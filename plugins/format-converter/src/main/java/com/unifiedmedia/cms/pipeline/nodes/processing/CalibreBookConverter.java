package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.BookConversionPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

/** Export the managed structured edition, with its chapters, images and current metadata. */
abstract class CalibreBookConverter implements BookConversionPlugin {
    @Override public boolean available(){return CalibreTool.available();}
    @Override public boolean supportsInput(MediaFormat format){return CalibreTool.available();}
    @Override public VfsFile convert(Input input)throws IOException {
        VfsFile epub=new EpubBookConverter().convert(input);
        String name=epub.getFileName().replaceFirst("\\.epub$","."+outputFormat().name().toLowerCase(java.util.Locale.ROOT));
        var target=EpubBookConverter.emptyWorkspace(input.workspace(),name);
        try {
            var options=outputFormat()==MediaFormat.PDF?List.of("--pdf-default-font-size","14","--paper-size","a5"):List.<String>of();
            CalibreTool.convert(java.nio.file.Path.of(epub.getLocalPath()),target,options,input.cancellation());
            return VfsFile.builder().fileName(name).remotePath(name).localPath(target.toString()).format(outputFormat())
                    .contentHash(DigestUtil.computeContentHash(target)).size(Files.size(target)).mimeType(outputFormat().getMimeType())
                    .providerType("LOCAL").build();
        } finally { input.workspace().release(java.nio.file.Path.of(epub.getLocalPath())); }
    }
}
