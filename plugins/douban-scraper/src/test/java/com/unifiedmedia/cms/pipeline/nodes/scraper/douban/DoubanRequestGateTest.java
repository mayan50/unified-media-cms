package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason;
import com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class DoubanRequestGateTest {
    @Test void oneRequestPerBatchAfterExplicitDenialAndOneProbeAtExpiry() throws Exception {
        var clock = new TestClock();
        var gate = new DoubanRequestGate(clock);
        var calls = new AtomicInteger();
        var workers = Executors.newFixedThreadPool(6);
        try {
            for (int batch = 1; batch <= 2; batch++) {
                var start = new CountDownLatch(1);
                var results = new ArrayList<java.util.concurrent.Future<Reason>>();
                for (int file = 0; file < 9; file++) {
                    results.add(workers.submit(() -> {
                        start.await();
                        return assertThrows(MetadataSourceException.class, () -> gate.call("120", () -> {
                            calls.incrementAndGet();
                            throw new MetadataSourceException(Reason.COOLDOWN);
                        })).getReason();
                    }));
                }
                start.countDown();
                for (var result : results) assertEquals(Reason.COOLDOWN, result.get(3, TimeUnit.SECONDS));
                assertEquals(batch, calls.get());
                clock.advance(Duration.ofMinutes(120));
            }
        } finally {
            workers.shutdownNow();
        }
        assertEquals("ok", gate.call("120", () -> "ok"));
    }

    @Test void configuredAutomationAndManualInspectionSharePauseWhileCachedDetailsRemainUsable() {
        var clock = new TestClock();
        var gate = new DoubanRequestGate(clock);
        var calls = new AtomicInteger();
        var automatic = new DoubanMetadataPlugin((url, cookie) -> {
            calls.incrementAndGet();
            if (url.endsWith("/4913064/")) return Jsoup.parse(DoubanDetailClientTest.DETAIL, url);
            throw new MetadataSourceException(Reason.COOLDOWN);
        }, gate);
        var manual = new DoubanSearchProvider(gate) {
            @Override org.jsoup.nodes.Document fetch(String url,String cookie) {
                calls.incrementAndGet();
                return Jsoup.parse("[]", url);
            }
        };
        var cache = new MetadataLookupCache() {
            private final Map<Lookup, String> entries = new HashMap<>();
            @Override public <T> T getOrLoad(Lookup lookup, Codec<T> codec, Supplier<T> loader) {
                try {
                    if (entries.containsKey(lookup)) return codec.decode(entries.get(lookup));
                    T value = loader.get();
                    if (codec.cacheable(value)) entries.put(lookup, codec.encode(value));
                    return value;
                } catch (RuntimeException failure) {
                    throw failure;
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
            }
        };
        var detail = new BookMetadataPlugin.Input(null,null,null,"4913064",cache,()->null,()->{});
        var newBook = new BookMetadataPlugin.Input("新书",null,null,null,cache,()->null,()->{});
        try (var configuration = new PluginCallConfiguration(Map.of(DoubanRequestGate.CONFIG_KEY,"30"), Map.of())) {
            assertEquals(BookMetadataPlugin.Status.FOUND, automatic.lookupConfigured(detail, configuration).status());
            assertEquals(Reason.COOLDOWN, assertThrows(MetadataSourceException.class,
                    () -> automatic.lookupConfigured(newBook, configuration)).getReason());
            assertEquals(Reason.COOLDOWN, assertThrows(MetadataSourceException.class,
                    () -> manual.checkConfiguredConnectivity(configuration)).getReason());
            assertEquals(BookMetadataPlugin.Status.FOUND, automatic.lookupConfigured(detail, configuration).status());
            assertEquals(2, calls.get());
            clock.advance(Duration.ofMinutes(30));
            manual.checkConfiguredConnectivity(configuration);
            assertEquals(3, calls.get());
        }
    }

    @Test void realHttpRetryAfterIsHonoredAndPlain403DoesNotPause() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var status = new AtomicInteger(403);
        var body = new java.util.concurrent.atomic.AtomicReference<>("<title>403 Forbidden</title>");
        server.createContext("/", exchange -> {
            if (status.get() == 429) exchange.getResponseHeaders().set("Retry-After","30");
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(),bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try {
            var clock = new TestClock();
            var gate = new DoubanRequestGate(clock);
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            DoubanRequestGate.Request<org.jsoup.nodes.Document> fetch = () -> DoubanSearchClient.fetch(url,"bid=test");
            assertEquals(Reason.ACCESS_DENIED, assertThrows(MetadataSourceException.class, () -> gate.call("120",fetch)).getReason());
            status.set(429);
            var limited = assertThrows(MetadataSourceException.class, () -> gate.call("120",fetch));
            assertEquals(Reason.COOLDOWN, limited.getReason());
            assertEquals(Duration.ofSeconds(30), limited.retryAfter());
            status.set(200);
            body.set("<title>普通响应</title>");
            clock.advance(Duration.ofSeconds(29));
            assertEquals(Reason.COOLDOWN, assertThrows(MetadataSourceException.class, () -> gate.call("120",fetch)).getReason());
            clock.advance(Duration.ofSeconds(1));
            assertEquals("普通响应",gate.call("120",fetch).title());
            status.set(403);
            body.set("<title>豆瓣安全验证</title>");
            assertEquals(Reason.COOLDOWN, assertThrows(MetadataSourceException.class, () -> gate.call("120",fetch)).getReason());
            assertEquals(Duration.ofSeconds(60), DoubanRequestGate.retryAfter("Thu, 3 Dec 2026 08:01:00 GMT",clock.start));
            assertEquals(Duration.ZERO, DoubanRequestGate.retryAfter("bad header",clock.start));
        } finally {
            server.stop(0);
        }
    }

    private static final class TestClock extends Clock {
        private final Instant start = Instant.parse("2026-12-03T08:00:00Z");
        private volatile Instant now = start;

        void advance(Duration period) { now = now.plus(period); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now,zone); }
        @Override public Instant instant() { return now; }
    }
}
