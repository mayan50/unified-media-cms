package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 容量展示缓存的定向回归。反例来自由“每次进入页面都重新探测”和“WS 每10秒绕过缓存”组成的根因，
 * 不依赖真实云盘凭据，也不删除主库资料。
 */
class StorageCapacityDisplayCacheTest {

    private final StorageCapacityService capacity = mock(StorageCapacityService.class);
    private final MutableClock clock = new MutableClock(1_000_000);
    private final StorageNode node = StorageNode.builder()
            .id(UUID.randomUUID()).providerType("LOCAL").connectionConfig("{\"url\":\"a\"}").build();
    private final List<String> directories = List.of("/data");

    private StorageCapacityService.Capacity cap(long available, String state, long capturedAt) {
        long total = 1000;
        long used = total - Math.max(available, 0);
        var directory = new StorageCapacityService.Directory("/data", total, used, available, state);
        return new StorageCapacityService.Capacity(total, used, available, state, List.of(directory),
                capturedAt, false, "FAILED".equals(state));
    }

    private StorageCapacityDisplayCache cache(long ttlMillis, long waitMillis) {
        when(capacity.directories(node)).thenReturn(directories);
        return new StorageCapacityDisplayCache(capacity, ttlMillis, waitMillis, clock);
    }

    @Test
    void withinTtlReusesOneProbeAndManualRefreshBypassesIt() {
        when(capacity.read(node, directories)).thenReturn(cap(800, "READY", 5000));
        var cache = cache(300_000, 5000);

        var first = cache.read(node, false);
        clock.advance(Duration.ofSeconds(299));
        var second = cache.read(node, false);
        verify(capacity, times(1)).read(node, directories);
        assertThat(second.capturedAt()).isEqualTo(first.capturedAt());
        assertThat(second.stale()).isFalse();

        cache.read(node, true);
        verify(capacity, times(2)).read(node, directories);
    }

    @Test
    void expiredResultIsMeasuredAgain() {
        when(capacity.read(node, directories)).thenReturn(cap(800, "READY", 5000));
        var cache = cache(300_000, 5000);
        cache.read(node, false);
        clock.advance(Duration.ofSeconds(301));
        cache.read(node, false);
        verify(capacity, times(2)).read(node, directories);
    }

