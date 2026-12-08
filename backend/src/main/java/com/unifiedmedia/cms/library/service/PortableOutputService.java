package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.library.manifest.*;
import com.unifiedmedia.cms.library.sidecar.SidecarModels;
import com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter;
import com.unifiedmedia.cms.library.store.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.product.BookTaskPublicationWorkflow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.Files;
import java.util.*;

/** Portable metadata is also written for arbitrary output directories, without adding a library configuration. */
@Service
@RequiredArgsConstructor
public class PortableOutputService {
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetFileRepository files;
    private final AssetAttachmentRepository attachments;
    private final LibraryPublicationIndexer indexer;
    private final LibraryStoreFactory stores;
    private final ManifestCodec codec;
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporary;
    private final WorkSidecarWriter sidecarWriter;

    @Transactional
    public void write(UUID assetId,UUID versionId,BookTaskPublicationWorkflow.Plan output) {
        write(assetId,versionId,output,null);
    }
    @Transactional
    public void write(UUID assetId,UUID versionId,BookTaskPublicationWorkflow.Plan output,com.unifiedmedia.cms.product.ConfirmedFragments.Part fragment) {
        if(output.sourceAction()==SourceFileAction.NONE)return;
        if(fragment!=null)assets.lockContentOwner(assetId).orElseThrow();
        var node=nodes.findById(output.outputStorageNode()).orElseThrow();var adapter=adapters.getAdapter(node.getProviderType());
        String root=adapter.canonicalPath(node,output.outputDirectory());
        var store=stores.formalStore(node.getId(),root);var relative=new StorageMetadataLocationStore(node,adapter,root);
        var version=versions.findById(versionId).orElseThrow();var asset=assets.findById(assetId).orElseThrow();
        var adopted=indexer.adopted(version,asset);String title=fragment==null?adopted.get("title").toString():fragment.title();adopted.put("title",title);
        var body=new ArrayList<CollectionManifest.FilePortable>();
        for(var file:files.findByAssetId(assetId)) {
            if(!node.getId().equals(file.getStorageNodeId())||!"ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))
                    ||!Objects.equals(version.getRegistrationIdentity().get("rawHash"),file.getContentHash())
                    ||!file.getRemotePath().startsWith(root.replaceAll("/+$","")+"/"))continue;
            body.add(new CollectionManifest.FilePortable(null,relative.relativePath(file.getRemotePath()),file.getFileName(),
                    file.getContentHash(),file.getFileSize(),file.getMediaFormat(),file.getMimeType(),"FORMAL_MEDIA",body.size(),null));
        }
        if(body.isEmpty())throw new IllegalStateException("原书归档结果尚未登记，未生成空规范清单");
        String workDir=WorkDirectoryLayout.workDirOf(body.get(0).rootRelativePath());
        String coverFileName=null;
        String coverSha256=null;
        if(version.getCoverAttachmentId()!=null) {
            var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();var imageNode=image.getStorageNode();
            var file=VfsFile.builder().storageNodeId(imageNode.getId()).remotePath(image.getRelativePath()).fileName(image.getFileName()).build();
            var imageAdapter=adapters.getAdapter(imageNode.getProviderType());
            var borrowed=imageAdapter.downloadToSandbox(imageNode,file,"library-cover");
            try {
                if(Files.size(borrowed)>32L*1024*1024)throw new IllegalArgumentException("封面超过32MiB");
                byte[] bytes=Files.readAllBytes(borrowed);String name=image.getFileName();
                String ext=name.substring(name.lastIndexOf('.')+1).replaceAll("[^A-Za-z0-9]","");
                if(ext.isBlank()||ext.length()>8)ext="jpg";
                String locator=WorkDirectoryLayout.workCoverPath(workDir,ext);
                if(!store.exists(locator)||!java.util.Arrays.equals(store.read(locator),bytes)) {
                    store.write(locator,bytes);
                }
                coverFileName=WorkDirectoryLayout.fileNameOf(locator);
                coverSha256=codec.sha256(bytes);
            }catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
            finally {if(!imageAdapter.isLocalZeroCopy())temporary.releaseFile(borrowed);}
        }
        var part=fragment==null?null:new SidecarModels.Coordinate(fragment.kind(),fragment.ordinal(),fragment.title());
        var itemEntries=new ArrayList<WorkSidecarWriter.ItemEntry>();
        for(var bf:body) {
            var af=com.unifiedmedia.cms.entity.AssetFile.builder()
                    .fileName(bf.fileName()).mediaFormat(bf.mediaFormat()).fileSize(bf.size()).contentHash(bf.sha256()).build();
            itemEntries.add(new WorkSidecarWriter.ItemEntry(
                    bf.rootRelativePath(),af,version,version.getEdition(),null,part));
        }
        sidecarWriter.writePackage(store,workDir,"BOOK",assetId,versionId,adopted,coverFileName,coverSha256,itemEntries);
    }
}
