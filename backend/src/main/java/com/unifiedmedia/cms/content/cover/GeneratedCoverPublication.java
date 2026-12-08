package com.unifiedmedia.cms.content.cover;

import java.util.UUID;

/** Task-local producer proof consumed by the existing attachment publisher. No global cache. */
public record GeneratedCoverPublication(UUID versionId, String contentHash, CoverStyleSettings options,
                                        UUID replacesAttachmentId, Long expectedVersionRevision, boolean manualStyleChange,
                                        UUID workId,Long expectedWorkRevision) {
    public String candidateId() {
        return "generated-cover-" + (workId == null ? versionId : workId) + "-" + contentHash;
    }
    public boolean matchesOwner(UUID assetId, UUID contentVersionId) {
        return workId == null ? versionId.equals(contentVersionId) : workId.equals(assetId);
    }
    public GeneratedCoverPublication(UUID versionId,String contentHash,CoverStyleSettings options,UUID old,Long revision,boolean manual) {this(versionId,contentHash,options,old,revision,manual,null,null);}
    public GeneratedCoverPublication(UUID versionId,String contentHash) {this(versionId,contentHash,null,null,null,false);}
    public GeneratedCoverPublication(UUID versionId,String contentHash,CoverStyleSettings options,UUID old,Long revision) {this(versionId,contentHash,options,old,revision,false);}
    public GeneratedCoverPublication {
        if((versionId==null && workId==null) || (workId!=null && (versionId!=null || replacesAttachmentId==null || expectedWorkRevision==null))
                || contentHash==null || !contentHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("生成封面发布证据不合法");
    }
}
