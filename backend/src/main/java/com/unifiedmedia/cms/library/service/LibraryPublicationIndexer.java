package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.product.BookTaskPublicationWorkflow;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Adds library membership to the original organizer's committed files, without copying assets or bodies. */
@Service
@RequiredArgsConstructor
public class LibraryPublicationIndexer {
    private final MediaLibraryDirectoryRepository directories;
    private final MediaLibraryRepository libraries;
    private final CollectionGroupRepository groups;
    private final CollectionEntryRepository entries;
    private final CollectionFileRepository links;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetFileRepository files;
    private final AssetAttachmentRepository attachments;
    private final CollectionMetadataService metadata;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry adapters;
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporary;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Transactional
    public Optional<UUID> registerVersion(UUID versionId,BookTaskPublicationWorkflow.Plan output) {
        return register(versions.findById(versionId).orElseThrow().getAssetId(),versionId,output);
    }

    @Transactional
    public boolean sync(UUID groupId,UUID versionId) {
        return sync(groupId, versionId, null);
    }

    @Transactional
    public boolean sync(UUID groupId, UUID versionId, java.nio.file.Path stagedCover) {
        var group=groups.findById(groupId).orElseThrow();
        var version=versions.findById(versionId).orElseThrow();
        if(!group.getAdoptedMetadata().containsKey("coverRelativePath")&&version.getCoverAttachmentId()!=null) {
            var cover=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
            String name = cover.getFileName();
            String ext = name.substring(name.lastIndexOf('.') + 1).replaceAll("[^A-Za-z0-9]", "");
            byte[] publishedBytes = publishedCoverBytes(stagedCover, cover.getContentHash());
            if (publishedBytes != null) {
                return "SYNCED".equals(metadata.storeCover(groupId, publishedBytes, ext).get("syncState"));
            }
            var node=cover.getStorageNode();
            var file=com.unifiedmedia.cms.pipeline.core.VfsFile.builder().storageNodeId(node.getId())
                    .providerType(node.getProviderType()).remotePath(cover.getRelativePath()).fileName(cover.getFileName()).size(cover.getFileSize()).build();
            var local=adapters.getAdapter(node.getProviderType()).downloadToSandbox(node,file,"library-cover");
            try {
                if(java.nio.file.Files.size(local)>32L*1024*1024)throw new IllegalArgumentException("封面超过32MiB");
                return "SYNCED".equals(metadata.storeCover(groupId,java.nio.file.Files.readAllBytes(local),ext).get("syncState"));
            }catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
            finally {if(!"LOCAL".equalsIgnoreCase(node.getProviderType()))temporary.releaseFile(local);}
        }
        return "SYNCED".equals(metadata.syncManifest(groupId).get("syncState"));
    }

