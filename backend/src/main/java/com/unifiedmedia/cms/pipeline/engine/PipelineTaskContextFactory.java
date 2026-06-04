package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.util.*;

/**
 * 上下文工厂 — 负责查询数据库实体，通过 Mapper 转为纯净 Draft，组装 PipelineTaskContext。
 * <p>
 * 对象拷贝职责委托给 {@link AssetDraftMapper} 和 {@link MediaDetailDraftMapper}，
 * 此处只做"查库取数 + 组装"，不手写 setter。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineTaskContextFactory {

    private final AssetRepository assetRepository;
    private final AssetCreatorRepository assetCreatorRepository;
    private final CreatorRepository creatorRepository;
    private final BookDetailRepository bookDetailRepository;
    private final PipelineTaskRepository taskRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper mediaDetailDraftMapper;

    @Transactional
    public PipelineTaskContext buildContext(UUID jobId, VfsFile file, Map<String, Object> globalConfigs) {
        Asset asset = findOrCreateAsset(jobId, file);
        PipelineTaskContext ctx = new PipelineTaskContext(UUID.randomUUID(), asset.getId());
        ctx.setTargetFile(file);

        // Draft 由 Mapper 生成，避免手动 setter
        ctx.setAssetDraft(assetDraftMapper.createDraftFromEntity(asset));
        bookDetailRepository.findByAssetId(asset.getId()).ifPresent(bd ->
                ctx.setDetailDraft(mediaDetailDraftMapper.createDraftFromEntity(bd)));

        globalConfigs.forEach(ctx::setPipelineData);

        // 已有作者
        List<AssetCreator> acs = assetCreatorRepository.findByAssetId(asset.getId());
        if (!acs.isEmpty()) {
            List<String> authorNames = acs.stream()
                    .filter(ac -> "作者".equals(ac.getRole()))
                    .map(ac -> creatorRepository.findById(ac.getCreatorId()).map(Creator::getName).orElse(null))
                    .filter(Objects::nonNull).toList();
        }
        return ctx;
    }

    /**
     * 为 resume 场景重建上下文 — 从 Task + Asset + BookDetail 恢复，
     * 标记 dataSource=MANUAL，设置 globalConfigs（outputPath 等）。
     */
    @Transactional
    public PipelineTaskContext buildContextForResume(PipelineTask task, PipelineJob job) {
        UUID assetId = task.getAssetId();
        if (assetId == null) {
            log.error("[PipelineTaskContextFactory] PipelineTask {} has no assetId, cannot resume", task.getId());
            return null;
        }

        Asset asset = assetRepository.findById(assetId).orElse(null);
        if (asset == null) {
            log.error("[PipelineTaskContextFactory] Asset {} not found, cannot resume", assetId);
            return null;
        }

        // Use the original task ID for logging continuity
        PipelineTaskContext ctx = new PipelineTaskContext(task.getId(), assetId);

        // Reconstruct VfsFile from Task.filePath (local file scenario)
        VfsFile vfsFile = VfsFile.builder()
                .remotePath(task.getFilePath())
                .localPath(task.getFilePath())
                .fileName(task.getFilePath() != null ? Path.of(task.getFilePath()).getFileName().toString() : "unknown")
                .format(MediaFormat.fromExtension(task.getFilePath()))
                .storageNodeId(job.getInputStorageNodeId())
                .build();
        ctx.setTargetFile(vfsFile);

        // Build drafts from current entity state
        AssetDraft draft = assetDraftMapper.createDraftFromEntity(asset);
        draft.setDataSource(AssetDraft.DataSource.MANUAL);  // Mark manual override
        ctx.setAssetDraft(draft);

        bookDetailRepository.findByAssetId(assetId).ifPresent(bd ->
                ctx.setDetailDraft(mediaDetailDraftMapper.createDraftFromEntity(bd)));

        // Set global configs (outputPath etc.)
        if (job.getOutputPathText() != null) {
            ctx.setPipelineData(PipelineKeys.TARGET_PATH, Map.of(
                    "storage_node_id", job.getOutputStorageNodeId() != null ? job.getOutputStorageNodeId().toString() : "",
                    "path", job.getOutputPathText()));
        }
        if (job.getInputStorageNodeId() != null) {
            ctx.setPipelineData("storageNodeId", job.getInputStorageNodeId());
        }
        if (job.getInputPathText() != null) {
            ctx.setPipelineData("sourceDirectory", job.getInputPathText());
        }

        // Restore manualOverride flag from Task if present
        if (task.getManualOverride() != null && task.getManualOverride()) {
            draft.setDataSource(AssetDraft.DataSource.MANUAL);
        }

        return ctx;
    }

    private Asset findOrCreateAsset(UUID jobId, VfsFile file) {
        List<PipelineTask> tasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        for (int i = tasks.size() - 1; i >= 0; i--) {
            String remotePath = file.getRemotePath();
            String taskFilePath = tasks.get(i).getFilePath();
            if (remotePath != null && remotePath.equals(taskFilePath)) {
                PipelineTask prev = tasks.get(i);
                if (prev.getAssetId() != null) {
                    return assetRepository.findById(prev.getAssetId()).orElseGet(() -> createAsset(file));
                }
            }
        }
        return createAsset(file);
    }

    private Asset createAsset(VfsFile file) {
        Asset a = Asset.builder()
                .title(Path.of(file.getRemotePath()).getFileName().toString().replaceAll("\\.[^.]+$", ""))
                .mediaType("BOOK").build();
        return assetRepository.save(a);
    }
}
