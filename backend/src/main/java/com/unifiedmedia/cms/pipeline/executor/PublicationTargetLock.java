package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Shared reservation across participating publications; not a lock on external filesystem writers. */
@Service
public class PublicationTargetLock {
    private final javax.sql.DataSource sessions;

    @Autowired
    public PublicationTargetLock(DataSourceProperties properties) {
        // Session locks outlive the short publication transactions. Use an unpooled,
        // independently closed session so a lock never reserves a business-pool slot.
        var source = new DriverManagerDataSource(properties.determineUrl(),
                properties.determineUsername(), properties.determinePassword());
        source.setDriverClassName(properties.determineDriverClassName());
        this.sessions = source;
    }

    PublicationTargetLock(javax.sql.DataSource sessions) { this.sessions = sessions; }

    public void run(StorageNode target, String address, Runnable work) {
        runKey(key(target,address),work);
    }

    /** Same work/content must not race through different output names or storage nodes. */
    public void runCoverContent(java.util.UUID assetId,String hash,Runnable work) {
        if(assetId==null || hash==null || !hash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("封面内容身份不可核对");
        runKey("cover-content:"+assetId+":"+hash,work);
    }

    private void runKey(String key,Runnable work) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("文件发布需要独立提交边界");
        try (var connection = sessions.getConnection()) {
            try (var statement = connection.prepareStatement("SELECT pg_try_advisory_lock(hashtextextended(?,0))")) {
                statement.setString(1, key);
                try (var result = statement.executeQuery()) {
                    if (!result.next() || !result.getBoolean(1))
                        throw new IllegalStateException("文件目标正在发布，请稍后重试");
                }
            }
            try { work.run(); }
            finally {
                try (var statement = connection.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?,0))")) {
                    statement.setString(1, key);
                    statement.execute();
                } catch (java.sql.SQLException unavailable) {
                    // Never return a session holding our lock to the pool if release cannot be confirmed.
                    try { connection.abort(Runnable::run); } catch (java.sql.SQLException ignored) { }
                    throw new IllegalStateException("发布互斥释放未完成，请检查数据库连接");
                }
            }
        } catch (java.sql.SQLException unavailable) {
            throw new IllegalStateException("发布互斥连接不可用，请稍后重试");
        }
    }

    public static String key(StorageNode node,String address) {
        // Address-only intentionally serializes possible aliases across storage connections.
        return "file-publication:"+StoragePaths.resource(node,address);
    }
}
