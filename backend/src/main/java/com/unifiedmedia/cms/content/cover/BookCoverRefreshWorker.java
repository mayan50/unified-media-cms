package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

@Service @RequiredArgsConstructor
public class BookCoverRefreshWorker {
    private final BookCoverRefreshQueue queue;
    private final BookCoverRefreshService refresh;
    private final PipelineRunExecutor executor;
    private final JdbcTemplate jdbc;
    @Value("${cms.covers.refresh.enabled:true}") private boolean enabled;
    @Scheduled(fixedDelayString="${cms.covers.refresh.poll-ms:5000}",initialDelayString="${cms.covers.refresh.initial-delay-ms:15000}")
    public void scheduled(){if(enabled) drain();}
    public synchronized void drain(){for(var intent:queue.pending()){
        try {
            if(intent.runId()!=null&&intent.generation()!=null&&intent.generation()>intent.handled()) {
                var states=jdbc.queryForList("SELECT status FROM pipeline_runs WHERE id=?",String.class,intent.runId());
                if(!states.isEmpty()&&!java.util.Set.of("SUCCESS","WARN","FAILED","CANCELLED").contains(states.get(0))) continue;
                queue.finish(intent,intent.generation(),states.isEmpty()?"RUN_MISSING":java.util.Set.of("SUCCESS","WARN").contains(states.get(0))?null:"REFRESH_"+states.get(0));
                continue;
            }
            var submission=refresh.prepareWork(intent.assetId());
            if(submission==null){queue.finish(intent,intent.requested(),null);continue;}
            queue.follow(intent,submission.runId());
            if(!executor.dispatch("start",submission.runId(),submission.taskId(),()->executor.executeRun(submission.runId())))
                queue.finish(intent,intent.requested(),"DISPATCH_REJECTED");
        } catch(BookCoverRefreshService.RefreshLockedException locked) {queue.paused(intent);}
        catch(BookCoverRefreshService.RefreshActiveException active) { /* keep the newer intent pending */ }
        catch(org.springframework.dao.DataAccessException unavailable) { /* keep durable intent pending */ }
        catch(RuntimeException unavailable){queue.finish(intent,intent.requested(),unavailable instanceof BookCoverRefreshService.StyleUnavailableException?"STYLE_UNKNOWN":"PREPARATION_UNAVAILABLE");}
    }}
}
