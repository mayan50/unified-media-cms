package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 三队列调度器实现：读取／处理／写入各最多
 * {@code cms.schedule.queue-concurrency}（默认 3）项同时执行，底层共用一个
 * {@code cms.schedule.pool-threads}（默认 9）线程池，跨批次共享。
 *
 * <p>准入顺序：先核对线程池空位与暂存预算，再核对队列空位，再逐键核对资源
 * 额度——全部取到才提交线程池；取不到的工作留在队列，其他可运行工作先走。
 * 件数在准入时（持锁内）即计入占用，避免一次队列扫描成批超发。
 *
 * <p>暂存预算按文件粒度（FIX-01 复核一轮）：读取件准入即计入其已知大小，
 * 跨读、处理、写交接持续占用，直到业务在文件最后一个使用者释放后调用
 * {@link #releaseStaging} 归还——避免「读取段各自释放、两件副本同时占盘、
 * 计数器却从未超预算」的洞。大小未知的读取件以 0 计入，业务在实际读取后
 * 经 {@link #tryAccountStaging} 按实际读取量核验。单件已知大小超过总预算的
 * 件不排队等待：提交即以 {@link StagingBudgetExceededException} 收口。
 *
 * <p>锁纪律（FIX-01 复核一轮）：资源键→闸门的解析（可能含数据库查询）只发生在
 * 提交线程（锁外）；持锁期间只做已解析额度的判断与队列状态更新。
 * 归还使用准入时实际取得的额度凭据（同一解析结果），不重查数据库。
 *
 * <p>收口纪律：提交解析失败、单件超限、线程池拒绝、服务关闭、按组取消排队件
 * 各自有明确异常完成 future；已领取的业务件由调用方按异常收敛任务终态，
 * 不留 RUNNING 孤儿。准入核对自身抛错（如闸门实现故障）按件出队收口并回滚
 * 该件已取额度，同批其他件照常放行；服务关闭时已派发尚未开工的件同样回滚
 * 占用并明确收口（复核二轮）。
 *
 * <p>冷却唤醒（复核二轮）：闸门经 {@code attachWake} 登记「额度状态可自行
 * 解除」的重扫描入口（如 115 账号限频冷却）——冷却结束后无需新提交或他人
 * 归还，排队件凭定时唤醒自行开工；不会自行解除的条件（纯额度占用）仍由
 * 归还触发的重扫描放行。
 *
 * <p>刻意不感知任何业务语义（图书、视频、后缀、插件 ID 一概不认识）。
 */
@Component
public class ThreeQueueWorkScheduler implements WorkScheduler, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ThreeQueueWorkScheduler.class);

    private final Map<Category, Semaphore> slots;
    private final ExecutorService pool;
    /** 冷却等自行解除条件的唤醒定时器：闸门经 attachWake 登记重扫描入口。 */
    private final ScheduledExecutorService wakeTimer;
    private final List<ResourceGate> gates;
    private final long stagingBudget;
    private final int poolThreads;
    /** 在跑件数：与三队列空位共同约束，池满则留在队列（不在池内排队）。 */
    private final AtomicInteger running = new AtomicInteger();
    /** 按文件计入的暂存字节：读取件准入计入，业务在文件释放后归还。 */
    private final AtomicLong stagingInflight = new AtomicLong();
    private final Deque<Pending<?>> waiting = new ArrayDeque<>();
    /** 已派发件：关闭时对其中尚未开工的件回滚占用并明确收口。 */
    private final Set<Pending<?>> inflight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    // 双构造器（公开生产＋包内测试）后单构造器隐式注入不再适用，显式标注生产构造器。
    @org.springframework.beans.factory.annotation.Autowired
    public ThreeQueueWorkScheduler(
            ObjectProvider<ResourceGate> gates,
            @Value("${cms.schedule.queue-concurrency:3}") int queueConcurrency,
            @Value("${cms.schedule.pool-threads:9}") int poolThreads,
            @Value("${cms.schedule.staging-budget-bytes:2000000000}") long stagingBudget) {
        this(gates, queueConcurrency, poolThreads, stagingBudget, defaultPool(poolThreads));
    }

    ThreeQueueWorkScheduler(ObjectProvider<ResourceGate> gates, int queueConcurrency,
            int poolThreads, long stagingBudget, ExecutorService pool) {
        if (queueConcurrency < 1 || poolThreads < queueConcurrency * 3)
            throw new IllegalArgumentException("三队列并发与线程池配置不合法");
        if (stagingBudget < 1)
            throw new IllegalArgumentException("暂存预算必须为正");
        this.slots = new EnumMap<>(Category.class);
        for (Category category : Category.values()) this.slots.put(category, new Semaphore(queueConcurrency));
        this.pool = pool;
        this.wakeTimer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "work-scheduler-wake");
            thread.setDaemon(true);
            return thread;
        });
        this.gates = gates.stream().toList();
        this.stagingBudget = stagingBudget;
        this.poolThreads = poolThreads;
        // 冷却唤醒登记（FIX-01 复核二轮）：冷却结束等自行解除条件由闸门安排
        // 重扫描——无新提交／归还时排队件也能开工；重扫描沿用与提交路径相同的
        // 异常纪律（扫描意外不外抛、按件收口）。
        ResourceGate.WakeTimer timer = (task, delayMillis) ->
                wakeTimer.schedule(task, Math.max(1, delayMillis), TimeUnit.MILLISECONDS);
        for (var gate : this.gates) gate.attachWake(this::drainSafely, timer);
    }

    private static ExecutorService defaultPool(int poolThreads) {
        return Executors.newFixedThreadPool(poolThreads, runnable -> {
            Thread thread = new Thread(runnable, "work-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public boolean exceedsStagingBudget(long bytes) {
        return bytes > stagingBudget;
    }

    @Override
    public long stagingBudgetBytes() {
        return stagingBudget;
    }

    @Override
    public boolean tryAccountStaging(long bytes) {
        if (bytes < 0) throw new IllegalArgumentException("暂存字节不能为负");
        if (bytes == 0) return true;
        if (bytes > stagingBudget) return false;
        synchronized (waiting) {
            if (stagingInflight.get() + bytes > stagingBudget) return false;
            stagingInflight.getAndAdd(bytes);
        }
        return true;
    }

    @Override
    public void releaseStaging(long bytes) {
        if (bytes <= 0) return;
        var before = stagingInflight.getAndAdd(-bytes);
        if (before - bytes < 0) {
            // 归还超出已计额度属调用方 bug：夹紧到 0 并留痕，不让计数器腐蚀预算。
            stagingInflight.updateAndGet(value -> Math.max(0, value));
            log.warn("暂存归还 {} 字节超出已计额度 {}，已夹紧", bytes, before);
        }
        drain();
    }

    @Override
    public <R> CompletableFuture<R> submit(WorkRequest<R> work) {
        var future = new CompletableFuture<R>();
        if (closed) {
            future.completeExceptionally(new SchedulerClosedException());
            return future;
        }
        // 锁外解析：资源键→闸门可能含数据库查询（如目标节点归属核对）。
        // 解析失败即以原始异常收口，调用方据此给出任务终态。
        List<ResolvedResource> resolved;
        try {
            resolved = resolve(work.resources());
        } catch (Throwable failure) {
            future.completeExceptionally(failure);
            return future;
        }
        // 单件已知大小超过总预算：等不到任何空位，不排队，立即明确收口。
        if (work.category() == Category.READ && work.stagedBytes() > 0 && exceedsStagingBudget(work.stagedBytes())) {
            future.completeExceptionally(new StagingBudgetExceededException(work.stagedBytes(), stagingBudget));
            return future;
        }
        var pending = new Pending<>(work, future, resolved);
        synchronized (waiting) {
            if (closed) {
                future.completeExceptionally(new SchedulerClosedException());
                return future;
            }
            waiting.addLast(pending);
        }
        drainSafely();
        return future;
    }

    /** 队列扫描的异常纪律：意外异常不外抛给提交线程或唤醒线程——
     *  逐件收口（见 {@link #drain}），扫描整体不再因单件异常而中断。 */
    private void drainSafely() {
        try {
            drain();
        } catch (Throwable failure) {
            // 兜底（正常路径已在 drain 内按件收口）：保持日志可定位，不悬挂调用方。
            log.error("队列扫描意外异常", failure);
        }
    }

    /** 队列扫描：头部受阻不阻塞后方——跳过取不到额度/空位的件，继续看下一件。
     *  准入核对自身抛错（如闸门实现故障）的件出队按异常收口、已取额度在
     *  {@link #tryAdmit} 内回滚（FIX-01 复核二轮：修前异常逃出整次扫描，
     *  同批已放行件失去派发、半取额度泄漏、后方件被堵）。 */
    private void drain() {
        List<Pending<?>> admitted = new ArrayList<>();
        List<AdmissionFailure> failed = new ArrayList<>();
        synchronized (waiting) {
            if (closed) return;
            var iterator = waiting.iterator();
            while (iterator.hasNext()) {
                var pending = iterator.next();
                try {
                    if (tryAdmit(pending)) {
                        iterator.remove();
                        admitted.add(pending);
                    }
                } catch (Throwable failure) {
                    iterator.remove();
                    failed.add(new AdmissionFailure(pending, failure));
                }
            }
        }
        // 锁外收口：future 回调可能同步执行业务收敛，不得在队列锁内触发。
        for (var entry : failed)
            entry.pending().future.completeExceptionally(entry.failure());
        for (var pending : admitted) dispatch(pending);
    }

    private record AdmissionFailure(Pending<?> pending, Throwable failure) {}

    /**
     * 空位与额度核对（调用方持有 waiting 锁）：失败不留任何半取额度。
     * 只使用提交时已解析的闸门凭据，持锁期间零数据库查询。
     */
    private boolean tryAdmit(Pending<?> pending) {
        var work = pending.work;
        // 下游满了就暂停预读：读取件按文件预留，处理/写入件 0 字节不受影响。
        if (work.category() == Category.READ
                && stagingInflight.get() + work.stagedBytes() > stagingBudget) {
            return false;
        }
        if (running.get() >= poolThreads) return false;
        var slot = slots.get(work.category());
        if (!slot.tryAcquire()) return false;
        var acquired = new ArrayList<ResolvedResource>();
        boolean ok = true;
        for (var resource : pending.resolved) {
            var gate = resource.gate();
            if (gate == null) continue; // 无闸门计量的键不受限：声明了没人看的额度不构成等待
            boolean acquiredNow;
            try {
                acquiredNow = gate.acquire(resource.key());
            } catch (Throwable gateFailure) {
                // 准入核对自身故障（复核二轮）：回滚本件已取的全部额度与空位，
                // 原样上抛给 drain 按件收口——不留半取额度、不拖垮同批其他件。
                // FIX-01 复核四轮：回滚必须逐资源收口（复用 releaseResourcesQuietly
                // 同规则）——修前裸循环里某道归还抛错会中断后方额度归还、跳过空位
                // 释放，且归还异常顶替原始准入故障上抛（后方额度泄漏、写入空位
                // 滞留、future 原因失真三处皆红）。
                releaseResourcesQuietly(acquired);
                slot.release();
                throw gateFailure;
            }
            if (!acquiredNow) { ok = false; break; }
            acquired.add(resource);
        }
        if (!ok) {
            releaseResourcesQuietly(acquired);
            slot.release();
            return false;
        }
        running.incrementAndGet();
        // 暂存按文件粒度计入：不在件完成时自动归还，业务经 releaseStaging 归还。
        stagingInflight.getAndAdd(work.stagedBytes());
        pending.acquired = acquired;
        // FIX-01 复核三轮：准入即（持锁内）登记已派发集合——已出队件对 close 必然
        // 可见，「已出队但尚未派发」的关闭窗口随之消除（修前登记在锁外 dispatch，
        // close 恰落在出队与登记之间时件被漏扫，随后的池提交被 shutdownNow 丢弃，
        // future 悬挂）。开工前的收口由 close / 池拒绝 / dispatch 复检三方 CAS 去重。
        inflight.add(pending);
        return true;
    }

    private void dispatch(Pending<?> pending) {
        var work = pending.work;
        try {
            pool.execute(() -> {
                // 关闭与工作线程开工共用同一锁边界（waiting）：close 生效时已在锁内一次性
                // 认领全部未开工件；此处一旦 closed 或 started 已置位即退出，绝不开工或双还。
                synchronized (waiting) {
                    if (closed || !pending.started.compareAndSet(false, true)) return;
                }
                try { completeQuietly(pending, work.execution().call()); }
                catch (Throwable failure) { pending.future.completeExceptionally(failure); }
                finally {
                    running.decrementAndGet();
                    slots.get(work.category()).release();
                    releaseResourcesQuietly(pending.acquired);
                    inflight.remove(pending);
                    drain();
                }
            });
        } catch (RejectedExecutionException rejection) {
            boolean claimed;
            synchronized (waiting) {
                claimed = pending.started.compareAndSet(false, true);
                if (claimed) inflight.remove(pending);
            }
            // 线程池拒绝（服务关闭窗口）：回滚准入占用的全部凭据，明确收口不留悬挂；
            // close 可能已抢先认领（CAS 失败）——同一件只回滚一次。
            if (claimed) {
                rollbackAdmission(pending);
                pending.future.completeExceptionally(new SchedulerClosedException());
            }
            drain();
        }
        // 同轮晚期交错兜底（复核三轮）：与 close 共用同一锁边界，至多一方认领并回滚一次。
        if (closed) {
            boolean claimed;
            synchronized (waiting) {
                claimed = pending.started.compareAndSet(false, true);
                if (claimed) inflight.remove(pending);
            }
            if (claimed) {
                rollbackAdmission(pending);
                pending.future.completeExceptionally(new SchedulerClosedException());
            }
        }
    }

    /** 逐道归还额度：单道实现抛错不得中断其余归还（FIX-01 复核三轮反例——
     *  修前首道归还抛错即跳出循环：后续额度滞留、inflight 不清、重扫描不触发，
     *  兄弟件因额度挂死）。异常带键名记日志可查；件自身的执行失败已在 future
     *  上，不被归还异常覆盖。clear 幂等：重复调用不双重归还。 */
    private void releaseResourcesQuietly(List<ResolvedResource> acquired) {
        for (var resource : acquired) {
            try { resource.gate().release(resource.key()); }
            catch (Throwable releaseFailure) {
                log.error("资源额度归还异常（键 {}），其余额度继续归还", resource.key(), releaseFailure);
            }
        }
        acquired.clear();
    }

    /** 回滚一次准入的全部占用（调用前提：该件尚未真正开工）。 */
    private void rollbackAdmission(Pending<?> pending) {
        running.decrementAndGet();
        stagingInflight.getAndAdd(-pending.work.stagedBytes());
        slots.get(pending.work.category()).release();
        releaseResourcesQuietly(pending.acquired);
    }

    @Override
    public int cancelPending(Object group) {
        if (group == null) return 0;
        List<Pending<?>> aborted = new ArrayList<>();
        synchronized (waiting) {
            var iterator = waiting.iterator();
            while (iterator.hasNext()) {
                var pending = iterator.next();
                if (group.equals(pending.work.group())) {
                    iterator.remove();
                    aborted.add(pending);
                }
            }
        }
        for (var pending : aborted)
            pending.future.completeExceptionally(new ScheduledWorkAbortedException());
        return aborted.size();
    }

    @SuppressWarnings("unchecked")
    private <R> void completeQuietly(Pending<R> pending, Object result) {
        ((CompletableFuture<R>) pending.future).complete((R) result);
    }

    /** 锁外解析（允许数据库查询与身份归并）：把每个资源键经闸门 normalize
     *  绑定到实际计量的稳定身份键——共享账号的多节点归并同键共用额度；
     *  acquire/release 一律使用归并后的键，持锁期间零查询。 */
    private List<ResolvedResource> resolve(java.util.Collection<String> resources) {
        var resolved = new ArrayList<ResolvedResource>(resources.size());
        for (var resource : resources) {
            var gate = gateFor(resource);
            resolved.add(new ResolvedResource(gate == null ? resource : gate.normalize(resource), gate));
        }
        return resolved;
    }

    private ResourceGate gateFor(String resource) {
        for (var gate : gates) if (gate.supports(resource)) return gate;
        return null;
    }

    @PreDestroy
    @Override public void close() {
        List<Pending<?>> remaining = new ArrayList<>();
        List<Pending<?>> claimed = new ArrayList<>();
        // FIX-01 复核六轮组4（关闭与开工共用认领边界）：在 waiting 锁内一次性
        // 置位 closed 并认领全部已准入尚未开工的件（零外部调用），出锁后再逐件调用
        // 外部闸门归还与完成 future。修前逐件「认领＋归还」，第一件外部归还被卡时
        // 第二件尚未认领、工作线程抢先开工；修后关闭生效瞬即阻断所有未开工件。
        synchronized (waiting) {
            closed = true;
            remaining.addAll(waiting);
            waiting.clear();
            for (var pending : inflight.toArray(new Pending<?>[0])) {
                if (pending.started.compareAndSet(false, true)) {
                    inflight.remove(pending);
                    claimed.add(pending);
                }
            }
        }
        for (var pending : claimed) rollbackAdmission(pending);
        for (var pending : claimed)
            pending.future.completeExceptionally(new SchedulerClosedException());
        for (var pending : remaining)
            pending.future.completeExceptionally(new SchedulerClosedException());
        pool.shutdownNow();
        wakeTimer.shutdownNow();
    }

    /** 已解析的资源凭据：键与其计量闸门在提交时绑定，持锁期间只做额度判断。 */
    private static final class ResolvedResource {
        final String key;
        final ResourceGate gate;
        ResolvedResource(String key, ResourceGate gate) { this.key = key; this.gate = gate; }
        String key() { return key; }
        ResourceGate gate() { return gate; }
    }

    private static final class Pending<R> {
        final WorkRequest<R> work;
        final CompletableFuture<R> future;
        final List<ResolvedResource> resolved;
        /** 开工标记：close 与池任务凭 CAS 竞争决定谁收口，杜绝双重归还。 */
        final AtomicBoolean started = new AtomicBoolean();
        List<ResolvedResource> acquired = new ArrayList<>();
        Pending(WorkRequest<R> work, CompletableFuture<R> future, List<ResolvedResource> resolved) {
            this.work = work; this.future = future; this.resolved = resolved;
        }
    }
}
