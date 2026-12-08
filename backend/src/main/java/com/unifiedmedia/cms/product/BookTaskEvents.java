package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;
import java.util.*;

/** Notify only committed business results; a failed transaction must not advance the UI. */
@Service
@lombok.RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class BookTaskEvents {
    private final List<PipelineEventListener> listeners;
    public void changed(PipelineTask task) {
        UUID id=task.getId(),job=task.getJobId();String status=task.getStatus(),error=task.getErrorMessage();
        Runnable notify=()->listeners.forEach(listener->{
            try { listener.onTaskStatusChanged(id,job,status,error); }
            catch(RuntimeException unavailable) { log.warn("任务结果已提交，但实时通知失败"); }
        });
        if(TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCommit(){notify.run();}
            });
        else notify.run();
    }
}
