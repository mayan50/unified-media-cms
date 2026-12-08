package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Covers belong to the work. Other image membership may follow a body; bytes are immutable. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class BookVersionAttachmentService {
    public static class AutomaticImageLockedException extends IllegalStateException {
        public AutomaticImageLockedException() { super("已保留人工图片选择，自动图片变更已跳过"); }
    }
    private final AssetContentVersionRepository versions;
    private final AssetAttachmentRepository attachments;
    private final AssetRepository assets;
    private final JdbcTemplate jdbc;
    private final ManagedResourceCleanup cleanup;
    private final BookConversionRefreshQueue conversionRefresh;
    private final BookWorkMetadataRepository metadataRows;
    private final BookVersionMetadataService metadata;
    private final com.unifiedmedia.cms.service.AssetAttachmentService projection;

    public AssetContentVersion require(Asset owner,UUID versionId) {
        return versions.findById(versionId).filter(v->owner.getId().equals(v.getAssetId()))
                .orElseThrow(()->new IllegalStateException("图片版本不存在或归属已变化"));
    }

    public List<AssetAttachment> list(Asset owner,UUID versionId) {
        if(versionId==null) {
            var staged=new HashSet<>(jdbc.queryForList("SELECT s.attachment_id FROM task_image_staging s JOIN asset_attachments a ON a.id=s.attachment_id WHERE a.asset_id=?",UUID.class,owner.getId()));
            return attachments.findByAssetId(owner.getId()).stream().filter(a->!staged.contains(a.getId())).toList();
        }
        require(owner,versionId);
        var membership=new HashSet<>(jdbc.queryForList("SELECT attachment_id FROM version_attachments WHERE version_id=?",UUID.class,versionId));
        var staged=new HashSet<>(jdbc.queryForList("SELECT s.attachment_id FROM task_image_staging s JOIN asset_attachments a ON a.id=s.attachment_id WHERE a.asset_id=?",UUID.class,owner.getId()));
        return attachments.findByAssetId(owner.getId()).stream()
                .filter(a->!staged.contains(a.getId()) && ("COVER".equals(a.getAttachmentRole()) || membership.contains(a.getId())))
                .sorted(Comparator.comparing(AssetAttachment::getId)).toList();
    }

    public void initialize(Asset owner,AssetContentVersion version,boolean first) {
        if(!first) return;
        var staged=new HashSet<>(jdbc.queryForList("SELECT s.attachment_id FROM task_image_staging s JOIN asset_attachments a ON a.id=s.attachment_id WHERE a.asset_id=?",UUID.class,owner.getId()));
        for(var attachment:attachments.findByAssetId(owner.getId()).stream()
                .filter(a->!staged.contains(a.getId()))
                .sorted(Comparator.comparing((AssetAttachment a)->!Boolean.TRUE.equals(a.getIsPrimary()))
                        .thenComparing(AssetAttachment::getId)).toList()) link(owner,version.getId(),attachment,false);
    }

    public void link(Asset owner,UUID versionId,AssetAttachment attachment,boolean automatic) {
        var version=require(owner,versionId);
        if(automatic) assertAutomaticAllowed(owner,versionId,attachment.getAttachmentRole());
        if(!owner.getId().equals(attachment.getAsset().getId())) throw new IllegalStateException("版本图片归属无效");
        boolean first=list(owner,versionId).stream().noneMatch(a->attachment.getAttachmentRole().equals(a.getAttachmentRole()));
        jdbc.update("INSERT INTO version_attachments(version_id,attachment_id,asset_id,is_primary) VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                versionId,attachment.getId(),owner.getId(),first);
        if("COVER".equals(attachment.getAttachmentRole()) && (version.getCoverAttachmentId()==null || automatic)
                && !attachment.getId().equals(version.getCoverAttachmentId())) {
            version.setCoverAttachmentId(attachment.getId());versions.saveAndFlush(version);
            refreshWork(owner);
        }
    }

    public boolean isPrimary(AssetContentVersion version,AssetAttachment attachment) {
        if("COVER".equals(attachment.getAttachmentRole())) return attachment.getId().equals(version.getCoverAttachmentId());
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT is_primary FROM version_attachments WHERE version_id=? AND attachment_id=?",
                Boolean.class,version.getId(),attachment.getId()));
    }

    public boolean isPrimary(Asset owner,AssetContentVersion version,AssetAttachment attachment) {
        if("COVER".equals(attachment.getAttachmentRole())) {
            var data=metadata.data(owner,version);
            if(data!=null)return attachment.getId().equals(data.getCoverAttachmentId());
        }
        return version==null?Boolean.TRUE.equals(attachment.getIsPrimary()):isPrimary(version,attachment);
    }

    public void selectCover(Asset owner,UUID versionId,UUID attachmentId) {
        BookMetadataAccess version=versionId==null?metadata.ensure(owner):require(owner,versionId);
        boolean changed=!Objects.equals(version.getCoverAttachmentId(),attachmentId);
        if(attachmentId!=null) {
            var image=attachments.findById(attachmentId).filter(a->owner.getId().equals(a.getAsset().getId()) && "COVER".equals(a.getAttachmentRole()))
                    .orElseThrow(()->new IllegalArgumentException("封面不存在或不属于此作品的封面图片"));
            if(versionId!=null) link(owner,versionId,image,false);
        }
        version.setCoverAttachmentId(attachmentId);
        version.getLockedFields().add("coverUrl");
        metadataRows.saveAndFlush(version instanceof AssetContentVersion body?body.getMetadata():(BookWorkMetadata)version);
        if(changed) refreshWork(owner);
    }

    public void setPrimary(Asset owner,UUID versionId,AssetAttachment attachment) {
        if("COVER".equals(attachment.getAttachmentRole())) {selectCover(owner,versionId,attachment.getId());return;}
        var version=require(owner,versionId);
        boolean changed=!attachment.getId().equals(version.getCoverAttachmentId());
        if(list(owner,versionId).stream().noneMatch(a->a.getId().equals(attachment.getId())))
            throw new IllegalArgumentException("图片不属于当前选用版本");
        if("COVER".equals(attachment.getAttachmentRole())) {
            version.setCoverAttachmentId(attachment.getId());version.getLockedFields().add("coverUrl");
        }
        else {
            jdbc.update("UPDATE version_attachments va SET is_primary=false FROM asset_attachments a WHERE va.attachment_id=a.id AND va.version_id=? AND a.attachment_role=?",
                    versionId,attachment.getAttachmentRole());
            jdbc.update("UPDATE version_attachments SET is_primary=true WHERE version_id=? AND attachment_id=?",versionId,attachment.getId());
        }
        versions.save(version);
        if(changed && "COVER".equals(attachment.getAttachmentRole())) refreshWork(owner);
    }
    public void assertAutomaticAllowed(Asset owner,UUID versionId,String role) {
        var version=require(owner,versionId);
        if(Boolean.TRUE.equals(owner.getAutomationLocked()) || "COVER".equals(role)&&version.getLockedFields().contains("coverUrl"))
            throw new AutomaticImageLockedException();
    }

    /** Removing a cover is a work operation; removing another image only unlinks this body. */
    public void remove(Asset owner,UUID versionId,AssetAttachment attachment) {
        BookMetadataAccess version=versionId==null?metadata.ensure(owner):require(owner,versionId);
        boolean cover="COVER".equals(attachment.getAttachmentRole());
        if(list(owner,versionId).stream().noneMatch(a->a.getId().equals(attachment.getId())))
            throw new IllegalArgumentException("图片不属于当前选用版本");
        if(cover) jdbc.update("DELETE FROM version_attachments WHERE attachment_id=?",attachment.getId());
        else jdbc.update("DELETE FROM version_attachments WHERE version_id=? AND attachment_id=?",versionId,attachment.getId());
        if(attachment.getId().equals(version.getCoverAttachmentId())) {
            version.setCoverAttachmentId(list(owner,versionId).stream().filter(a->"COVER".equals(a.getAttachmentRole()))
                    .filter(a->!attachment.getId().equals(a.getId()))
                    .findFirst().map(AssetAttachment::getId).orElse(null));
            version.getLockedFields().add("coverUrl");
            metadataRows.saveAndFlush(version instanceof AssetContentVersion body?body.getMetadata():(BookWorkMetadata)version);
            refreshWork(owner);
        }
        deleteUnreferenced(attachment);
    }

    /** Explicit style editing is human work, but never mutates shared attachment bytes. */
    public void replaceGeneratedManually(Asset owner,UUID versionId,AssetAttachment old,AssetAttachment replacement) {
        var version=require(owner,versionId);
        if(!Boolean.TRUE.equals(old.getGeneratedCover())||!old.getId().equals(version.getCoverAttachmentId())) throw new IllegalStateException("当前封面不是原生成图");
        link(owner,versionId,replacement,false);
        version.setCoverAttachmentId(replacement.getId());versions.saveAndFlush(version);
        refreshWork(owner);
        remove(owner,versionId,old);
    }

    /** Shared cover refresh never needs a body, nor follows a body's later owner. */
    public void replaceGeneratedWork(Asset owner,AssetAttachment replacement,
                                    com.unifiedmedia.cms.content.cover.GeneratedCoverPublication proof) {
        var data=metadata.ensure(owner);
        if(!owner.getId().equals(proof.workId()) || !Objects.equals(data.getCoverAttachmentId(),proof.replacesAttachmentId())
                || proof.expectedWorkRevision()==null || proof.expectedWorkRevision()!=data.getRowVersion())
            throw new IllegalStateException("图书资料或封面已变化，未覆盖当前封面");
        if(!proof.manualStyleChange() && (Boolean.TRUE.equals(owner.getAutomationLocked())||data.getLockedFields().contains("coverUrl")))
            throw new AutomaticImageLockedException();
        var old=attachments.findById(proof.replacesAttachmentId()).filter(a->owner.getId().equals(a.getAsset().getId())
                && "COVER".equals(a.getAttachmentRole())&&Boolean.TRUE.equals(a.getGeneratedCover()))
                .orElseThrow(()->new IllegalStateException("原生成封面不可替换"));
        data.setCoverAttachmentId(replacement.getId());metadataRows.saveAndFlush(data);
        refreshWork(owner);remove(owner,null,old);
    }

    public void release(AssetContentVersion version) {
        var owner=assets.findById(version.getAssetId()).orElseThrow();
        var images=list(owner,version.getId());
        jdbc.update("DELETE FROM version_attachments WHERE version_id=?",version.getId());
        // Bibliographic covers survive a body deletion or transfer, including when no bodies remain.
        images.stream().filter(a->!"COVER".equals(a.getAttachmentRole())).forEach(this::deleteUnreferenced);
    }

    private void deleteUnreferenced(AssetAttachment attachment) {
        Long count=jdbc.queryForObject("SELECT (SELECT count(*) FROM version_attachments WHERE attachment_id=?) + (SELECT count(*) FROM book_work_metadata WHERE cover_attachment_id=?)",
                Long.class,attachment.getId(),attachment.getId());
        if(count!=null && count==0) {
            cleanup.queueAttachment(attachment);attachments.delete(attachment);attachments.flush();
        }
    }

    /** Metadata mutation is copy-on-write when the record is shared, bytes remain reference protected. */
    public AssetAttachment updateLanguage(Asset owner,UUID versionId,AssetAttachment attachment,String language) {
        var version=require(owner,versionId);
        if(list(owner,versionId).stream().noneMatch(a->a.getId().equals(attachment.getId())))
            throw new IllegalArgumentException("图片不属于当前选用版本");
        Long references=jdbc.queryForObject("SELECT count(*) FROM version_attachments WHERE attachment_id=?",Long.class,attachment.getId());
        if(!"COVER".equals(attachment.getAttachmentRole()) && references!=null && references>1) {
            var copy=new AssetAttachment();org.springframework.beans.BeanUtils.copyProperties(attachment,copy);
            copy.setId(null);copy.setLanguage(language);copy=attachments.saveAndFlush(copy);
            boolean primary=isPrimary(version,attachment);
            jdbc.update("DELETE FROM version_attachments WHERE version_id=? AND attachment_id=?",versionId,attachment.getId());
            link(owner,versionId,copy,false);
            if(primary) setPrimary(owner,versionId,copy);
            return copy;
        }
        attachment.setLanguage(language);return attachments.save(attachment);
    }

    private void refreshWork(Asset owner) {
        projection.syncRoleFieldInTransaction(owner.getId(),"COVER");
        versions.findByAssetIdOrderByCreatedAtAsc(owner.getId()).forEach(body->conversionRefresh.request(body.getId()));
    }
}
