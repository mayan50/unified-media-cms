package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver;
import com.unifiedmedia.cms.storage.spi.StorageCredentialUpdater;
import com.unifiedmedia.cms.storage.spi.StoragePluginServices;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FIX-01 复核六轮组1（115 冷却到期临界）：
 * <ul>
 *   <li>常规测试使用独立可控时钟夹具（镜像真实 115 {@code AccountRequests} 同一
 *       {@code clock.instant().isBefore(until)} 语义），不依赖本机旧插件产物或固定 SHA；</li>
 *   <li>实际插件 JAR 验收通过系统属性 {@code -Dcms.storage115.jar=<路径>} 与
 *       {@code -Dcms.storage115.jar.sha256=<指纹>} 接收本轮构建产物，装载真实
 *       {@code Cloud115Storage.Adapter} 与 {@code AccountRequests} 验证同一边界。</li>
 * </ul>
 *
 * <p>反例契约：在<b>同一次调度准入</b>内，{@code writeAdmissible} 返回 {@code false}，
 * 随后受控时钟推进越过冷却截止，紧接的 {@code writeBlockedUntil} 返回 {@code null}。
 * 第五轮代码此时拒绝准入且漏掉唤醒，原写入 future 永挂。修后不提交任何新工作、不手调
 * 准入、不靠其他任务归还额度，原写入自行开工，且同账号并发限制仍有效。
 */
class Cloud115CooldownWakeSchedulingTest {

    static final String JAR_PATH_PROP = "cms.storage115.jar";
    static final String JAR_SHA256_PROP = "cms.storage115.jar.sha256";

