package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import org.pf4j.Extension;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

@Slf4j
@Extension
@NodeDef(name = "VideoFrameNode", label = "视频抽帧", icon = "🎬", type = NodeType.PROCESSING)
public class VideoFrameNode extends BaseProcessingNode {

    public VideoFrameNode() {
        super("VideoFrameNode", "视频抽帧", "🖼",
                "从视频文件中提取关键帧截图（需 FFmpeg）",
                List.of(),
                List.of());
    }

    @Override
    public boolean canExecute(TaskContext context) {
        VfsFile target = PipelineTaskContext.getTarget(context);
        return target != null && target.getMimeType() != null && target.getMimeType().startsWith("video/");
    }

    @Override
    public void execute(TaskContext context) {
        VfsFile target = PipelineTaskContext.getTarget(context);
        String path = target != null ? target.getLocalPath() : "unknown";
        log.info("[VideoFrameNode] Extracting frames from: {}", path);
        // TODO: FFmpeg integration
        context.addLog("warn", "视频抽帧: " + path + " (FFmpeg待集成)");
    }
}
