package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.VfsSaveCommand;
import com.unifiedmedia.cms.pipeline.executor.PublicationBatch;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.executor.handlers.AssetAttachmentDbHandler;
import com.unifiedmedia.cms.pipeline.executor.handlers.AssetFileDbHandler;
import org.springframework.stereotype.Service;
import java.util.List;

/** Actual routing, file publication and association, not a graph output node. */
@Service
public class BookFileSaveStage {
    private final VfsSaveExecutor executor;
    private final AssetFileDbHandler files;
    private final AssetAttachmentDbHandler attachments;

    public BookFileSaveStage(VfsSaveExecutor executor, AssetFileDbHandler files, AssetAttachmentDbHandler attachments) {
        this.executor = executor;
        this.files = files;
        this.attachments = attachments;
    }

    public VfsSaveExecutor.ExecuteResult execute(List<VfsSaveCommand> commands, PublicationBatch batch) {
        return executor.execute(List.copyOf(commands), batch, target -> switch (target) {
            case ASSET_FILE -> files::savePublication;
            case ASSET_ATTACHMENT -> attachments;
            default -> throw new IllegalArgumentException("不支持的文件关联目标");
        });
    }

    public VfsSaveExecutor.DeferredExecuteResult executeDeferred(List<VfsSaveCommand> commands, PublicationBatch batch) {
        return executor.executeDeferred(List.copyOf(commands), batch, target -> switch (target) {
            case ASSET_FILE -> files::savePublication;
            case ASSET_ATTACHMENT -> attachments;
            default -> throw new IllegalArgumentException("不支持的文件关联目标");
        });
    }

    public void completeSourceCleanup(List<java.util.UUID> pendingSourceMoves) {
        executor.completeSourceCleanup(pendingSourceMoves);
    }
}
