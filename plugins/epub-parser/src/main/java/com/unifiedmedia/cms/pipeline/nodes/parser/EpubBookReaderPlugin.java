package com.unifiedmedia.cms.pipeline.nodes.parser;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.document.epub.EpubFileReader;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.pf4j.Extension;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Extension
public final class EpubBookReaderPlugin implements BookReaderPlugin {
    @Override public Set<MediaFormat> formats(){return Set.of(MediaFormat.EPUB);}
    @Override public com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings(){
        return new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("EpubDocumentReaderNode",
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(java.util.List.of(),Set.of()));
    }
    @Override public Result readBook(Input input) throws IOException {
        var workspace=Objects.requireNonNull(input.workspace(),"EPUB requires a managed workspace");
        var result=new EpubFileReader().readAllocatedWorkspace(input.source(),input.fileName(),input.expectedHash(),
                workspace.allocate("epub-input-"+UUID.randomUUID()+".epub"));
        var reference=result.document().packageReference();
        var cover=result.cover();
        return new Result(result.document(),reference.contentHash(),reference.size(),result.chapters(),result.metadata(),
                cover==null?null:new Cover(cover.bytes(),cover.mime(),cover.extension()));
    }
}
