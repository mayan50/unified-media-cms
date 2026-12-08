package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.content.*;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.graph.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.PipelineJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service @RequiredArgsConstructor
public class BookCoverRefreshService {
    @org.springframework.beans.factory.annotation.Autowired
    private BookCoverRenderer generators;
    public static class StyleUnavailableException extends IllegalStateException {
        public StyleUnavailableException(){super("原生成封面的样式记录缺失，请主动选择样式后再生成");}
    }
    public static class RefreshActiveException extends IllegalStateException {
        public RefreshActiveException(){super("此图书已有封面更新任务，等待当前任务结束");}
    }
    public static class RefreshLockedException extends IllegalStateException {
        public RefreshLockedException(){super("已保留锁定封面，自动文字更新暂停");}
    }
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetAttachmentRepository attachments;
    private final PipelineTaskRepository tasks;
    private final BookContentService content;
    private final BookVersionMetadataService metadata;
    private final BookWorkMetadataRepository workMetadata;
    private final BookContentLocation location;
    private final PipelineJobService jobs;
    private final jakarta.persistence.EntityManager entities;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final BookCoverRefreshQueue refreshQueue;
    private final CoverBackgroundService backgrounds;
    public record Input(ResolvedMetadata metadata,CoverStyleSettings options,UUID oldAttachment,long revision){}
    public record Submission(UUID jobId,UUID runId,UUID taskId){}
    public record View(UUID coverId,long rowVersion,String layout,String palette,BookCoverRefreshQueue.View refresh,UUID backgroundId,CoverStyleSettings options){}
    @Transactional(readOnly=true)
    public View viewWork(UUID assetId) {
        var owner=assets.findById(assetId).orElseThrow(()->new IllegalArgumentException("图书不存在"));
        var data=workMetadata.findById(assetId).orElse(null);if(data==null)return null;
        var image=eligible(owner,data,true);if(image==null)return null;
        return new View(image.getId(),data.getRowVersion(),image.getGeneratedCoverLayout(),image.getGeneratedCoverPalette(),refreshQueue.viewWork(assetId),image.getGeneratedCoverBackgroundId(),editorOptions(image));
    }
    public static CoverStyleSettings editorOptions(AssetAttachment image) {
        if(image.getGeneratedCoverLayout()==null||image.getGeneratedCoverPalette()==null)return null;
        return new CoverStyleSettings(CoverStyleSettings.Layout.valueOf(image.getGeneratedCoverLayout()),CoverStyleSettings.Palette.valueOf(image.getGeneratedCoverPalette()),image.getGeneratedCoverBackgroundId(),image.getGeneratedCoverRecipe()).forEditing();
    }

