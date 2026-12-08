package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe;
import com.unifiedmedia.cms.content.cover.GeneratedCoverPublication;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.function.BiConsumer;

/** Completes ordinary organization: optional image generation, choice, then actual attachment publication. */
@Service
public final class BookTaskPublicationWorkflow {
    private final BookImageGenerationStage images;
    private final BookPublicationStage publication;
    public BookTaskPublicationWorkflow(BookImageGenerationStage images,BookPublicationStage publication) {
        this.images=images; this.publication=publication;
    }
    public record Plan(List<GeneratedImageRecipe> images, PublicationPolicy paths, UUID outputStorageNode,
                       String outputDirectory, Map<String,AssetDecisionEngine.AssetSelectionPolicy> policies, String pathRule, SourceFileAction sourceAction,
                       TargetConflictPolicy conflictPolicy) {
        public Plan(List<GeneratedImageRecipe> images, PublicationPolicy paths, UUID outputStorageNode,
                    String outputDirectory, Map<String,AssetDecisionEngine.AssetSelectionPolicy> policies, String pathRule, SourceFileAction sourceAction) {
            this(images,paths,outputStorageNode,outputDirectory,policies,pathRule,sourceAction,TargetConflictPolicy.ASK);
        }
        public Plan(List<GeneratedImageRecipe> images,PublicationPolicy paths,UUID outputStorageNode,String outputDirectory,
                    Map<String,AssetDecisionEngine.AssetSelectionPolicy> policies,String pathRule) {
            this(images,paths,outputStorageNode,outputDirectory,policies,pathRule,SourceFileAction.NONE,TargetConflictPolicy.ASK);
        }
        public Plan(List<GeneratedImageRecipe> images, PublicationPolicy paths, UUID outputStorageNode,
                    String outputDirectory, Map<String,AssetDecisionEngine.AssetSelectionPolicy> policies) {
            this(images, paths, outputStorageNode, outputDirectory, policies, null, SourceFileAction.NONE, TargetConflictPolicy.ASK);
        }
        public Plan {
            sourceAction=sourceAction==null?SourceFileAction.NONE:sourceAction;
            conflictPolicy=conflictPolicy==null?TargetConflictPolicy.ASK:conflictPolicy;
            images=List.copyOf(images); Objects.requireNonNull(paths); Objects.requireNonNull(outputStorageNode);
            if(outputDirectory==null||outputDirectory.isBlank())throw new IllegalArgumentException("保存目录不能为空");
            policies=Map.copyOf(policies);
            if(!Set.of(AssetSlots.COVER).containsAll(policies.keySet()))
                throw new IllegalArgumentException("图书整理只接受封面选择策略");
            if(images.stream().map(GeneratedImageRecipe::nodeType).distinct().count()!=images.size())
                throw new IllegalArgumentException("图片插件不能重复");
        }
        @Override public String toString() { return "FixedBookPublicationPlan"; }
    }

    public BookPublicationStage.Result execute(BookTaskContentWorkflow.Saved prepared,Plan plan,
            Map<String,ManualLocks.Lock> choices,ArtifactSourceRegistry sources,BookReaderPlugin.Workspace workspace,
            BiConsumer<String,String> messages,Runnable cancellation) throws Exception {
        return execute(prepared,plan,choices,sources,workspace,messages,cancellation,List.of());
    }

    public BookPublicationStage.Result execute(BookTaskContentWorkflow.Saved prepared,Plan plan,
            Map<String,ManualLocks.Lock> choices,ArtifactSourceRegistry sources,BookReaderPlugin.Workspace workspace,
            BiConsumer<String,String> messages,Runnable cancellation,List<String> requiredFields) throws Exception {
        return execute(prepared,plan,choices,sources,workspace,messages,cancellation,requiredFields,false,receipt->{});
    }

    public record ImageReceipt(String producer,String status) {}

    public BookPublicationStage.Result execute(BookTaskContentWorkflow.Saved prepared,Plan plan,
            Map<String,ManualLocks.Lock> choices,ArtifactSourceRegistry sources,BookReaderPlugin.Workspace workspace,
            BiConsumer<String,String> messages,Runnable cancellation,List<String> requiredFields,
            boolean continueOnFailure,java.util.function.Consumer<ImageReceipt> observer) throws Exception {
        Objects.requireNonNull(prepared); Objects.requireNonNull(plan); Objects.requireNonNull(choices);
        Objects.requireNonNull(sources); Objects.requireNonNull(cancellation);
        if(!Set.of(AssetSlots.COVER).containsAll(choices.keySet()))
            throw new IllegalArgumentException("图书整理不能选择原件移动或转换产物");
        var saved=prepared.content();
        var asset=saved.registered().asset();
        var detail=saved.registered().detail();
        var candidates=new ArrayList<>(prepared.covers().candidates());
        GeneratedCoverPublication generated=null;
        cancellation.run();
        // Automatic generation must not spend work or manufacture candidates for locked attachments.
        if(!asset.isAutomationLocked()&&!asset.isFieldLocked("coverUrl")) {
            for(var recipe:plan.images()) {
                cancellation.run();
                BookImageGenerationStage.Result image;
                try {
                    image=images.execute(new BookImageGenerationStage.Input(prepared.taskId(),saved.assetId(),saved.versionId(),
                        prepared.observations().metadata().metadata(),!candidates.isEmpty(),recipe),
                        name->Objects.requireNonNull(workspace,"封面生成需要受管工作目录").allocate(name),cancellation);
                } catch(com.unifiedmedia.cms.content.cover.BookImageGenerationFailure failure) {
                    cancellation.run();observer.accept(new ImageReceipt(recipe.pluginId(),"FAILED"));
                    if(!continueOnFailure)throw failure;
                    continue;
                }
                observer.accept(new ImageReceipt(recipe.pluginId(),image instanceof BookImageGenerationStage.Generated?"GENERATED":"KEPT_EXISTING"));
                if(image instanceof BookImageGenerationStage.Generated created) {
                    candidates.add(created.candidate());
                    sources.registerSandbox(created.candidate().candidateId(),created.file().toFile());
                    generated=created.proof();
                }
            }
        }
        var completeness=BookMetadataResolution.resolve(List.of(),asset,detail,requiredFields,
                candidates.stream().anyMatch(candidate->!candidate.invalid())||asset.getCoverUrl()!=null&&!asset.getCoverUrl().isBlank());
        if(!completeness.missing().isEmpty())return new BookPublicationStage.AwaitingMetadata(completeness.missing());
        var selection=new BookAssetSelection.Input(prepared.runId(),prepared.taskId(),saved.assetId(),saved.versionId(),
                prepared.observations().metadata().metadata(),candidates,AssetSlots.defaultSlots(),plan.policies(),choices,
                null,asset.isAutomationLocked(),asset.isFieldLocked("coverUrl"),generated);
        // Ordinary organization preserves original bytes and never implicitly adds a converted book.
        return publication.execute(new BookPublicationStage.Input(selection,plan.paths(),asset,detail,null,null,
                plan.outputStorageNode().toString(),plan.outputDirectory(),plan.sourceAction(),sources,plan.pathRule()),messages,cancellation);
    }
}
