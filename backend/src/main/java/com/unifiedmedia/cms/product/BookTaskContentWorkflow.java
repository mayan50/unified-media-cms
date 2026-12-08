package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import org.springframework.stereotype.Service;

import java.util.*;

/** Fixed content preparation and registration. No executable graph, node context or port routing. */
@Service
public final class BookTaskContentWorkflow {
    private final BookTaskInformationStage information;
    private final BookTaskMetadataStage metadata;
    private final BookInternetStage internet;
    private final BookTaskSupplementStage supplements;
    private final BookTaskDrafts drafts;
    private final BookContentSaveStage content;
    private final BookTaskCovers covers;

    public BookTaskContentWorkflow(BookTaskInformationStage information, BookTaskMetadataStage metadata,
            BookInternetStage internet, BookTaskSupplementStage supplements, BookTaskDrafts drafts, BookContentSaveStage content,
            BookTaskCovers covers) {
        this.information=information; this.metadata=metadata; this.internet=internet;
        this.supplements=supplements; this.drafts=drafts; this.content=content;
        this.covers=covers;
    }

    /** Captured at submission. Internet connection details live in the private frozen run configuration. */
    public record Plan(BookInformationConfiguration.Plan information, BookMetadataConfiguration.Plan sources,
                       BookTaskInformationStage.Correction correction, BookSelectedMetadata.Snapshot selected,
                       boolean internetEnabled, List<BookSupplementConfiguration.Plan> supplements, List<String> requiredFields) {
        public Plan {
            Objects.requireNonNull(information); Objects.requireNonNull(sources);
            requiredFields=List.copyOf(requiredFields);
            supplements=List.copyOf(supplements);
            if(supplements.stream().map(BookSupplementConfiguration.Plan::extensionId).distinct().count()!=supplements.size())
                throw new IllegalArgumentException("资料补充插件不能重复");
            MetadataCompletenessChecker.parseRequiredFields(requiredFields);
            if (selected!=null && (correction!=null || internetEnabled || !sources.sources().isEmpty()
                    || !information.model().isBlank()))
                throw new IllegalArgumentException("选定资料后不能再次识别身份或查询资料");
        }
        @Override public String toString() { return "FixedBookContentPlan"; }
    }

    /** Internal results, not a public DTO: provider results can contain private cover references. */
    public record Observations(BookInformationStage.Result information, BookMetadataStage.Result sources,
                               BookSelectedMetadata.Result selected, BookInternetStage.Result internet,
                               List<SupplementResult> supplements, BookMetadataResolution.Result metadata) {
        public Observations { supplements=List.copyOf(supplements); }
    }
    public record SupplementResult(String extensionId,BookTaskSupplementStage.Result result,String failure,String displayName) {
        public SupplementResult(String extensionId,BookTaskSupplementStage.Result result) { this(extensionId,result,null,extensionId); }
        public SupplementResult {
            Objects.requireNonNull(extensionId);
            displayName=displayName==null||displayName.isBlank()?extensionId:displayName;
            if((result==null)==(failure==null))throw new IllegalArgumentException("资料补充必须返回结果或明确失败");
        }
    }
    public sealed interface Result permits AwaitingSource, AwaitingInternet, AwaitingTitle, Saved {}
    public record AwaitingTitle() implements Result {}
    public record AwaitingSource(BookTaskDrafts.State drafts, Observations observations) implements Result {}
    public record AwaitingInternet(BookTaskDrafts.State drafts, Observations observations) implements Result {}
    /** Content registration is not attachment publication. The caller must still publish selected files. */
    public record Saved(UUID runId, UUID taskId, BookContentSaveStage.Result content, Observations observations,
                        BookCoverPreparationStage.Result covers) implements Result {}

    /** Receipts are emitted only after the associated domain write has committed. */
    public interface Observer {
        default void readingProgress(String stage, int completed, int total) {}
        default void informationReady(BookTaskInformationStage.Result result) {}
        default boolean awaitTitleConfirmation() {return false;}
        default void metadataReady(Observations result) {}
        default void coversPrepared(BookCoverPreparationStage.Result result) {}
        default void contentSaved(BookContentSaveStage.Result result) {}
    }

    public Result execute(UUID runId, UUID taskId, Plan plan, VfsFile source,
                          BookReaderPlugin.Workspace workspace, ArtifactSourceRegistry artifacts,
                          boolean internetSkipped, Runnable cancellation) throws Exception {
        return execute(runId,taskId,plan,source,workspace,artifacts,internetSkipped,cancellation,new Observer(){});
    }

    public Result execute(UUID runId, UUID taskId, Plan plan, VfsFile source,
                          BookReaderPlugin.Workspace workspace, ArtifactSourceRegistry artifacts,
                          boolean internetSkipped, Runnable cancellation,Observer observer) throws Exception {
        return execute(runId,taskId,plan,source,workspace,artifacts,internetSkipped,cancellation,observer,false);
    }