    private AssetAttachment eligible(Asset owner,BookMetadataAccess version,boolean manual) {
        if(version.getCoverAttachmentId()==null) return null;
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow(()->new IllegalStateException("图书封面记录缺失"));
        if(!owner.getId().equals(image.getAsset().getId())||!"COVER".equals(image.getAttachmentRole())) throw new IllegalStateException("图书封面归属无效");
        if(!Boolean.TRUE.equals(image.getGeneratedCover())) return null;
        if(!manual && (Boolean.TRUE.equals(owner.getAutomationLocked())||version.getLockedFields().contains("coverUrl"))) throw new RefreshLockedException();
        return image;
    }
    private CoverStyleSettings style(AssetAttachment image) {
        try {return new CoverStyleSettings(CoverStyleSettings.Layout.valueOf(image.getGeneratedCoverLayout()),CoverStyleSettings.Palette.valueOf(image.getGeneratedCoverPalette()),image.getGeneratedCoverBackgroundId(),image.getGeneratedCoverRecipe());}
        catch(RuntimeException invalid){throw new StyleUnavailableException();}
    }
    @Transactional
    public Input input(UUID assetId,UUID versionId,UUID expectedImage) {
        return input(assetId,versionId,expectedImage,null,false);
    }
    @Transactional
    public Input input(UUID assetId,UUID versionId,UUID expectedImage,CoverStyleSettings override,boolean manual) {
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("作品不存在"));
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId())).orElseThrow(()->new IllegalStateException("版本归属已变化"));
        var image=eligible(owner,version,manual);
        if(image==null||!expectedImage.equals(image.getId())) throw new IllegalStateException("封面选择已变化，未覆盖当前封面");
        return new Input(content.describe(assetId,versionId).metadata(),override==null?style(image):override,image.getId(),version.getRowVersion());
    }
    @Transactional
    public Input inputWork(UUID assetId,UUID expectedImage,CoverStyleSettings override,boolean manual) {
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("图书不存在"));
        var data=workMetadata.findById(assetId).orElseThrow(()->new IllegalStateException("图书资料不存在"));
        var image=eligible(owner,data,manual);
        if(image==null||!expectedImage.equals(image.getId()))throw new IllegalStateException("封面选择已变化，未覆盖当前封面");
        var fields=new LinkedHashMap<String,FieldValue>();metadata.effectiveFields(data).forEach((key,value)->fields.put(key,FieldValue.of(value,Confidence.HIGH)));
        return new Input(ResolvedMetadata.of(fields),override==null?style(image):override,image.getId(),data.getRowVersion());
    }
    @Transactional
    public Submission prepare(UUID versionId) {
        var body=versions.findById(versionId).orElse(null);
        return body==null?null:prepareWorkInternal(body.getAssetId(),null,false);
    }
    @Transactional
    public Submission prepareWork(UUID assetId) {return prepareWorkInternal(assetId,null,false);}
    /** Resource repair never refreshes a newly selected image on behalf of a stale list row. */
    @Transactional
    public Submission prepareRepair(UUID assetId,UUID versionId,UUID expectedImage) {
        var owner=assets.lockContentOwner(assetId).orElseThrow();
        BookMetadataAccess data=versionId==null?workMetadata.findById(assetId).orElseThrow():versions.findById(versionId).filter(v->owner.getId().equals(v.getAssetId())).orElseThrow();
        if(!Objects.equals(expectedImage,data.getCoverAttachmentId())) return null;
        return prepareWorkInternal(assetId,null,false);
    }
    @Transactional
    public Submission prepareManual(UUID assetId,UUID versionId,UUID expectedImage,long expectedRevision,CoverStyleSettings options) {
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        var version=versions.findById(versionId).filter(v->owner.getId().equals(v.getAssetId())).orElseThrow(()->new IllegalArgumentException("版本不属于此作品"));
        if(!Objects.equals(expectedImage,version.getCoverAttachmentId())||expectedRevision!=version.getRowVersion()) throw new IllegalStateException("版本资料或封面已变化，请刷新后重新选择");
        return prepareWorkInternal(assetId,Objects.requireNonNull(options),true);
    }
    @Transactional
    public Submission prepareManualWork(UUID assetId,UUID expectedImage,long expectedRevision,CoverStyleSettings options) {
        assets.lockContentOwner(assetId).orElseThrow(()->new IllegalArgumentException("图书不存在"));
        var data=workMetadata.findById(assetId).orElseThrow(()->new IllegalArgumentException("图书资料不存在"));
        if(expectedRevision!=data.getRowVersion() || !Objects.equals(expectedImage,data.getCoverAttachmentId()))
            throw new IllegalStateException("图书资料或封面已变化，请刷新后重新选择");
        return prepareWorkInternal(assetId,Objects.requireNonNull(options),true);
    }
    private Submission prepareWorkInternal(UUID assetId,CoverStyleSettings override,boolean manual) {
        var owner=assets.lockContentOwner(assetId).orElse(null);if(owner==null)return null;
        if(!"BOOK".equals(owner.getMediaType()))throw new IllegalArgumentException("仅图书支持生成封面更新");
        var data=workMetadata.findById(assetId).orElse(null);if(data==null)return null;entities.refresh(data);
        var image=eligible(owner,data,manual);if(image==null) return null;
        if(!manual && Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id
            WHERE t.asset_id=? AND r.job_configs_snapshot->>'product.id'='book-cover-refresh'
            AND r.status IN ('QUEUED','RUNNING','PENDING_ARBITRATION','CANCELLING')
            AND t.status NOT IN ('SUCCESS','WARN','FAILED','CANCELLED','SKIPPED'))
            """,Boolean.class,assetId))) throw new RefreshActiveException();
        var options=generators.freeze(override==null?style(image):override);
        backgrounds.require(options.backgroundId());
        var target=location.target();String marker="work-metadata/"+assetId;
        var operation=new com.unifiedmedia.cms.product.BookOperationPlan(assetId,null,null,
                new com.unifiedmedia.cms.product.BookOperationPlan.CoverRefresh(image.getId(),options,manual,
                        target.node().getId(),com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(target.node(),target.directory(),"covers/"+owner.getId()),
                        "cover-"+UUID.randomUUID()+".png"));
        var configs=Map.<String,Object>of(PipelineKeys.PRODUCT_ID,"book-cover-refresh",PipelineKeys.INPUT_MODE,PipelineKeys.INPUT_MODE_WORK_METADATA,
            PipelineKeys.PREFERRED_OUTPUT_STORAGE_NODE_ID,target.node().getId().toString(),
            PipelineKeys.PREFERRED_OUTPUT_DIRECTORY,com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(target.node(),target.directory(),"covers/"+owner.getId()));
        String title=Objects.toString(data.getTitle(),"图书");if(title.codePointCount(0,title.length())>80) title=title.substring(0,title.offsetByCodePoints(0,80));
        var job=jobs.submitBookOperation("更新生成封面 · "+title+" · "+java.time.LocalDateTime.now(),target.node().getId(),marker,configs,operation);
        var run=jobs.startRun(job.id());
        var task=tasks.saveAndFlush(PipelineTask.builder().jobId(job.id()).runId(run.getId()).assetId(owner.getId())
            .filePath(marker).status("PENDING").build());
        return new Submission(job.id(),run.getId(),task.getId());
    }
}