    /** 共享受控时钟：闸门与 115 账号限频冷却用同一时钟，测试拨针固定时机。 */
    static final class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant start) { this.now = start; }
        void set(Instant at) { this.now = at; }
        @Override public Instant instant() { return now; }
        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }

    /** 独立夹具适配器：与真实 115 AccountRequests 完全同构的冷却读取语义，零外部产物依赖。 */
    private static final class IndependentCooldown115Adapter implements StorageAdapter {
        private final Clock clock;
        private final java.util.Map<String, Instant> cooldownUntil = new java.util.concurrent.ConcurrentHashMap<>();
        IndependentCooldown115Adapter(Clock clock) { this.clock = clock; }
        void armCooling(String account, long retryAfterSeconds) {
            cooldownUntil.put(account, clock.instant().plusSeconds(Math.max(retryAfterSeconds, 60L)));
        }
        @Override public String supports() { return "CLOUD115"; }
        @Override public String writeQuotaIdentity(com.unifiedmedia.cms.pipeline.core.StorageConnection node) {
            return node.getConfig().get("accountId") instanceof String id && !id.isBlank() ? "CLOUD115:" + id : null;
        }
        @Override public boolean writeAdmissible(com.unifiedmedia.cms.pipeline.core.StorageConnection node) {
            if (!(node.getConfig().get("accountId") instanceof String account)) return true;
            var until = cooldownUntil.get(account);
            return until == null || !clock.instant().isBefore(until);
        }
        @Override public Instant writeBlockedUntil(com.unifiedmedia.cms.pipeline.core.StorageConnection node) {
            if (!(node.getConfig().get("accountId") instanceof String account)) return null;
            var until = cooldownUntil.get(account);
            return until != null && clock.instant().isBefore(until) ? until : null;
        }
        @Override public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(
                com.unifiedmedia.cms.pipeline.core.StorageConnection n, String p, long max) {
            throw new UnsupportedOperationException();
        }
        @Override public Path downloadToSandbox(com.unifiedmedia.cms.pipeline.core.StorageConnection n,
                com.unifiedmedia.cms.pipeline.core.VfsFile f, String t) {
            throw new UnsupportedOperationException();
        }
        @Override public void uploadFromSandbox(com.unifiedmedia.cms.pipeline.core.StorageConnection n, Path f, String t) {
            throw new UnsupportedOperationException();
        }
    }

    /** 在同一次准入内于 writeAdmissible 返回 false 之后、writeBlockedUntil 调用之前拨钟的观察代理。 */
    private static final class MidAdmissionClockAdvanceAdapter implements StorageAdapter {
        private final StorageAdapter delegate;
        private final MutableClock clock;
        private final Instant advanceTo;
        private final java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean(true);
        final java.util.concurrent.atomic.AtomicReference<Boolean> firstAdmissible = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Instant> observedBlockedUntil = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicBoolean blockedUntilQueried = new java.util.concurrent.atomic.AtomicBoolean();
        MidAdmissionClockAdvanceAdapter(StorageAdapter delegate, MutableClock clock, Instant advanceTo) {
            this.delegate = delegate;
            this.clock = clock;
            this.advanceTo = advanceTo;
        }
        @Override public String supports() { return delegate.supports(); }
        @Override public String writeQuotaIdentity(com.unifiedmedia.cms.pipeline.core.StorageConnection n) { return delegate.writeQuotaIdentity(n); }
        @Override public String readQuotaIdentity(com.unifiedmedia.cms.pipeline.core.StorageConnection n) { return delegate.readQuotaIdentity(n); }
        @Override public boolean writeAdmissible(com.unifiedmedia.cms.pipeline.core.StorageConnection n) {
            boolean ok = delegate.writeAdmissible(n);
            if (!ok && armed.compareAndSet(true, false)) {
                firstAdmissible.set(false);
                // 精准交错：同一次 acquire() 内，writeAdmissible 刚返回 false，立即拨钟越过截止时刻。
                clock.set(advanceTo);
            }
            return ok;
        }
        @Override public Instant writeBlockedUntil(com.unifiedmedia.cms.pipeline.core.StorageConnection n) {
            Instant until = delegate.writeBlockedUntil(n);
            if (blockedUntilQueried.compareAndSet(false, true)) {
                observedBlockedUntil.set(until);
            }
            return until;
        }
        @Override public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(
                com.unifiedmedia.cms.pipeline.core.StorageConnection n, String p, long max) {
            return delegate.listFiles(n, p, max);
        }
        @Override public Path downloadToSandbox(com.unifiedmedia.cms.pipeline.core.StorageConnection n,
                com.unifiedmedia.cms.pipeline.core.VfsFile f, String t) {
            return delegate.downloadToSandbox(n, f, t);
        }
        @Override public void uploadFromSandbox(com.unifiedmedia.cms.pipeline.core.StorageConnection n, Path f, String t) {
            delegate.uploadFromSandbox(n, f, t);
        }
    }

    /** 受控 115 夹具：真实 AccountRequests 冷却＋真实 Cloud115Storage.Adapter（按传入 JAR 路径与指纹加载）。 */
    private static final class Fixture implements AutoCloseable {
        final StorageAdapter adapter;
        final Object requests;
        final Class<?> requestsClass;
        final MutableClock clock;
        final StorageNodeRepository nodes;
        final StorageAdapterRegistry adapters;
        final UUID nodeId, node2Id;
        final com.unifiedmedia.cms.entity.StorageNode node;
        final URLClassLoader loader;
        Fixture(URLClassLoader loader, StorageAdapter adapter, Object requests, Class<?> requestsClass,
                MutableClock clock, StorageNodeRepository nodes, StorageAdapterRegistry adapters,
                UUID nodeId, UUID node2Id, com.unifiedmedia.cms.entity.StorageNode node) {
            this.loader = loader;
            this.adapter = adapter; this.requests = requests; this.requestsClass = requestsClass;
            this.clock = clock; this.nodes = nodes; this.adapters = adapters;
            this.nodeId = nodeId; this.node2Id = node2Id; this.node = node;
        }
        @Override public void close() { if (loader != null) try { loader.close(); } catch (Exception ignored) {} }
        /** 武装指定账号的限频冷却（供体抛 115 限频异常，零真实网络）。 */
        void armCooling(String account, long retryAfterSeconds) throws Exception {
            Method request = requestsClass.getDeclaredMethod("request", String.class, Supplier.class);
            request.setAccessible(true);
            Supplier<Object> rateLimited = () -> {
                throw new StorageProviderException(StorageProviderException.Code.RATE_LIMITED, retryAfterSeconds);
            };
            try {
                request.invoke(requests, account, rateLimited);
                throw new IllegalStateException("夹具供体应触发限频异常以武装冷却");
            } catch (InvocationTargetException armed) {
                assertThat(armed.getCause()).isInstanceOf(StorageProviderException.class);
            }
        }
    }

    private static Fixture loadReal115(Path jar, String expectedSha256, MutableClock clock) throws Exception {
        assertThat(jar).as("传入的 115 插件 JAR 必须存在").isRegularFile();
        assertThat(sha256(jar)).as("传入的 115 插件 JAR SHA-256 必须与本轮制品指纹一致")
                .isEqualTo(expectedSha256);
        var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                Thread.currentThread().getContextClassLoader());
        var requestsClass = Class.forName("com.unifiedmedia.cms.plugins.storage115.AccountRequests", true, loader);
        Constructor<?> requestsCtor = requestsClass.getDeclaredConstructor(Clock.class, Duration.class);
        requestsCtor.setAccessible(true);
        var requests = requestsCtor.newInstance(clock, Duration.ofSeconds(2));
        var runtimeClass = Class.forName("com.unifiedmedia.cms.plugins.storage115.Cloud115Runtime", true, loader);
        var runtimeCtor = runtimeClass.getDeclaredConstructor(
                Class.forName("com.unifiedmedia.cms.plugins.storage115.Cloud115Client", true, loader),
                requestsClass);
        runtimeCtor.setAccessible(true);
        var runtime = runtimeCtor.newInstance(null, requests);
        var storageClass = Class.forName("com.unifiedmedia.cms.plugins.storage115.Cloud115Storage", true, loader);
        var downloader = Class.forName("com.unifiedmedia.cms.plugins.storage115.Cloud115Download$Downloader", true, loader);
        var uploader = Class.forName("com.unifiedmedia.cms.plugins.storage115.Cloud115Upload$Uploader", true, loader);
        var storageCtor = storageClass.getDeclaredConstructor(runtimeClass, downloader, uploader);
        storageCtor.setAccessible(true);
        var storage = storageCtor.newInstance(runtime, null, null);
        var services = new StoragePluginServices(mock(PipelineSecretResolver.class),
                mock(TemporaryFileService.class), mock(FileContentCache.class),
                mock(StorageCredentialUpdater.class));
        var create = storageClass.getMethod("createAdapter", StoragePluginServices.class);
        var adapter = (StorageAdapter) create.invoke(storage, services);

        var account = "acc-IT-1";
        var nodes = mock(StorageNodeRepository.class);
        var node = mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getConfig()).thenReturn(java.util.Map.of("accountId", account));
        var nodeId = UUID.randomUUID();
        when(nodes.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var node2 = mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node2.getProviderType()).thenReturn("CLOUD115");
        when(node2.getIsMaintaining()).thenReturn(false);
        when(node2.getConfig()).thenReturn(java.util.Map.of("accountId", account));
        var node2Id = UUID.randomUUID();
        when(nodes.findById(node2Id)).thenReturn(java.util.Optional.of(node2));

        var adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        when(adapters.providerToken("CLOUD115")).thenReturn("IT-稳定令牌");
        return new Fixture(loader, adapter, requests, requestsClass, clock, nodes, adapters, nodeId, node2Id, node);
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(file)));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ResourceGate> provider(ResourceGate... gates) {
        List<ResourceGate> list = List.of(gates);
        return new ObjectProvider<>() {
            @Override public ResourceGate getObject() { throw new UnsupportedOperationException(); }
            @Override public ResourceGate getObject(Object... args) { throw new UnsupportedOperationException(); }
            @Override public ResourceGate getIfAvailable() { return null; }
            @Override public ResourceGate getIfUnique() { return null; }
            @Override public java.util.Iterator<ResourceGate> iterator() { return list.iterator(); }
            @Override public java.util.stream.Stream<ResourceGate> stream() { return list.stream(); }
        };
    }

    /** 公共验证体：同一次准入内 writeAdmissible=false → 拨钟到期 → writeBlockedUntil=null；
     *  直接等最初那条写入的 future（不提交其他工作、不手调准入、不靠他人归还），并验同账号并发上限。 */
    private void verifyMidAdmissionExpiryStartsOriginalWrite(StorageAdapter rawAdapter, MutableClock clock,
            Instant deadline, StorageNodeRepository nodes, UUID nodeId, UUID node2Id) throws Exception {
        var wrapped = new MidAdmissionClockAdvanceAdapter(rawAdapter, clock, deadline.plusSeconds(1));
        var adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter("CLOUD115")).thenReturn(wrapped);
        when(adapters.providerToken("CLOUD115")).thenReturn("IT-稳定令牌");
        var gate = new RemoteTargetWriteGate(nodes, adapters, 1, clock);
        try (var scheduler = new ThreeQueueWorkScheduler(provider(gate), 3, 9, Long.MAX_VALUE)) {
            var executed = new java.util.concurrent.atomic.AtomicInteger();
            var inFlight = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var first = scheduler.submit(new WorkRequest<>(UUID.randomUUID(), UUID.randomUUID(), Category.WRITE,
                    Set.of("storage-write:" + nodeId), 0L, () -> {
                        executed.incrementAndGet();
                        inFlight.countDown();
                        if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("写件门闩未放行");
                        return "done-first";
                    }));
            assertThat(wrapped.firstAdmissible.get())
                    .as("同一次准入内首次 writeAdmissible 必须返回 false").isEqualTo(Boolean.FALSE);
            assertThat(wrapped.blockedUntilQueried.get())
                    .as("同一次准入内随后必须查询 writeBlockedUntil").isTrue();
            assertThat(wrapped.observedBlockedUntil.get())
                    .as("拨钟到期后同一准入内紧接的 writeBlockedUntil 必须返回 null").isNull();
            // 不提交其他工作、不手调准入、不靠其他任务归还额度——直接等最初那条写入开工。
            assertThat(inFlight.await(3, TimeUnit.SECONDS))
                    .as("冷却恰好在同一次准入内到期时，原写入必须自行开工（第五轮漏唤醒永挂为红）").isTrue();

            // 同账号并发限制仍有效：首件在跑期间，同账号另一节点的写入留队列不动。
            var second = scheduler.submit(new WorkRequest<>(UUID.randomUUID(), UUID.randomUUID(), Category.WRITE,
                    Set.of("storage-write:" + node2Id), 0L, () -> {
                        executed.incrementAndGet();
                        return "done-second";
                    }));
            assertThat(second).isNotDone();
            long holdUntil = System.currentTimeMillis() + 300;
            while (System.currentTimeMillis() < holdUntil) {
                assertThat(second).as("同账号并发限制必须有效：首件未收口时第二件留队列").isNotDone();
                Thread.sleep(30);
            }
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("done-first");
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo("done-second");
            assertThat(executed.get()).isEqualTo(2);
        }
    }

    @Test void ordinaryCooldownWakeAutoStartsWithIndependentFixture() throws Exception {
        // 独立夹具覆盖普通冷却唤醒：不依赖本机旧插件产物和固定 SHA。
        var start = Instant.parse("2026-11-23T10:00:00Z");
        var clock = new MutableClock(start);
        var account = "acc-ind-1";
        var adapter = new IndependentCooldown115Adapter(clock);
        adapter.armCooling(account, 90);
        var deadline = start.plusSeconds(90);
        var nodes = mock(StorageNodeRepository.class);
        var node = mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(node.getConfig()).thenReturn(java.util.Map.of("accountId", account));
        var nodeId = UUID.randomUUID();
        when(nodes.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var adapters = mock(StorageAdapterRegistry.class);
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        when(adapters.providerToken("CLOUD115")).thenReturn("ind-token");
        var gate = new RemoteTargetWriteGate(nodes, adapters, 1, clock);
        try (var scheduler = new ThreeQueueWorkScheduler(provider(gate), 3, 9, Long.MAX_VALUE)) {
            clock.set(deadline.minusMillis(80));
            var first = scheduler.submit(new WorkRequest<>(UUID.randomUUID(), UUID.randomUUID(), Category.WRITE,
                    Set.of("storage-write:" + nodeId), 0L, () -> "woken"));
            assertThat(first).isNotDone();
            clock.set(deadline.plusSeconds(1));
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("woken");
        }
    }

    @Test void midAdmissionCooldownExpiryStartsOriginalWriteWithIndependentFixture() throws Exception {
        // 常规测试：独立可控时钟夹具覆盖「同一次准入内 writeAdmissible=false → 拨钟 → writeBlockedUntil=null」。
        var start = Instant.parse("2026-11-23T10:00:00Z");
        var clock = new MutableClock(start);
        var account = "acc-ind-boundary";
        var adapter = new IndependentCooldown115Adapter(clock);
        adapter.armCooling(account, 90);
        var deadline = start.plusSeconds(90);
        var nodes = mock(StorageNodeRepository.class);
        var node = mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(node.getConfig()).thenReturn(java.util.Map.of("accountId", account));
        var nodeId = UUID.randomUUID();
        when(nodes.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var node2 = mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node2.getProviderType()).thenReturn("CLOUD115");
        when(node2.getConfig()).thenReturn(java.util.Map.of("accountId", account));
        var node2Id = UUID.randomUUID();
        when(nodes.findById(node2Id)).thenReturn(java.util.Optional.of(node2));
        verifyMidAdmissionExpiryStartsOriginalWrite(adapter, clock, deadline, nodes, nodeId, node2Id);
    }

    @Test void real115PluginJarMidAdmissionCooldownExpiryStartsOriginalWrite() throws Exception {
        // 实际 115 插件 JAR 验收：接收本轮产物路径与指纹（-Dcms.storage115.jar / -Dcms.storage115.jar.sha256），
        // 未传入时跳过，常规测试不再依赖本机旧产物和固定 SHA。
        String jarPath = System.getProperty(JAR_PATH_PROP);
        String jarSha = System.getProperty(JAR_SHA256_PROP);
        org.junit.jupiter.api.Assumptions.assumeTrue(
                jarPath != null && !jarPath.isBlank() && jarSha != null && !jarSha.isBlank(),
                "实际插件 JAR 验收需传入 -D" + JAR_PATH_PROP + " 与 -D" + JAR_SHA256_PROP);
        var start = Instant.parse("2026-11-23T10:00:00Z");
        var clock = new MutableClock(start);
        try (var fixture = loadReal115(Path.of(jarPath), jarSha.trim(), clock)) {
            fixture.armCooling("acc-IT-1", 90);
            var deadline = start.plusSeconds(90);
            assertThat(fixture.adapter.writeAdmissible(fixture.node)).isFalse();
            assertThat(fixture.adapter.writeBlockedUntil(fixture.node)).isEqualTo(deadline);
            verifyMidAdmissionExpiryStartsOriginalWrite(
                    fixture.adapter, clock, deadline, fixture.nodes, fixture.nodeId, fixture.node2Id);
        }
    }
}
