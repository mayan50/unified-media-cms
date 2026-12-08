package com.unifiedmedia.cms.security.store;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 托管密钥 Repository（SEC-01B.2）。
 * <p>
 * 不提供按 ciphertext/nonce 搜索、不明文查重、不持久化明文 hash（Cookie/API Key 低熵，
 * 摘要索引会制造可离线猜测的查询面）、不提供任意 SQL 接口。
 */
public interface ManagedSecretRepository extends JpaRepository<ManagedSecret, UUID> {

    /** 按 ID 查询。 */
    Optional<ManagedSecret> findById(UUID id);

    /** 按 ID 悲观写锁查询（替换场景，配合 @Version 防并发丢失更新）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from ManagedSecret m where m.id = :id")
    Optional<ManagedSecret> findByIdForUpdate(UUID id);

    /** 启动校验：安全的分页读取全部记录（只读，逐批）。 */
    @Query("select m from ManagedSecret m order by m.id")
    List<ManagedSecret> findAllForValidation(org.springframework.data.domain.Pageable pageable);
}