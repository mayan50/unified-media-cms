package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.content.BookVersionDraftService;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Saves managed content through the existing ownership, cancellation and replay safeguards. */
@Service
public final class BookContentSaveStage {
    private final BookContentService content;
    private final BookVersionDraftService versions;
    public BookContentSaveStage(BookContentService content, BookVersionDraftService versions) {
        this.content = content; this.versions = versions;
    }
    public record Input(UUID taskId, UUID runId, UUID assetId, VfsFile source,
                        BookDocument document, ChapterCatalog chapters, ResolvedMetadata metadata) {
        public Input {
            Objects.requireNonNull(taskId); Objects.requireNonNull(runId); Objects.requireNonNull(assetId);
            Objects.requireNonNull(source); Objects.requireNonNull(document);
            Objects.requireNonNull(chapters); Objects.requireNonNull(metadata);
        }
    }
    public record Result(UUID assetId, UUID versionId, BookDocument document, ChapterCatalog chapters,
                         BookVersionDraftService.Registered registered) {}

    public Result execute(Input input, Runnable cancellationCheckpoint) {
        Objects.requireNonNull(input); Objects.requireNonNull(cancellationCheckpoint);
        cancellationCheckpoint.run();
        // storeForTask commits the task/version binding and validates current parent cancellation,
        // input identity and ownership. Never replace this with a raw store or node invocation.
        var versionId = content.storeForTask(input.taskId(), input.runId(), input.assetId(), input.source(),
                input.document(), input.chapters(), input.metadata());
        var owner = content.ownerOfVersion(versionId);
        var registered = versions.readRegistered(owner, versionId);
        var document = input.document().packageReference() == null ? input.document() : content.load(owner, versionId).document();
        // Return the committed result even if cancellation arrives during persistence. The caller
        // records it before checking cancellation and starting another stage.
        return new Result(owner, versionId, document, input.chapters(), registered);
    }
}