    @Test
    void concurrentReadersShareASingleProbe() throws Exception {
        when(capacity.read(node, directories)).thenAnswer(invocation -> {
            Thread.sleep(120);
            return cap(800, "READY", 5000);
        });
        var cache = cache(300_000, 5000);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(4);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<StorageCapacityService.Capacity>>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return cache.read(node, true);
                }));
            }
            start.countDown();
            for (var future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS).availableCapacity()).isEqualTo(800);
            }
            verify(capacity, times(1)).read(node, directories);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void directoryOrConnectionChangeCannotReuseTheOldResult() {
        when(capacity.read(node, List.of("/a"))).thenReturn(cap(100, "READY", 1000));
        when(capacity.directories(node)).thenReturn(List.of("/a"));
        var cache = new StorageCapacityDisplayCache(capacity, 300_000, 5000, clock);
        cache.read(node, false);

        when(capacity.directories(node)).thenReturn(List.of("/b"));
        when(capacity.read(node, List.of("/b"))).thenReturn(cap(200, "READY", 2000));
        assertThat(cache.read(node, false).availableCapacity()).isEqualTo(200);

        var relogged = StorageNode.builder().id(node.getId()).providerType("LOCAL")
                .connectionConfig("{\"url\":\"b\"}").build();
        when(capacity.directories(relogged)).thenReturn(List.of("/b"));
        when(capacity.read(relogged, List.of("/b"))).thenReturn(cap(300, "READY", 3000));
        assertThat(cache.read(relogged, false).availableCapacity()).isEqualTo(300);
        verify(capacity).read(node, List.of("/b"));
        verify(capacity).read(relogged, List.of("/b"));
    }

    @Test
    void explicitInvalidationForcesTheNextDisplayQueryToProbeAgain() {
        when(capacity.read(node, directories)).thenReturn(cap(800, "READY", 5000));
        var cache = cache(300_000, 5000);
        cache.read(node, false);
        cache.invalidate(node.getId());
        cache.read(node, false);
        verify(capacity, times(2)).read(node, directories);
    }

    @Test
    void failureKeepsTheLastSuccessWithItsCaptureTimeInsteadOfFakingZero() {
        when(capacity.read(node, directories)).thenReturn(cap(800, "READY", 5000));
        var cache = cache(300_000, 5000);
        cache.read(node, false);

        clock.advance(Duration.ofSeconds(301));
        when(capacity.read(node, directories)).thenReturn(cap(-1, "FAILED", 9000));
        var failed = cache.read(node, false);

        assertThat(failed.availableCapacity()).isEqualTo(800);
        assertThat(failed.state()).isEqualTo("READY");
        assertThat(failed.capturedAt()).isEqualTo(5000);
        assertThat(failed.stale()).isTrue();
        assertThat(failed.refreshFailed()).isTrue();
        verify(capacity, times(2)).read(node, directories);

        clock.advance(Duration.ofSeconds(301));
        when(capacity.read(node, directories)).thenReturn(cap(700, "READY", 9100));
        var recovered = cache.read(node, false);
        assertThat(recovered.availableCapacity()).isEqualTo(700);
        assertThat(recovered.stale()).isFalse();
        assertThat(recovered.refreshFailed()).isFalse();
    }

    @Test
    void unsupportedAndNoDirectoryAreDistinctFromRefreshFailure() {
        when(capacity.read(node, directories)).thenReturn(
                new StorageCapacityService.Capacity(-1, -1, -1, "UNSUPPORTED", List.of(), 5000, false, false));
        var cache = cache(300_000, 5000);
        var unsupported = cache.read(node, true);
        assertThat(unsupported.state()).isEqualTo("UNSUPPORTED");
        assertThat(unsupported.refreshFailed()).isFalse();

        when(capacity.directories(node)).thenReturn(List.of());
        when(capacity.read(node, List.of())).thenReturn(
                new StorageCapacityService.Capacity(-1, -1, -1, "NO_DIRECTORY", List.of(), 5001, false, false));
        var missing = cache.read(node, true);
        assertThat(missing.state()).isEqualTo("NO_DIRECTORY");
        assertThat(missing.stale()).isFalse();
    }

    @Test
    void slowNodeFallsBackWithoutHoldingOtherNodes() {
        var fast = StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        var slow = StorageNode.builder().id(UUID.randomUUID()).providerType("CLOUD115").build();
        when(capacity.directories(fast)).thenReturn(List.of("/fast"));
        when(capacity.directories(slow)).thenReturn(List.of());
        when(capacity.read(fast, List.of("/fast"))).thenReturn(cap(800, "READY", 5000));
        when(capacity.read(slow, List.of())).thenAnswer(invocation -> {
            Thread.sleep(400);
            return cap(1, "READY", 9000);
        });
        var cache = new StorageCapacityDisplayCache(capacity, 300_000, 120, clock);

        long started = System.nanoTime();
        var result = cache.readAll(List.of(fast, slow), false);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(elapsedMillis).isLessThan(1500);
        assertThat(result.get(fast.getId()).availableCapacity()).isEqualTo(800);
        assertThat(result.get(slow.getId()).refreshFailed()).isTrue();
    }

    @Test
    void publishProbeRemainsRealTimeAndNeverReadsTheDisplayCache() {
        var adapters = mock(StorageAdapterRegistry.class);
        var routes = mock(StorageRoutingRepository.class);
        var resources = mock(BookContentLocation.class);
        var adapter = mock(StorageAdapter.class);
        var local = StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        when(resources.capacityDirectories(local)).thenReturn(Set.of("/data"));
        when(routes.findAll()).thenReturn(List.of());
        when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
        when(adapter.getStorageMetrics(local, "/data")).thenReturn(new StorageMetrics(1000, 200, 800));

        var real = new StorageCapacityService(adapters, routes, resources);
        var display = new StorageCapacityDisplayCache(real, 300_000, 5000, clock);
        display.read(local, false);
        display.read(local, false);
        real.read(local);

        verify(adapter, times(2)).getStorageMetrics(local, "/data");
    }

    @Test
    void summaryReportsTtlStateAndRealCaptureTimePerEntry() {
        when(capacity.read(node, directories)).thenReturn(cap(800, "READY", 5000));
        var cache = cache(300_000, 5000);
        clock.advance(Duration.ofSeconds(10));
        cache.read(node, false);

        var fresh = cache.summary();
        assertThat(fresh.ttlSeconds()).isEqualTo(300);
        assertThat(fresh.entries()).isEqualTo(1);
        assertThat(fresh.validEntries()).isEqualTo(1);
        assertThat(fresh.expiredEntries()).isZero();
        var item = fresh.items().get(0);
        assertThat(item.nodeId()).isEqualTo(node.getId());
        assertThat(item.state()).isEqualTo("VALID");
        assertThat(item.capturedAt()).isEqualTo(5000);
        assertThat(item.expiresAt()).isEqualTo(clock.millis() + 300_000);

        clock.advance(Duration.ofSeconds(301));
        var expired = cache.summary();
        assertThat(expired.validEntries()).isZero();
        assertThat(expired.expiredEntries()).isEqualTo(1);
        // TTL 过后条目仍保留为刷新失败的回退值，管理入口如实标为已过期
        assertThat(expired.items().get(0).state()).isEqualTo("EXPIRED");
    }

    @Test
    void configurationChangeKeepsOnlyTheLatestEntryForTheNode() {
        when(capacity.directories(node)).thenReturn(List.of("/a"));
        when(capacity.read(node, List.of("/a"))).thenReturn(cap(100, "READY", 1000));
        var cache = new StorageCapacityDisplayCache(capacity, 300_000, 5000, clock);
        cache.read(node, false);

        when(capacity.directories(node)).thenReturn(List.of("/b"));
        when(capacity.read(node, List.of("/b"))).thenReturn(cap(200, "READY", 2000));
        cache.read(node, false);

        var summary = cache.summary();
        assertThat(summary.entries()).isEqualTo(1);
        assertThat(summary.items().get(0).capturedAt()).isEqualTo(2000);

        // 旧目录结果不再可读：同一节点只按当前键回退
        clock.advance(Duration.ofSeconds(301));
        when(capacity.read(node, List.of("/b"))).thenReturn(cap(-1, "FAILED", 9000));
        assertThat(cache.read(node, false).availableCapacity()).isEqualTo(200);
    }

    @Test
    void clearingAllEntriesOnlyDropsDisplayResultsAndReprobesNextTime() {
        when(capacity.read(node, directories)).thenReturn(cap(800, "READY", 5000));
        var cache = cache(300_000, 5000);
        cache.read(node, false);

        cache.invalidateAll();
        assertThat(cache.summary().entries()).isZero();

        cache.read(node, false);
        verify(capacity, times(2)).read(node, directories);
    }

    static final class MutableClock extends Clock {
        private long millis;

        MutableClock(long millis) {
            this.millis = millis;
        }

        void advance(Duration duration) {
            millis += duration.toMillis();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public long millis() {
            return millis;
        }
    }
}
