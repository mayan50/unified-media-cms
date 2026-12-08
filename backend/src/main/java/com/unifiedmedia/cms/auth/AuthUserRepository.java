package com.unifiedmedia.cms.auth;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthUserRepository extends JpaRepository<AuthUser, UUID> {
    Optional<AuthUser> findByUsernameLower(String usernameLower);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM AuthUser u WHERE u.id = :userId")
    Optional<AuthUser> findForUpdate(@Param("userId") UUID userId);

    long countByTotpSecretEncryptedIsNotNull();

    /** 原子推进 TOTP 时间步长，杜绝同一 30 秒窗口内并发重放双消费。 */
    @Modifying
    @Query("UPDATE AuthUser u SET u.totpLastStep = :step, u.updatedAt = :now "
            + "WHERE u.id = :userId AND u.totpEnabled = true AND (u.totpLastStep IS NULL OR u.totpLastStep < :step)")
    int claimTotpStep(@Param("userId") UUID userId, @Param("step") long step, @Param("now") Instant now);
}
