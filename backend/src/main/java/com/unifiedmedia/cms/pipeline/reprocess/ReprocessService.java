package com.unifiedmedia.cms.pipeline.reprocess;

import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.graph.*;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.PipelineJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** 手动独立重新生成：真实Job/Run/Task，加载已整理版本；不调用来源、不删除旧产物。 */
@Service
@RequiredArgsConstructor
public class ReprocessService {
    private final AssetFileRepository files;
    private final AssetContentVersionRepository versions;
    private final PipelineTaskRepository tasks;
    private final PipelineJobService jobs;
    private final BookContentService content;
    private final com.unifiedmedia.cms.content.BookContentLocation resourceLocation;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.unifiedmedia.cms.content.cover.ConversionCoverInputs coverInputs;
    private final com.unifiedmedia.cms.product.BookConversionWorkflow conversionWorkflow;

    public record ReprocessResult(boolean success,String message,String producerNode,UUID jobId,UUID runId,UUID taskId) {
        static ReprocessResult fail(String message) { return new ReprocessResult(false,message,null,null,null,null); }
    }

    @Transactional
    public ReprocessResult reprocess(UUID assetId,UUID fileId) {
        var file=files.findById(fileId).orElse(null);
        if (file==null || !assetId.equals(file.getAssetId())) return ReprocessResult.fail("文件不存在或不属于该作品");
        if (!"CONVERSION".equals(file.getPublicationPurpose()) || file.getContentVersionId()==null
                || file.getMediaDetails()==null || !"CONVERTED_DOCUMENT".equals(file.getMediaDetails().get("assetRole")))
            return ReprocessResult.fail("该文件没有可重新生成的已整理版本");
        var version=versions.findById(file.getContentVersionId()).orElseThrow(()->new IllegalStateException("正文版本已删除"));
        if (!assetId.equals(version.getAssetId())) throw new IllegalStateException("产物与正文版本归属不一致");
        conversionWorkflow.requireFormat(file.getMediaFormat());
        return submitConversion(assetId,version,file,file.getMediaFormat(),null,content.loadRecovering(assetId,version.getId()));
    }

    /** 首次和再次转换共用同一执行计划；目标格式必须是已实装能力。 */
    @Transactional
    public ReprocessResult convert(UUID assetId,UUID versionId,String format) {
        return convert(assetId,versionId,format,null);
    }

    @Transactional
    public ReprocessResult convert(UUID assetId,UUID versionId,String format,
            com.unifiedmedia.cms.content.cover.CoverStyleSettings coverOverride) {
        conversionWorkflow.requireFormat(format);
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId()))
                .orElseThrow(()->new IllegalArgumentException("正文版本不存在或不属于此作品"));
        // Acquire the same owner lock as deletion and regeneration before selecting the existing target.
        var source=content.loadRecovering(assetId,versionId);
        var existing=files.findByAssetId(assetId).stream().filter(f->versionId.equals(f.getContentVersionId())
                && "CONVERSION".equals(f.getPublicationPurpose()) && format.equals(f.getMediaFormat())).toList();
        if (existing.size()>1) throw new IllegalStateException("版本转换产物不唯一，请检查文件记录");
        return submitConversion(assetId,version,existing.isEmpty() ? null : existing.get(0),format,coverOverride,source);
    }

    private ReprocessResult submitConversion(UUID assetId,com.unifiedmedia.cms.entity.AssetContentVersion version,
            com.unifiedmedia.cms.entity.AssetFile file,String format, com.unifiedmedia.cms.content.cover.CoverStyleSettings coverOverride,BookContentService.Loaded loaded) {
        // 验证正式正文，不退回原件；任务建立后，活动引用阻止版本删除。
        conversionWorkflow.requireInput(format,loaded.document().sourceFormat());
        Boolean active=jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id
                WHERE t.asset_id=? AND t.content_version_id=? AND r.job_configs_snapshot->>'product.id'='book-conversion'
                AND r.status IN ('QUEUED','RUNNING','PENDING_ARBITRATION','CANCELLING')
                AND t.status NOT IN ('SUCCESS','WARN','FAILED','CANCELLED','SKIPPED'))
                """,Boolean.class,assetId,version.getId());
        if (Boolean.TRUE.equals(active)) throw new IllegalStateException("此版本已有未结束的转换，请查看处理记录");
        var body=files.findById(version.getDocumentFileId()).orElseThrow(()->new IllegalStateException("正式正文不存在"));
        // The bound managed body has already been loaded and verified. It is not a new source file.
        String inputPath=body.getRemotePath();
        UUID targetNode;
        String directory,filename;
        if (file!=null) {
            String path=file.getRemotePath(); int slash=path.lastIndexOf('/');
            directory=slash<=0 ? "/" : path.substring(0,slash);
            filename=slash<0 ? path : path.substring(slash+1);
            targetNode=file.getStorageNodeId();
        } else {
            var target=resourceLocation.target();
            targetNode=target.node().getId();
            directory=com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(target.node(),target.directory(),
                    "conversions/"+assetId+"/"+version.getId());
            filename="book."+format.toLowerCase(java.util.Locale.ROOT);
        }
        VfsSaveCommand.validateTargetRelativePath(filename);
        var conversion=conversionWorkflow.freeze(format,loaded.document().sourceFormat(),coverInputs.snapshot(coverOverride),targetNode,directory,filename);
        var operation=new com.unifiedmedia.cms.product.BookOperationPlan(assetId,version.getId(),conversion,null);
        Object rawTitle=loaded.metadata().fields().containsKey("title") ? loaded.metadata().fields().get("title").value() : version.getLogicalName();
        String title=rawTitle instanceof String text ? text : version.getLogicalName();
        if (title.codePointCount(0,title.length())>80) title=title.substring(0,title.offsetByCodePoints(0,80));
        var job=jobs.submitBookOperation("转换 "+format+" · "+title+" · "+java.time.LocalDateTime.now(),body.getStorageNodeId(),inputPath,
                Map.of(PipelineKeys.PRODUCT_ID,"book-conversion",PipelineKeys.PRODUCT_OPTIONS,Map.of("format",format),
                        PipelineKeys.INPUT_MODE,PipelineKeys.INPUT_MODE_MANAGED_CONTENT,
                        PipelineKeys.PREFERRED_OUTPUT_STORAGE_NODE_ID,targetNode.toString(),
                        PipelineKeys.PREFERRED_OUTPUT_DIRECTORY,directory),operation);
        var run=jobs.startRun(job.id());
        var task=tasks.saveAndFlush(PipelineTask.builder().jobId(job.id()).runId(run.getId()).assetId(assetId)
                .filePath(inputPath).contentVersionId(version.getId())
                .contentVersionSnapshot(Map.of("versionId",version.getId().toString(),"documentHash",version.getContentHash()))
                .status("PENDING").build());
        return new ReprocessResult(true,"转换已提交", conversion.pluginId(),job.id(),run.getId(),task.getId());
    }
}
