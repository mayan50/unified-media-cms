package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.content.BookCoverQuality;
import com.unifiedmedia.cms.content.cover.GeneratedCoverPublication;
import java.util.*;

/** Fixed-workflow selection. Pending choices are domain results, not successful publication. */
public final class BookAssetSelection {
    private BookAssetSelection() {}
    public record Input(UUID runId,UUID taskId,UUID assetId,UUID versionId,
                        ResolvedMetadata metadata,List<MediaArtifactCandidate> candidates,
                        Map<String,AssetDecisionEngine.AssetSlot> slots,
                        Map<String,AssetDecisionEngine.AssetSelectionPolicy> policies,
                        Map<String,ManualLocks.Lock> manualLocks,String primarySlot,
                        boolean automationLocked,boolean coverLocked,GeneratedCoverPublication generated) {
        public Input {
            Objects.requireNonNull(runId);Objects.requireNonNull(taskId);Objects.requireNonNull(metadata);
            candidates=List.copyOf(candidates);slots=Map.copyOf(slots);policies=Map.copyOf(policies);
            manualLocks=Map.copyOf(manualLocks);
        }
    }
    public static AssetAssemblyOutcome select(Input input) {
        var candidates=input.candidates().stream().filter(candidate ->
                !input.slots().containsKey(candidate.slot())
                || input.generated()!=null && input.generated().manualStyleChange()
                    && input.generated().matchesOwner(input.assetId(),input.versionId())
                    && candidate.candidateId().equals(input.generated().candidateId())
                || candidate.slot().equals(input.primarySlot())
                || input.manualLocks().containsKey(candidate.slot())
                || !input.automationLocked() && !(candidate.role().toPersistedRole().orElse(null)==AssetRole.COVER && input.coverLocked()))
                .toList();
        var locks=ManualLocks.toEngineContract(input.manualLocks());
        if(input.versionId()!=null)candidates=BookCoverQuality.prefer(candidates,
                input.policies().getOrDefault(AssetSlots.COVER,AssetDecisionEngine.AssetSelectionPolicy.defaults()),
                locks.containsKey(AssetSlots.COVER));
        var metadata=new LinkedHashMap<String,String>();
        input.metadata().fields().forEach((key,value)->metadata.put(key,String.valueOf(value.value())));
        return AssetAssembler.assemble(new AssetAssembler.AssemblyInput(input.runId()+":"+input.taskId(),metadata,candidates,
                input.slots(),input.policies(),locks,input.primarySlot()),input.runId(),input.taskId());
    }
}
