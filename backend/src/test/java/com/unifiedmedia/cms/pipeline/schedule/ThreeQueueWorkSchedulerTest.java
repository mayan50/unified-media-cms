package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 二段：通用三队列调度器的反例锁定（纯单测，不起 Spring）。
 *
 * <p>每个用例对应一条「修复前会挂」的反例：整波等待（队列头部受阻不得阻塞
 * 后方可运行件）、在队列里阻塞等待（额度取不到只能留队，不许占线程干等）、
 * 池满成批超发（一次扫描放进去的件必须共同受池容量与暂存预算约束）、
 * 按业务分支（非图书的读→写夹具不改调度器即可接入）。
 */
class ThreeQueueWorkSchedulerTest {

    /** 计数闸门：每个资源键最多 {@code limit} 件同时持有，并记录峰值。 */
    static final class CountingGate implements ResourceGate {
        private final String prefix;
        private final int limit;
        private final Map<String,Integer> held=new ConcurrentHashMap<>();
        private final Map<String,Integer> peak=new ConcurrentHashMap<>();
        CountingGate(String prefix,int limit){this.prefix=prefix;this.limit=limit;}
        public boolean supports(String resource){return resource!=null&&resource.startsWith(prefix);}
        public synchronized boolean acquire(String resource){
            int current=held.getOrDefault(resource,0);
            if(current>=limit)return false;
            held.put(resource,current+1);
            peak.merge(resource,current+1,Math::max);
            return true;
        }
        public synchronized void release(String resource){held.merge(resource,-1,Integer::sum);}
        synchronized int heldNow(String resource){return held.getOrDefault(resource,0);}
        synchronized int peak(String resource){return peak.getOrDefault(resource,0);}
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ResourceGate> provider(ResourceGate... gates){
        List<ResourceGate> list=List.of(gates);
        return new ObjectProvider<>() {
            @Override public ResourceGate getObject(){throw new UnsupportedOperationException();}
            @Override public ResourceGate getObject(Object... args){throw new UnsupportedOperationException();}
            @Override public ResourceGate getIfAvailable(){return null;}
            @Override public ResourceGate getIfUnique(){return null;}
            @Override public java.util.Iterator<ResourceGate> iterator(){return list.iterator();}
            @Override public java.util.stream.Stream<ResourceGate> stream(){return list.stream();}
        };
    }

    private static void awaitTrue(BooleanSupplier condition) throws TimeoutException,InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(!condition.getAsBoolean()){
            if(System.nanoTime()>deadline)throw new TimeoutException("等待调度器状态超时");
            TimeUnit.MILLISECONDS.sleep(10);
        }
    }

    /** 一件会挂住当前额度的工作：开工即计入 active，直到 hold 放行。 */
    private static Callable<String> heldWork(AtomicInteger active,Semaphore hold){
        return ()->{
            active.incrementAndGet();
            hold.acquire();
            active.decrementAndGet();
            return "done";
        };
    }

    private static WorkRequest<String> request(Category category,Callable<String> execution){
        return new WorkRequest<>(UUID.randomUUID(),category,execution);
    }

