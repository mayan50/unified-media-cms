package com.unifiedmedia.cms.pipeline.nodes.io;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.util.Locale;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import java.util.Locale;

/**
 * 归档节点 — 重构后只产出 VfsSaveCommand，不直接执行 I/O。
 * <p>
 * 原有的文件写入和 repository.save() 逻辑已下沉到 VfsSaveExecutor，
 * 本节点只负责将文件信息转为落盘指令放入 Context。
 */
@Slf4j
@NodeDef(name = "ArchiveNode", label = "归档写入", icon = "📦", type = NodeType.OUTPUT,
        description = "将处理完成的文件产出落盘指令，由引擎统一执行")
public class ArchiveNode extends BaseOutputNode implements EntityDataOperator {

    public ArchiveNode() {
        super("ArchiveNode", "归档写入", "📦",
                "将处理完成的文件产出落盘指令，由引擎统一执行",
                java.util.List.of(), java.util.List.of());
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

        // 产出原始文件落盘指令
        if (target != null && target.getLocalPath() != null) {
            String vfsUri = target.getProviderType().toLowerCase() + "://" + target.getStorageNodeId() + "/" + target.getRemotePath();
            // 源文件处理方式 — 仅对 ORIGINAL_SOURCE 角色生效
            String actionStr = context.getPipelineData("sourceFileAction", String.class);
            SourceFileAction action = actionStr != null ? SourceFileAction.valueOf(actionStr.toUpperCase(Locale.ROOT)) : SourceFileAction.NONE;
            context.addCommand(VfsSaveCommand.fromUri(
                    vfsUri,
                    MediaCategory.BOOK,
                    AssetRole.ORIGINAL_SOURCE,
                    TargetEntityType.ASSET_FILE,
                    target.getFileName(),
                    action
            ));
            context.addLog("ok", "产出原始文件落盘指令: " + target.getFileName());
        }

        // 产出 EPUB 转换结果落盘指令（从沙盒文件）
        File epubSandbox = context.getPipelineData(PipelineKeys.CONVERTED_EPUB_SANDBOX, File.class);
        if (epubSandbox != null && epubSandbox.exists()) {
            String epubFileName = target != null
                    ? target.getFileName().replaceAll("\\.(txt|TXT)$", ".epub")
                    : "output.epub";
            context.addCommand(VfsSaveCommand.fromSandbox(
                    epubSandbox,
                    MediaCategory.BOOK,
                    AssetRole.EPUB_CONVERTED,
                    TargetEntityType.ASSET_FILE,
                    epubFileName
            ));
            context.addLog("ok", "产出 EPUB 落盘指令: " + epubFileName);
        }

        // 封面落盘指令由刮削节点产出，归档节点不再重复产出。
        // 历史原因：归档节点曾产出封面指令，但刮削节点已发射 VfsSaveCommand，
        // 如果归档节点再产出（此时 draft.coverUrl 可能已是 VFS URI），
        // 会走 VfsUriTransferStrategy 导致 .php 等错误后缀无法修正。

        context.addLog("ok", "归档指令产出完成: id=" + assetId + ", 标题=" + draft.getTitle());
        log.info("[ArchiveNode] Commands emitted: id={}, title={}", assetId, draft.getTitle());
    }
}
