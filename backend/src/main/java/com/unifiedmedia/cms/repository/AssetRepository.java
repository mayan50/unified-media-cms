package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.Asset;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface AssetRepository extends JpaRepository<Asset, UUID> {
    List<Asset> findByMediaType(String mediaType);

    /** 预加载 tags 和 categories，避免 N+1 懒加载查询 */
    @EntityGraph(attributePaths = {"tags", "categories"})
    @Query("SELECT a FROM Asset a")
    List<Asset> findAllWithTagsAndCategories();

    @Query("SELECT COUNT(a) > 0 FROM Asset a JOIN a.tags t WHERE t.id = :tagId")
    boolean existsByTagId(@Param("tagId") UUID tagId);

    @Query("SELECT COUNT(a) > 0 FROM Asset a JOIN a.categories c WHERE c.id = :categoryId")
    boolean existsByCategoryId(@Param("categoryId") UUID categoryId);

    /** 查询与指定分类 ID 列表有关联的资产（排除自身） */
    @EntityGraph(attributePaths = {"tags", "categories"})
    @Query("SELECT DISTINCT a FROM Asset a JOIN a.categories c WHERE c.id IN :categoryIds AND a.id <> :excludeId")
    List<Asset> findBySharedCategories(@Param("categoryIds") List<UUID> categoryIds, @Param("excludeId") UUID excludeId);

    /** 查询与指定标签 ID 列表有关联的资产（排除自身） */
    @EntityGraph(attributePaths = {"tags", "categories"})
    @Query("SELECT DISTINCT a FROM Asset a JOIN a.tags t WHERE t.id IN :tagIds AND a.id <> :excludeId")
    List<Asset> findBySharedTags(@Param("tagIds") List<UUID> tagIds, @Param("excludeId") UUID excludeId);

    /** 按标题查找（用于重复检测，排除自身） */
    @Query("SELECT a FROM Asset a WHERE LOWER(a.title) = LOWER(:title) AND a.id <> :excludeId")
    List<Asset> findByTitleIgnoreCase(@Param("title") String title, @Param("excludeId") UUID excludeId);
}
