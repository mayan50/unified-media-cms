package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import java.util.*;

/** Received image ownership until body registration; no URL persistence or network I/O. */
@Service @RequiredArgsConstructor
public class TaskImageStagingService {
    private final AssetAttachmentRepository attachments;
    private final AssetRepository assets;
    private final PipelineTaskRepository tasks;
    private final BookVersionAttachmentService images;
    private final ManagedResourceCleanup cleanup;
    private final JdbcTemplate jdbc;
    private final org.springframework.transaction.PlatformTransactionManager transactions;

    public void validateSchema() {
        try {jdbc.queryForList("SELECT attachment_id,task_id,input_content_hash,created_at FROM task_image_staging WHERE false");}
        catch(org.springframework.dao.DataAccessException invalid) {
            throw new IllegalStateException("任务图片归属结构不可用，请检查数据库迁移");
        }
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void accept(PipelineTask task,VfsFile file,StorageNode node) {
        if(task.getInputContentHash()==null || !task.getInputContentHash().matches("[0-9a-f]{64}"))
            throw new IllegalStateException("本次输入证据不可用，未采用封面");
        var owner=assets.lockContentOwner(task.getAssetId()).orElseThrow(()->new IllegalStateException("作品已变化"));
        if(task.getContentVersionId()!=null) {
            var existing=attachments.findByAssetIdAndAttachmentRole(owner.getId(),"COVER").stream().filter(a->
                    !Boolean.TRUE.equals(a.getGeneratedCover())&&node.getId().equals(a.getStorageNode().getId())
                    &&file.getRemotePath().equals(a.getRelativePath())&&Objects.equals(file.getContentHash(),a.getContentHash()))
                    .filter(a->jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE attachment_id=?",Long.class,a.getId())==0).findFirst();
            if(existing.isPresent()){images.selectCover(owner,task.getContentVersionId(),existing.get().getId());return;}
        }
        var image=attachments.saveAndFlush(AssetAttachment.builder().asset(owner).storageNode(node)
                .attachmentRole("COVER").fileName(file.getFileName()).relativePath(file.getRemotePath())
                .fileSize(file.getSize()).contentHash(file.getContentHash()).mimeType(file.getMimeType()).isPrimary(false).build());
        if(task.getContentVersionId()!=null) {
            images.selectCover(owner,task.getContentVersionId(),image.getId()); return;
        }
        release(task.getId());
        jdbc.update("INSERT INTO task_image_staging(attachment_id,task_id,input_content_hash) VALUES(?,?,?)",
                image.getId(),task.getId(),task.getInputContentHash());
    }

    @Transactional(readOnly=true)
    public void restore(PipelineTask task,AssetDraft draft) {
        if(task.getContentVersionId()!=null) return;
        var ids=jdbc.queryForList("SELECT attachment_id FROM task_image_staging WHERE task_id=? AND input_content_hash=?",
                UUID.class,task.getId(),task.getInputContentHash());
        if(ids.isEmpty()) return;
        var image=attachments.findById(ids.get(0)).filter(a->Objects.equals(task.getAssetId(),a.getAsset().getId()))
                .orElseThrow(()->new IllegalStateException("本次暂存封面归属已变化，未借用其他版本图片"));
        draft.setCoverUrlDirect(image.getVfsUri());
        draft.getLockedFields().add("coverUrl");
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void transfer(PipelineTask task,UUID versionId) {
        var ids=jdbc.queryForList("SELECT attachment_id FROM task_image_staging WHERE task_id=? AND input_content_hash=? FOR UPDATE",
                UUID.class,task.getId(),task.getInputContentHash());
        if(ids.isEmpty()) return;
        var image=attachments.findById(ids.get(0)).orElseThrow(()->new IllegalStateException("暂存封面记录缺失"));
        var owner=assets.lockContentOwner(task.getAssetId()).orElseThrow(()->new IllegalStateException("作品不存在"));
        if(!owner.getId().equals(image.getAsset().getId())) {
            if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM version_attachments WHERE attachment_id=?)",Boolean.class,image.getId())))
                throw new IllegalStateException("暂存封面已被其他版本使用，未转移图片归属");
            UUID prior=image.getAsset().getId();
            image.setAsset(owner);attachments.saveAndFlush(image);
            jdbc.update("""
                    UPDATE trash_files SET publication_owner_asset_id=?,publication_owner_version_id=?
                    WHERE publication_owner_asset_id=? AND storage_node_id=? AND file_path=?
                        AND expected_content_hash=? AND status IN ('STAGED','RETAINED')
                    """,owner.getId(),versionId,prior,image.getStorageNode().getId(),image.getRelativePath(),image.getContentHash());
        }
        images.selectCover(owner,versionId,image.getId());
        jdbc.update("DELETE FROM task_image_staging WHERE attachment_id=?",image.getId());
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void release(UUID taskId) {
        for(UUID id:jdbc.queryForList("SELECT attachment_id FROM task_image_staging WHERE task_id=? FOR UPDATE",UUID.class,taskId)) {
            attachments.findById(id).ifPresent(image->assets.lockContentOwner(image.getAsset().getId()));
            releaseImage(id);
        }
    }
    private void releaseImage(UUID id) {
        var image=attachments.findById(id).orElse(null);
        jdbc.update("DELETE FROM task_image_staging WHERE attachment_id=?",id);
        if(image==null) return;
        // A deliberate subsequent edition link owns the bytes; release only staging.
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM version_attachments WHERE attachment_id=?)",Boolean.class,id))) return;
        cleanup.queueAttachment(image); attachments.delete(image); attachments.flush();
    }

    /** Bounded recovery for deleted tasks, cancellation and raw SQL deletion paths. */
    public int recover() {
        int released=0;
        var ids=jdbc.queryForList("""
                SELECT s.attachment_id FROM task_image_staging s LEFT JOIN pipeline_tasks t ON t.id=s.task_id
                LEFT JOIN pipeline_runs r ON r.id=t.run_id
                WHERE t.id IS NULL OR t.status='CANCELLED' OR r.status='CANCELLED'
                    OR t.input_content_hash IS DISTINCT FROM s.input_content_hash
                ORDER BY s.attachment_id LIMIT 200
                """,UUID.class);
        for(UUID id:ids) {
            var transaction=new org.springframework.transaction.support.TransactionTemplate(transactions);
            transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            released+=Boolean.TRUE.equals(transaction.execute(status->recoverOne(id)))?1:0;
        }
        return released;
    }
    private boolean recoverOne(UUID id) {
            var ownerTasks=jdbc.queryForList("SELECT task_id FROM task_image_staging WHERE attachment_id=?",UUID.class,id);
            if(ownerTasks.isEmpty()) return false;
            UUID taskId=ownerTasks.get(0);
            if(taskId!=null) {
                var task=tasks.lockById(taskId).orElse(null);
                if(task!=null) {
                    String hash=jdbc.queryForObject("SELECT input_content_hash FROM task_image_staging WHERE attachment_id=?",String.class,id);
                    boolean cancelled="CANCELLED".equals(task.getStatus()) || task.getRunId()!=null
                            && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pipeline_runs WHERE id=? AND status='CANCELLED')",Boolean.class,task.getRunId()));
                    if(!cancelled && Objects.equals(task.getInputContentHash(),hash)) return false;
                }
            }
            var image=attachments.findById(id).orElse(null);
            if(image!=null) assets.lockContentOwner(image.getAsset().getId());
            releaseImage(id);return true;
    }
}
