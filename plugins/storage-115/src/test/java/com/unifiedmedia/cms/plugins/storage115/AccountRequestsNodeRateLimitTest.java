package com.unifiedmedia.cms.plugins.storage115;

import com.unifiedmedia.cms.storage.spi.StorageProviderDefinition;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import com.unifiedmedia.cms.storage.spi.StorageRequestRateLimit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AccountRequestsNodeRateLimitTest {

    @Test
    void twoNodesOnSameAccountUseIndependentRequestWindows() throws Exception {
        var clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        var requests = new AccountRequests(clock, AccountRequests.RateLimitPolicy.fixedSpacing(Duration.ofSeconds(5)));
        var nodeA = UUID.randomUUID();
        var nodeB = UUID.randomUUID();
        var slowFixed = AccountRequests.RateLimitPolicy.fixedSpacing(Duration.ofSeconds(5));
        var enteredA = new CountDownLatch(1);
        var releaseA = new CountDownLatch(1);
        var nodeBDoneWhileAHeld = new AtomicBoolean(false);

        var pool = Executors.newFixedThreadPool(2);
        try {
            var futureA = pool.submit(() -> requests.request("10001", nodeA, slowFixed, 0L, () -> {
                enteredA.countDown();
                try {
                    assertTrue(releaseA.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "A";
            }));

            assertTrue(enteredA.await(2, TimeUnit.SECONDS));

            // 节点 B 绑定同一 115 账号，但在独立窗口内运行，不应被节点 A 的在途请求或间隔阻塞
            String resultB = requests.request("10001", nodeB, slowFixed, 0L, () -> "B");
            assertEquals("B", resultB);
            nodeBDoneWhileAHeld.set(true);
            releaseA.countDown();
            assertEquals("A", futureA.get(5, TimeUnit.SECONDS));
            assertTrue(nodeBDoneWhileAHeld.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rateLimitOnOneNodeSharesAccountCooldownAcrossNodes() {
        var clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        var requests = new AccountRequests(clock, AccountRequests.RateLimitPolicy.fixedSpacing(Duration.ZERO));
        var nodeA = UUID.randomUUID();
        var nodeB = UUID.randomUUID();
        var sliding = AccountRequests.RateLimitPolicy.slidingWindow(5, Duration.ofSeconds(10), 2);

        StorageProviderException first = assertThrows(StorageProviderException.class, () ->
                requests.request("10002", nodeA, sliding, 0L, () -> {
                    throw new StorageProviderException(StorageProviderException.Code.RATE_LIMITED, 120);
                }));
        assertEquals(StorageProviderException.Code.RATE_LIMITED, first.code());
        assertTrue(requests.cooling("10002"));
        assertNotNull(requests.coolingUntil("10002"));

        // 同一账号的另一个节点立即共享风控冷却，不再继续撞限流
        StorageProviderException second = assertThrows(StorageProviderException.class, () ->
                requests.request("10002", nodeB, sliding, 0L, () -> "should-not-run"));
        assertEquals(StorageProviderException.Code.RATE_LIMITED, second.code());
        assertTrue(second.retryAfterSeconds() >= 120);
    }

    @Test
    void cloud115DefinitionDeclaresRateLimitCapabilityAndValidatesSettings() {
        var plugin = new Cloud115Storage();
        var def = plugin.definition();
        assertTrue(def.capabilities().contains(StorageProviderDefinition.Capability.REQUEST_RATE_LIMIT));

        assertDoesNotThrow(() -> plugin.validateConfiguration(Map.of(
                "accountId", "123456",
                StorageRequestRateLimit.MODE, StorageRequestRateLimit.SLIDING,
                StorageRequestRateLimit.WINDOW, 10,
                StorageRequestRateLimit.REQUESTS, 5,
                StorageRequestRateLimit.IN_FLIGHT, 2
        ), Set.of("cookie")));

        assertThrows(IllegalArgumentException.class, () -> plugin.validateConfiguration(Map.of(
                "accountId", "123456",
                StorageRequestRateLimit.MODE, "unknown"
        ), Set.of("cookie")));

        assertThrows(IllegalArgumentException.class, () -> plugin.validateConfiguration(Map.of(
                "accountId", "123456",
                StorageRequestRateLimit.MODE, StorageRequestRateLimit.FIXED,
                StorageRequestRateLimit.SPACING, 0
        ), Set.of("cookie")));
    }

    @Test
    void runtimeUsesNodeConfiguredRateLimitAndFallsBackWhenUnset() {
        var clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        var defaultPolicy = AccountRequests.RateLimitPolicy.fixedSpacing(Duration.ZERO);
        var runtime = new Cloud115Runtime(new Cloud115Client(), new AccountRequests(clock, defaultPolicy));

        assertEquals(defaultPolicy, runtime.policyFor(Map.of("accountId", "12345")));

        var slidingPolicy = runtime.policyFor(Map.of(
                "accountId", "12345",
                StorageRequestRateLimit.MODE, StorageRequestRateLimit.SLIDING,
                StorageRequestRateLimit.WINDOW, 15,
                StorageRequestRateLimit.REQUESTS, 6,
                StorageRequestRateLimit.IN_FLIGHT, 3
        ));
        assertTrue(slidingPolicy.isSlidingWindow());
        assertEquals(6, slidingPolicy.maxRequestsPerWindow());
        assertEquals(Duration.ofSeconds(15).toNanos(), slidingPolicy.windowNanos());
        assertEquals(3, slidingPolicy.maxInFlight());
    }

    @Test
    void localConcurrencyWaitTimeoutThrowsUnavailableWithoutTriggeringAccountCooldown() throws Exception {
        var clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        var slidingOne = AccountRequests.RateLimitPolicy.slidingWindow(10, Duration.ofSeconds(10), 1);
        var requests = new AccountRequests(clock, slidingOne, Duration.ofMillis(80));
        var nodeId = UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var pool = Executors.newSingleThreadExecutor();
        try {
            var holder = pool.submit(() -> requests.request("10003", nodeId, slidingOne, 1L, () -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "held";
            }));

            assertTrue(entered.await(2, TimeUnit.SECONDS));

            // 第二个并发请求在本地等待槽位超时 -> 应报 UNAVAILABLE，绝不误触发账号冷却
            StorageProviderException timeout = assertThrows(StorageProviderException.class, () ->
                    requests.request("10003", nodeId, slidingOne, 1L, () -> "blocked"));
            assertEquals(StorageProviderException.Code.UNAVAILABLE, timeout.code());
            assertFalse(requests.cooling("10003"));
            assertNull(requests.coolingUntil("10003"));

            release.countDown();
            assertEquals("held", holder.get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void staleInFlightOperationCannotOverwriteNewerSavedRateLimitPolicy() throws Exception {
        var clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        var oldFixedSlow = AccountRequests.RateLimitPolicy.fixedSpacing(Duration.ofSeconds(30));
        var newSlidingFast = AccountRequests.RateLimitPolicy.slidingWindow(10, Duration.ofSeconds(10), 2);
        var requests = new AccountRequests(clock, oldFixedSlow, Duration.ofMillis(120));
        var nodeId = UUID.randomUUID();

        // 1. 新保存的配置（revision=200）更新节点窗口为 2 并发滑动窗口
        assertEquals("new", requests.request("10004", nodeId, newSlidingFast, 200L, () -> "new"));

        // 2. 旧在途操作（revision=100，旧 30s 固定间隔）发起后续请求，不得把窗口策略改回旧值
        assertEquals("old-inflight", requests.request("10004", nodeId, oldFixedSlow, 100L, () -> "old-inflight"));

        // 3. 紧接着下一条新请求仍按滑动窗口放行（若被旧策略覆盖则会阻塞 30s）
        long t0 = System.nanoTime();
        assertEquals("still-fast", requests.request("10004", nodeId, newSlidingFast, 200L, () -> "still-fast"));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 1000);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void transferFromOldConfigCountsTowardSlidingMaxInFlight(boolean switchBeforeFirstTransfer) throws Exception {
        var clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        var slidingOne = AccountRequests.RateLimitPolicy.slidingWindow(10, Duration.ofSeconds(10), 1);
        var runtime = new Cloud115Runtime(new Cloud115Client(), new AccountRequests(clock, slidingOne, Duration.ofMillis(80)));
        var nodeId = UUID.randomUUID();
        var config = Map.<String, Object>of(
                "accountId", "10005",
                StorageRequestRateLimit.MODE, StorageRequestRateLimit.SLIDING,
                StorageRequestRateLimit.WINDOW, 10,
                StorageRequestRateLimit.REQUESTS, 10,
                StorageRequestRateLimit.IN_FLIGHT, 1,
                StorageRequestRateLimit.REVISION, 10L
        );
        String cookie = "UID=10005_A1_1; CID=c; SEID=s";
        var oldConfig = Map.<String, Object>of(
                StorageRequestRateLimit.MODE, StorageRequestRateLimit.FIXED,
                StorageRequestRateLimit.REVISION, 9L
        );
        if (switchBeforeFirstTransfer) {
            runtime.withNode(nodeId, config, () -> runtime.call(cookie, () -> "current config applied"));
        }
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var pool = Executors.newSingleThreadExecutor();
        try {
            var transferFuture = pool.submit(() -> runtime.withNode(nodeId, oldConfig, () ->
                    runtime.transfer(cookie, () -> {
                        entered.countDown();
                        try {
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return "uploaded";
                    })));

            assertTrue(entered.await(2, TimeUnit.SECONDS));

            // 节点 maxInFlight=1 时，在途 transfer 占满槽位，第二路 transfer 须受限并在超时后报 UNAVAILABLE
            StorageProviderException second = assertThrows(StorageProviderException.class, () ->
                    runtime.withNode(nodeId, config, () -> runtime.transfer(cookie, () -> "second")));
            assertEquals(StorageProviderException.Code.UNAVAILABLE, second.code());
            assertFalse(runtime.cooling("10005"));

            release.countDown();
            assertEquals("uploaded", transferFuture.get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
