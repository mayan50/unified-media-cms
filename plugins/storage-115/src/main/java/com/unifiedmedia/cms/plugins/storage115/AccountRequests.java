package com.unifiedmedia.cms.plugins.storage115;

import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import com.unifiedmedia.cms.storage.spi.StorageRequestRateLimit;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Account-wide limiter and bounded memory cache. Download tickets are short-lived and never persisted. */
final class AccountRequests {
    static final long MAX_RETRY_AFTER_SECONDS = 7200L;
    private static final System.Logger LOG = System.getLogger(AccountRequests.class.getName());

    /** 账号限频策略：支持既有固定间隔（默认 2s 串行）与候选滑动窗口（如 5 次/10s、最多 2 在途）。 */
    record RateLimitPolicy(long spacingNanos, int maxRequestsPerWindow, long windowNanos, int maxInFlight) {
        static RateLimitPolicy fixedSpacing(Duration spacing) {
            return new RateLimitPolicy(Math.max(0L, spacing.toNanos()), 0, 0L, 1);
        }
        static RateLimitPolicy slidingWindow(int maxRequests, Duration window, int maxInFlight) {
            if (maxRequests < 1 || maxInFlight < 1 || window.isNegative() || window.isZero()) {
                throw new IllegalArgumentException("Invalid sliding-window rate limit policy");
            }
            return new RateLimitPolicy(0L, maxRequests, window.toNanos(), maxInFlight);
        }
        boolean isSlidingWindow() { return maxRequestsPerWindow > 0 && windowNanos > 0L; }
        static RateLimitPolicy fromSystemProperties() {
            return from(systemSettings());
        }
        static RateLimitPolicy from(StorageRequestRateLimit settings) {
            return StorageRequestRateLimit.SLIDING.equals(settings.mode())
                    ? slidingWindow(settings.windowMaxRequests(), Duration.ofSeconds(settings.windowSeconds()), settings.maxInFlight())
                    : fixedSpacing(Duration.ofMillis(settings.spacingMillis()));
        }
    }

    static StorageRequestRateLimit systemSettings() {
        var defaults = StorageRequestRateLimit.DEFAULT;
        String mode = System.getProperty("cms.storage115.rateLimitMode", defaults.mode()).trim().toLowerCase(Locale.ROOT);
        return new StorageRequestRateLimit(
                StorageRequestRateLimit.SLIDING.equals(mode) ? mode : defaults.mode(),
                Math.max(0, Integer.getInteger("cms.storage115.spacingMillis", defaults.spacingMillis())),
                Math.max(1, Integer.getInteger("cms.storage115.windowSeconds", defaults.windowSeconds())),
                Math.max(1, Integer.getInteger("cms.storage115.windowMaxRequests", defaults.windowMaxRequests())),
                Math.max(1, Integer.getInteger("cms.storage115.maxInFlight", defaults.maxInFlight())));
    }

    private final Clock clock;
    private final RateLimitPolicy policy;
    private final long localWaitNanos;
    private final LinkedHashMap<String,Account> accounts=new LinkedHashMap<>(16,.75f,true);
    private final LinkedHashMap<String,Cached> cache=new LinkedHashMap<>(16,.75f,true);
    private final ConcurrentMap<String,CompletableFuture<Object>> pending=new ConcurrentHashMap<>();
    private record Cached(Object value,Instant expires,long weight){}
    private long cacheBytes;
    private static final class Account {
        final ReentrantLock writes=new ReentrantLock(true);
        final Map<UUID,RequestWindow> windows=new HashMap<>();
        volatile Instant until=Instant.MIN;
        int limits;
        synchronized RequestWindow window(UUID nodeId, RateLimitPolicy policy, long policyRevision) {
            return windows.computeIfAbsent(nodeId, ignored -> new RequestWindow(policy, policyRevision));
        }
        synchronized List<RequestWindow> allWindows() {
            return List.copyOf(windows.values());
        }
    }
    private static final class RequestWindow {
        final ReentrantLock lock=new ReentrantLock(true);
        final java.util.concurrent.locks.Condition changed=lock.newCondition();
        final ArrayDeque<Long> starts=new ArrayDeque<>();
        RateLimitPolicy policy;
        long policyRevision;
        int apiInFlight;
        int transfersInFlight;
        long lastStart;
        RequestWindow(RateLimitPolicy policy, long policyRevision){this.policy=policy;this.policyRevision=policyRevision;}

