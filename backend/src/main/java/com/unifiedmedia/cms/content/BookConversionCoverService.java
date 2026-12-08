package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.*;
import java.util.UUID;

/** Only the explicitly selected edition image is an input; no remote source lookup. */
@Service @RequiredArgsConstructor
public class BookConversionCoverService {
    private static final int MAX_BYTES=25*1024*1024;
    private final AssetContentVersionRepository versions;
    private final AssetAttachmentRepository attachments;
    private final VfsManager vfs;

    public record Cover(String uri,String hash,String mime,long size,boolean generated) {
        public Cover(String uri,String hash,String mime,long size) { this(uri,hash,mime,size,false); }
        @Override public String toString() { return "ConversionCover{resource=***}"; }
    }

    @Transactional(readOnly=true)
    public Cover describe(UUID asset,UUID version) {
        var edition=versions.findById(version).filter(v->asset.equals(v.getAssetId()))
                .orElseThrow(()->new IllegalStateException("转换版本不存在"));
        UUID selected=edition.getCoverAttachmentId();
        if(selected==null) return null;
        var image=attachments.findById(selected).orElseThrow(()->new IllegalStateException("版本封面记录缺失"));
        // Covers are work-owned, including refreshed images with no body membership.
        if(!asset.equals(image.getAsset().getId()) || !"COVER".equals(image.getAttachmentRole())
                || image.getContentHash()==null || !image.getContentHash().matches("[0-9a-f]{64}"))
            throw new IllegalStateException("版本封面校验信息不可用");
        long size=image.getFileSize()==null?-1:image.getFileSize();
        if(size>MAX_BYTES) throw new IllegalStateException("版本封面超过转换大小上限");
        // A user explicitly selecting even a generated image makes that selection authoritative.
        boolean generated=Boolean.TRUE.equals(image.getGeneratedCover()) && !edition.getLockedFields().contains("coverUrl");
        return new Cover(image.getVfsUri(),image.getContentHash(),image.getMimeType(),size,generated);
    }

    @Transactional(readOnly=true)
    public String identity(UUID asset,UUID version) {
        var cover=describe(asset,version);
        return cover==null?null:cover.hash();
    }

    public VfsFile copy(Cover cover,java.util.function.Function<String,Path> workspace) {
        if(cover==null) return null;
        Path target=workspace.apply("conversion-cover.img");
        try {
            if(Files.isSymbolicLink(target)||!Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS)||Files.size(target)!=0)
                throw new IllegalStateException("封面暂存必须使用空白受管文件");
        } catch(java.io.IOException failure) { throw new IllegalStateException("封面暂存文件不可用"); }
        try(var in=vfs.getAsStream(cover.uri());var out=Files.newOutputStream(target)) {
            byte[] buffer=new byte[8192];long total=0;int count;
            while((count=in.read(buffer))!=-1) {
                total+=count;if(total>MAX_BYTES) throw new IllegalStateException("版本封面超过转换大小上限");
                out.write(buffer,0,count);
            }
        } catch(Exception failure) { throw new IllegalStateException("版本封面当前不可读取，请检查资源后重试"); }
        if(!cover.hash().equals(DigestUtil.computeContentHash(target)))
            throw new IllegalStateException("版本封面内容已变化，请检查资源后重试");
        String mime;
        try { mime=new org.apache.tika.Tika().detect(target); }
        catch(Exception failure) { throw new IllegalStateException("版本封面格式无法识别"); }
        MediaFormat format=switch(mime) {
            case "image/png" -> MediaFormat.PNG;
            case "image/jpeg" -> MediaFormat.JPG;
            case "image/gif" -> MediaFormat.GIF;
            default -> throw new IllegalStateException("版本封面格式暂不支持EPUB嵌入");
        };
        return VfsFile.builder().localPath(target.toString()).fileName("cover."+format.name().toLowerCase())
                .format(format).mimeType(mime).contentHash(cover.hash()).build();
    }
}