    private byte[] publishedCoverBytes(java.nio.file.Path stagedCover, String attachmentHash) {
        if (stagedCover == null || attachmentHash == null
                || !java.nio.file.Files.isRegularFile(stagedCover, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
        int coverLimit = 32 * 1024 * 1024;
        try (var in = java.nio.file.Files.newInputStream(stagedCover, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (java.nio.file.Files.size(stagedCover) > coverLimit) return null;
            byte[] bytes = in.readNBytes(coverLimit + 1);
            return bytes.length <= coverLimit && attachmentHash.equals(DigestUtil.computeBytesHash(bytes)) ? bytes : null;
        } catch (java.io.IOException unavailable) {
            return null;
        }
    }

    @Transactional
    public Optional<UUID> register(UUID assetId,UUID versionId,BookTaskPublicationWorkflow.Plan output) {
        return register(assetId,versionId,output,null);
    }
    @Transactional
    public Optional<UUID> register(UUID assetId,UUID versionId,BookTaskPublicationWorkflow.Plan output,com.unifiedmedia.cms.product.ConfirmedFragments.Part fragment) {
        // Serialize creation of the same declared group without taking an asset lock ahead of its group.
        // Metadata sync locks group -> referenced asset; reversing that order deadlocks parallel parts.
        if(fragment!=null)jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,"fragment-publication:"+fragment.cohort());
        var roots=directories.findByStorageNodeId(output.outputStorageNode()).stream()
                .filter(d->"MEDIA_FORMAL".equals(d.getRole()))
                .filter(d->output.outputDirectory().equals(d.getRootPath())||output.outputDirectory().startsWith(d.getRootPath().replaceAll("/+$","")+"/"))
                .sorted(Comparator.comparingInt((MediaLibraryDirectory d)->d.getRootPath().length()).reversed()).toList();
        if(roots.isEmpty())return Optional.empty();
        var root=roots.get(0);var library=libraries.findById(root.getLibraryId()).orElseThrow();
        // REQ-LIBRARY-01 2026-11-17：库允许的媒体类型不再是入库硬门槛（图书可整理进视频类型库）。
        // 资料自身媒体类型保持真实——Asset/AssetContentVersion 不被改写，下方 sourceSnapshot 仍按 BOOK 登记；
        // allowedMediaTypes 仅保留为库的描述性配置，不参与登记、浏览或筛选。
        var version=versions.findById(versionId).orElseThrow();
        var rootPrefix=root.getRootPath().replaceAll("/+$","")+"/";
        // Nested MEDIA_FORMAL roots on one node are separate libraries even when one path nests the
        // other: only files whose deepest containing formal root is THIS root (or an equal-length
        // shared root) belong here. A file under a deeper child-library root must never register upward.
        var formalRoots=directories.findByStorageNodeId(output.outputStorageNode()).stream()
                .filter(d->"MEDIA_FORMAL".equals(d.getRole())).toList();
        var candidates=files.findByAssetId(assetId).stream().filter(file->versionId.equals(file.getContentVersionId())
                ||("ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))&&Objects.equals(file.getContentHash(),version.getRegistrationIdentity().get("rawHash")))).toList();
        // The original-vs-formal preference is scoped to THIS library root: an original archived
        // into another library must not suppress the current edition's body under this root,
        // otherwise retargeted reprocessing publishes a fresh edition but can never register it.
        boolean hasOriginal=candidates.stream().filter(file->ownedByThisRoot(file,root,formalRoots))
                .anyMatch(file->"ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole")));
        var eligible=candidates.stream().filter(file->!hasOriginal||"ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole")))
                .filter(file->ownedByThisRoot(file,root,formalRoots)).toList();
        if(eligible.isEmpty())return Optional.empty();
        var asset=assets.findById(assetId).orElseThrow();
        String key=fragment==null?"body-"+(version.getRegistrationHash()==null?version.getContentHash():version.getRegistrationHash())+"-"+version.getSourceFormat()
                :"parts-"+fragment.cohort()+"-"+version.getSourceFormat();
        var existing=fragment==null?groups.findByLibraryIdAndGroupKey(library.getId(),key):groups.lockByLibraryAndKey(library.getId(),key);
        var group=existing.orElseGet(()->{
            var adopted=adopted(version,asset);String title=fragment==null?adopted.get("title").toString():fragment.title();
            adopted.put("title",title);
            String identity=title+"\n"+String.join("\n",version.getAuthors());
            return groups.save(CollectionGroup.builder().libraryId(library.getId()).assetId(assetId)
                    .workKey(DigestUtil.computeBytesHash(identity.getBytes(StandardCharsets.UTF_8))).groupKey(key).title(title)
                    .organizationMode(fragment==null?"SINGLE":"VOLUME".equals(fragment.kind())?"VOLUMES":"CHAPTER".equals(fragment.kind())?"CHAPTERS":"PARTS")
                    .versionTraits(fragment==null?Map.of("sourceFormat",version.getSourceFormat()):Map.of("sourceFormat",version.getSourceFormat(),"fragment",Map.of("scopeHash",fragment.cohort(),"baseTitle",fragment.title(),"kind",fragment.kind(),"confirmed",true)))
                    .sourceSnapshot(Map.of("mediaType","BOOK","origin","organizer"))
                    .adoptedMetadata(adopted).metadataRevision(1).syncState("PENDING_SYNC").status("ACTIVE").build());
        });
        if(!assetId.equals(group.getAssetId()))throw new IllegalStateException("分段组对应另一作品，未合并已有归属");
        String entryKey=fragment==null?"document":"part-"+fragment.kind()+"-"+fragment.ordinal();
        var entry=entries.findByGroupIdAndSourceKey(group.getId(),entryKey).orElseGet(()->entries.save(CollectionEntry.builder()
                .groupId(group.getId()).sourceKey(entryKey).displayName(fragment==null?group.getTitle():group.getTitle()+" · "+fragment.ordinal())
                .position(fragment==null?0:fragment.ordinal()).coverage(fragment==null?Map.of():Map.of("ordinal",fragment.ordinal(),"kind",fragment.kind(),"continuity","UNKNOWN"))
                .traits(Map.of()).publicationMetadata(adopted(version,asset)).build()));
        int position=links.findByGroupIdOrderByPositionAsc(group.getId()).size();
        var linked=links.findByGroupIdOrderByPositionAsc(group.getId()).stream().map(CollectionFile::getAssetFileId).collect(java.util.stream.Collectors.toSet());
        for(var file:eligible) {
            if(!ownedByThisRoot(file,root,formalRoots))continue;
            if(linked.contains(file.getId()))continue;
            // collection_files.asset_file_id 全局唯一：同一物理文件只能属于一个库内作品。
            // 改过归属意向（如先按单本发布、后又声明为某作品的分段）时必须明确拒绝，
            // 否则约束冲突会退化成无法定位的“保存处理记录失败”。
            var elsewhere=links.findByAssetFileId(file.getId());
            if(elsewhere.isPresent())throw new IllegalStateException("文件「"+(file.getFileName()==null?file.getRemotePath():file.getFileName())
                    +"」已归入库内作品「"+groups.findById(elsewhere.get().getGroupId()).map(CollectionGroup::getTitle).orElse("另一作品")
                    +"」。同一文件只能属于一个库内作品，当前不支持在已入库作品之间搬移归属；"
                    +"可改用未归入库内的文件，或先删除该作品后再重新整理");
            links.save(CollectionFile.builder().groupId(group.getId()).entryId(entry.getId()).assetFileId(file.getId())
                    .contentSha256(file.getContentHash()).fileRole("FORMAL_MEDIA").position(position++).build());
        }
        if(fragment!=null) {
            var ordered=entries.findByGroupIdOrderByPositionAsc(group.getId()).stream().sorted(Comparator.comparingInt(CollectionEntry::getPosition)).toList();
            int number=0;for(var item:ordered)for(var link:links.findByEntryIdOrderByPositionAsc(item.getId())){link.setPosition(number++);links.save(link);}
            var present=ordered.stream().map(CollectionEntry::getPosition).collect(java.util.stream.Collectors.toSet());
            var traits=new LinkedHashMap<>(group.getVersionTraits());
            var expected=new TreeSet<Integer>(fragment.expectedOrdinals());expected.addAll(present);
            var missing=java.util.stream.IntStream.rangeClosed(expected.first(),expected.last()).filter(i->!present.contains(i)).boxed().toList();
            traits.put("fragmentCoverage",Map.of("present",present.stream().sorted().toList(),"missingExpected",missing,"continuity","UNKNOWN"));
            group.setVersionTraits(traits);group.setStatus(missing.isEmpty()?"ACTIVE":"PARTIAL");
            if(existing.isPresent())group.setMetadataRevision(group.getMetadataRevision()+1);
            group.setSyncState("PENDING_SYNC");groups.saveAndFlush(group);
        }
        return Optional.of(group.getId());
    }
    /**
     * Root ownership for nested formal roots: the file must sit under this root, and the deepest
     * MEDIA_FORMAL root containing it must not be a strictly deeper, different library root.
     * Two libraries sharing one identical root path co-own it (equal prefix length).
     */
    private boolean ownedByThisRoot(AssetFile file,MediaLibraryDirectory self,List<MediaLibraryDirectory> formalRoots) {
        if(!self.getStorageNodeId().equals(file.getStorageNodeId()))return false;
        String selfPrefix=self.getRootPath().replaceAll("/+$","");
        String path=file.getRemotePath().replaceAll("/+$","");
        if(!path.equals(selfPrefix)&&!path.startsWith(selfPrefix+"/"))return false;
        String deepest=formalRoots.stream()
                .map(d->d.getRootPath().replaceAll("/+$",""))
                .filter(prefix->path.equals(prefix)||path.startsWith(prefix+"/"))
                .max(Comparator.comparingInt(String::length)).orElse(null);
        return deepest==null||deepest.length()==selfPrefix.length();
    }

