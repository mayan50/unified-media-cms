package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import org.springframework.stereotype.Service;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Fixed metadata execution with committed source checkpoints between calls. */
@Service
public class BookMetadataRecovery {
    private final BookMetadataStage stage;
    private final BookMetadataCheckpointStore checkpoints;
    private final BookMetadataLookupPlan.Resources resources;

    public BookMetadataRecovery(BookMetadataStage stage, BookMetadataCheckpointStore checkpoints,
                                MetadataLookupCache cache,PipelineSecretResolver secrets) {
        this.stage = stage; this.checkpoints = checkpoints;
        this.resources=new BookMetadataLookupPlan.Resources(cache,reference->secrets.resolveSensitiveValue(reference)
                .orElseThrow(()->new PipelineSecretResolutionException("冻结的来源凭据不可用")));
    }

    public BookMetadataStage.Result execute(BookMetadataLookupPlan lookup, BookMetadataStage.RecoveryScope scope,
                                           Runnable cancellationCheckpoint) throws Exception {
        if (!lookup.fingerprint().equals(scope.configurationHash()))
            throw new IllegalArgumentException("恢复配置与冻结查询不一致");
        cancellationCheckpoint.run();
        var selected = checkpoints.decisionResume(scope);
        if (selected.isPresent()) {
            var saved = selected.get();
            if (!saved.lookup().sources().equals(lookup.sources()))
                throw new IllegalStateException("资料选择与本次冻结来源不一致");
            var decisionScope = saved.checkpoint().scope();
            return executeRemaining(saved.lookup(), decisionScope, saved.checkpoint(),
                    checkpoints.manuallyAdoptedSources(decisionScope), cancellationCheckpoint);
        }
        var checkpoint = checkpoints.loadOrCreate(scope, lookup);
        return executeRemaining(lookup, scope, checkpoint, Set.of(), cancellationCheckpoint);
    }

    public BookMetadataStage.Result resume(BookMetadataStage.RecoveryScope scope,
                                          Runnable cancellationCheckpoint) throws Exception {
        cancellationCheckpoint.run();
        var saved = checkpoints.load(scope);
        return executeRemaining(saved.lookup(), scope, saved.checkpoint(),
                checkpoints.manuallyAdoptedSources(scope), cancellationCheckpoint);
    }

    private BookMetadataStage.Result executeRemaining(BookMetadataLookupPlan lookup, BookMetadataStage.RecoveryScope scope,
                                                      BookMetadataStage.Checkpoint checkpoint,
                                                      Set<String> manuallyAdoptedSources,
                                                      Runnable cancellationCheckpoint) throws Exception {
        var result = stage.resume(lookup.sources(), scope, checkpoint, BookMetadataStage.QueryEvidence.fromLookup(lookup),
                source -> lookup.input(source, resources, cancellationCheckpoint),
                (source, sourceResult) -> checkpoints.record(scope, lookup, source, sourceResult),
                source -> checkpoints.reserveAttempt(scope, lookup, source), cancellationCheckpoint);
        if (manuallyAdoptedSources.isEmpty()) return result;

        // The manual transaction already wrote the chosen draft. Keep the completion signal
        // without producing another metadata patch or treating an empty plugin result as trusted.
        var adopted = new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND, Map.of(), null, true, List.of(), null);
        var sources = result.sources().stream().map(source -> manuallyAdoptedSources.contains(source.sourceId())
                ? new BookMetadataStage.SourceResult(source.sourceId(), adopted, source.displayName())
                : source).toList();
        return new BookMetadataStage.Result(sources, false);
    }
}
