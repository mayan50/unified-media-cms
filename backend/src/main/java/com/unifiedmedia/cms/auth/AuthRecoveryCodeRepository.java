package com.unifiedmedia.cms.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AuthRecoveryCodeRepository extends JpaRepository<AuthRecoveryCode, UUID> {
    List<AuthRecoveryCode> findByUserIdAndUsedAtIsNull(UUID userId);
    long countByUserIdAndUsedAtIsNull(UUID userId);
    void deleteByUserId(UUID userId);

    /** 原子标记单个备用恢复码已消费，杜绝并发双消费。 */
    @Modifying
    @Query("UPDATE AuthRecoveryCode c SET c.usedAt = :now WHERE c.id = :id AND c.usedAt IS NULL")
    int claimUnusedCode(@Param("id") UUID id, @Param("now") Instant now);
}