        void applyPolicy(RateLimitPolicy next, long revision) {
            if (revision > policyRevision || (revision == 0L && policyRevision == 0L)) {
                policyRevision = revision;
                if (!policy.equals(next)) {
                    policy = next;
                    changed.signalAll();
                }
            }
        }
    }
    AccountRequests(){this(Clock.systemUTC(),RateLimitPolicy.fromSystemProperties());}
    AccountRequests(Clock clock,Duration spacing){this(clock,RateLimitPolicy.fixedSpacing(spacing));}
    AccountRequests(Clock clock,RateLimitPolicy policy){this(clock,policy,Duration.ofSeconds(25));}
    AccountRequests(Clock clock,RateLimitPolicy policy,Duration localWaitTimeout){
        this.clock=clock;this.policy=policy;
        this.localWaitNanos=Math.max(TimeUnit.MILLISECONDS.toNanos(10),localWaitTimeout.toNanos());
    }
    RateLimitPolicy policy(){return policy;}
    private synchronized Account account(String id){
        var a=accounts.get(id);if(a!=null)return a;
        // Never evict live limiters: otherwise many connections could bypass an account's cooldown.
        if(accounts.size()>=128)throw new StorageProviderException(UNAVAILABLE);
        a=new Account();accounts.put(id,a);return a;
    }
    /** 该账号是否处于限频冷却（写入闸门据此把新写入件留在队列等待，冷却解除后重扫描放行）。 */
    synchronized boolean cooling(String id){
        var a=accounts.get(id);
        return a!=null&&clock.instant().isBefore(a.until);
    }
    /** 该账号限频冷却的解除时刻（无账号或未冷却返回 null）：写入闸门在冷却受阻时
     *  据此安排自行唤醒——冷却结束后无新提交/归还，排队写入也能开工。 */
    synchronized Instant coolingUntil(String id){
        var a=accounts.get(id);
        return a!=null&&clock.instant().isBefore(a.until)?a.until:null;
    }
    <T>T write(String id,Supplier<T> operation){
        var lock=account(id).writes;lock.lock();
        try{return operation.get();}finally{lock.unlock();}
    }
    private enum RequestKind { API, LONG_POLL, TRANSFER }

    <T>T request(String id,Supplier<T> operation){
        return request(id,null,policy,0L,operation);
    }
    <T>T longPoll(String id,Supplier<T> operation){
        return request(id,null,policy,0L,operation,RequestKind.LONG_POLL);
    }
    <T>T request(String id,UUID nodeId,RateLimitPolicy policy,long revision,Supplier<T> operation){
        return request(id,nodeId,policy,revision,operation,RequestKind.API);
    }
    <T>T transfer(String id,UUID nodeId,RateLimitPolicy policy,long revision,Supplier<T> operation){
        return request(id,nodeId,policy,revision,operation,RequestKind.TRANSFER);
    }
    void applyPolicy(String accountId, UUID nodeId, RateLimitPolicy policy, long revision) {
        var window = account(accountId).window(nodeId, policy, revision);
        window.lock.lock();
        try {
            window.applyPolicy(policy, revision);
        } finally {
            window.lock.unlock();
        }
    }

