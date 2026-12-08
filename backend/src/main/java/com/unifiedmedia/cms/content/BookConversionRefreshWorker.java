package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Single-application dispatcher, like the existing Run executor (not a multi-instance lease).
 * No transaction/owner lock spans preparation or asynchronous execution. Failed Runs remain
 * visible/retryable in the existing history; a poll must not silently retry them forever. */
@Service
@Slf4j
@RequiredArgsConstructor
public class BookConversionRefreshWorker {
    private final BookConversionRefreshQueue queue;
    private final BookFormatDownloadService downloads;
    private final PipelineRunExecutor executor;
    @Value("${cms.conversions.refresh.enabled:true}") private boolean enabled;

    @Scheduled(fixedDelayString="${cms.conversions.refresh.poll-ms:5000}",initialDelayString="${cms.conversions.refresh.initial-delay-ms:15000}")
    public void scheduled() {
        if(enabled) drain();
    }

    /** Public for bounded integration checks; scheduling and direct drains cannot overlap. */
    public synchronized void drain() {
        for(var intent:queue.pending()) {
            try { process(intent); }
            catch(org.springframework.dao.DataAccessException infrastructure) {
                // Do not acknowledge unobserved database state; the next poll recovers it.
                log.warn("转换自动更新记录暂不可用");
            } catch(RuntimeException unavailable) {
                queue.finish(intent,intent.runGeneration()==null?intent.requested():intent.runGeneration(),"PREPARATION_UNAVAILABLE");
                log.warn("已有转换自动更新暂不可用，请检查版本资源或处理记录");
            }
        }
    }

    private void process(BookConversionRefreshQueue.Intent intent) {
        var formats=queue.existingFormats(intent.versionId());
        if(formats.isEmpty()) {queue.finish(intent,intent.requested(),null);return;}
        var active=queue.activeRun(intent.versionId());
        if(active!=null&&!active.equals(intent.runId())) {queue.follow(intent,active);queue.defer(intent);return;}
        String readyFormat=null;
        if(intent.runId()!=null && intent.runGeneration()!=null && intent.runGeneration()>intent.handled()) {
            var format=downloads.runFormat(intent.runId());
            var state=downloads.status(intent.assetId(),intent.versionId(),format,intent.runId());
            if("WAITING".equals(state.status())) {queue.defer(intent);return;}
            if("FAILED".equals(state.status()) || "CANCELLED".equals(state.status())) {
                queue.finish(intent,intent.runGeneration(),"CONVERSION_"+state.status());return;
            }
            if("READY".equals(state.status())) readyFormat=format;
            else queue.clearRun(intent);
        }
        try {
            for(var format:formats) {
                if(format.equals(readyFormat))continue;
                var result=downloads.prepare(intent.assetId(),intent.versionId(),format);
                if("READY".equals(result.status()))continue;
                queue.follow(intent,result.runId());
                if(result.dispatchRequired())executor.dispatch("start",result.runId(),downloads.dispatchTask(result.runId()),
                        ()->executor.executeRun(result.runId()));
                return;
            }
            queue.finish(intent,readyFormat==null?intent.requested():intent.runGeneration(),null);
        } catch(org.springframework.dao.DataAccessException infrastructure) { throw infrastructure; }
        catch(RuntimeException unavailable) {
            // Fixed diagnostic only. An edit stays committed; manual format preparation
            // surfaces the underlying resource issue and remains an independent retry.
            queue.finish(intent,intent.requested(),"PREPARATION_UNAVAILABLE");
            log.warn("已有转换自动更新未能准备，请检查版本资源或处理记录");
        }
    }
}
