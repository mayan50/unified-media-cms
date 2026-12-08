package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.pf4j.Extension;
import java.util.Map;
import java.util.Set;

@Extension
public final class BookIdentityStagePlugin implements BookIdentityPlugin {
    private final BookIdentityExtraction extraction=new BookIdentityExtraction();
    public Set<MediaFormat> formats(){return extraction.formats();}
    public com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings(){
        return new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("BookIdentityExtractorNode",
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(java.util.List.of(
                        com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.aiModel("aiModel","使用的模型")),Set.of()));
    }
    public Result extract(Input input){
        var result=extraction.extract(input.document(),input.embedded(),input.corrections(),input.model(),input.ai(),input.memo(),input.execution());
        return new Result(result.metadata()==null?Map.of():result.metadata().fields(),result.assistance().name(),
                result.messages().stream().filter(message->"warn".equals(message.level())).map(BookIdentityExtraction.Message::text).toList(),result.review());
    }
}