    // 反例一：写入队列最多 3 件同时执行；第 4 件必须等空位（修复前若整批
    // 一起放行，或队列无上限，此断言挂）。
    @Test void writeQueueCapsAtThreeAndFourthBackfills() throws Exception {
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,Long.MAX_VALUE)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            List<CompletableFuture<String>> futures=new ArrayList<>();
            for(int i=0;i<4;i++)futures.add(scheduler.submit(request(Category.WRITE,heldWork(active,hold))));
            awaitTrue(()->active.get()==3);
            // 第 4 件未获得空位：既不在跑，也没有占线程池空转。
            assertThat(active.get()).isEqualTo(3);
            hold.release(3);
            awaitTrue(()->active.get()==1);
            hold.release(1);
            for(var future:futures)assertThat(future.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 反例二：三队列合计最多吃满 9 线程池，第 10 件留队列等归还——
    // 一次扫描不得成批超发（tryAdmit 必须在扫描内即计入占用）。
    @Test void sharedPoolCapsAtNineAcrossCategories() throws Exception {
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,Long.MAX_VALUE)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            List<CompletableFuture<String>> futures=new ArrayList<>();
            for(var category:List.of(Category.READ,Category.PROCESS,Category.WRITE))
                for(int i=0;i<3;i++)futures.add(scheduler.submit(request(category,heldWork(active,hold))));
            futures.add(scheduler.submit(request(Category.WRITE,heldWork(active,hold))));
            awaitTrue(()->active.get()==9);
            assertThat(active.get()).isEqualTo(9);
            hold.release(9);
            awaitTrue(()->active.get()==1);
            hold.release(1);
            for(var future:futures)assertThat(future.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 反例三：队列头部等 115 账号写锁时，后方无额度要求的工作必须先走
    // （整波等待在此挂）；写锁等额度的件不得占线程池空转。
    @Test void gateBlockedHeadDoesNotStopUnrelatedWorkBehind() throws Exception {
        var gate=new CountingGate("115:",1);
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var first=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            // 头部受阻件：同账号第二件，额度被第一件占着。
            var queued=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,heldWork(active,hold)));
            // 后方无关件：无额度要求，必须越过受阻头部先走。
            var unrelated=scheduler.submit(request(Category.PROCESS,()->"unrelated"));
            assertThat(unrelated.get(5,TimeUnit.SECONDS)).isEqualTo("unrelated");
            assertThat(queued).isNotDone();
            // 两件都各自占住一个 hold 信号量，放行两份让 first 退出、
            // finally 归还账号额度并重新扫描，queued 才开工。
            hold.release(2);
            assertThat(first.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(queued.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 反例四：同一 115 账号写入串行——额度闸门保证同键峰值 1，
    // 等待发生在队列而不是线程上（占线程干等的实现在池上限用例挂）。
    @Test void singleAccountWritesSerializeThroughGate() throws Exception {
        var gate=new CountingGate("115:",1);
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            var concurrent=new AtomicInteger();
            List<CompletableFuture<String>> futures=new ArrayList<>();
            for(int i=0;i<6;i++)futures.add(scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,()->{
                        concurrent.incrementAndGet();
                        TimeUnit.MILLISECONDS.sleep(50);
                        concurrent.decrementAndGet();
                        return "done";
                    })));
            for(var future:futures)assertThat(future.get(10,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(gate.peak("115:account-a")).isEqualTo(1);
        }
    }

    // 反例五：下游暂存占满时暂停预读——读取件留队列，写入件不受影响；
    // 暂存按文件粒度持续计入：件完成（读段结束、副本仍占盘等处理/等写）
    // 不归还预算，业务 releaseStaging 后读取件才继续。
    // 修复前件完成即自动归还计数，extraRead 会在副本仍在盘时被放行，
    // 实际占盘超预算——正是「预算 100、两件各 60 读完排队占盘 120」的洞。
    @Test void stagingSpansFileLifecycleUntilBusinessRelease() throws Exception {
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,1000L)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var bigRead=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),1000L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            var extraRead=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),1L,heldWork(active,hold)));
            var write=scheduler.submit(request(Category.WRITE,()->"write-done"));
            assertThat(write.get(5,TimeUnit.SECONDS)).isEqualTo("write-done");
            assertThat(extraRead).isNotDone();
            // bigRead 件完成：副本仍在盘，预算不得随件完成归还。
            hold.release(1);
            assertThat(bigRead.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(extraRead).isNotDone();
            // 文件最后一个使用者释放后业务归还，extraRead 才获准入。
            scheduler.releaseStaging(1000L);
            hold.release(1);
            assertThat(extraRead.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 一段反例：预算 100、两个各 60 字节文件——第二件必须等第一件
    // 文件级释放后才准入，实际占盘不超预算；无关处理/写入件不受影响。
    @Test void sixtyByteFilesSerializeUntilFileRelease() throws Exception {
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,100L)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var first=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),60L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            var second=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),60L,heldWork(active,hold)));
            var process=scheduler.submit(request(Category.PROCESS,()->"process-done"));
            assertThat(process.get(5,TimeUnit.SECONDS)).isEqualTo("process-done");
            assertThat(second).isNotDone();
            // 第一件读取段结束：副本仍占 60 预算，第二件照旧留队。
            hold.release(1);
            assertThat(first.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(second).isNotDone();
            // 文件级释放后第二件获准入。
            scheduler.releaseStaging(60L);
            hold.release(1);
            assertThat(second.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 一段反例：单个 101 字节文件超过 100 预算——永等不到空位，不得排队
    // 挂起：提交即以 StagingBudgetExceededException 收口，闭包零次执行；
    // 后续件照常运行（业务层据此建行给出明确任务结果）。
    @Test void oversizeFileCompletesImmediatelyWithoutQueueing() throws Exception {
        var executed=new AtomicInteger();
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,100L)){
            var future=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),101L,()->{executed.incrementAndGet();return "never";}));
            assertThatThrownBy(()->future.get(1,TimeUnit.SECONDS))
                    .hasCauseInstanceOf(StagingBudgetExceededException.class);
            assertThat(executed.get()).isZero();
            var sibling=scheduler.submit(request(Category.READ,()->"sibling-done"));
            assertThat(sibling.get(5,TimeUnit.SECONDS)).isEqualTo("sibling-done");
        }
    }

    // 一段反例：大小未知输入以 0 预约准入，实际读取量经 tryAccountStaging
    // 原子核验——超限返回 false 且不占用预算；恰可计入时真实计入，
    // 满额后新读取件留队，业务归还后恢复。
    @Test void unknownSizeVerifiedAtomicallyAtActualRead() throws Exception {
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,100L)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var unknown=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),0L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            assertThat(scheduler.tryAccountStaging(101L)).isFalse();
            var second=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),60L,heldWork(active,hold)));
            awaitTrue(()->active.get()==2);
            assertThat(scheduler.tryAccountStaging(40L)).isTrue();
            var third=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),1L,heldWork(active,hold)));
            assertThat(third).isNotDone();
            scheduler.releaseStaging(40L);
            awaitTrue(()->active.get()==3);
            hold.release(3);
            assertThat(third.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(unknown.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(second.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 反例六：非图书夹具（视频 ffprobe 探测：读→写，跳过处理；读可重复）。
    // 夹具只说类别与资源键，调度器零改动即接入——若调度器按业务分支，
    // 本用例根本无法用现有 SPI 表达。
    @Test void nonBookProbeWorkRunsReadThenWriteWithoutSchedulerChange() throws Exception {
        var gate=new CountingGate("probe:",1);
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            List<String> order=new java.util.concurrent.CopyOnWriteArrayList<>();
            var taskId=UUID.randomUUID();
            var probeWrite=new CompletableFuture<String>();
            var probeRead=scheduler.submit(new WorkRequest<>(taskId,Category.READ,
                    java.util.Set.of(),0L,()->{order.add("read");return "probe-data";}));
            probeRead.thenAccept(data->probeWrite.complete(scheduler.submit(
                    new WorkRequest<>(taskId,Category.WRITE,java.util.Set.of("probe:node-x"),0L,
                            ()->{order.add("write");return "written:"+data;})).join()));
            awaitTrue(()->order.size()==2);
            assertThat(order).containsExactly("read","write");
            // 读类别可重复（重探测再读一次），写入仍受 probe 资源额度约束。
            var repeat=scheduler.submit(new WorkRequest<>(taskId,Category.READ,
                    java.util.Set.of(),0L,()->"probe-data"));
            assertThat(repeat.get(5,TimeUnit.SECONDS)).isEqualTo("probe-data");
        }
    }

    // 反例七：执行闭包抛错必须走完额度归还，后续件照常准入；
    // 错误原样交给 future，不让调度器吞掉或半取额度泄漏。
    @Test void failingWorkReleasesSlotsAndResourcesForSiblings() throws Exception {
        var gate=new CountingGate("115:",1);
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            var failed=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,()->{throw new IllegalStateException("fixture: 发布失败");}));
            awaitTrue(failed::isDone);
            assertThat(failed).isCompletedExceptionally();
            var sibling=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,()->"done"));
            assertThat(sibling.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(gate.peak("115:account-a")).isEqualTo(1);
        }
    }

    // 反例八：声明的资源键没有任何闸门计量（如本地目标的写入键）——
    // 不得因此被拒之门外。修复前 gateFor 为 null 被误判额度不足，
    // 工作永久留队：BookContentLifecycle 集成一度整体挂死于此。
    @Test void resourceKeyWithoutAnyGateStillRuns() throws Exception {
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,Long.MAX_VALUE)){
            var outcome=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("storage-write:"+UUID.randomUUID()),0L,()->"done"));
            assertThat(outcome.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 二段反例：A 占住 115 写额度上传中，B 已处理完排队等同一额度——
    // 按组取消 B：B 无需等 A 放行即以 ScheduledWorkAbortedException 收口，
    // 执行闭包零次调用（零次新存储操作）；A 继续执行不受影响；
    // 修复前 B 只能挂在队列里等 A 归还额度才能进闭包收口。
    @Test void cancellingQueuedRunDoesNotWaitForSiblingGateHolder() throws Exception {
        var gate=new CountingGate("115:",1);
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var runA=UUID.randomUUID();
            var runB=UUID.randomUUID();
            var a=scheduler.submit(new WorkRequest<>(runA,runA,Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            var bExecuted=new AtomicInteger();
            var b=scheduler.submit(new WorkRequest<>(runB,runB,Category.WRITE,
                    java.util.Set.of("115:account-a"),0L,()->{bExecuted.incrementAndGet();return "never";}));
            assertThat(b).isNotDone();
            assertThat(scheduler.cancelPending(runB)).isEqualTo(1);
            assertThatThrownBy(()->b.get(1,TimeUnit.SECONDS))
                    .hasCauseInstanceOf(ScheduledWorkAbortedException.class);
            assertThat(bExecuted.get()).isZero();
            assertThat(a).isNotDone();
            hold.release(1);
            assertThat(a.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(gate.peak("115:account-a")).isEqualTo(1);
        }
    }

    // 二段配套：按组取消只移除排队件，已在执行的件不被误伤——
    // 运行中的收口由闭包内取消检查点负责。
    @Test void cancelPendingLeavesRunningWorkUntouched() throws Exception {
        var group=UUID.randomUUID();
        try(var scheduler=new ThreeQueueWorkScheduler(provider(),3,9,Long.MAX_VALUE)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var running=scheduler.submit(new WorkRequest<>(group,group,Category.PROCESS,
                    java.util.Set.of(),0L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            assertThat(scheduler.cancelPending(group)).isZero();
            hold.release(1);
            assertThat(running.get(5,TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    // 二段反例：资源键→闸门解析（生产中含 DB 查询）阻塞时不得占住全局
    // 队列锁——解析卡住期间，后方无关件照常提交并执行。
    // 修复前解析持锁，unrelated 会挂死在 drain 的锁竞争上直至超时。
    @Test void blockedGateResolutionDoesNotHoldTheQueueLock() throws Exception {
        var latch=new java.util.concurrent.CountDownLatch(1);
        var resolving=new java.util.concurrent.atomic.AtomicBoolean();
        var slowGate=new ResourceGate() {
            @Override public boolean supports(String resource){
                if("slow:node".equals(resource)){
                    resolving.set(true);
                    try{latch.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}
                }
                return "slow:node".equals(resource);
            }
            @Override public boolean acquire(String resource){return true;}
            @Override public void release(String resource){}
        };
        try(var scheduler=new ThreeQueueWorkScheduler(provider(slowGate),3,9,Long.MAX_VALUE)){
            var slowBox=new java.util.concurrent.atomic.AtomicReference<CompletableFuture<String>>();
            var resolver=new Thread(()->slowBox.set(scheduler.submit(new WorkRequest<>(
                    UUID.randomUUID(),Category.WRITE,java.util.Set.of("slow:node"),0L,()->"slow-done"))));
            resolver.start();
            awaitTrue(resolving::get);
            // 解析线程正卡在 supports 里：此刻全局锁必须是空闲的。
            var unrelated=scheduler.submit(request(Category.PROCESS,()->"unrelated-done"));
            assertThat(unrelated.get(5,TimeUnit.SECONDS)).isEqualTo("unrelated-done");
            latch.countDown();
            awaitTrue(()->slowBox.get()!=null);
            assertThat(slowBox.get().get(5,TimeUnit.SECONDS)).isEqualTo("slow-done");
        }
    }

    // 二段反例：服务关闭时排队件以 SchedulerClosedException 明确收口，
    // 不留悬挂 future；关闭后再提交同样立即收口。
    @Test void closeConvergesQueuedWorkWithClosedException() throws Exception {
        var gate=new CountingGate("115:",1);
        var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE);
        var active=new AtomicInteger();
        var hold=new Semaphore(0);
        var running=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:account-a"),0L,heldWork(active,hold)));
        awaitTrue(()->active.get()==1);
        var queued=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:account-a"),0L,()->"never"));
        assertThat(queued).isNotDone();
        scheduler.close();
        assertThatThrownBy(()->queued.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        var afterClose=scheduler.submit(request(Category.PROCESS,()->"never"));
        assertThatThrownBy(()->afterClose.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        hold.release(1);
        // 已开工件由池关闭的中断自然收口（本断言只确认不留悬挂占位）。
        awaitTrue(running::isDone);
    }

    // 三段反例：同 115 账号两节点的写入键经闸门锁外归并为同一身份键——
    // 两件共用额度串行（修前按节点键各占一份、同账号双倍占写入线程为红）；
    // 归并不影响异键件照常并行；归并发生在锁外 resolve，调度器零厂商认知。
    @Test void normalizedIdentityKeysShareQuotaAcrossNodes() throws Exception {
        var heldKeys=new java.util.concurrent.ConcurrentHashMap<String,Integer>();
        var peaks=new java.util.concurrent.ConcurrentHashMap<String,Integer>();
        var gate=new ResourceGate() {
            @Override public boolean supports(String resource){return resource!=null&&resource.startsWith("storage-write:");}
            @Override public String normalize(String resource){
                return resource.endsWith("node-a")||resource.endsWith("node-b")
                        ?"storage-write:115:acc1":resource;
            }
            @Override public synchronized boolean acquire(String key){
                int current=heldKeys.getOrDefault(key,0);
                if(current>=1)return false;
                heldKeys.put(key,current+1);
                peaks.merge(key,current+1,Math::max);
                return true;
            }
            @Override public synchronized void release(String key){heldKeys.merge(key,-1,Integer::sum);}
        };
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            var active=new AtomicInteger();
            var hold=new Semaphore(0);
            var a=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("storage-write:node-a"),0L,heldWork(active,hold)));
            awaitTrue(()->active.get()==1);
            var b=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("storage-write:node-b"),0L,heldWork(active,hold)));
            assertThat(b).isNotDone();
            var other=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("storage-write:node-c"),0L,()->"other-done"));
            assertThat(other.get(5,TimeUnit.SECONDS)).isEqualTo("other-done");
            hold.release(2);
            assertThat(a.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(b.get(5,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(peaks.get("storage-write:115:acc1")).isEqualTo(1);
        }
    }

    /** 冷却闸门：按解除时刻安排唤醒（与生产 RemoteTargetWriteGate 同契约）。 */
    static final class CooldownGate implements ResourceGate {
        volatile long blockedUntilMillis=Long.MIN_VALUE; // 大于当前毫秒即冷却中
        final java.util.Set<String> wakeScheduled=java.util.concurrent.ConcurrentHashMap.newKeySet();
        Runnable recheck;ResourceGate.WakeTimer timer;
        @Override public boolean supports(String resource){return resource!=null&&resource.startsWith("cooldown:");}
        @Override public void attachWake(Runnable recheck,ResourceGate.WakeTimer timer){this.recheck=recheck;this.timer=timer;}
        @Override public synchronized boolean acquire(String key){
            long blockedUntil=blockedUntilMillis,now=System.currentTimeMillis();
            if(blockedUntil>now){
                if(timer!=null&&recheck!=null&&wakeScheduled.add(key))
                    timer.schedule(()->{wakeScheduled.remove(key);recheck.run();},Math.max(1,blockedUntil-now));
                return false;
            }
            return true;
        }
        @Override public synchronized void release(String key){}
    }

    // 复核二轮反例：冷却中的写入件留队列后，冷却结束、既无新提交也无他人
    // 归还额度——原写入必须凭闸门安排的自行唤醒开工（修前 acquire 只返回
    // false、闸门拿不到唤醒入口，件永挂队列直至无关提交触发重扫描为红）。
    // 等待期间不占写入线程：同批其他键与本地件照常推进。
    @Test void cooldownEndWakesBlockedWriteWithoutReleaseOrNewSubmission() throws Exception {
        var gate=new CooldownGate();
        try(var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE)){
            var executed=new AtomicInteger();
            gate.blockedUntilMillis=System.currentTimeMillis()+400;
            var write=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("cooldown:acc-a"),0L,()->{executed.incrementAndGet();return "done";}));
            // 冷却期间：等待件不占写入线程，本地／无额度件照常开工。
            var local=scheduler.submit(request(Category.WRITE,()->"local-done"));
            assertThat(local.get(5,TimeUnit.SECONDS)).isEqualTo("local-done");
            assertThat(write).isNotDone();
            assertThat(executed.get()).isZero();
            // 冷却到期、无任何新提交或归还：原写入凭自行唤醒开工。
            assertThat(write.get(10,TimeUnit.SECONDS)).isEqualTo("done");
            assertThat(executed.get()).isEqualTo(1);
        }
    }

    /** 准入核对即抛错的闸门（模拟额度核对实现故障）。 */
    static final class ThrowingGate implements ResourceGate {
        @Override public boolean supports(String resource){return resource!=null&&resource.startsWith("failing:");}
        @Override public boolean acquire(String resource){throw new IllegalStateException("fixture: 额度核对故障");}
        @Override public void release(String resource){}
    }

    // 复核二轮反例：一件工作的第二道闸门 acquire 抛错——该件须按异常收口，
    // 先行取得的第一道额度即时归还（兄弟件可立即复用），同一扫描内后方件
    // 照常执行（修前异常逃出整次扫描：件留在队列、额度泄漏、兄弟件被堵为红）。
    @Test void gateAcquireFailureClosesRequestAndReturnsEarlierQuotaForSiblings() throws Exception {
        var quota=new CountingGate("quota:",1);
        var broken=new ThrowingGate();
        try(var scheduler=new ThreeQueueWorkScheduler(provider(quota,broken),3,9,Long.MAX_VALUE)){
            var failing=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("quota:acc-a","failing:node-x"),0L,()->"never"));
            assertThatThrownBy(()->failing.get(5,TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("额度核对故障");
            assertThat(quota.heldNow("quota:acc-a")).as("先行取得的额度必须随失败即时归还").isZero();
            var sibling=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of("quota:acc-a"),0L,()->"sibling-done"));
            assertThat(sibling.get(5,TimeUnit.SECONDS)).as("失败件不得拖垮兄弟件").isEqualTo("sibling-done");
            assertThat(quota.peak("quota:acc-a")).isEqualTo(1);
        }
    }

    /** 归还抛错的计数闸门：acquire 正常计数（限 1），release 对指定键抛错并计数尝试。
     *  抛错键经运行时选定（本 JVM 内实测 SetN 迭代序后登记）。 */
    static final class ThrowingOnKeyReleaseGate implements ResourceGate {
        private final String prefix;
        private final java.util.Set<String> throwOnRelease=ConcurrentHashMap.newKeySet();
        private final Map<String,Integer> held=new ConcurrentHashMap<>();
        private final AtomicInteger releaseAttempts=new AtomicInteger();
        ThrowingOnKeyReleaseGate(String prefix){this.prefix=prefix;}
        void throwOn(String key){throwOnRelease.add(key);}
        @Override public boolean supports(String resource){return resource!=null&&resource.startsWith(prefix);}
        @Override public synchronized boolean acquire(String resource){
            int current=held.getOrDefault(resource,0);
            if(current>=1)return false;
            held.put(resource,current+1);
            return true;
        }
        @Override public synchronized void release(String resource){
            releaseAttempts.incrementAndGet();
            if(throwOnRelease.contains(resource))throw new IllegalStateException("fixture: 归还故障-"+resource);
            held.merge(resource,-1,Integer::sum);
        }
        synchronized int heldNow(String resource){return held.getOrDefault(resource,0);}
        int releaseAttemptCount(){return releaseAttempts.get();}
    }

    // 复核四轮反例：第三道准入抛错后，第一道已取额度的归还也抛错——归还必须
    // 逐资源收口：后方额度仍归还得回、写入空位仍释放（并发 1 时后续写入件
    // 立即可跑）、上抛的仍是原始准入故障（修前裸循环：第一道归还抛错即中断
    // 后方归还、跳过空位释放，且归还异常顶替原始准入故障上抛——三处皆红）。
    // JDK 17 的 ImmutableCollections.SetN 迭代序按 JVM 随机（SALT），不能假设
    // Set.of/LinkedHashSet 顺序（WorkRequest 构造还做 Set.copyOf 重排）——在
    // 本 JVM 内对候选键组实测迭代序，选出恰为「aa→bb→cc」的一组，且把该
    // SetN 实例原样传入 WorkRequest（Set.copyOf 对已是不可变 SetN 的实例
    // 原样返回）：准入顺序在本 JVM 内完全确定。
    @Test void admissionFailureWithThrowingReleaseStillReturnsAllQuotaAndKeepsCause() throws Exception {
        var first=new ThrowingOnKeyReleaseGate("quota-first:");
        var second=new CountingGate("quota-second:",1);
        var broken=new ThrowingGate();
        java.util.Set<String> resources=null;
        String aa=null,bb=null;
        for(int i=0;i<60&&resources==null;i++){
            var candidate=java.util.Set.copyOf(java.util.List.of(
                    "quota-first:a"+i,"quota-second:b"+i,"failing:c"+i));
            var order=new java.util.ArrayList<String>();
            candidate.forEach(order::add);
            if(order.get(0).startsWith("quota-first:")&&order.get(1).startsWith("quota-second:")
                    &&order.get(2).startsWith("failing:")){
                resources=candidate;
                aa=order.get(0);bb=order.get(1);
                first.throwOn(aa);
            }
        }
        assertThat(resources).as("候选键组必须找到 aa→bb→cc 顺序的一组（本 JVM 实测迭代序）").isNotNull();
        try(var scheduler=new ThreeQueueWorkScheduler(provider(first,second,broken),1,3,Long.MAX_VALUE)){
            var failing=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    resources,0L,()->"never"));
            assertThatThrownBy(()->failing.get(5,TimeUnit.SECONDS))
                    .as("上抛的必须是原始准入故障，不得被归还异常顶替")
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("额度核对故障");
            assertThat(first.heldNow(aa))
                    .as("第一道归还自身抛错：调度器只能如实尝试（一次），闸门内部计数由闸门自理")
                    .isEqualTo(1);
            assertThat(first.releaseAttemptCount()).isEqualTo(1);
            assertThat(second.heldNow(bb))
                    .as("第一道归还抛错不得中断后方额度归还").isZero();
            // 写入空位必须已释放（并发 1）：无额度要求的后续写入件立即开工。
            var writable=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    java.util.Set.of(),0L,()->"write-slot-restored"));
            assertThat(writable.get(5,TimeUnit.SECONDS)).as("写入空位随失败件归还").isEqualTo("write-slot-restored");
            // 普通读取件照常开工：失败收口不拖垮其他队列。
            var readable=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.READ,
                    java.util.Set.of(),0L,()->"read-done"));
            assertThat(readable.get(5,TimeUnit.SECONDS)).isEqualTo("read-done");
        }
    }

    /** 手动执行池：任务收下不执行，close 后逐个手放以验证「不再开工」。 */
    static final class ManualPool extends java.util.concurrent.AbstractExecutorService {
        final List<Runnable> tasks=new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile boolean shutdown;
        public void execute(Runnable task){if(shutdown)throw new java.util.concurrent.RejectedExecutionException("pool closed");tasks.add(task);}
        public void shutdown(){shutdown=true;}
        public List<Runnable> shutdownNow(){shutdown=true;return List.of();}
        public boolean isShutdown(){return shutdown;}
        public boolean isTerminated(){return false;}
        public boolean awaitTermination(long timeout,TimeUnit unit){return false;}
    }

    // 复核二轮反例：服务关闭时，已派发、尚未开工的件（还在池队列里）同样要
    // 回滚准入占用并明确收口——future 以 SchedulerClosedException 完成、额度
    // 即时归还；close 之后手动补跑池任务也不得再开工或双重归还
    // （修前 close 只收口 waiting 队列、跳过池内未开工件：future 悬挂、额度滞留为红）。
    @Test void closeReturnsUnstartedDispatchedWorkWithClearAdmission() throws Exception {
        var gate=new CountingGate("115:",1);
        var pool=new ManualPool();
        var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE,pool);
        var executed=new AtomicInteger();
        var write=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:account-a"),0L,()->{executed.incrementAndGet();return "never";}));
        awaitTrue(()->pool.tasks.size()==1); // 已准入、已派发，尚未开工
        assertThat(write).isNotDone();
        scheduler.close();
        assertThatThrownBy(()->write.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        assertThat(gate.heldNow("115:account-a")).as("关闭须回滚已派发未开工件的额度").isZero();
        assertThat(executed.get()).isZero();
        // close 后补跑池任务：开工标记已被 close 抢先置位——闭包零执行、不双重归还。
        pool.tasks.forEach(Runnable::run);
        assertThat(executed.get()).as("close 后池内补跑不得开工").isZero();
        assertThat(gate.heldNow("115:account-a")).as("不得双重归还").isZero();
    }

    /** 同步执行池：execute 即同线程执行，制造「admitted 循环内件1触发关闭、件2尚未派发」
     *  的确定性交错；shutdownNow 后仍收任务不执行，模拟真实池「execute 恰在丢弃前
     *  提交成功、任务被 shutdownNow 丢弃」。 */
    static final class SyncDropPool extends java.util.concurrent.AbstractExecutorService {
        final List<Runnable> tasks=new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile boolean shutdown;
        public void execute(Runnable task){
            if(!shutdown){task.run();return;}
            // 已关闭后仍收下不执行＝真实池 execute 于 shutdownNow 前提交成功、随后被丢弃。
            tasks.add(task);
        }
        public void shutdown(){shutdown=true;}
        public List<Runnable> shutdownNow(){shutdown=true;var pending=List.copyOf(tasks);tasks.clear();return pending;}
        public boolean isShutdown(){return shutdown;}
        public boolean isTerminated(){return shutdown;}
        public boolean awaitTermination(long timeout,TimeUnit unit){return shutdown;}
    }

    // 复核三轮反例（Codex：已出队但尚未登记为已派发的关闭窗口）：两件先被
    // 冷却门闩挡在队列（互不争额度），冷却到期唤醒触发同一轮 drain 同时准入
    // 两件——件1 的闭包（同步池同线程执行）在派发循环中触发 close，件2 此刻
    // 已出队、尚未派发登记。修前 close 扫不到件2（未入 inflight），随后
    // dispatch 把件2 提交进已关闭的池：execute 恰在 shutdownNow 前成功、任务
    // 被池丢弃——future 悬挂为红。修后：准入即（持锁内）登记 inflight，close
    // 必然扫到件2 并明确收口、额度只回滚一次。
    @Test void closeDuringAdmittedDispatchClosesUndispatchedSiblingWithClearFuture() throws Exception {
        var cooldown=new CooldownGate();
        var firstQuota=new CountingGate("q1:",1);
        var secondQuota=new CountingGate("q2:",1);
        var pool=new SyncDropPool();
        var scheduler=new ThreeQueueWorkScheduler(provider(cooldown,firstQuota,secondQuota),3,9,Long.MAX_VALUE,pool);
        var group=UUID.randomUUID();
        cooldown.blockedUntilMillis=System.currentTimeMillis()+300;
        var closedFromTask=new java.util.concurrent.atomic.AtomicBoolean();
        var secondBodyRan=new java.util.concurrent.atomic.AtomicBoolean();
        var first=scheduler.submit(new WorkRequest<>(group,Category.WRITE,
                java.util.Set.of("cooldown:acc-a","q1:a"),0L,()->{
            closedFromTask.set(true);
            scheduler.close(); // 件1执行中关闭：件2已出队、尚未派发
            return "done-1";
        }));
        var second=scheduler.submit(new WorkRequest<>(group,Category.WRITE,
                java.util.Set.of("cooldown:acc-a","q2:a"),0L,()->{
            secondBodyRan.set(true);
            return "never";
        }));
        assertThat(first).isNotDone();
        assertThat(second).isNotDone();
        // 冷却到期：闸门安排的自行唤醒触发同一轮扫描，两件同时准入；
        // 件1 同步执行即触发关闭，件2 处于「已出队、尚未派发」窗口。
        assertThat(first.get(10,TimeUnit.SECONDS)).isEqualTo("done-1");
        assertThat(closedFromTask.get()).as("关闭应由件1闭包触发").isTrue();
        assertThatThrownBy(()->second.get(2,TimeUnit.SECONDS))
                .as("已出队未派发的兄弟件必须明确收口（修前悬挂即红）")
                .hasCauseInstanceOf(SchedulerClosedException.class);
        assertThat(firstQuota.heldNow("q1:a")).as("件1按原规则收口归还").isZero();
        assertThat(secondQuota.heldNow("q2:a")).as("件2额度只回滚一次").isZero();
        assertThat(secondBodyRan.get())
                .as("被池丢弃的任务闭包从未执行（即便池先收下后丢弃也不得开工）").isFalse();
    }

    /** 计归还次数的闸门：准入同 CountingGate，release 恒成功并逐键计数
     *  ——供「额度恰回滚一次」按调用次数断言（heldNow 只能看到归零看不到双还）。 */
    static final class ReleaseCountingGate implements ResourceGate {
        private final String prefix;
        private final int limit;
        private final Map<String,Integer> held=new ConcurrentHashMap<>();
        final Map<String,Integer> releaseAttempts=new ConcurrentHashMap<>();
        ReleaseCountingGate(String prefix,int limit){this.prefix=prefix;this.limit=limit;}
        public boolean supports(String resource){return resource!=null&&resource.startsWith(prefix);}
        public synchronized boolean acquire(String resource){
            int current=held.getOrDefault(resource,0);
            if(current>=limit)return false;
            held.put(resource,current+1);
            return true;
        }
        public synchronized void release(String resource){releaseAttempts.merge(resource,1,Integer::sum);held.merge(resource,-1,Integer::sum);}
        synchronized int heldNow(String resource){return held.getOrDefault(resource,0);}
    }

    // 复核五轮组3反例（关闭交接顺序）：close 必须先认领已准入未开工件（CAS＋
    // 回滚额度＋明确收口），再触发任何业务完成回调。修前 close 先完成排队件
    // future——第一个完成回调在关闭线程上同步执行（真实场景即任务收口、刷库），
    // 若该回调阻塞，认领 inflight 被无限推迟；此刻放行池内已准入未开工件，
    // 其 started CAS 仍可被池线程抢先成功 → 闭包在 closed=true 之后照常执行
    // （零执行失守）。修后认领先于完成 future：卡回调期间放行的件 CAS 必然
    // 失败、零执行、future 已有定值、额度恰回滚一次。已开工件沿既有规则收口
    // （池关闭中断），由既有用例覆盖。
    @Test void closeClaimsUnstartedWorkBeforeAnyCompletionCallbackRuns() throws Exception {
        var gate=new ReleaseCountingGate("115:",1);
        var pool=new ManualPool();
        var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE,pool);
        var executed=new AtomicInteger();
        // 件1：已准入、已派发、尚未开工（收在 ManualPool 队列里）。
        var first=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:acc-a"),0L,()->{executed.incrementAndGet();return "never-1";}));
        awaitTrue(()->pool.tasks.size()==1);
        // 件2：因 115:acc-a 额度被件1占用而排队——close 时它是第一个被完成
        // future 的件，其完成回调挂在关闭线程上并被夹具卡住。
        var second=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:acc-a"),0L,()->{executed.incrementAndGet();return "never-2";}));
        var callbackEntered=new java.util.concurrent.CountDownLatch(1);
        var callbackRelease=new java.util.concurrent.CountDownLatch(1);
        second.whenComplete((result,failure)->{
            callbackEntered.countDown();
            try{callbackRelease.await(10,TimeUnit.SECONDS);}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        });
        var closer=new Thread(scheduler::close,"test-close-stuck-at-first-callback");
        closer.start();
        assertThat(callbackEntered.await(10,TimeUnit.SECONDS))
                .as("关闭已进入第一个完成回调并被夹具卡住（此刻认领尚未发生）").isTrue();
        // 回调卡住期间放行已准入未开工件：close 生效后闭包必须零执行。
        pool.tasks.forEach(Runnable::run);
        assertThat(executed.get())
                .as("close 生效后放行的已准入未开工闭包不得执行（修前先跑回调、后认领，"
                        +"池线程抢先 CAS 成功即红）")
                .isZero();
        // 修后 close 进入回调前已认领件1：此刻它的 future 已有定值。
        assertThatThrownBy(()->first.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        callbackRelease.countDown();
        closer.join(10_000);
        assertThatThrownBy(()->second.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        assertThat(gate.heldNow("115:acc-a")).as("额度全部归还").isZero();
        assertThat(gate.releaseAttempts.getOrDefault("115:acc-a",0))
                .as("额度恰回滚一次（认领一次＋补跑零次；修前闭包 finally 归还后派发复检"
                        +"再次回滚为两次）")
                .isEqualTo(1);
    }

    // 复核六轮组4反例（关闭与开工共用认领边界）：两个已准入未开工件都在池队列里，
    // close() 生效后卡住第一件的外部 gate.release()，同时放行第二件执行体。
    // 第五轮逐件「认领＋归还」，第一件归还被卡时第二件尚未认领，工作线程抢先 CAS 成功
    // 导致关闭后闭包照常执行（executed==1 红）。修后关闭与开工共用同一锁边界，先一次性
    // 认领全部未开工件，再调用任何外部闸门归还或完成 future。
    @Test void closeClaimsAllUnstartedWorkBeforeExternalGateReleaseRuns() throws Exception {
        var firstReleaseEntered=new java.util.concurrent.CountDownLatch(1);
        var firstReleaseGate=new java.util.concurrent.CountDownLatch(1);
        var firstBlocked=new java.util.concurrent.atomic.AtomicBoolean(true);
        var gate=new ResourceGate() {
            final Map<String,Integer> held=new ConcurrentHashMap<>();
            final Map<String,Integer> releaseAttempts=new ConcurrentHashMap<>();
            @Override public boolean supports(String resource){return resource!=null&&resource.startsWith("115:");}
            @Override public synchronized boolean acquire(String resource){
                int current=held.getOrDefault(resource,0);
                if(current>=1)return false;
                held.put(resource,current+1);
                return true;
            }
            @Override public void release(String resource){
                if(firstBlocked.compareAndSet(true,false)){
                    firstReleaseEntered.countDown();
                    try{if(!firstReleaseGate.await(10,TimeUnit.SECONDS))throw new AssertionError("首件归还门闩未放行");}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                }
                synchronized(this){
                    releaseAttempts.merge(resource,1,Integer::sum);
                    held.merge(resource,-1,Integer::sum);
                }
            }
            synchronized int heldNow(String resource){return held.getOrDefault(resource,0);}
            synchronized int releases(String resource){return releaseAttempts.getOrDefault(resource,0);}
        };
        var pool=new ManualPool();
        var scheduler=new ThreeQueueWorkScheduler(provider(gate),3,9,Long.MAX_VALUE,pool);
        var executed=new AtomicInteger();
        var first=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:acc-1"),0L,()->{executed.incrementAndGet();return "never-1";}));
        var second=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                java.util.Set.of("115:acc-2"),0L,()->{executed.incrementAndGet();return "never-2";}));
        awaitTrue(()->pool.tasks.size()==2);
        var closer=new Thread(scheduler::close,"test-close-stuck-at-first-release");
        closer.start();
        try {
            assertThat(firstReleaseEntered.await(10,TimeUnit.SECONDS))
                    .as("close 必须已进入第一件的外部闸门归还并被卡住").isTrue();
            // 此时关闭标记已生效、第一件归还正被卡住：放行所有已准入未开工请求的执行体。
            pool.tasks.forEach(Runnable::run);
            assertThat(executed.get())
                    .as("关闭生效后所有未开工请求必须已一次性认领，第二件不得趁第一件归还被卡时开工（第五轮 executed==1 红）")
                    .isZero();
        } finally {
            firstReleaseGate.countDown();
            closer.join(10_000);
        }
        assertThatThrownBy(()->first.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        assertThatThrownBy(()->second.get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(SchedulerClosedException.class);
        assertThat(gate.heldNow("115:acc-1")).isZero();
        assertThat(gate.heldNow("115:acc-2")).isZero();
        assertThat(gate.releases("115:acc-1")).as("第一件额度恰归还一次").isEqualTo(1);
        assertThat(gate.releases("115:acc-2")).as("第二件额度恰归还一次").isEqualTo(1);
    }

    /** 归还抛错的闸门：release 恒抛（模拟额度实现故障），准入计数与 CountingGate 同构。 */
    static final class ThrowingReleaseGate implements ResourceGate {
        private final String prefix;
        private final int limit;
        private final Map<String,Integer> held=new ConcurrentHashMap<>();
        ThrowingReleaseGate(String prefix,int limit){this.prefix=prefix;this.limit=limit;}
        public boolean supports(String resource){return resource!=null&&resource.startsWith(prefix);}
        public synchronized boolean acquire(String resource){
            int current=held.getOrDefault(resource,0);
            if(current>=limit)return false;
            held.put(resource,current+1);
            return true;
        }
        public void release(String key){throw new IllegalStateException("fixture: 归还故障 "+key);}
        synchronized int heldNow(String resource){return held.getOrDefault(resource,0);}
    }

    // 复核三轮反例（Codex：release 抛错跳过后续归还）：件带三道额度，首道归还抛错
    // ——修前 finally 直接中断：后两道额度泄漏、inflight 不清、重扫描不触发，
    // 兄弟件因额度滞留永挂（红）。修后：逐道独立归还（异常记日志可查、原始失败
    // 不被吞），兄弟件照常推进，兄弟件自身归还也按同规则收口。
    @Test void releaseFailureDoesNotSkipSiblingQuotaReturnsOrQueueAdvance() throws Exception {
        // 首道归还即抛错的前提＝broken 键在迭代序首位。JDK 17 的
        // ImmutableCollections.SetN 迭代序按 JVM 随机（SALT）——原夹具按
        // 「实测选定」固定键名不可靠（换一台 JVM 即可能假绿，属夹具失误，
        // 复核四轮勘误）。改为本 JVM 内对候选键组实测迭代序，选出 broken
        // 键恰排首位的一组，SetN 实例原样传入 WorkRequest（Set.copyOf 对
        // 不可变 SetN 原样返回，顺序不折不扣）。
        var broken=new ThrowingReleaseGate("broken:",8);
        var secondGate=new CountingGate("second:",1);
        var thirdGate=new CountingGate("third:",1);
        java.util.Set<String> resources=null;
        String brokenKey=null,secondKey=null,thirdKey=null;
        for(int i=0;i<60&&resources==null;i++){
            var candidate=java.util.Set.copyOf(java.util.List.of(
                    "broken:x"+i,"second:y"+i,"third:z"+i));
            var order=new java.util.ArrayList<String>();
            candidate.forEach(order::add);
            if(order.get(0).startsWith("broken:")){
                resources=candidate;
                brokenKey=order.get(0);secondKey=order.get(1);thirdKey=order.get(2);
            }
        }
        assertThat(resources).as("候选键组必须找到 broken 键排首位的一组（本 JVM 实测迭代序）").isNotNull();
        final String secondHeld=secondKey,thirdHeld=thirdKey;
        var scheduler=new ThreeQueueWorkScheduler(provider(broken,secondGate,thirdGate),3,9,Long.MAX_VALUE);
        try {
            var failed=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    resources,0L,()->{
                throw new IllegalStateException("原始执行失败");
            }));
            assertThatThrownBy(()->failed.get(5,TimeUnit.SECONDS))
                    .as("原始失败原因必须保留在 future 上")
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("原始执行失败");
            // future 在 catch 内即完成、归还尚在 finally 进行（首道 broken 抛错＋
            // 记日志耗时在前），断言归还结果须等待收口完成，不与执行线程赛跑。
            awaitTrue(()->secondGate.heldNow(secondHeld)==0&&thirdGate.heldNow(thirdHeld)==0);
            assertThat(secondGate.heldNow(secondHeld))
                    .as("首道归还抛错不得跳过后续额度归还（修前滞留即红）").isZero();
            assertThat(thirdGate.heldNow(thirdHeld)).as("第三道额度同样归还").isZero();
            // 队列推进不被归还异常拖垮：兄弟件可凭全部三道额度照常执行。
            var sibling=scheduler.submit(new WorkRequest<>(UUID.randomUUID(),Category.WRITE,
                    resources,0L,()->"sibling-done"));
            assertThat(sibling.get(5,TimeUnit.SECONDS)).isEqualTo("sibling-done");
        } finally { scheduler.close(); }
    }
}
