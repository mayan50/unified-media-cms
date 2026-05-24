package com.unifiedmedia.cms.pipeline.nodes.io;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.spi.RelationMerger;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

@Slf4j
@NodeDef(name = "ArchiveNode", label = "归档写入", icon = "📦", type = NodeType.OUTPUT,
        description = "将处理完成的文件写入目标媒体库目录并入库")
public class ArchiveNode extends BaseOutputNode implements EntityDataOperator {

    private final AssetFileRepository mediaFileRepository;
    private final StorageAdapterRegistry adapterRegistry;

    public ArchiveNode(AssetFileRepository mediaFileRepository,
                       StorageAdapterRegistry adapterRegistry) {
        super("ArchiveNode", "归档写入", "📦",
                "将处理完成的文件写入目标媒体库目录并入库",
                List.of(), List.of());
        this.mediaFileRepository = mediaFileRepository;
        this.adapterRegistry = adapterRegistry;
    }

    @Override
    public boolean canExecute(TaskContext context) {
        AssetDraft draft = context.getAssetDraft();
        return draft != null && draft.getTitle() != null && !draft.getTitle().isBlank();
    }

    @Override
    public void execute(TaskContext context) throws IOException {
        AssetDraft draft = context.getAssetDraft();
        if (draft == null) throw new IllegalStateException("AssetDraft not found in context");
        UUID assetId = context.getAssetId();

        VfsFile target = context instanceof PipelineTaskContext ptc ? ptc.getTargetFile() : null;

        // EPUB 文件写入（纯文件 I/O，不涉及数据库）
        byte[] epubBytes = context.getPipelineData(PipelineKeys.CONVERTED_EPUB, byte[].class);
        if (epubBytes != null) {
            writeEpubFile(context, target, epubBytes);
            context.addLog("ok", "写入 EPUB 文件: " + epubBytes.length + " 字节");
        }

        // 记录原始文件

        if (target != null) {
            AssetFile originalFile = AssetFile.builder()
                    .assetId(assetId).storageNodeId(target.getStorageNodeId())
                    .mediaFormat(target.getFormat() != null ? target.getFormat().getExtension() : "UNKNOWN")
                    .remotePath(target.getRemotePath())
                    .fileName(target.getFileName())
                    .mimeType(target.getMimeType() != null ? target.getMimeType() : "application/octet-stream")
                    .mediaCategory("BOOK").build();
            mediaFileRepository.save(originalFile);
            context.addLog("ok", "记录原始文件");
        }

        context.addLog("ok", "归档完成: id=" + assetId + ", 标题=" + draft.getTitle());
        log.info("[ArchiveNode] Asset archived: id={}, title={}", assetId, draft.getTitle());

        // 远端文件清理：委托给 StorageAdapter
        if (target != null && target.getProviderType() != null) {
            adapterRegistry.getAdapter(target.getProviderType()).cleanupAfterProcessing(target);
        }
    }

    private void writeEpubFile(TaskContext context, VfsFile target, byte[] epubBytes) throws IOException {
        String outputDir = "/tmp/unified-media-cms/output";
        UUID outputNodeId = null;
        Object targetPath = context.getPipelineData(PipelineKeys.TARGET_PATH, Object.class);
        if (targetPath instanceof Map<?, ?> tp) {
            Object p = tp.get("path");
            if (p != null) outputDir = p.toString();
            Object sid = tp.get("storage_node_id");
            if (sid != null && !sid.toString().isBlank()) outputNodeId = UUID.fromString(sid.toString());
        }
        String epubFileName = target.getFileName().replaceAll("\\.(txt|TXT)$", ".epub");
        Path epubPath = Path.of(outputDir, epubFileName);
        Files.createDirectories(epubPath.getParent());
        Files.write(epubPath, epubBytes);
        AssetFile epubFile = AssetFile.builder()
                .assetId(context.getAssetId()).storageNodeId(outputNodeId)
                .mediaFormat("EPUB").remotePath(epubFileName)
                .fileName(epubFileName).fileSize((long) epubBytes.length)
                .mimeType("application/epub+zip").mediaCategory("BOOK").build();
        mediaFileRepository.save(epubFile);
        log.info("[ArchiveNode] EPUB written: path={}, size={}", epubPath, epubBytes.length);
    }
}
