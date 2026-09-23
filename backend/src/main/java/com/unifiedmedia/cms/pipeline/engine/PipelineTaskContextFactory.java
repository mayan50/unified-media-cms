package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.spi.LlmChatService;
import com.unifiedmedia.cms.pipeline.spi.VocabularyProvider;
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
    private final BookDetailRepository bookDetailRepository;
    private final PipelineTaskRepository taskRepository;
    private final AssetFileRepository assetFileRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper mediaDetailDraftMapper;
    private final LlmChatService llmChatService;
    private final VocabularyProvider vocabularyProvider;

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

        // 注入扩展服务（供插件节点消费）
        injectExtensionServices(ctx);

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

        // Reconstruct VfsFile from Task.filePath (now stores remotePath)
        // localPath 置 null，由 LifecycleManager.ensureFileDownloaded 负责下载到沙盒
        String providerType = StorageProviderType.LOCAL.name();
        if (job.getInputStorageNodeId() != null) {
            StorageNode sn = storageNodeRepository.findById(job.getInputStorageNodeId()).orElse(null);
            if (sn != null) providerType = sn.getProviderType();
        }

        VfsFile vfsFile = VfsFile.builder()
                .remotePath(task.getFilePath())
                .localPath(null)
                .fileName(task.getFilePath() != null ? Path.of(task.getFilePath()).getFileName().toString() : "unknown")
                .format(MediaFormat.fromExtension(task.getFilePath()))
                .providerType(providerType)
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

        // 仲裁恢复模式标记：skip 模式下 LLM 节点跳过，ai 模式下 LLM 节点执行
        ctx.setPipelineData(PipelineKeys.AI_REQUESTED,
                task.getAiRequested() != null && task.getAiRequested());

        // 注入扩展服务（供插件节点消费）
        injectExtensionServices(ctx);

        return ctx;
    }

    /**
     * 查找或创建资产 — 四级去重。
     * <p>
     * Level 0: 同 Job 内同路径 → 复用其 assetId
     * Level 1: 跨 Job 同路径+同存储节点 → 复用已有资产
     * Level 2: 按 contentHash(MD5) 查 asset_files → 复用已有资产（同内容不同路径）
     * Level 3: 都没找到 → 新建资产
     */
    private Asset findOrCreateAsset(UUID jobId, VfsFile file) {
        // Level 0: 同 Job 内 Task 匹配
        Asset sameJobAsset = findBySameJobTask(jobId, file);
        if (sameJobAsset != null) return sameJobAsset;

        // Level 1: 跨 Job：通过源文件路径查 asset_files
        Asset existingAsset = findByExistingFile(file);
        if (existingAsset != null) {
            log.info("[PipelineTaskContextFactory] Level 1 match: id={}, title={}, for file={}",
                    existingAsset.getId(), existingAsset.getTitle(), file.getRemotePath());
            return existingAsset;
        }

        // Level 2: 按 contentHash 查 asset_files（同内容不同路径）
        Asset hashMatchAsset = findByContentHash(file);
        if (hashMatchAsset != null) {
            log.info("[PipelineTaskContextFactory] Level 2 match (contentHash): id={}, title={}, hash={}, for file={}",
                    hashMatchAsset.getId(), hashMatchAsset.getTitle(), file.getContentHash(), file.getRemotePath());
            return hashMatchAsset;
        }

        // Level 3: 新建
        log.info("[PipelineTaskContextFactory] No match found, creating new asset for file={}", file.getRemotePath());
        return createAsset(file);
    }

    /**
     * 同 Job 内 Task 匹配 — 用唯一约束直接查找，避免全量加载。
     */
    private Asset findBySameJobTask(UUID jobId, VfsFile file) {
        if (file.getRemotePath() == null) return null;
        return taskRepository.findByJobIdAndFilePath(jobId, file.getRemotePath())
                .filter(t -> t.getAssetId() != null)
                .map(t -> assetRepository.findById(t.getAssetId()).orElse(null))
                .orElse(null);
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

    /**
     * Level 2 去重 — 按 contentHash 查 asset_files，找到同内容不同路径的已有资产。
     * <p>
     * 匹配条件：contentHash 相同（精确匹配），且该 AssetFile 关联的资产确实存在。
     * 命中时复用资产，后续 AssetFileDbHandler 会为当前文件新增一条 AssetFile 记录。
     */
    private Asset findByContentHash(VfsFile file) {
        if (file.getContentHash() == null) return null;

        List<AssetFile> matches = assetFileRepository.findByContentHash(file.getContentHash());
        for (AssetFile af : matches) {
            Asset asset = assetRepository.findById(af.getAssetId()).orElse(null);
            if (asset != null) {
                return asset;
            }
        }
        return null;
    }

    private Asset createAsset(VfsFile file) {
        Asset a = Asset.builder()
                .title(Path.of(file.getRemotePath()).getFileName().toString().replaceAll("\\.[^.]+$", ""))
                .mediaType("BOOK").build();
        return assetRepository.save(a);
    }

    /**
     * 注入扩展服务到管线上下文 — 供插件节点通过 getExtensionService() 消费。
     * 避免插件依赖 Spring 注入或静态单例，防止 PF4J 热重载时的内存泄漏。
     */
    private void injectExtensionServices(PipelineTaskContext ctx) {
        if (llmChatService != null) {
            ctx.registerService(LlmChatService.class, llmChatService);
        }
        if (vocabularyProvider != null) {
            ctx.registerService(VocabularyProvider.class, vocabularyProvider);
        }
    }
}
