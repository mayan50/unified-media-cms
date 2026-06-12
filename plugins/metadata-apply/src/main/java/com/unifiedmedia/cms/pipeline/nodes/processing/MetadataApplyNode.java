package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import org.pf4j.Extension;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 通用元数据应用节点 — 读取仲裁后的 ScrapeCandidate，将结果写入 AssetDraft。
 */
@Slf4j
@Extension
@NodeDef(name = "MetadataApplyNode", label = "元数据应用", icon = "📋", type = NodeType.PROCESSING)
public class MetadataApplyNode extends BaseProcessingNode implements EntityDataOperator {

    public MetadataApplyNode() {
        super("MetadataApplyNode", "元数据应用", "📋",
                "将刮削结果应用到资产草稿",
                List.of(), List.of());
    }

    @Override
    public boolean canExecute(TaskContext context) {
        return context.getPipelineData(PipelineKeys.SELECTED_RESULT, ScrapeCandidate.class) != null;
    }

    @Override
    public void execute(TaskContext context) {
        ScrapeCandidate candidate = context.getPipelineData(PipelineKeys.SELECTED_RESULT, ScrapeCandidate.class);
        if (candidate == null) return;

        AssetDraft draft = context.getAssetDraft();

        if (candidate.title() != null) draft.setTitle(candidate.title());
        if (candidate.summary() != null) draft.setSummary(candidate.summary());
        if (candidate.coverUrl() != null) {
            draft.setCoverUrl(candidate.coverUrl());
            // 产出封面落盘指令，由引擎统一下载落盘
            // 图片命名统一用 cover-{6位随机hex} 格式，后缀由 HttpTransferStrategy Tika 推断
            context.addCommand(VfsSaveCommand.fromUri(
                    candidate.coverUrl(),
                    MediaCategory.BOOK,
                    AssetRole.COVER,
                    TargetEntityType.ASSET_ATTACHMENT,
                    generateCoverFileName()
            ));
        }

        if (candidate.authors() != null) {
            candidate.authors().forEach(a -> draft.addCreator(CreatorRole.AUTHOR, a));
        }
        if (candidate.tags() != null) {
            candidate.tags().forEach(t -> draft.addTag(t));
        }

        context.addLog("ok", "元数据应用完成: 标题=" + (candidate.title() != null ? candidate.title() : "无"));
    }

    /**
     * 生成封面标准化文件名：cover-{6位随机hex}
     * 后缀由 HttpTransferStrategy 下载后通过 Tika 推断填入 relativePath。
     */
    private String generateCoverFileName() {
        String hex = Integer.toHexString(ThreadLocalRandom.current().nextInt() & 0xFFFFFF).toLowerCase();
        while (hex.length() < 6) hex = "0" + hex;
        return "cover-" + hex;
    }
}
