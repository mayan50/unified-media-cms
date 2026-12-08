package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import org.springframework.stereotype.Service;
import java.util.*;

/** Direct extension call and host-owned acceptance. No executable node or port adaptation. */
@Service
public final class BookTaskSupplementStage {
    private final BookSupplementConfiguration configurations;
    private final BookTaskDrafts drafts;
    private final BookSupplementCheckpointStore checkpoints;
    private final com.unifiedmedia.cms.pipeline.spi.VocabularyProvider vocabulary;
    public BookTaskSupplementStage(BookSupplementConfiguration configurations,BookTaskDrafts drafts,
                                   BookSupplementCheckpointStore checkpoints) {
        this(configurations,drafts,checkpoints,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public BookTaskSupplementStage(BookSupplementConfiguration configurations,BookTaskDrafts drafts,
                                   BookSupplementCheckpointStore checkpoints,
                                   com.unifiedmedia.cms.pipeline.spi.VocabularyProvider vocabulary) {
        this.configurations=configurations;this.drafts=drafts;this.checkpoints=checkpoints;
        this.vocabulary=vocabulary;
    }
    public record Result(BookSupplementPlugin.Status status,Set<String> adoptedFields,BookTaskDrafts.State drafts) {
        public Result { adoptedFields=Set.copyOf(adoptedFields); }
    }
    public Result execute(BookTaskDrafts.State state,BookSupplementConfiguration.Plan plan,BookDocument document,
                          Runnable cancellation) {
        Objects.requireNonNull(state);Objects.requireNonNull(plan);Objects.requireNonNull(document);
        Objects.requireNonNull(cancellation).run();
        var view=BookSupplementAcceptance.view(state);
        if(view.locked())return new Result(BookSupplementPlugin.Status.LOCKED,Set.of(),state);
        if(vocabulary!=null)view=new com.unifiedmedia.cms.pipeline.core.OrganizerMetadataView(view.values(),view.lockedFields(),false,
                vocabulary.snapshot("BOOK"));
        var capability=configurations.require(plan);
        var plugin=(BookSupplementPlugin)capability.plugin();
        boolean ai=plan.requirements().contains(BookExtension.Requirement.AI);
        boolean search=plan.requirements().contains(BookExtension.Requirement.WEB_SEARCH);
        if(ai&&(capability.ai()==null||capability.memo()==null)||search&&capability.search()==null)
            throw new IllegalStateException("资料补充依赖服务不可用");
        var reservation=checkpoints.reserve(state,plan);
        var proposal=reservation.completed();
        if(proposal==null) {
            try {
                proposal=Objects.requireNonNull(plugin.supplement(new BookSupplementPlugin.Input(document,view,plan.settings().values(),
                ai?capability.ai():null,ai?capability.memo():null,search?capability.search():null,
                new AiCapability.Context(state.runId(),state.taskId(),plan.executionPurpose()),()->{cancellation.run();return false;})));
                // Validate the entire proposal before checkpointing or mutating the draft.
                // Invalid plugin output obeys the same failure policy as an unsuccessful call.
                if(proposal.status()==BookSupplementPlugin.Status.ENRICHED)
                    view.accept(proposal.metadata(),plan.extensionId());
            } catch(RuntimeException failure) {
                checkpoints.failed(state,plan,reservation);
                cancellation.run();
                BookExecutionCancellation.rethrowIfCancelled(failure);
                throw new BookSupplementFailure("资料补充插件调用失败，已有资料保留；本次不会重复调用");
            }
            checkpoints.complete(state,plan,reservation,proposal);
        }
        cancellation.run();
        if(proposal.status()!=BookSupplementPlugin.Status.ENRICHED)
            return new Result(proposal.status(),Set.of(),state);
        var accepted=BookSupplementAcceptance.commit(drafts,state,view,proposal.metadata(),plan.extensionId(),cancellation);
        return new Result(accepted.fields().isEmpty()?BookSupplementPlugin.Status.NO_ADDITIONS:BookSupplementPlugin.Status.ENRICHED,
                accepted.fields(),accepted.state());
    }
}
