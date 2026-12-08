package com.unifiedmedia.cms.metadata.cache;

import io.lettuce.core.*;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.function.Function;

/** 懒连接 + 命令/连接超时 + 短冷却；不在启动时要求 Redis 存活，不记录连接异常原文或密码。 */
@Component
public class MetadataRedisConnection {
    private final String host, username, password;
    private final int port, database, timeoutMs;
    private RedisClient client;
    private volatile StatefulRedisConnection<String, String> connection;
    private volatile long retryAfter;

    public MetadataRedisConnection(String host, int port, int database, int timeoutMs) {
        this(host, port, database, timeoutMs, "", "");
    }

    @Autowired
    public MetadataRedisConnection(@Value("${cms.metadata-cache.redis-host:}") String host,
            @Value("${cms.metadata-cache.redis-port:6379}") int port,
            @Value("${cms.metadata-cache.redis-database:0}") int database,
            @Value("${cms.metadata-cache.timeout-ms:500}") int timeoutMs,
            @Value("${cms.metadata-cache.redis-username:}") String username,
            @Value("${cms.metadata-cache.redis-password:}") String password) {
        if (port < 1 || port > 65535 || database < 0 || database > 15 || timeoutMs < 50 || timeoutMs > 2000)
            throw new IllegalArgumentException("Redis 缓存连接配置不合法");
        if (!host.isEmpty() && (!host.matches("[A-Za-z0-9.:_-]{1,253}") || host.contains("@")))
            throw new IllegalArgumentException("Redis 缓存地址不合法");
        this.host = host; this.port = port; this.database = database; this.timeoutMs = timeoutMs;
        this.username = username == null ? "" : username.trim();
        this.password = password == null ? "" : password;
    }
    public boolean configured() { return !host.isBlank(); }
    private synchronized StatefulRedisConnection<String, String> connect() {
        if (!configured() || System.currentTimeMillis() < retryAfter) throw new IllegalStateException("元数据缓存暂不可用");
        if (connection != null && connection.isOpen()) return connection;
        if (client == null) {
            var builder = RedisURI.Builder.redis(host, port).withDatabase(database)
                    .withTimeout(Duration.ofMillis(timeoutMs));
            if (!password.isEmpty()) {
                if (!username.isEmpty()) builder.withAuthentication(username, password.toCharArray());
                else builder.withPassword(password.toCharArray());
            }
            var uri = builder.build();
            client = RedisClient.create(uri);
            client.setOptions(ClientOptions.builder().autoReconnect(true)
                    .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(timeoutMs)).build())
                    .timeoutOptions(TimeoutOptions.enabled(Duration.ofMillis(timeoutMs))).build());
        }
        connection = client.connect();
        return connection;
    }
    public <T> T execute(Function<RedisCommands<String, String>, T> action) {
        // 冷却拒绝不能再次延长冷却；持续查询时也必须有机会自动恢复。
        if (!configured() || System.currentTimeMillis() < retryAfter)
            throw new IllegalStateException("元数据缓存暂不可用");
        try { return action.apply(connect().sync()); }
        catch (RuntimeException e) { retryAfter = System.currentTimeMillis() + 5000; throw new IllegalStateException("元数据缓存暂不可用"); }
    }
    public String status() {
        if (!configured()) return "notConfigured";
        try { return "PONG".equals(execute(RedisCommands::ping)) ? "available" : "unavailable"; }
        catch (RuntimeException e) { return "unavailable"; }
    }
    @PreDestroy public synchronized void close() {
        if (connection != null) { connection.close(); connection = null; }
        if (client != null) { client.shutdown(); client = null; }
    }
}