    Map<String,Object> adopted(AssetContentVersion version,Asset asset) {
            var adopted=new LinkedHashMap<String,Object>();String title=version.getTitleOverride()==null?asset.getTitle():version.getTitleOverride();
            adopted.put("title",title);adopted.put("author",String.join("、",version.getAuthors()));adopted.put("authors",version.getAuthors());
            if(version.getSubtitle()!=null&&!version.getSubtitle().isBlank())adopted.put("subtitle",version.getSubtitle());
            if(version.getOriginalTitle()!=null&&!version.getOriginalTitle().isBlank())adopted.put("originalTitle",version.getOriginalTitle());
            if(version.getAliases()!=null&&!version.getAliases().isEmpty())adopted.put("aliases",version.getAliases());
            if(version.getSummaryOverride()!=null)adopted.put("summary",version.getSummaryOverride());
            if(version.getOriginalSummary()!=null&&!version.getOriginalSummary().equals(version.getSummaryOverride()))adopted.put("originalSummary",version.getOriginalSummary());
            if(version.getTagline()!=null&&!version.getTagline().isBlank())adopted.put("tagline",version.getTagline());
            if(version.getPublishedDate()!=null&&!version.getPublishedDate().isBlank())adopted.put("publishedDate",version.getPublishedDate());
            if(version.getPublishYear()!=null)adopted.put("year",version.getPublishYear());
            if(version.getPublisher()!=null)adopted.put("publisher",version.getPublisher());
            if(version.getPublishers()!=null&&!version.getPublishers().isEmpty())adopted.put("publishers",version.getPublishers());
            if(version.getCountries()!=null&&!version.getCountries().isEmpty())adopted.put("countries",version.getCountries());
            if(version.getLanguage()!=null&&!version.getLanguage().isBlank())adopted.put("language",version.getLanguage());
            if(version.getAgeRating()!=null&&!version.getAgeRating().isBlank())adopted.put("ageRating",version.getAgeRating());
            if(version.getTranslator()!=null&&!version.getTranslator().isBlank())adopted.put("translator",version.getTranslator());
            if(version.getIsbn()!=null&&!version.getIsbn().isBlank())adopted.put("isbn",version.getIsbn());
            if(version.getPages()!=null)adopted.put("pages",version.getPages());
            if(version.getRating()!=null)adopted.put("rating",version.getRating());
            if(version.getCompletionStatus()!=null&&!version.getCompletionStatus().isBlank())adopted.put("completionStatus",version.getCompletionStatus());
            if(version.getSeriesName()!=null)adopted.put("series",version.getSeriesName());
            if(version.getSeriesNumber()!=null)adopted.put("seriesNumber",version.getSeriesNumber());
            if(version.getTotalBooks()!=null)adopted.put("totalBooks",version.getTotalBooks());
            adopted.put("tags",version.getTags().stream().map(Tag::getName).sorted().toList());
            adopted.put("categories",version.getCategories().stream().map(Category::getName).sorted().toList());
        return adopted;
    }

}
