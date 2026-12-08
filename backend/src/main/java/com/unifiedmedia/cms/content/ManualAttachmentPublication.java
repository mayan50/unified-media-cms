package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.service.AssetAttachmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.Files;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Human uploads use the same managed location, verified publication and durable cleanup as generated resources. */
@Service @RequiredArgsConstructor
public class ManualAttachmentPublication {
    private final BookContentLocation location;
    private final VerifiedFilePublication publication;
    private final TemporaryFileService temporary;
    private final AssetRepository assets;
    private final AssetAttachmentRepository attachments;
    private final AssetAttachmentService projection;
    private final BookCoverReuse coverReuse;
    private final com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock publicationLocks;
    private final BookVersionAttachmentService versionImages;
    private final BookVersionMetadataService versionMetadata;
    private final org.springframework.transaction.PlatformTransactionManager transactions;
    @Value("${spring.servlet.multipart.max-file-size:1MB}") private DataSize maxFileSize;

    public AssetAttachment upload(UUID assetId,MultipartFile file,String roleName,String language) {
        AssetRole role;
        try { role=AssetRole.valueOf(roleName); }
        catch (RuntimeException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"附件角色不合法"); }
        if (role.isMainFile()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"主文件不能作为附件上传");
        if (file==null || file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"文件不能为空");
        long limit=maxFileSize.toBytes();
        if (limit<=0 || file.getSize()>limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"附件超过允许的上传大小");
        if (!assets.existsById(assetId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"作品不存在");
        UUID versionId=new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{
            var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalArgumentException("作品不存在"));
            var version=versionMetadata.selected(owner);return version==null?null:version.getId();
        });
        String original=file.getOriginalFilename();
        int dot=original==null ? -1 : original.lastIndexOf('.');
        String rawExtension=dot<0 ? "bin" : original.substring(dot+1).toLowerCase(Locale.ROOT);
        String extension=rawExtension.matches("[a-z0-9]{1,16}")?rawExtension:"bin";
        String name=role.name().toLowerCase(Locale.ROOT)+"-"+UUID.randomUUID()+"."+extension;
        String displayName=displayName(original,name);
        var staging=temporary.createStagingFile();
        try {
            long copied=0;
            try(var input=file.getInputStream();var output=Files.newOutputStream(staging)) {
                byte[] buffer=new byte[8192];int count;
                while((count=input.read(buffer))!=-1) {
                    copied+=count;
                    if (copied>limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"附件超过允许的上传大小");
                    output.write(buffer,0,count);
                }
            }
            if (copied==0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"文件不能为空");
            if("artwork".equals(role.getTab())) {
                try {
                    String mime=new org.apache.tika.Tika().detect(staging);
                    if(!mime.startsWith("image/"))throw new IllegalArgumentException();
                    CoverImageDimensions.inspect(staging);
                } catch(Exception invalid){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择可读取的图片");}
            }
            var result=new AtomicReference<AssetAttachment>();
            var primary=new AtomicReference<Boolean>();
            Runnable publish=()->{
            var target=location.target();
            String relative="attachments/"+assetId+"/"+name;
            String path=StoragePaths.join(target.node(),target.directory(),relative);
            var command=VfsSaveCommand.fromSandbox(staging.toFile(),MediaCategory.categoryOf(MediaFormat.fromExtension(extension)),role,TargetEntityType.ASSET_ATTACHMENT,name)
                    .withTargetRelativePath(relative);
            var publicationContext=new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(
                    assetId,versionId,null,null,java.util.Set.of(relative));
            publication.publishFile(command,target.node(),path,publicationContext,(cmd,saved,authorization)->{
                    var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("作品已删除"));
                    boolean first=versionId==null && attachments.findByAssetIdAndAttachmentRole(assetId,role.name()).isEmpty();
                    var attachment=attachments.saveAndFlush(AssetAttachment.builder().asset(owner).storageNode(target.node())
                            .attachmentRole(role.name()).fileName(displayName).relativePath(saved.getRemotePath())
                            .contentHash(saved.getContentHash()).fileSize(saved.getSize()).mimeType(saved.getMimeType())
                            .isPrimary(first).language(language).build());
                    if(versionId!=null) {
                        versionImages.link(owner,versionId,attachment,false);
                        // This newly-created row is not shared; return the edition's
                        // primary state immediately. Later selection uses edition links.
                        primary.set(versionImages.isPrimary(versionImages.require(owner,versionId),attachment));
                        var version=versionImages.require(owner,versionId);
                        if("COVER".equals(role.name()) && attachment.getId().equals(version.getCoverAttachmentId()))
                            version.getLockedFields().add("coverUrl");
                    }
                    else {
                        if(first && "BOOK".equals(owner.getMediaType()) && role==AssetRole.COVER)
                            versionImages.selectCover(owner,null,attachment.getId());
                        else projection.syncRoleFieldInTransaction(assetId,role.name());
                        primary.set(versionImages.isPrimary(owner,null,attachment));
                    }
                    result.set(attachment);
            });
            };
            if(role==AssetRole.COVER) {
                String hash=DigestUtil.computeContentHash(staging);
                if(hash==null)throw new IllegalStateException("无法核对上传图片");
                long size=copied;
                publicationLocks.runCoverContent(assetId,hash,()->{
                    if(!coverReuse.apply(assetId,hash,size,()->{},existing->{
                        var owner=assets.findById(assetId).orElseThrow();
                        if(versionId!=null)versionImages.link(owner,versionId,existing,false);
                        primary.set(versionImages.isPrimary(owner,versionId==null?null:versionImages.require(owner,versionId),existing));
                        result.set(existing);
                    }))publish.run();
                });
            } else publish.run();
            if (result.get()==null) throw new IllegalStateException("附件发布结果不存在");
            result.get().setIsPrimary(primary.get());
            return result.get();
        } catch (ResponseStatusException failure) { throw failure; }
        catch (Exception failure) { throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"附件保存失败，请检查资源存储与权限后重试"); }
        finally { temporary.releaseFile(staging); }
    }

    private static String displayName(String original,String fallback) {
        if(original==null)return fallback;
        String leaf=original.replace('\\','/');leaf=leaf.substring(leaf.lastIndexOf('/')+1).replaceAll("[\\p{Cc}\\p{Cf}]","").strip();
        if(leaf.isBlank()||leaf.equals(".")||leaf.equals(".."))return fallback;
        if(leaf.length()<=255)return leaf;
        int dot=leaf.lastIndexOf('.');String suffix=dot>0&&leaf.length()-dot<=17?leaf.substring(dot):"";
        int[] points=leaf.codePoints().limit(220).toArray();
        return new String(points,0,points.length)+suffix;
    }
}
