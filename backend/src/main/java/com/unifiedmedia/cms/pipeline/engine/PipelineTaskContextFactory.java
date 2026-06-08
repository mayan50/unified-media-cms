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
    private final AssetFileRepository assetFileRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper mediaDetailDraftMapper;

    @Transactional
    public PipelineTaskContext buildContext(UUID jobId, VfsFile file, Map<String, Object> globalConfigs) {
        Asset asset = findOrCreateAsset(jobId, file);
        PipelineTaskContext ctx = new PipelineTaskContext(UUID.randomUUID(), asset.getId(), jobId);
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
        PipelineTaskContext ctx = new PipelineTaskContext(task.getId(), assetId, task.getJobId());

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
        // 源文件处理方式
        ctx.setPipelineData("sourceFileAction", job.getSourceFileAction() != null ? job.getSourceFileAction() : "NONE");

        // Restore manualOverride flag from Task if present
        if (task.getManualOverride() != null && task.getManualOverride()) {
            draft.setDataSource(AssetDraft.DataSource.MANUAL);
        }

        return ctx;
    }

    /**
     * 查找或创建资产 — 支持跨 Job 复用。
     * <p>
     * 查找顺序：
     * 1. 同 Job 内已有 Task 匹配（同路径）→ 复用其 assetId
     * 2. 跨 Job 查 asset_files 表，按源文件路径 + 存储节点匹配 → 复用已有资产
     * 3. 都没找到 → 新建资产
     */
    private Asset findOrCreateAsset(UUID jobId, VfsFile file) {
        // ① 同 Job 内 Task 匹配
        Asset sameJobAsset = findBySameJobTask(jobId, file);
        if (sameJobAsset != null) return sameJobAsset;

        // ② 跨 Job：通过源文件路径查 asset_files，找到已有资产
        Asset existingAsset = findByExistingFile(file);
        if (existingAsset != null) {
            log.info("[PipelineTaskContextFactory] Reusing existing asset: id={}, title={}, for file={}",
                    existingAsset.getId(), existingAsset.getTitle(), file.getRemotePath());
            return existingAsset;
        }

        // ③ 新建
        return createAsset(file);
    }

    /**
     * 同 Job 内 Task 匹配 — 原有逻辑保留。
     */
    private Asset findBySameJobTask(UUID jobId, VfsFile file) {
        List<PipelineTask> tasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        for (int i = tasks.size() - 1; i >= 0; i--) {
            String remotePath = file.getRemotePath();
            String taskFilePath = tasks.get(i).getFilePath();
            if (remotePath != null && remotePath.equals(taskFilePath)) {
                PipelineTask prev = tasks.get(i);
                if (prev.getAssetId() != null) {
                    return assetRepository.findById(prev.getAssetId()).orElse(null);
                }
            }
        }
        return null;
    }

    /**
     * 跨 Job 查找 — 按源文件路径在 asset_files 中找已有记录，复用其关联的 Asset。
     * 源文件在 VfsFile 中的 remotePath 就是原始输入路径（如 local://nodeId/path 或绝对路径）。
     */
    private Asset findByExistingFile(VfsFile file) {
        if (file.getRemotePath() == null || file.getStorageNodeId() == null) return null;

        // 尝试按源文件路径直接匹配
        return assetFileRepository.findByRemotePathAndStorageNodeId(
                        file.getRemotePath(), file.getStorageNodeId())
                .map(af -> assetRepository.findById(af.getAssetId()).orElse(null))
                .orElse(null);
    }

    private Asset createAsset(VfsFile file) {
        Asset a = Asset.builder()
                .title(Path.of(file.getRemotePath()).getFileName().toString().replaceAll("\\.[^.]+$", ""))
                .mediaType("BOOK").build();
        return assetRepository.save(a);
    }
}
