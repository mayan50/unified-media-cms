package com.unifiedmedia.cms.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionRepository extends JpaRepository<AuthSession, UUID> {
    Optional<AuthSession> findByTokenHash(String tokenHash);

    boolean existsByIdAndRevokedAtIsNullAndExpiresAtAfter(UUID id, Instant now);

    @Query("SELECT s.expiresAt FROM AuthSession s WHERE s.id = :id AND s.revokedAt IS NULL AND s.expiresAt > :now")
    Optional<Instant> findActiveExpiration(@Param("id") UUID id, @Param("now") Instant now);

    List<AuthSession> findByUserIdAndRevokedAtIsNullAndExpiresAtAfterOrderByLastSeenAtDesc(UUID userId, Instant now);

    /** 条件刷新活跃会话，避免并发续期把其他线程刚写入的 revokedAt 覆盖回 NULL。 */
    @Modifying
    @Query("UPDATE AuthSession s SET s.lastSeenAt = :now, s.expiresAt = :expiresAt "
            + "WHERE s.id = :id AND s.revokedAt IS NULL AND s.expiresAt > :now")
    int touchIfActive(@Param("id") UUID id, @Param("now") Instant now, @Param("expiresAt") Instant expiresAt);

    @Modifying
    @Query("UPDATE AuthSession s SET s.revokedAt = :now WHERE s.userId = :userId AND s.revokedAt IS NULL AND s.id <> :keepId")
    int revokeOtherSessionsForUser(@Param("userId") UUID userId, @Param("keepId") UUID keepId, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE AuthSession s SET s.revokedAt = :now WHERE s.userId = :userId AND s.revokedAt IS NULL")
    int revokeAllSessionsForUser(@Param("userId") UUID userId, @Param("now") Instant now);
}
