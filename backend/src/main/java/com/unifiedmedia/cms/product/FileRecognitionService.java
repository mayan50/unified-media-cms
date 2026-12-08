package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.util.*;

/** Read-only file extraction. Source lookup is composed by the recognition endpoint, never by internal fingerprint checks. */
@Service @RequiredArgsConstructor
public class FileRecognitionService {
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final JobSourceScanner scanner;
    private final Pf4jPluginManager plugins;
    private final NodeDefaultSettingsService defaults;
    private final TemporaryFileService temporary;

    public record Request(UUID storageNodeId,String path) {}
    public record Result(String path,String format,String title,String author,String contentHash,List<String> steps,
                         Long size,String mediaType,String summary,String publisher,String publishedDate) {}

    public Result recognize(Request request) {
        return extract(request,false);
    }
    public Result preview(Request request) {return extract(request,true);}
    private Result extract(Request request,boolean assistance) {
        if(request==null||request.storageNodeId()==null)throw new IllegalArgumentException("请选择一个文件");
        var node=nodes.findById(request.storageNodeId()).orElseThrow(()->new IllegalArgumentException("存储连接不存在"));
        if(Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalArgumentException("存储连接正在维护");
        String path=StoragePaths.resource(node,request.path());StoragePaths.requireFile(node,path);
        var file=scanner.scanFiles(node,path).stream().filter(item->!item.isDirectory()&&path.equals(StoragePaths.resource(node,item.getRemotePath())))
                .findFirst().orElseThrow(()->new IllegalArgumentException("文件不存在或暂不支持识别，请刷新目录"));
        var reader=plugins.captureBookReaders().require(file.getFormat());
        var extraction=plugins.requireBookIdentity(file.getFormat());
        var readerOptions=defaults.effective(reader.reader().settings().id(),Map.of());
        String model=assistance?Objects.toString(defaults.effective(extraction.plugin().settings().id(),Map.of()).get("aiModel"),""):null;
        var workspaceId=UUID.randomUUID();
        var adapter=adapters.getAdapter(node.getProviderType());Path borrowed=null;
        try {
            borrowed=adapter.downloadToSandbox(node,file,workspaceId.toString());
            if(!Files.isRegularFile(borrowed,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException("请选择可读取的普通文件");
            var read=reader.reader().readBook(new BookReaderPlugin.Input(borrowed,file.getFileName(),file.getSize(),file.getContentHash(),
                    readerOptions,name->temporary.createWorkspaceFile(workspaceId,name)));
            if(read.document().sourceFormat()!=file.getFormat())throw new IllegalArgumentException("读取插件返回了错误的文件格式");
            var result=extraction.plugin().extract(new BookIdentityPlugin.Input(read.document(),read.metadata(),Map.of(),model,
                    assistance?extraction.ai():null,
                    assistance?(execution,hash,fingerprint,computation)->computation.get():null,
                    assistance?new AiCapability.Context(null,null,"basic-identity-preview"):null));
            var fields=result.fields();
            return new Result(path,file.getFormat().name(),text(fields,"title"),text(fields,"author"),read.sourceHash(),List.of(),
                    read.sourceBytes(),"BOOK",text(fields,"summary"),text(fields,"publisher"),text(fields,"publishedDate"));
        }catch(IllegalArgumentException failure){throw failure;}
        catch(Exception failure){throw new IllegalArgumentException("文件读取或识别失败，请检查文件是否完整及存储连接是否可用");}
        finally {
            temporary.releaseWorkspace(workspaceId);
            if(borrowed!=null&&!adapter.isLocalZeroCopy())temporary.releaseFile(borrowed);
        }
    }
    private static String text(Map<String,FieldValue> fields,String key){var field=fields.get(key);return field!=null&&field.value() instanceof String value?value:null;}
}
