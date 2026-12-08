package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.CollectionFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CollectionFileRepository extends JpaRepository<CollectionFile, UUID> {
    List<CollectionFile> findByGroupIdOrderByPositionAsc(UUID groupId);
    List<CollectionFile> findByEntryIdOrderByPositionAsc(UUID entryId);
    Optional<CollectionFile> findByAssetFileId(UUID assetFileId);
    /** 作品删除前核对该作品文件是否仍挂在别的收藏组下，避免删到共享归属。 */
    List<CollectionFile> findByAssetFileIdIn(Collection<UUID> assetFileIds);
    boolean existsByContentSha256(String contentSha256);

    /** 库内幂等判断：同一内容在别的库已登记，不构成本库跳过恢复/审计的理由。 */
    @Query("select case when count(cf) > 0 then true else false end from CollectionFile cf "
            + "where cf.contentSha256 = :sha and cf.groupId in "
            + "(select cg.id from CollectionGroup cg where cg.libraryId = :libraryId)")
    boolean existsByContentSha256AndGroupLibraryId(@Param("sha") String sha, @Param("libraryId") UUID libraryId);

    /**
     * 二轮返工 A5：位置级幂等。只有“同一存储节点＋同一绝对位置＋同一内容指纹”已被本库收藏关系
     * 引用时才允许发现阶段跳过。同字节出现在新位置时本查询返回 false，新位置必须照常登记
     * AssetFile 与收藏关系，绝不因内容去重让用户保存的另一个位置消失。
     */
    @Query("select case when count(cf) > 0 then true else false end from CollectionFile cf "
            + "join AssetFile af on af.id = cf.assetFileId "
            + "where cf.groupId in (select cg.id from CollectionGroup cg where cg.libraryId = :libraryId) "
            + "and af.storageNodeId = :nodeId and af.remotePath = :remotePath and cf.contentSha256 = :sha")
    boolean existsRegisteredLocationInLibrary(@Param("libraryId") UUID libraryId,
                                              @Param("nodeId") UUID nodeId,
                                              @Param("remotePath") String remotePath,
                                              @Param("sha") String sha);

    /**
     * 库内物理定位复用（返工 R3）：只有该 AssetFile 已被本库收藏关系引用时才复用；
     * 别的库登记过的同路径/同字节文件不能阻止本库建立自己的 AssetFile 与收藏关系。
     */
    @Query("select cf.assetFileId from CollectionFile cf where cf.groupId in "
            + "(select cg.id from CollectionGroup cg where cg.libraryId = :libraryId)")
    List<UUID> findAssetFileIdsByLibraryId(@Param("libraryId") UUID libraryId);

    long countByGroupId(UUID groupId);
}
