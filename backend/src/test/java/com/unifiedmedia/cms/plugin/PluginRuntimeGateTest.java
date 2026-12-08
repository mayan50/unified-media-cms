package com.unifiedmedia.cms.plugin;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
class PluginRuntimeGateTest {
 @Test void submissionStaysPinnedAfterMethodReturnsUntilCommit()throws Exception{
  var gate=new PluginRuntimeGate();var entered=new CountDownLatch(1);var commit=new CountDownLatch(1);var worker=Executors.newSingleThreadExecutor();
  try{
   var result=worker.submit(()->{TransactionSynchronizationManager.initSynchronization();try{
    assertEquals("frozen",gate.submission(()->"frozen"));entered.countDown();assertTrue(commit.await(3,TimeUnit.SECONDS));
    for(var callback:TransactionSynchronizationManager.getSynchronizations())callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
    return true;
   }finally{TransactionSynchronizationManager.clearSynchronization();}});
   assertTrue(entered.await(3,TimeUnit.SECONDS));assertThrows(PluginOperationException.class,()->gate.reload(()->"unsafe"));
   commit.countDown();assertTrue(result.get(3,TimeUnit.SECONDS));assertEquals("reloaded",gate.reload(()->"reloaded"));
  }finally{commit.countDown();worker.shutdownNow();}
 }
 @Test void asynchronousExecutorRetainsLeaseUntilGatewayAndUnwindingHaveReturned()throws Exception{
  var gate=new PluginRuntimeGate();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var worker=Executors.newSingleThreadExecutor();
  com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor.PipelineJobServiceGateway gateway=id->{entered.countDown();try{assertTrue(release.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}};
  var executor=new com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor(gateway,org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.run.PipelineRunService.class),null,null,gate);
  try{var done=worker.submit(()->executor.executeRun(java.util.UUID.randomUUID()));assertTrue(entered.await(3,TimeUnit.SECONDS));assertThrows(PluginOperationException.class,()->gate.reload(()->true));release.countDown();done.get(3,TimeUnit.SECONDS);assertTrue(gate.reload(()->true));}
  finally{release.countDown();worker.shutdownNow();}
 }
 @Test void rollbackAndFailedCallsReleaseTheirLeases(){
  var gate=new PluginRuntimeGate();assertThrows(IllegalStateException.class,()->gate.call(()->{throw new IllegalStateException();}));
  TransactionSynchronizationManager.initSynchronization();try{
   assertThrows(IllegalStateException.class,()->gate.submission(()->{throw new IllegalStateException();}));
   assertThrows(PluginOperationException.class,()->gate.reload(()->true));
   for(var callback:TransactionSynchronizationManager.getSynchronizations())callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
  }finally{TransactionSynchronizationManager.clearSynchronization();}
  assertTrue(gate.reload(()->true));
 }
 @Test void runningCallBlocksReloadAndRecursiveLeaseIsSafe(){var gate=new PluginRuntimeGate();gate.call(()->{gate.call(()->true);assertThrows(PluginOperationException.class,()->gate.reload(()->true));return true;});assertTrue(gate.reload(()->true));}
}
