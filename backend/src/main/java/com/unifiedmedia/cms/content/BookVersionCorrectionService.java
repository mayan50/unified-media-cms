package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Ownership command for an explicitly corrected version, never an automatic
 * title match or a whole-work merge. Performs no file I/O or physical deletion.
 * Caller chooses the already verified target; metadata search is a separate step. */
@Service
@RequiredArgsConstructor
public class BookVersionCorrectionService {
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final JdbcTemplate jdbc;
    private final EntityManager entities;
    private final BookVersionAttachmentService versionImages;
    private final BookContentService content;
    private final BookConversionRefreshQueue conversionRefresh;
    private final BookVersionMetadataService metadata;
    private final BookWorkGroupService groups;

    public record Result(UUID assetId, UUID versionId, boolean sourceHasNoVersions, boolean sourceDeleted) {}

    @Transactional
    public Result moveToExistingWork(UUID sourceId, UUID versionId, UUID targetId, long expectedRevision) {
        if (sourceId==null || versionId==null || targetId==null || sourceId.equals(targetId) || expectedRevision<0)
            throw new IllegalArgumentException("请选择不同的目标作品及有效版本");

        // Existing execution order is Task -> Asset. Lock terminal live references
        // first, then owner rows in UUID order; recheck active work after locking.
        jdbc.queryForList("SELECT id FROM pipeline_tasks WHERE content_version_id=? ORDER BY id FOR UPDATE",UUID.class,versionId);
        groups.lockRelatedWorks(Set.of(sourceId,targetId));
        var owners=new HashMap<UUID,Asset>();
        for (UUID id:List.of(sourceId,targetId).stream().sorted().toList())
            owners.put(id,assets.lockContentOwner(id).orElseThrow(()->id.equals(sourceId)
                    ? new IllegalStateException("来源作品已变化，请刷新后重试")
                    : new IllegalArgumentException("目标作品不存在")));
        Asset source=owners.get(sourceId),target=owners.get(targetId);

        if (!"BOOK".equals(source.getMediaType()) || !"BOOK".equals(target.getMediaType()))
            throw new IllegalArgumentException("正文版本只能归入图书作品");
        metadata.ensure(target);
        var version=versions.findById(versionId).filter(v->sourceId.equals(v.getAssetId()))
                .orElseThrow(()->new IllegalStateException("版本归属已变化，请刷新后重试"));
        if (version.getRowVersion()!=expectedRevision)
            throw new IllegalStateException("版本资料已变化，请刷新后重试");
        content.requireNoActivePublication(versionId);
        Integer active=jdbc.queryForObject("""
                SELECT count(*) FROM pipeline_tasks WHERE asset_id IN (?,?)
                AND status IN ('PENDING','QUEUED','RUNNING','PENDING_ARBITRATION')
                """,Integer.class,sourceId,targetId);
        if (active!=null && active>0)
            throw new IllegalStateException("相关作品仍有未结束的处理，请结束后再纠正归属");
        Integer updating=jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE content_version_id=? AND publication_state<>'VALID'",Integer.class,versionId);
        if (updating!=null && updating>0)
            throw new IllegalStateException("该版本的文件更新尚未收敛，请恢复处理后再纠正归属");

        if (versionId.equals(source.getSelectedContentVersionId())) {
            var remaining=versions.findByAssetIdOrderByCreatedAtAsc(sourceId).stream()
                    .filter(v->!versionId.equals(v.getId())).findFirst();
            source.setSelectedContentVersionId(remaining.map(v->v.getId()).orElse(null));
            source.setContentSelectionManual(false);
        }
        if (target.getSelectedContentVersionId()==null) {
            var previous=versions.findByAssetIdOrderByCreatedAtAsc(targetId);
            target.setSelectedContentVersionId(previous.isEmpty()?versionId:previous.get(0).getId());
            target.setContentSelectionManual(false);
        }
        assets.saveAndFlush(source);assets.saveAndFlush(target);

        // A body transfer changes ownership, not either work's shared metadata or covers.
        entities.flush();
        long bodyRevision=version.getBodyRowVersion();
        versionImages.release(version);
        jdbc.update("UPDATE asset_files SET asset_id=? WHERE content_version_id=?",targetId,versionId);
        jdbc.update("UPDATE asset_source_bindings SET asset_id=? WHERE content_version_id=?",targetId,versionId);
        jdbc.update("UPDATE book_metadata_migration_evidence SET asset_id=? WHERE body_id=?",targetId,versionId);
        jdbc.update("UPDATE pipeline_tasks SET asset_id=? WHERE content_version_id=?",targetId,versionId);
        jdbc.update("""
                UPDATE trash_files SET publication_owner_asset_id=?
                WHERE publication_owner_asset_id=? AND publication_owner_version_id=?
                """,targetId,sourceId,versionId);
        int changed=jdbc.update("""
                UPDATE asset_content_versions SET asset_id=?,row_version=row_version+1,updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND asset_id=? AND row_version=?
                """,targetId,versionId,sourceId,bodyRevision);
        if (changed!=1) throw new IllegalStateException("版本归属已变化，本次未修改资料或文件");
        // Only the live Task projection follows the version. Status, attempts,
        // timestamps, Run/Graph snapshots and recorded content identity are untouched.
        entities.clear();
        boolean empty=jdbc.queryForObject("SELECT count(*)=0 FROM asset_content_versions WHERE asset_id=?",Boolean.class,sourceId);
        boolean deleted=empty && removeEmptySource(sourceId);
        conversionRefresh.request(versionId);
        return new Result(targetId,versionId,empty,deleted);
    }

    /** Owner row remains locked by this command. Never deletes physical resources
     * or history: only a work with no remaining owned outcomes can be pruned. */
    private boolean removeEmptySource(UUID sourceId) {
        Boolean occupied=jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM asset_files WHERE asset_id=?)
                    OR EXISTS(SELECT 1 FROM asset_attachments WHERE asset_id=?)
                    OR EXISTS(SELECT 1 FROM trash_files WHERE publication_owner_asset_id=? AND status IN ('STAGED','PENDING'))
                """,Boolean.class,sourceId,sourceId,sourceId);
        if (!Boolean.FALSE.equals(occupied)) return false;
        groups.beforeWorkDeletion(sourceId);
        // Historical tasks without a live version no longer link to a deleted
        // work; filenames, snapshots, attempts and Run records stay intact.
        jdbc.update("UPDATE pipeline_tasks SET asset_id=NULL WHERE asset_id=?",sourceId);
        for (String table:List.of("asset_tags","asset_categories","asset_creators","book_details",
                "external_ids","asset_characters","media_ratings","media_reviews","media_tracks"))
            jdbc.update("DELETE FROM "+table+" WHERE asset_id=?",sourceId);
        int deleted=jdbc.update("DELETE FROM assets WHERE id=?",sourceId);
        if (deleted!=1) throw new IllegalStateException("来源作品状态已变化，本次纠正未完成");
        return true;
    }
}
