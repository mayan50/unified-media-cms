package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.entity.StorageNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Actual PG session locks, read-only callbacks; no application database is modified. */
class PublicationTargetLockTest {
    private final String url = System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    private final String user = System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    private final String password = System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    private final StorageNode node = StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();

    @Test void independentTargetsDoNotReserveBusinessPoolConnections() throws Exception {
        var config = new HikariConfig();
        config.setJdbcUrl(url); config.setUsername(user); config.setPassword(password);
        config.setMaximumPoolSize(2); config.setMinimumIdle(2); config.setConnectionTimeout(1000);
        try (var pool = new HikariDataSource(config)) {
            var lock = new PublicationTargetLock(new DriverManagerDataSource(url, user, password));
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(pool));
            var jdbc = new JdbcTemplate(pool);
            var entered = new CountDownLatch(2);
            var workers = Executors.newFixedThreadPool(2);
            try {
                var first = workers.submit(() -> lock.run(node, "/tmp/lock-test-"+UUID.randomUUID(), () -> {
                    entered.countDown(); await(entered);
                    Integer value=transaction.execute(s -> jdbc.queryForObject("SELECT 1", Integer.class));
                    assertThat(value).isEqualTo(1);
                }));
                var second = workers.submit(() -> lock.run(node, "/tmp/lock-test-"+UUID.randomUUID(), () -> {
                    entered.countDown(); await(entered);
                    Integer value=transaction.execute(s -> jdbc.queryForObject("SELECT 1", Integer.class));
                    assertThat(value).isEqualTo(1);
                }));
                first.get(10, TimeUnit.SECONDS); second.get(10, TimeUnit.SECONDS);
            } finally { workers.shutdownNow(); assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue(); }
        }
    }

    @Test void sameTargetIsRejectedAndFailureReleasesItsSession() throws Exception {
        var lock = new PublicationTargetLock(new DriverManagerDataSource(url, user, password));
        String target = "/tmp/lock-test-"+UUID.randomUUID();
        assertThatThrownBy(() -> lock.run(node, target, () -> {
            assertThatThrownBy(() -> lock.run(node, target, () -> fail("same target executed")))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("正在发布");
            throw new IllegalArgumentException("fixture callback failed");
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("fixture callback failed");
        lock.run(node, target, () -> {});
    }

    private static void await(CountDownLatch latch) {
        try { if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("publication rendezvous timed out"); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
}
