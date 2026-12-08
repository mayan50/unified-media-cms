package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.CollectionGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CollectionGroupRepository extends JpaRepository<CollectionGroup, UUID> {

    Optional<CollectionGroup> findByLibraryIdAndGroupKey(UUID libraryId, String groupKey);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM CollectionGroup g WHERE g.id=:id")
    Optional<CollectionGroup> lockForMetadata(@Param("id") UUID id);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM CollectionGroup g WHERE g.libraryId=:libraryId AND g.groupKey=:key")
    Optional<CollectionGroup> lockByLibraryAndKey(@Param("libraryId") UUID libraryId,@Param("key") String key);

    Optional<CollectionGroup> findFirstByLibraryIdAndWorkKeyOrderByCreatedAtAsc(UUID libraryId, String workKey);

    List<CollectionGroup> findByLibraryIdOrderByTitleAscCreatedAtAsc(UUID libraryId);

    List<CollectionGroup> findByAssetId(UUID assetId);

    @Query("SELECT DISTINCT g FROM CollectionGroup g WHERE g.libraryId IN :libraryIds ORDER BY g.title ASC, g.createdAt ASC")
    List<CollectionGroup> browse(@Param("libraryIds") List<UUID> libraryIds);

    @Query("SELECT DISTINCT g FROM CollectionGroup g, Asset a WHERE g.assetId = a.id "
            + "AND g.libraryId IN :libraryIds AND (:type IS NULL OR a.mediaType = :type) "
            + "ORDER BY g.title ASC, g.createdAt ASC")
    List<CollectionGroup> browseByType(@Param("libraryIds") List<UUID> libraryIds, @Param("type") String type);

    @Query("SELECT COUNT(g) FROM CollectionGroup g WHERE g.syncState = 'PENDING_SYNC'")
    long countPendingSync();

    /** 删除资源库前的安全护栏：库内仍有版本组则拒绝删除。 */
    long countByLibraryId(UUID libraryId);

    /** 资源库管理卡片统计：一次查询汇总各库的作品数与按媒体类型分布。 */
    @Query("SELECT g.libraryId, COALESCE(a.mediaType, 'BOOK'), COUNT(g) "
            + "FROM CollectionGroup g LEFT JOIN Asset a ON g.assetId = a.id "
            + "WHERE g.libraryId IN :libraryIds "
            + "GROUP BY g.libraryId, COALESCE(a.mediaType, 'BOOK')")
    List<Object[]> countByLibraryAndMediaType(@Param("libraryIds") List<UUID> libraryIds);

    @Query("SELECT g FROM CollectionGroup g WHERE g.libraryId = :libraryId AND g.syncState = 'PENDING_SYNC'")
    List<CollectionGroup> findPendingSync(@Param("libraryId") UUID libraryId);
}
