package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.BookConversionPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import org.pf4j.Extension;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@Extension
public final class TextBookConverter implements BookConversionPlugin {
    @Override public MediaFormat outputFormat(){return MediaFormat.TXT;}
    @Override public VfsFile convert(Input input)throws IOException {
        input.cancellation().run();
        if(input.document().content().isBlank())throw new IOException("该版本没有可导出的文字");
        String name=input.document().logicalName().replaceFirst("\\.[^.]+$","")+".txt";
        var target=EpubBookConverter.emptyWorkspace(input.workspace(),name);
        Files.writeString(target,input.document().content(),StandardCharsets.UTF_8);
        input.cancellation().run();
        return VfsFile.builder().fileName(name).remotePath(name).localPath(target.toString()).format(MediaFormat.TXT)
                .contentHash(DigestUtil.computeContentHash(target)).size(Files.size(target)).mimeType("text/plain; charset=UTF-8")
                .providerType("LOCAL").build();
    }
}
