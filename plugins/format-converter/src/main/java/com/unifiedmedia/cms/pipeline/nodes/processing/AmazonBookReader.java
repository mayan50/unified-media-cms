package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.document.epub.EpubFileReader;
import org.pf4j.Extension;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

@Extension
public final class AmazonBookReader implements BookReaderPlugin {
    @Override public Set<MediaFormat> formats(){return Set.of(MediaFormat.MOBI,MediaFormat.AZW3,MediaFormat.AZW);}
    @Override public boolean available(){return CalibreTool.available();}
    @Override public BookPluginSettings settings(){return new BookPluginSettings("AmazonBookReader",new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()));}
    @Override public Result readBook(Input input)throws IOException {
        Objects.requireNonNull(input.workspace(),"A managed workspace is required");
        long size=Files.size(input.source());
        if(size<=0||size>512L*1024*1024)throw new IOException("亚马逊图书大小须在 512 MiB 以内");
        var snapshot=input.workspace().allocate("amazon-source-"+UUID.randomUUID()+"."+input.sourceFormat().name().toLowerCase(Locale.ROOT));
        Files.copy(input.source(),snapshot,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        size=Files.size(snapshot);
        if(size<=0||size>512L*1024*1024)throw new IOException("亚马逊图书大小须在 512 MiB 以内");
        String hash=DigestUtil.computeContentHash(snapshot);
        if(input.expectedHash()!=null&&!input.expectedHash().equals(hash))throw new IOException("源文件校验不一致");
        var converted=input.workspace().allocate("amazon-"+UUID.randomUUID()+".epub");
        CalibreTool.convert(snapshot,converted,List.of("--no-default-epub-cover"),input.cancellation());
        var normalized=input.workspace().allocate("amazon-normalized-"+UUID.randomUUID()+".epub");
        CalibreEpubSnapshot.write(converted,normalized,hash);
        input.cancellation().run();
        var result=new EpubFileReader().readAllocatedWorkspace(normalized,input.fileName(),DigestUtil.computeContentHash(normalized),
                input.workspace().allocate("amazon-package-"+UUID.randomUUID()+".epub"));
        var document=BookDocument.packaged(input.sourceFormat(),input.fileName(),result.document().content(),result.document().packageReference());
        var cover=result.cover();
        return new Result(document,hash,size,result.chapters(),result.metadata(),cover==null?null:new Cover(cover.bytes(),cover.mime(),cover.extension()));
    }
}