    public Result execute(UUID runId, UUID taskId, Plan plan, VfsFile source,
                          BookReaderPlugin.Workspace workspace, ArtifactSourceRegistry artifacts,
                          boolean internetSkipped, Runnable cancellation,Observer observer,boolean continueOnFailure) throws Exception {
        return execute(runId,taskId,plan,source,workspace,artifacts,internetSkipped,cancellation,observer,continueOnFailure,null);
    }
    public Result execute(UUID runId, UUID taskId, Plan plan, VfsFile source,BookReaderPlugin.Workspace workspace,ArtifactSourceRegistry artifacts,
                          boolean internetSkipped,Runnable cancellation,Observer observer,boolean continueOnFailure,ConfirmedFragments.Part fragment) throws Exception {
        Objects.requireNonNull(plan); Objects.requireNonNull(artifacts); Objects.requireNonNull(cancellation);
        Objects.requireNonNull(observer);
        cancellation.run();
        var read=BookTaskInformationStage.withProgress(observer::readingProgress, () ->
                fragment==null?information.execute(runId,taskId,plan.information(),source,plan.correction(),workspace,cancellation)
                        :information.execute(runId,taskId,plan.information(),source,plan.correction(),workspace,cancellation,fragment));
        observer.informationReady(read);
        var state=read.drafts();
        boolean titleNeedsConfirmation=com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.TITLE_CONFIRMATION_REQUIRED
                .equals(read.information().identity().review().get("title"));
        if(titleNeedsConfirmation && plan.selected()==null && !state.asset().isFieldLocked("title")
                && observer.awaitTitleConfirmation())return new AwaitingTitle();
        BookMetadataStage.Result queried=null;
        BookSelectedMetadata.Result selected=null;
        boolean hasCover=read.information().file().cover()!=null;
        if (plan.selected()!=null) {
            var adoption=metadata.select(state,source,plan.selected(),
                    List.of(new EnrichmentResult("book_identity",read.information().identity().fields())),
                    List.of(),hasCover,artifacts,cancellation);
            state=adoption.drafts(); selected=adoption.selection();
            hasCover |= selected.cover()!=null;
        } else {
            // Query identity comes from the immutable input extraction, not a draft changed by a
            // previously completed provider. Recovery therefore addresses the same checkpoint.
            var fields=read.information().identity().fields();
            String title=titleNeedsConfirmation?state.asset().getTitle():text(fields,"title");
            var lookup=plan.sources().lookup(title,text(fields,"author"),text(fields,"isbn"),Map.of());
            BookTaskMetadataStage.Result found;
            try {
                found=metadata.execute(state,lookup,List.of(),hasCover,cancellation);
            } catch (BookMetadataStage.SourceFailedException failure) {
                observer.metadataReady(new Observations(read.information(),failure.observations(),null,null,List.of(),null));
                throw failure;
            }
            state=found.drafts(); queried=found.sources();
            var lookupReceipt=new Observations(read.information(),queried,null,null,List.of(),null);
            observer.metadataReady(lookupReceipt);
            if (queried.needsSelection())
                return new AwaitingSource(state,lookupReceipt);
            hasCover |= queried.sources().stream().anyMatch(result->result.result().coverUrl()!=null
                    && !result.result().coverUrl().isBlank());
        }
        boolean sourceMatched=selected!=null || queried!=null && queried.sources().stream()
                .anyMatch(result->result.result().status()==com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND);
        BookInternetStage.Result online;
        try {
            online=internet.execute(new BookInternetStage.Input(runId,taskId,plan.internetEnabled(),internetSkipped,
                    sourceMatched,state.asset(),state.book(),List.of()),cancellation);
        } catch(BookInternetFailure failure) {
            cancellation.run();
            online=new BookInternetStage.Result(BookInternetStage.Status.ERROR,null,null,false,null,failure.code());
            if(!continueOnFailure) {
                observer.metadataReady(new Observations(read.information(),queried,selected,online,List.of(),null));
                throw failure;
            }
        }
        var onlineReceipt=new Observations(read.information(),queried,selected,online,List.of(),null);
        observer.metadataReady(onlineReceipt);
        if (online.status()==BookInternetStage.Status.NEEDS_SELECTION)
            return new AwaitingInternet(state,onlineReceipt);
        if (online.patch()!=null) {
            BookMetadataResolution.resolve(List.of(online.patch()),state.asset(),state.book(),List.of(),hasCover);
            cancellation.run(); state=drafts.commit(state);
        }
        var supplemented=new ArrayList<SupplementResult>();
        for (var extension:plan.supplements()) {
            try {
                var result=supplements.execute(state,extension,read.information().file().document(),cancellation);
                supplemented.add(new SupplementResult(extension.extensionId(),result,null,extension.displayName()));
                state=result.drafts();
            } catch(BookSupplementFailure failure) {
                cancellation.run();
                supplemented.add(new SupplementResult(extension.extensionId(),null,failure.getMessage(),extension.displayName()));
                if(!continueOnFailure) {
                    observer.metadataReady(new Observations(read.information(),queried,selected,online,supplemented,null));
                    throw failure;
                }
            }
            observer.metadataReady(new Observations(read.information(),queried,selected,online,supplemented,null));
        }
        cancellation.run();
        var preparedCovers=covers.prepare(read.information().file(),queried,selected,artifacts,workspace,cancellation,
                BookInternetStage.coverUrls(online.evidence()));
        observer.coversPrepared(preparedCovers);
        hasCover=!preparedCovers.candidates().isEmpty();
        var resolved=BookMetadataResolution.resolve(List.of(),state.asset(),state.book(),plan.requiredFields(),hasCover);
        observer.metadataReady(new Observations(read.information(),queried,selected,online,supplemented,resolved));
        var saved=content.execute(new BookContentSaveStage.Input(taskId,runId,state.assetId(),source,
                read.information().file().document(),read.information().chapters(),resolved.metadata()),cancellation);
        observer.contentSaved(saved);
        // Use committed metadata (including late manual edits), not pre-save proposals, for downstream publication.
        var finalMetadata=BookMetadataResolution.resolve(List.of(),saved.registered().asset(),saved.registered().detail(),
                plan.requiredFields(),hasCover);
        return new Saved(runId,taskId,saved,new Observations(read.information(),queried,selected,online,supplemented,finalMetadata),preparedCovers);
    }

    private static String text(Map<String,FieldValue> fields,String key) {
        var field=fields.get(key);
        return field!=null && field.value() instanceof String text && !text.isBlank()?text:null;
    }
}
