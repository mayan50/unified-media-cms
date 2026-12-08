package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.content.cover.GeneratedCoverPublication;
import com.unifiedmedia.cms.pipeline.core.TargetConflictChoice;
import com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Explicit publication identity and authorizations; no executable node state. */
public record PublicationOwner(UUID assetId, UUID versionId, String conversionInputHash,
                               GeneratedCoverPublication generatedCover, Set<String> manualAttachmentPaths,
                               java.util.Map<String,com.unifiedmedia.cms.pipeline.core.MediaSourceReference> recoverySources,
                               TargetConflictPolicy conflictPolicy,
                               TargetConflictChoice conflictChoice,
                               TargetConflictPendingException.ConflictSnapshot conflictSnapshot,
                               Instant sourceModifiedAt) {
    public PublicationOwner(UUID assetId,UUID versionId,String conversionInputHash,GeneratedCoverPublication generatedCover,Set<String> manualAttachmentPaths){
        this(assetId,versionId,conversionInputHash,generatedCover,manualAttachmentPaths,java.util.Map.of(),null,null,null,null);
    }
    public PublicationOwner(UUID assetId,UUID versionId,String conversionInputHash,GeneratedCoverPublication generatedCover,Set<String> manualAttachmentPaths,
                            java.util.Map<String,com.unifiedmedia.cms.pipeline.core.MediaSourceReference> recoverySources){
        this(assetId,versionId,conversionInputHash,generatedCover,manualAttachmentPaths,recoverySources,null,null,null,null);
    }
    public PublicationOwner(UUID assetId, UUID versionId, String conversionInputHash,
                            GeneratedCoverPublication generatedCover, Set<String> manualAttachmentPaths,
                            java.util.Map<String,com.unifiedmedia.cms.pipeline.core.MediaSourceReference> recoverySources,
                            TargetConflictPolicy conflictPolicy,
                            TargetConflictChoice conflictChoice,
                            TargetConflictPendingException.ConflictSnapshot conflictSnapshot) {
        this(assetId, versionId, conversionInputHash, generatedCover, manualAttachmentPaths, recoverySources, conflictPolicy, conflictChoice, conflictSnapshot, null);
    }
    public PublicationOwner {
        Objects.requireNonNull(assetId, "Publication requires an asset owner");
        manualAttachmentPaths = Set.copyOf(manualAttachmentPaths);
        recoverySources=java.util.Map.copyOf(recoverySources);
    }

    public PublicationOwner withConflict(TargetConflictPolicy policy, TargetConflictChoice choice) {
        return new PublicationOwner(assetId, versionId, conversionInputHash, generatedCover, manualAttachmentPaths, recoverySources, policy, choice, null, sourceModifiedAt);
    }

    public PublicationOwner withConflict(TargetConflictPolicy policy, TargetConflictChoice choice,
                                         TargetConflictPendingException.ConflictSnapshot snapshot) {
        return new PublicationOwner(assetId, versionId, conversionInputHash, generatedCover, manualAttachmentPaths, recoverySources, policy, choice, snapshot, sourceModifiedAt);
    }

    public PublicationOwner withSourceModifiedAt(Instant modifiedAt) {
        return new PublicationOwner(assetId, versionId, conversionInputHash, generatedCover, manualAttachmentPaths, recoverySources, conflictPolicy, conflictChoice, conflictSnapshot, modifiedAt);
    }

    public boolean isManualAttachmentPath(String path) {
        return path != null && manualAttachmentPaths.contains(path);
    }
}
