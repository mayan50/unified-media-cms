package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.Asset;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface AssetRepository extends JpaRepository<Asset, UUID> {
    @org.springframework.data.jpa.repository.Query("SELECT a.mediaType FROM Asset a WHERE a.id=:id")
    java.util.Optional<String> findMediaTypeById(@org.springframework.data.repository.query.Param("id") UUID id);
    /** Working placeholders remain reachable through processing records, not library results. */
    @Query(value=LibraryAssetScope.IDS,nativeQuery=true)
    List<UUID> findLibraryAssetIds();
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Asset a WHERE a.id = :id")
    java.util.Optional<Asset> lockContentOwner(@Param("id") UUID id);
    List<Asset> findByMediaType(String mediaType);

    /** 预加载 tags 和 categories，避免 N+1 懒加载查询 */
    @EntityGraph(attributePaths = {"tags", "categories"})
    @Query("SELECT a FROM Asset a")
    List<Asset> findAllWithTagsAndCategories();

    @Query(value="SELECT EXISTS(SELECT 1 FROM asset_tags WHERE tag_id=:tagId) OR EXISTS(SELECT 1 FROM book_work_tags WHERE tag_id=:tagId)",nativeQuery=true)
    boolean existsByTagId(@Param("tagId") UUID tagId);

    @Query(value="SELECT EXISTS(SELECT 1 FROM asset_categories WHERE category_id=:categoryId) OR EXISTS(SELECT 1 FROM book_work_categories WHERE category_id=:categoryId)",nativeQuery=true)
    boolean existsByCategoryId(@Param("categoryId") UUID categoryId);

    /** 查询与指定分类 ID 列表有关联的资产（排除自身） */
    @Query(value="""
            SELECT a.* FROM assets a WHERE a.id<>:excludeId AND (
                a.selected_content_version_id IS NULL AND EXISTS(SELECT 1 FROM asset_categories c WHERE c.asset_id=a.id AND c.category_id IN (:categoryIds))
                OR EXISTS(SELECT 1 FROM book_work_categories c WHERE c.asset_id=a.id AND c.category_id IN (:categoryIds)))
            """,nativeQuery=true)
    List<Asset> findBySharedCategories(@Param("categoryIds") List<UUID> categoryIds, @Param("excludeId") UUID excludeId);

    /** 查询与指定标签 ID 列表有关联的资产（排除自身） */
    @Query(value="""
            SELECT a.* FROM assets a WHERE a.id<>:excludeId AND (
                a.selected_content_version_id IS NULL AND EXISTS(SELECT 1 FROM asset_tags t WHERE t.asset_id=a.id AND t.tag_id IN (:tagIds))
                OR EXISTS(SELECT 1 FROM book_work_tags t WHERE t.asset_id=a.id AND t.tag_id IN (:tagIds)))
            """,nativeQuery=true)
    List<Asset> findBySharedTags(@Param("tagIds") List<UUID> tagIds, @Param("excludeId") UUID excludeId);

    /** 按标题查找（用于重复检测，排除自身） */
    @Query(value="""
            SELECT a.* FROM assets a LEFT JOIN asset_content_versions v
                ON v.id=a.selected_content_version_id AND v.asset_id=a.id LEFT JOIN book_work_metadata m ON m.asset_id=a.id
            WHERE a.id<>:excludeId AND (NOT a.title_provisional OR v.id IS NOT NULL
                OR EXISTS(SELECT 1 FROM asset_files f WHERE f.asset_id=a.id)
                OR EXISTS(SELECT 1 FROM asset_attachments p WHERE p.asset_id=a.id
                    AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=p.id)))
            AND lower(COALESCE(m.title,a.title))=lower(:title)
            """,nativeQuery=true)
    List<Asset> findByTitleIgnoreCase(@Param("title") String title, @Param("excludeId") UUID excludeId);

    @Query(value="""
            SELECT a.* FROM assets a LEFT JOIN asset_content_versions v
                ON v.id=a.selected_content_version_id AND v.asset_id=a.id LEFT JOIN book_work_metadata m ON m.asset_id=a.id
            WHERE a.id<>:excludeId AND (
                m.asset_id IS NULL AND EXISTS(SELECT 1 FROM external_ids e
                    WHERE e.asset_id=a.id AND e.source=:source AND e.identifier=:identifier)
                OR m.asset_id IS NOT NULL AND (
                    lower(:source) IN ('isbn','isbn10','isbn13') AND m.isbn=:identifier
                    OR EXISTS(SELECT 1 FROM jsonb_array_elements(m.external_identifiers) e
                        WHERE e->>'source'=:source AND e->>'identifier'=:identifier)))
            """,nativeQuery=true)
    List<Asset> findByVersionIdentifier(@Param("source") String source,@Param("identifier") String identifier,@Param("excludeId") UUID excludeId);
}
