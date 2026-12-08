package com.unifiedmedia.cms.pipeline.nodes.reader;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.organizer.spi.TextDocumentReader;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.pf4j.Extension;
import java.util.Map;
import java.util.Set;

@Extension
public final class TextBookReaderPlugin implements BookReaderPlugin {
    @Override public Set<MediaFormat> formats(){return Set.of(MediaFormat.TXT);}
    @Override public com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings(){
        return new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("TxtDocumentReaderNode",
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(java.util.List.of(
                        com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.number("maxDocumentBytes","文档大小上限(字节)",String.valueOf(64L*1024*1024)),
                        com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.select("textEncoding","文本编码","AUTO",TxtEncoding.OPTIONS)),Set.of()));
    }
    @Override public Result readBook(Input input){
        var result=new TxtFileReader().read(new TextDocumentReader.Request(input.source(),input.fileName(),
                input.declaredSize(),input.expectedHash(),input.options().get("maxDocumentBytes"),input.options().get("textEncoding")));
        var warnings=result.issues().isEmpty()?java.util.List.<String>of():java.util.List.of(
                "正文有"+result.issues().size()+"处编码损坏，已用�标记，请核对");
        return new Result(result.document(),result.contentHash(),result.bytesRead(),null,Map.of(),null,warnings);
    }
}
