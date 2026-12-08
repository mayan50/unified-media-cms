package com.unifiedmedia.cms.plugin;

import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternetExecutionGuardTest {
    @Test void deadlineClosesTheStageGateBeforeTheMonitorObservesIt() {
        var now=new AtomicLong();var gateObserved=new CountDownLatch(1);var nextStage=new AtomicInteger();
        var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class),new InternetExecutionGuard.Policy(1000,1000,10),()->{
            long value=now.get();
            if(value>TimeUnit.MILLISECONDS.toNanos(1000)&&!Thread.currentThread().getName().equals("internet-execution"))
                await(gateObserved);
            return value;
        });
        try {
            var failure=assertThrows(AiCapabilityException.class,()->guard.execute(true,null,AiCapability.Cancellation.none(),control->{
                now.set(TimeUnit.MILLISECONDS.toNanos(1001));
                try {if(!control.cancelled())nextStage.incrementAndGet();}
                finally {gateObserved.countDown();}
                return "late result";
            }));
            assertEquals(AiCapabilityException.Code.TIMEOUT,failure.code());
            assertEquals(0,nextStage.get(),"An expired operation must not begin another search or inference");
        }finally {guard.close();}
    }

    @Test void aConnectionFailureAfterTheDeadlineIsReportedAsTimeout() {
        var now=new AtomicLong();var reads=new AtomicInteger();var waiting=new CountDownLatch(1);
        var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class),new InternetExecutionGuard.Policy(1000,1000,10),()->{
            long value=now.get();if(!Thread.currentThread().getName().equals("internet-execution")&&reads.incrementAndGet()==3)waiting.countDown();return value;
        });
        try {
            var failure=assertThrows(AiCapabilityException.class,()->guard.execute(true,null,AiCapability.Cancellation.none(),control->{
                await(waiting);now.set(TimeUnit.MILLISECONDS.toNanos(1001));throw new AiCapabilityException(AiCapabilityException.Code.CONNECTION);
            }));
            assertEquals(AiCapabilityException.Code.TIMEOUT,failure.code());
        }finally {guard.close();}
    }

    @Test void aConnectionFailureAfterCancellationIsReportedAsCancelled() {
        var waiting=new CountDownLatch(1);var cancelled=new AtomicBoolean();var checks=new AtomicInteger();
        AiCapability.Cancellation external=()->{
            boolean value=cancelled.get();
            if(!Thread.currentThread().getName().equals("internet-execution")&&checks.incrementAndGet()==2)waiting.countDown();
            return value;
        };
        var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class));
        try {
            var failure=assertThrows(AiCapabilityException.class,()->guard.execute(true,null,external,control->{
                await(waiting);cancelled.set(true);throw new AiCapabilityException(AiCapabilityException.Code.CONNECTION);
            }));
            assertEquals(AiCapabilityException.Code.CANCELLED,failure.code());
        }finally {guard.close();}
    }

    @Test void normalResultsAndConnectionFailuresKeepTheirMeaning() {
        var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class));
        try {
            assertEquals("ready",guard.execute(true,null,AiCapability.Cancellation.none(),control->"ready"));
            var failure=assertThrows(AiCapabilityException.class,()->guard.execute(true,null,AiCapability.Cancellation.none(),control->{throw new AiCapabilityException(AiCapabilityException.Code.CONNECTION);}));
            assertEquals(AiCapabilityException.Code.CONNECTION,failure.code());
        }finally {guard.close();}
    }

    private static void await(CountDownLatch latch) {
        try {assertTrue(latch.await(3,TimeUnit.SECONDS),"Controlled phase was not reached");}
        catch(InterruptedException failure){Thread.currentThread().interrupt();throw new AssertionError(failure);}
    }

    @Test void persistedCancelInterruptsRealSearchHttpAndNeverContactsTheNextProvider()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var exited=new CountDownLatch(1);
        var cancelled=new AtomicBoolean();var cancellation=mock(PipelineCancellationGuard.class);
        UUID runId=UUID.randomUUID();when(cancellation.isCancellationRequested(runId)).thenAnswer(i->cancelled.get());
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/search",exchange->{entered.countDown();try{
            release.await(5,TimeUnit.SECONDS);byte[] json="{}".getBytes();exchange.sendResponseHeaders(200,json.length);exchange.getResponseBody().write(json);
        }catch(Exception ignored){}finally{exchange.close();}});server.start();
        var settings=mock(InternetMetadataSettingsService.class);var providers=mock(WebSearchSettingsService.class);
        var search=new InternetSearchService(settings,providers);
        var choices=List.of(new InternetMetadataSettingsService.Choice("first",true),new InternetMetadataSettingsService.Choice("second",true));
        when(settings.validate(any(),any())).thenReturn(choices);
        var config=new WebSearchSettingsService.View("fixture",List.of("fixture"),10,true,0,false);
        when(providers.view(anyString())).thenReturn(config);
        when(providers.searchConfigured(eq("first"),anyString(),any())).thenAnswer(i->{try{
            WebSearchHttp.transport().get(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/search"),Map.of());return List.of();
        }finally{exited.countDown();}});
        var callers=Executors.newSingleThreadExecutor();var guard=new InternetExecutionGuard(cancellation);
        try{
            var pending=callers.submit(()->guard.execute(true,runId,AiCapability.Cancellation.none(),control->
                    search.search("public fixture",InternetMetadataSettingsService.Mode.ALL,choices,null,control::cancelled)));
            assertTrue(entered.await(3,TimeUnit.SECONDS));cancelled.set(true);
            var failure=assertThrows(ExecutionException.class,()->pending.get(3,TimeUnit.SECONDS));
            assertEquals(AiCapabilityException.Code.CANCELLED,((AiCapabilityException)failure.getCause()).code());
            assertTrue(exited.await(3,TimeUnit.SECONDS),"real HTTP waiting must end before the server replies");
            verify(providers,never()).searchConfigured(eq("second"),anyString(),any());
        }finally{release.countDown();guard.close();callers.shutdownNow();server.stop(0);}
    }

    @Test void oneDeadlineSpansMultipleStagesAndDoesNotRenewForSecondInference()throws Exception{
        var now=new AtomicLong();var entered=new CountDownLatch(1);var stopped=new CountDownLatch(1);
        var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class),new InternetExecutionGuard.Policy(1000,1000,10),now::get);
        var callers=Executors.newSingleThreadExecutor();var stages=new AtomicInteger();
        try{
            var pending=callers.submit(()->guard.execute(true,null,AiCapability.Cancellation.none(),control->{
                stages.incrementAndGet();now.set(TimeUnit.MILLISECONDS.toNanos(800)); // Search and the first inference consumed this.
                stages.incrementAndGet();entered.countDown();
                try{new CountDownLatch(1).await();throw new AssertionError("unreachable");}
                catch(InterruptedException cancelled){Thread.currentThread().interrupt();assertTrue(control.cancelled());throw new AiCapabilityException(AiCapabilityException.Code.CANCELLED);}
                finally{stopped.countDown();}
            }));
            assertTrue(entered.await(3,TimeUnit.SECONDS));now.set(TimeUnit.MILLISECONDS.toNanos(1001));
            var failure=assertThrows(ExecutionException.class,()->pending.get(3,TimeUnit.SECONDS));
            assertEquals(AiCapabilityException.Code.TIMEOUT,((AiCapabilityException)failure.getCause()).code());
            assertTrue(stopped.await(3,TimeUnit.SECONDS));assertEquals(2,stages.get());
        }finally{guard.close();callers.shutdownNow();}
    }

    @Test void cancellationRemainsStickyEvenIfAProviderSwallowsTheThreadInterrupt()throws Exception{
        var cancelled=new AtomicBoolean();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var exited=new CountDownLatch(1);
        var after=new AtomicBoolean();var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class));var callers=Executors.newSingleThreadExecutor();
        try{
            var pending=callers.submit(()->guard.execute(true,null,cancelled::get,control->{
                entered.countDown();try{release.await();}catch(InterruptedException ignored){Thread.interrupted();}
                if(!control.cancelled())after.set(true);exited.countDown();return "unused";
            }));
            assertTrue(entered.await(3,TimeUnit.SECONDS));cancelled.set(true);
            var failure=assertThrows(ExecutionException.class,()->pending.get(3,TimeUnit.SECONDS));
            assertEquals(AiCapabilityException.Code.CANCELLED,((AiCapabilityException)failure.getCause()).code());
            assertTrue(exited.await(3,TimeUnit.SECONDS));assertFalse(after.get());
        }finally{release.countDown();guard.close();callers.shutdownNow();}
    }

    @Test void cancelBeforeSubmissionDoesNotRunOrSpendAndPolicyComesFromOnePlace(){
        var guard=new InternetExecutionGuard(mock(PipelineCancellationGuard.class));var called=new AtomicBoolean();
        try{
            assertEquals(AiCapabilityException.Code.CANCELLED,assertThrows(AiCapabilityException.class,()->guard.execute(true,null,()->true,control->{called.set(true);return 1;})).code());
            assertFalse(called.get());assertEquals(1_700_000,guard.policy().extractionTimeoutMs());assertEquals(800_000,guard.policy().searchTimeoutMs());assertEquals(10_000,guard.policy().responseGraceMs());
        }finally{guard.close();}
    }
}
