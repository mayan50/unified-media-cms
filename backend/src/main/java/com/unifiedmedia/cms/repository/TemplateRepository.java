package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.Template;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TemplateRepository extends JpaRepository<Template, UUID> {
    Optional<Template> findByName(String name);
    Optional<Template> findByIsDefaultTrue();

    /** 存量敏感配置迁移（SEC-01C.4A）：迁移事务内按主键悲观写锁加载（锁内重读最新 Graph）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Template t where t.id = :id")
    Optional<Template> findByIdForUpdate(UUID id);

    /** keyset 分页：只取 ID（不加载 graph_payload），按 ID 升序，游标为上一页最大 ID。 */
    @Query("select t.id from Template t where (:lastSeenId is null or t.id > :lastSeenId) order by t.id asc")
    List<UUID> findIdsAfter(@org.springframework.lang.Nullable UUID lastSeenId,
                            org.springframework.data.domain.Pageable pageable);
}