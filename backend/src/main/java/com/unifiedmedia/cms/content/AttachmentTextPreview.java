package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.nio.charset.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded text only; NFO/XML is never parsed, expanded, or executed. */
@Service @RequiredArgsConstructor
public class AttachmentTextPreview {
    public static final int MAX_BYTES=1024*1024;
    public record Preview(String fileName,String content){}
    private final AssetAttachmentRepository attachments;
    private final PlatformTransactionManager transactions;
    private final PublicationTargetLock locks;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;

    public Preview read(UUID id) {
        var image=new TransactionTemplate(transactions).execute(s->{
            var row=attachments.findById(id).orElseThrow(()->error(HttpStatus.NOT_FOUND,"附件不存在"));
            if(!"NFO_META".equals(row.getAttachmentRole()))throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"此附件不支持文本预览");
            if(row.getFileSize()==null || row.getFileSize()>MAX_BYTES)throw error(HttpStatus.PAYLOAD_TOO_LARGE,"文件较大，请下载查看");
            org.hibernate.Hibernate.initialize(row.getStorageNode());return row;
        });
        var result=new AtomicReference<Preview>();
        var node=image.getStorageNode();
        locks.run(node,image.getRelativePath(),()->{
            Path copy=null;
            try {
                var adapter=adapters.getAdapter(node.getProviderType());
                if(!adapter.exists(node,image.getRelativePath()))throw error(HttpStatus.NOT_FOUND,"附件文件不存在");
                copy=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType())
                        .remotePath(image.getRelativePath()).fileName(image.getFileName()).build(),UUID.randomUUID().toString());
                byte[] bytes;
                try(var input=Files.newInputStream(copy)){bytes=input.readNBytes(MAX_BYTES+1);}
                if(bytes.length>MAX_BYTES)throw error(HttpStatus.PAYLOAD_TOO_LARGE,"文件较大，请下载查看");
                if(image.getContentHash()!=null&&!image.getContentHash().equals(DigestUtil.computeBytesHash(bytes)))
                    throw error(HttpStatus.CONFLICT,"附件内容已变化，请重新上传后查看");
                result.set(new Preview(image.getFileName(),decode(bytes)));
            } catch(ResponseStatusException failure){throw failure;}
            catch(Exception failure){throw error(HttpStatus.BAD_GATEWAY,"附件读取失败，请稍后重试");}
            finally {if(copy!=null)temporary.releaseFile(copy);}
        });
        return result.get();
    }

    private static String decode(byte[] bytes) {
        Charset charset=StandardCharsets.UTF_8;int offset=0;
        if(bytes.length>=3&&(bytes[0]&255)==239&&(bytes[1]&255)==187&&(bytes[2]&255)==191)offset=3;
        else if(bytes.length>=2&&(bytes[0]&255)==255&&(bytes[1]&255)==254){charset=StandardCharsets.UTF_16LE;offset=2;}
        else if(bytes.length>=2&&(bytes[0]&255)==254&&(bytes[1]&255)==255){charset=StandardCharsets.UTF_16BE;offset=2;}
        String text;
        try {text=charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes,offset,bytes.length-offset)).toString();}
        catch(CharacterCodingException invalid){
            if(charset!=StandardCharsets.UTF_8)throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"文件不是可预览文本，请下载查看");
            try{text=Charset.forName("GB18030").newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();}
            catch(CharacterCodingException unreadable){throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"文件不是可预览文本，请下载查看");}
        }
        if(text.codePoints().anyMatch(c->c<32&&c!='\n'&&c!='\r'&&c!='\t'))
            throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"文件不是可预览文本，请下载查看");
        return text;
    }
    private static ResponseStatusException error(HttpStatus status,String message){return new ResponseStatusException(status,message);}
}
