package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason;
import com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration;
import org.jsoup.Connection;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.locks.ReentrantLock;

/** One outbound slot per plugin runtime. Cached lookups never enter the gate. */
final class DoubanRequestGate {
    static final DoubanRequestGate SHARED = new DoubanRequestGate(Clock.systemUTC());
    static final String CONFIG_KEY = "accessCooldownMinutes";
    static final String DEFAULT_MINUTES = "120";
    private final ReentrantLock requestLock = new ReentrantLock();
    private final Clock clock;
    private Instant resumeAt = Instant.MIN;

    DoubanRequestGate(Clock clock) {
        this.clock = clock;
    }

    static String minutes(PluginCallConfiguration configuration) {
        return (String) configuration.values().getOrDefault(CONFIG_KEY, DEFAULT_MINUTES);
    }

    @FunctionalInterface
    interface Request<T> {
        T run() throws IOException;
    }

    <T> T call(String minutes, Request<T> request) throws IOException {
        try {
            requestLock.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MetadataSourceException(Reason.INTERRUPTED);
        }
        try {
            if (clock.instant().isBefore(resumeAt)) throw new MetadataSourceException(Reason.COOLDOWN);
            try {
                return request.run();
            } catch (MetadataSourceException failure) {
                if (failure.getReason() != Reason.COOLDOWN) throw failure;
                Duration wait = failure.retryAfter();
                if (wait.isZero() || wait.isNegative()) wait = Duration.ofMinutes(Long.parseLong(minutes));
                Instant now = clock.instant();
                resumeAt = wait.compareTo(Duration.between(now, Instant.MAX)) >= 0 ? Instant.MAX : now.plus(wait);
                throw failure;
            }
        } finally {
            requestLock.unlock();
        }
    }

    static void checkResponse(Connection.Response response, String finalLocation) throws IOException {
        if (response.statusCode() == 429) {
            throw new MetadataSourceException(Reason.COOLDOWN, retryAfter(response.header("Retry-After"), Instant.now()));
        }
        try {
            MetadataSourceAccessGuard.check(response.body(), finalLocation);
        } catch (MetadataSourceException failure) {
            if (failure.getReason() != Reason.ACCESS_DENIED) throw failure;
            if ("sec.douban.com".equalsIgnoreCase(URI.create(finalLocation).getHost())
                    || !response.parse().title().matches("(?i)403 forbidden|access denied")) {
                throw new MetadataSourceException(Reason.COOLDOWN);
            }
            throw failure;
        }
    }

    static Duration retryAfter(String header, Instant now) {
        if (header == null || header.isBlank()) return Duration.ZERO;
        String value = header.strip();
        try {
            // The protocol accepts both whole seconds and an HTTP date.
            if (value.matches("[0-9]+")) return Duration.ofSeconds(Long.parseLong(value));
            Duration duration = Duration.between(now, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            return duration.isNegative() ? Duration.ZERO : duration;
        } catch (NumberFormatException | DateTimeParseException invalid) {
            return Duration.ZERO;
        }
    }
}
