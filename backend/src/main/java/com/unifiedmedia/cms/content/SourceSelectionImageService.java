package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.service.SourceArbitrationCommandService;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Prepare chosen author facts and cover before the source command commits. No HTTP inside DB transactions. */
@Service @RequiredArgsConstructor
public class SourceSelectionImageService {
    private final SourceArbitrationCommandService commands;
    private final PipelineTaskRepository tasks;
    private final PipelineRunRepository runs;
    private final BookContentLocation location;
    private final VerifiedFilePublication publication;
    private final SourceImagePreparation sourceImages;
    private final BookCoverReuse coverReuse;
    private final com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock publicationLocks;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    private final com.unifiedmedia.cms.product.AuthorProfileEnrichment authorProfiles;

    public SourceArbitrationCommandService.ApplyResult apply(SourceArbitrationCommandService.ApplyCommand command) {
        if(command.detailDraft() instanceof BookDetailDraft book&&book.getExtraData()!=null
                &&book.getExtraData().containsKey("authorProfiles")) {
            commands.lockForSourcePublication(command);
            authorProfiles.completeDraft(command.source(),command.assetDraft(),book,()->commands.lockForSourcePublication(command));
        }
        String url=command.assetDraft()==null?null:command.assetDraft().getCoverUrl();
        if(url==null || url.isBlank()) return commands.applySourceSelection(command);
        commands.lockForSourcePublication(command); // reject stale/cancelled requests before any network I/O
        var task=tasks.findById(command.taskId()).orElseThrow(()->new IllegalArgumentException("任务不存在"));
        if(command.assetId()==null || !command.assetId().equals(task.getAssetId()))
            throw new IllegalStateException("任务归属已变化，未采用资料");
        var run=task.getRunId()==null?null:runs.findById(task.getRunId()).orElseThrow(()->new IllegalStateException("运行不存在"));
        Object snapshot=run==null || run.getJobConfigsSnapshot()==null?null:run.getJobConfigsSnapshot().get(
                com.unifiedmedia.cms.pipeline.payload.PipelineKeys.MANAGED_RESOURCE_LOCATION);
        // The product freezes this destination as an object, not as a string path.
        BookContentLocation.Target destination;
        if(snapshot!=null) {
            try { destination=location.fromSnapshot(mapper.writeValueAsString(snapshot)); }
            catch(java.io.IOException invalid) { throw new IllegalStateException("运行资源位置不可用"); }
        } else destination=location.target();
        try (var image=sourceImages.fetch(url)) {
            var result=new AtomicReference<SourceArbitrationCommandService.ApplyResult>();
            Runnable publish=()->{
            String extension=image.extension();
            String relative="task-images/"+task.getId()+"/cover-"+UUID.randomUUID()+"."+extension;
            var fileCommand=VfsSaveCommand.fromSandbox(image.file().toFile(),MediaCategory.IMAGE,AssetRole.COVER,
                    TargetEntityType.ASSET_ATTACHMENT,"cover."+extension).withTargetRelativePath(relative);
            var context=new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(
                    command.assetId(),null,null,null,java.util.Set.of(relative));
            publication.publishFile(fileCommand,destination.node(),StoragePaths.join(destination.node(),destination.directory(),relative),context,
                    (ignored,file,unused)->{
                            result.set(commands.applySourceSelectionWithCover(command,file,destination.node()));
                    },()->commands.lockForSourcePublication(command));
            };
            if(task.getContentVersionId()!=null) {
                String hash=DigestUtil.computeContentHash(image.file());
                if(hash==null)throw new IllegalStateException("无法核对来源图片");
                long size;
                try {size=java.nio.file.Files.size(image.file());}catch(java.io.IOException invalid){throw new IllegalStateException("来源图片无法读取");}
                publicationLocks.runCoverContent(command.assetId(),hash,()->{
                    if(!coverReuse.apply(command.assetId(),hash,size,()->commands.lockForSourcePublication(command),existing->{
                        var node=existing.getStorageNode();
                        var file=VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(existing.getRelativePath())
                                .fileName(existing.getFileName()).mimeType(existing.getMimeType()).contentHash(hash).size(size).build();
                        result.set(commands.applySourceSelectionWithCover(command,file,node));
                    }))publish.run();
                });
            } else publish.run(); // Unregistered inputs retain their private task/input ownership until transfer.
            if(result.get()==null)throw new IllegalStateException("资料采用未完成，请刷新后重试");
            return result.get();
        }
    }
}
