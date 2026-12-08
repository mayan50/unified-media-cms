package com.unifiedmedia.cms.content;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Bounded background IO. Opening a page never queues a whole-library scan. */
@Service @RequiredArgsConstructor
public class WorkMaintenanceWorker {
    private final WorkMaintenanceQueue queue;
    private final WorkInspectionService inspection;
    @Value("${cms.maintenance.enabled:true}") private boolean enabled;
    @Scheduled(fixedDelayString="${cms.maintenance.poll-ms:30000}",initialDelayString="${cms.maintenance.initial-delay-ms:60000}")
    public void scheduled(){if(enabled)drain();}
    public synchronized void drain(){
        queue.discover();
        for(int i=0;i<2;i++){
            var claim=queue.claim();if(claim==null)return;
            WorkHealthPolicy.Outcome outcome;
            try {outcome=inspection.inspect(claim.assetId(),claim.repair());}
            catch(RuntimeException unavailable){outcome=new WorkHealthPolicy.Outcome("UNCONFIRMED","本次检查未完成，稍后自动重试；也可手动处理",false);}
            queue.finish(claim,outcome);
        }
    }
}
