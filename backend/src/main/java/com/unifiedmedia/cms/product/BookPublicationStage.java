package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationBatch;
import com.unifiedmedia.cms.pipeline.executor.PublicationOwner;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.function.BiConsumer;

/** Fixed publication sequence. Selection and plans are never reported as saved files. */
@Service
public class BookPublicationStage {
    private final BookPublicationPlanning planning;
    private final BookFileSaveStage files;

    public BookPublicationStage(BookPublicationPlanning planning, BookFileSaveStage files) {
        this.planning = Objects.requireNonNull(planning);
        this.files = Objects.requireNonNull(files);
    }

    public record Input(BookAssetSelection.Input selection, PublicationPolicy policy,
                        AssetDraft asset, BookDetailDraft detail, String exactMainPath,
                        String conversionInputHash, String outputStorageNode, String outputDirectory,
                        SourceFileAction sourceAction, ArtifactSourceRegistry sources, String pathRule) {
        public Input(BookAssetSelection.Input selection, PublicationPolicy policy, AssetDraft asset,
                     BookDetailDraft detail, String exactMainPath, String conversionInputHash,
                     String outputStorageNode, String outputDirectory, SourceFileAction sourceAction, ArtifactSourceRegistry sources) {
            this(selection,policy,asset,detail,exactMainPath,conversionInputHash,outputStorageNode,outputDirectory,sourceAction,sources,null);
        }
        public Input {
            Objects.requireNonNull(selection);
            Objects.requireNonNull(selection.assetId(), "Publication requires a saved owner");
            Objects.requireNonNull(policy);
            Objects.requireNonNull(sourceAction);
            Objects.requireNonNull(sources);
        }
    }

    public sealed interface Result permits AwaitingSelection, AwaitingMetadata, Rejected, Executed {}
    public record AwaitingMetadata(java.util.List<MetadataCompletenessChecker.MissingMetadataField> missing) implements Result {
        public AwaitingMetadata { missing=java.util.List.copyOf(missing); }
    }
    public record AwaitingSelection(AssetAssemblyOutcome.AssetArbitrationBatch batch) implements Result {}
    public record Rejected(AssetAssemblyOutcome.FailureReason reason) implements Result {}
    /** A returned execution may contain failures or no writes; callers must inspect it. */
    public record Executed(BookPublicationPlanning.Result planning,
                            VfsSaveExecutor.ExecuteResult execution) implements Result {}

    public Result execute(Input input, BiConsumer<String, String> messages, Runnable cancellation) {
        Objects.requireNonNull(input);
        Objects.requireNonNull(messages);
        Objects.requireNonNull(cancellation);
        cancellation.run();
        var selection = BookAssetSelection.select(input.selection());
        cancellation.run();
        if (selection.status() == AssetAssemblyOutcome.AssemblyStatus.PENDING_ARBITRATION) {
            return new AwaitingSelection(selection.batch());
        }
        if (selection.status() == AssetAssemblyOutcome.AssemblyStatus.FAILED) {
            return new Rejected(selection.failReason());
        }
        var identity = input.selection();
        var planned = planning.plan(new BookPublicationPlanning.Input(selection.manifest(), input.policy(),
                identity.assetId(), identity.versionId(), input.asset(), input.detail(),
                input.exactMainPath(), identity.generated(), input.pathRule()));
        // Resolve every source before the first side effect; missing attachments cannot leave a partial batch.
        var commands = BookPublicationCommands.prepare(planned.plan(), input.sources(), input.sourceAction());
        var recoverySources=new java.util.HashMap<String,MediaSourceReference>();
        for(var entry:planned.plan().entries()) {
            if(entry.mediaCategory()!=MediaCategory.IMAGE)continue;
            identity.candidates().stream().filter(c->c.candidateId().equals(entry.candidateId())&&c.sourceReference()!=null)
                    .findFirst().ifPresent(c->recoverySources.put(entry.targetPath(),c.sourceReference()));
        }
        var owner = new PublicationOwner(identity.assetId(), identity.versionId(), input.conversionInputHash(),
                identity.generated(), planned.manualAttachmentPaths(),recoverySources);
        var batch = new PublicationBatch(identity.taskId(), owner, input.asset(), input.detail(),
                input.outputStorageNode(), input.outputDirectory(), messages, cancellation);
        cancellation.run();
        return new Executed(planned, files.execute(commands, batch));
    }
}
