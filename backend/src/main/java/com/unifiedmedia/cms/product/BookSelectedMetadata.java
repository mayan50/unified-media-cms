package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import java.util.*;

/** Adoption of an already selected result. Never performs a provider or internet lookup. */
public final class BookSelectedMetadata {
    private BookSelectedMetadata() {}

    public record Snapshot(String path, String contentHash, SelectedMetadata metadata) {
        public Snapshot {
            if (path == null || path.isBlank() || contentHash == null || !contentHash.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("选定资料缺少文件身份");
            Objects.requireNonNull(metadata);
        }
        @Override public String toString() { return "SelectedMetadataSnapshot"; }
    }
    public record Result(EnrichmentResult metadata, MediaArtifactCandidate cover, boolean invalidCover) {}

    public static Result adopt(Snapshot snapshot, VfsFile file, List<?> extracted,
                               ArtifactSourceRegistry sources) {
        Objects.requireNonNull(snapshot); Objects.requireNonNull(sources);
        if (file == null || !snapshot.contentHash().equals(file.getContentHash())
                || !snapshot.path().equals(file.getRemotePath()))
            throw new IllegalStateException("文件已变化，未采用旧的选定资料；请重新确认后整理");
        var selected = snapshot.metadata();
        var fields = new LinkedHashMap<>(MetadataPatchMerger.mergeValues(extracted,Confidence.MEDIUM));
        fields.putAll(selected.fields());
        var patch = new EnrichmentResult("selected-metadata",fields,1000);
        var cover = selected.fields().get("coverUrl");
        if (cover == null || !(cover.value() instanceof String url) || url.isBlank())
            return new Result(patch,null,false);
        try {
            var reference = MediaSourceReference.parse(url);
            var candidate = new MediaArtifactCandidate("selected-cover",MediaCategory.IMAGE,MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.COVER),AssetSlots.COVER,selected.source(),selected.externalId(),reference,
                    1.0,List.of(),null,"selected-cover.jpg",null,Map.of(),false,null);
            sources.registerRemote(candidate.candidateId(),reference);
            return new Result(patch,candidate,false);
        } catch (IllegalArgumentException invalid) {
            return new Result(patch,null,true);
        }
    }
}
