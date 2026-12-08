package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiCapabilityException;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongSupplier;
import static com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code.*;

/** One deadline for the entire operation, not a fresh allowance for each provider/model. */
@Component
public class InternetExecutionGuard {
    // Preserve the previous browser limits; now enforce them on the server as well.
    public record Policy(long searchTimeoutMs,long extractionTimeoutMs,long responseGraceMs) {}
    public static final Policy POLICY=new Policy(32*25_000L,32*25_000L+900_000L,10_000L);
    private final PipelineCancellationGuard cancellations;
    private final LongSupplier clock;
    private final Policy policy;
    // No queued paid calls. Saturation fails before any provider is contacted.
    private final ExecutorService workers=new ThreadPoolExecutor(0,8,60,TimeUnit.SECONDS,new SynchronousQueue<>(),r->{
        var thread=new Thread(r,"internet-execution");thread.setDaemon(true);return thread;
    },new ThreadPoolExecutor.AbortPolicy());
    @org.springframework.beans.factory.annotation.Autowired
    public InternetExecutionGuard(PipelineCancellationGuard cancellations){this(cancellations,POLICY,System::nanoTime);}
    InternetExecutionGuard(PipelineCancellationGuard cancellations,Policy policy,LongSupplier clock){
        this.cancellations=cancellations;this.policy=policy;this.clock=clock;
    }
    public Policy policy(){return policy;}
    public <T>T execute(boolean extraction,UUID runId,AiCapability.Cancellation external,Function<AiCapability.Cancellation,T> work){
        long deadline=clock.getAsLong()+TimeUnit.MILLISECONDS.toNanos(extraction?policy.extractionTimeoutMs():policy.searchTimeoutMs());
        var stopped=new AtomicBoolean();Future<T> pending=null;long nextCheck=clock.getAsLong();
        try {
            if(external.cancelled()||Thread.currentThread().isInterrupted()||runId!=null&&cancellations.isCancellationRequested(runId))throw new AiCapabilityException(CANCELLED);
            pending=workers.submit(()->{
                if(stopped.get()||Thread.currentThread().isInterrupted())throw new AiCapabilityException(CANCELLED);
                if(clock.getAsLong()>=deadline)throw new AiCapabilityException(TIMEOUT);
                // Stage boundaries must observe the deadline without waiting for the caller's polling loop.
                return work.apply(()->stopped.get()||Thread.currentThread().isInterrupted()||external.cancelled()||clock.getAsLong()>=deadline);
            });
            while(true){
                long now=clock.getAsLong();
                if(external.cancelled()||Thread.currentThread().isInterrupted())throw new AiCapabilityException(CANCELLED);
                if(runId!=null&&now>=nextCheck){
                    if(cancellations.isCancellationRequested(runId))throw new AiCapabilityException(CANCELLED);
                    nextCheck=now+TimeUnit.MILLISECONDS.toNanos(250);
                }
                long left=deadline-now;
                if(left<=0)throw new AiCapabilityException(TIMEOUT);
                try{
                    T result=pending.get(Math.min(left,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS);
                    if(external.cancelled()||Thread.currentThread().isInterrupted()||runId!=null&&cancellations.isCancellationRequested(runId))throw new AiCapabilityException(CANCELLED);
                    if(clock.getAsLong()>=deadline)throw new AiCapabilityException(TIMEOUT);
                    return result;
                }
                catch(TimeoutException waiting){/* Recheck the same operation deadline and persisted cancellation. */}
            }
        }catch(RejectedExecutionException busy){throw new AiCapabilityException(UNAVAILABLE);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new AiCapabilityException(CANCELLED);}
        catch(ExecutionException failed){
            if(failed.getCause() instanceof Error fatal)throw fatal;
            // A transport failure racing with termination must not hide the operation's final state.
            if(external.cancelled()||Thread.currentThread().isInterrupted()||runId!=null&&cancellations.isCancellationRequested(runId))throw new AiCapabilityException(CANCELLED);
            if(clock.getAsLong()>=deadline)throw new AiCapabilityException(TIMEOUT);
            if(failed.getCause() instanceof RuntimeException safe)throw safe;
            throw new AiCapabilityException(UNAVAILABLE);
        }finally{
            stopped.set(true);
            if(pending!=null&&!pending.isDone())pending.cancel(true);
        }
    }
    @PreDestroy public void close(){workers.shutdownNow();}
}
