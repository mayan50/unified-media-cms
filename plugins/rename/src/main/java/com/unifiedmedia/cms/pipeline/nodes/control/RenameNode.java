package com.unifiedmedia.cms.pipeline.nodes.control;

import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import org.pf4j.Extension;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

@Slf4j
@Extension
@NodeDef(name = "RenameNode", label = "重命名", icon = "✏️", type = NodeType.PROCESSING)
public class RenameNode extends BaseProcessingNode {

    public RenameNode() {
        super("RenameNode", "重命名", "✏️",
                "根据元数据自动生成规范文件名（作者 - 标题）",
                List.of(),
                List.of());
    }

    @Override
    public boolean canExecute(TaskContext context) {
        String title = context.getAssetDraft() != null ? context.getAssetDraft().getTitle() : null;
        return title != null && !title.isBlank();
    }

    @Override
    public void execute(TaskContext context) {
        String title = context.getAssetDraft() != null ? context.getAssetDraft().getTitle() : null;
        String author = context.getAssetDraft().getCurrentCreators().getOrDefault(CreatorRole.AUTHOR, List.of()).stream().findFirst().orElse(null);
        String newName = (author != null ? author + " - " : "") + title;
        context.addLog("ok", "重命名: " + newName);
        log.info("[RenameNode] Renamed to: {}", newName);
    }
}
