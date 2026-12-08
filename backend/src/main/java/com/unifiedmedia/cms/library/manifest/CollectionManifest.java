package com.unifiedmedia.cms.library.manifest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/** Versioned, portable package metadata. V2 files are relative to the selected media root.
 * No credentials, download URLs, database IDs or old machine paths are needed to scan the package.
 * storageName remains readable for internal V1 metadata, but is not used by directory scanning.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CollectionManifest(
        String kind,
        int manifestVersion,
        String exportedAt,
        LibraryPortable library,
        GroupPortable group,
        List<EntryPortable> entries,
        List<FilePortable> groupFiles
) {
    public static final String KIND = "umc-collection-manifest";
    public static final int CURRENT_VERSION = 2;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LibraryPortable(String name, List<String> allowedMediaTypes) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GroupPortable(
            String workKey,
            String groupKey,
            String title,
            String mediaType,
            String organizationMode,
            String status,
            Map<String, Object> versionTraits,
            Map<String, Object> sourceSnapshot,
            Map<String, Object> adoptedMetadata,
            List<String> lockedFields,
            boolean automationLocked,
            int revision,
            CoverPortable cover
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CoverPortable(String relativePath, String sha256) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EntryPortable(
            String sourceKey,
            String displayName,
            int position,
            Map<String, Object> coverage,
            Map<String, Object> traits,
            Map<String, Object> publicationMetadata,
            List<String> lockedFields,
            List<FilePortable> files
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FilePortable(
            String storageName,
            String rootRelativePath,
            String fileName,
            String sha256,
            long size,
            String mediaFormat,
            String mimeType,
            String role,
            int position,
            String coverageNote,
            Map<String,Object> supplement
    ) {
        public FilePortable { supplement=SupplementMetadata.from(supplement); }
        public FilePortable(String storageName,String rootRelativePath,String fileName,String sha256,long size,
                            String mediaFormat,String mimeType,String role,int position,String coverageNote) {
            this(storageName,rootRelativePath,fileName,sha256,size,mediaFormat,mimeType,role,position,coverageNote,Map.of());
        }
    }
}