    private <T>T request(String id,UUID nodeId,RateLimitPolicy policy,long policyRevision,Supplier<T> operation,RequestKind kind){
        long queuedAt = LOG.isLoggable(System.Logger.Level.DEBUG) ? System.nanoTime() : 0L;
        var a=account(id);
        var window=a.window(nodeId,policy,policyRevision);
        try{
            // 本地排队等锁/等并发槽位超时属于本机繁忙（UNAVAILABLE），绝不抛 RATE_LIMITED 误触发账号风控冷却
            if(!window.lock.tryLock(localWaitNanos,TimeUnit.NANOSECONDS))throw new StorageProviderException(UNAVAILABLE);
            try{
                window.applyPolicy(policy, policyRevision);
                long capacityWait=localWaitNanos;
                while(true){
                    if(clock.instant().isBefore(a.until))throw new StorageProviderException(RATE_LIMITED,remainingSeconds(a.until));
                    var current=window.policy;
                    int inFlight = window.apiInFlight + (current.isSlidingWindow() ? window.transfersInFlight : 0);
                    if ((kind != RequestKind.LONG_POLL || !current.isSlidingWindow()) && inFlight >= current.maxInFlight()) {
                        if(capacityWait<=0)throw new StorageProviderException(UNAVAILABLE);
                        capacityWait=window.changed.awaitNanos(capacityWait);
                        continue;
                    }
                    long now=System.nanoTime();
                    long wait;
                    if(current.isSlidingWindow()){
                        while(!window.starts.isEmpty()&&now-window.starts.peekFirst()>=current.windowNanos()){
                            window.starts.removeFirst();
                        }
                        wait=window.starts.size()>=current.maxRequestsPerWindow()
                                ? current.windowNanos()-(now-window.starts.peekFirst()) : 0;
                    }else{
                        wait=window.lastStart==0 ? 0 : current.spacingNanos()-(now-window.lastStart);
                    }
                    if(wait>0){
                        window.changed.awaitNanos(wait);
                        continue;
                    }
                    if(current.isSlidingWindow())window.starts.addLast(now);
                    window.lastStart=now;
                    if (kind == RequestKind.API) window.apiInFlight++;
                    if (kind == RequestKind.TRANSFER) window.transfersInFlight++;
                    break;
                }
            }finally{window.lock.unlock();}
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new StorageProviderException(UNAVAILABLE);}
        try{return executeTimed(a,operation,queuedAt);}
        finally{
            if (kind != RequestKind.LONG_POLL) {
                window.lock.lock();
                try{
                    if (kind == RequestKind.API) window.apiInFlight--;
                    else window.transfersInFlight--;
                    window.changed.signalAll();
                }finally{window.lock.unlock();}
            }
        }
    }
    private <T>T executeTimed(Account account, Supplier<T> operation, long queuedAt) {
        if (queuedAt == 0L) return executeWithCooldownTracking(account, operation);
        long startedAt = System.nanoTime();
        try {
            return executeWithCooldownTracking(account, operation);
        } finally {
            LOG.log(System.Logger.Level.DEBUG, "115 limiter timing: waitMs={0} requestMs={1}",
                    TimeUnit.NANOSECONDS.toMillis(startedAt - queuedAt),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        }
    }
    private <T>T executeWithCooldownTracking(Account a,Supplier<T> operation){
        try{
            T result=operation.get();
            synchronized(a){if(a.limits>0&&!clock.instant().isBefore(a.until))a.limits=0;}
            return result;
        }catch(StorageProviderException e){
            if(e.code()!=RATE_LIMITED)throw e;
            synchronized(a){
                a.limits=Math.min(a.limits+1,4);
                // 优先采用服务端可信 Retry-After（不低于当前阶梯保护下限 60/120/240/480s，上限 7200s）。
                long defaultBackoff=60L<<(a.limits-1);
                long backoffSeconds=e.retryAfterSeconds()>0
                        ?Math.min(MAX_RETRY_AFTER_SECONDS,Math.max(e.retryAfterSeconds(),defaultBackoff))
                        :defaultBackoff;
                Instant deadline=clock.instant().plusSeconds(backoffSeconds);
                if(deadline.isAfter(a.until))a.until=deadline;
                for (var w : a.allWindows()) {
                    if (w.lock.tryLock()) {
                        try { w.changed.signalAll(); } finally { w.lock.unlock(); }
                    }
                }
                throw new StorageProviderException(RATE_LIMITED,remainingSeconds(a.until));
            }
        }
    }
    private long remainingSeconds(Instant deadline){
        Duration remaining=Duration.between(clock.instant(),deadline);
        return Math.max(1,remaining.getSeconds()+(remaining.getNano()==0?0:1));
    }
    @SuppressWarnings("unchecked")
    <T>T cached(String key,Duration ttl,Supplier<T> loader){
        synchronized(cache){var c=cache.get(key);if(c!=null&&clock.instant().isBefore(c.expires()))return (T)c.value();if(c!=null){cache.remove(key);cacheBytes-=c.weight();}}
        var promise=new CompletableFuture<Object>();var existing=pending.putIfAbsent(key,promise);
        if(existing!=null){try{return (T)existing.get(90,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new StorageProviderException(UNAVAILABLE);}catch(ExecutionException e){if(e.getCause() instanceof StorageProviderException known)throw known;throw new StorageProviderException(UNAVAILABLE);}catch(TimeoutException e){throw new StorageProviderException(UNAVAILABLE);}}
        try{
            T value=loader.get();
            long weight=value instanceof List<?> list?2048L*list.size()+256:4096;
            synchronized(cache){if(!ttl.isZero()&&weight<=32L*1024*1024){var old=cache.put(key,new Cached(value,clock.instant().plus(ttl),weight));cacheBytes+=weight-(old==null?0:old.weight());while(cache.size()>512||cacheBytes>32L*1024*1024){var first=cache.keySet().iterator().next();cacheBytes-=cache.remove(first).weight();}}}
            promise.complete(value);return value;
        }catch(RuntimeException e){promise.completeExceptionally(e);throw e;}
        finally{pending.remove(key,promise);}
    }
    @SuppressWarnings("unchecked")
    <T> void updateCached(String key,java.util.function.UnaryOperator<T> updater){
        synchronized(cache){
            var c=cache.get(key);
            if(c==null)return;
            if(!clock.instant().isBefore(c.expires())){cache.remove(key);cacheBytes-=c.weight();return;}
            T updated=updater.apply((T)c.value());
            if(updated==null)return;
            long weight=updated instanceof List<?> list?2048L*list.size()+256:4096;
            cache.put(key,new Cached(updated,c.expires(),weight));
            cacheBytes+=weight-c.weight();
        }
    }
    void invalidate(String prefix){synchronized(cache){var iterator=cache.entrySet().iterator();while(iterator.hasNext()){var entry=iterator.next();if(entry.getKey().startsWith(prefix)){cacheBytes-=entry.getValue().weight();iterator.remove();}}}}
}
