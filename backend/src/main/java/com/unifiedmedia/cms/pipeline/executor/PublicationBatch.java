package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.BookDetailDraft;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Runtime-only routing inputs, separate from graph execution and persistent result records. */
public record PublicationBatch(UUID taskId, PublicationOwner owner, AssetDraft asset, BookDetailDraft detail,
                               String outputStorageNode, String outputDirectory,
                               BiConsumer<String, String> messages, Runnable cancellationCheckpoint) {
    public PublicationBatch {
        Objects.requireNonNull(taskId);
        Objects.requireNonNull(owner);
        Objects.requireNonNull(messages);
        Objects.requireNonNull(cancellationCheckpoint);
    }
}
