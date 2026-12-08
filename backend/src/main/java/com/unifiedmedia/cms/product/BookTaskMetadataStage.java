package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.ArtifactSourceRegistry;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import org.springframework.stereotype.Service;
import java.util.*;

/** Lookup outside transactions, checkpoint every source, then commit one resolved task draft. */
@Service
public final class BookTaskMetadataStage {
    private final BookMetadataRecovery recovery;
    private final BookTaskDrafts drafts;
    private final AuthorProfileEnrichment authorProfiles;

    public BookTaskMetadataStage(BookMetadataRecovery recovery, BookTaskDrafts drafts) {
        this(recovery,drafts,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public BookTaskMetadataStage(BookMetadataRecovery recovery,BookTaskDrafts drafts,AuthorProfileEnrichment authorProfiles) {
        this.recovery = recovery;
        this.drafts = drafts;
        this.authorProfiles=authorProfiles;
    }

    public record Result(BookMetadataStage.Result sources, BookTaskDrafts.State drafts,
                         BookMetadataResolution.Result resolution) {
        public Result {
            Objects.requireNonNull(sources); Objects.requireNonNull(drafts);
            if (sources.needsSelection() == (resolution != null))
                throw new IllegalArgumentException("待选择来源不能提交最终资料");
        }
    }

    public record SelectedResult(BookSelectedMetadata.Result selection, BookTaskDrafts.State drafts,
                                 BookMetadataResolution.Result resolution) {}

    public SelectedResult select(BookTaskDrafts.State state, VfsFile source, BookSelectedMetadata.Snapshot selected,
                                 List<EnrichmentResult> extracted, List<String> requiredFields, boolean coverAvailable,
                                 ArtifactSourceRegistry sources, Runnable cancellation) {
        Objects.requireNonNull(state); Objects.requireNonNull(source); Objects.requireNonNull(cancellation);
        cancellation.run();
        if (!state.inputHash().equals(source.getContentHash()))
            throw new IllegalStateException("选定资料对应的文件与任务不一致");
        var adopted = BookSelectedMetadata.adopt(selected,source,extracted,sources);
        if(authorProfiles!=null) {
            var completed=authorProfiles.complete(selected.metadata().source(),new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                    com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,adopted.metadata().fields(),null,true,List.of(),null),cancellation);
            adopted=new BookSelectedMetadata.Result(new EnrichmentResult(adopted.metadata().source(),completed.fields(),adopted.metadata().sourcePriority()),adopted.cover(),adopted.invalidCover());
        }
        // An explicit selection may replace file-derived authors; ordinary enrichment remains fill-only.
        adoptSelectedAuthors(state.asset(),selected.metadata());
        var resolved = BookMetadataResolution.resolve(List.of(adopted.metadata()),state.asset(),state.book(),requiredFields,coverAvailable);
        cancellation.run();
        return new SelectedResult(adopted,drafts.commit(state),resolved);
    }

    private static void adoptSelectedAuthors(com.unifiedmedia.cms.pipeline.core.AssetDraft asset,SelectedMetadata selected){
        if(asset.isAutomationLocked()||asset.isFieldLocked("creators")||asset.isFieldLocked("author"))return;
        var names=new LinkedHashSet<String>();
        var author=selected.fields().get("author");
        if(author!=null&&author.value() instanceof String name&&!name.isBlank())names.add(name);
        var creators=selected.fields().get("creators");
        if(creators!=null&&creators.value() instanceof Collection<?> values)for(var value:values)
            if(value instanceof Map<?,?> item&&"AUTHOR".equals(item.get("role"))&&item.get("name") instanceof String name&&!name.isBlank())names.add(name);
        if(names.isEmpty())return;
        var role=com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR;
        var current=new EnumMap<com.unifiedmedia.cms.pipeline.core.CreatorRole,List<String>>(com.unifiedmedia.cms.pipeline.core.CreatorRole.class);
        current.putAll(asset.getCurrentCreators());current.remove(role);asset.setCurrentCreators(current);
        asset.getPendingCreators().put(role,new ArrayList<>(names));
    }

    /** Reentry uses the same persisted source checkpoints, never replays completed source calls. */
    public Result execute(BookTaskDrafts.State state, BookMetadataLookupPlan lookup,
                          List<String> requiredFields, boolean coverAvailable, Runnable cancellation) throws Exception {
        Objects.requireNonNull(state); Objects.requireNonNull(lookup); Objects.requireNonNull(cancellation);
        cancellation.run();
        var scope = lookup.scope(state.runId(),state.taskId(),state.inputHash());
        var results = recovery.execute(lookup,scope,cancellation);
        cancellation.run();
        if (results.needsSelection()) return new Result(results,state,null);
        if (!results.sources().stream().map(BookMetadataStage.SourceResult::sourceId).toList()
                .equals(lookup.queries().stream().map(query -> query.source().sourceId()).toList()))
            throw new IllegalStateException("资料结果与本次查询来源不一致");
        var patches = new ArrayList<EnrichmentResult>();
        for (int index = 0; index < results.sources().size(); index++) {
            var source = results.sources().get(index);
            if (source.result().status() == BookMetadataPlugin.Status.FOUND)
                patches.add(new EnrichmentResult(source.sourceId(),source.result().fields(),lookup.queries().get(index).priority()));
        }
        var resolved = BookMetadataResolution.resolve(patches,state.asset(),state.book(),requiredFields,coverAvailable);
        cancellation.run();
        return new Result(results,drafts.commit(state),resolved);
    }
}
