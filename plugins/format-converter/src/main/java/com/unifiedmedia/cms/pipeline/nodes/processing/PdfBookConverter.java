package com.unifiedmedia.cms.pipeline.nodes.processing;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.pf4j.Extension;
@Extension public final class PdfBookConverter extends CalibreBookConverter {
    @Override public MediaFormat outputFormat(){return MediaFormat.PDF;}
    @Override public boolean available(){return CalibreTool.available()||PdfTool.available();}
    @Override public boolean supportsInput(MediaFormat source){return source==MediaFormat.PDF?PdfTool.available():CalibreTool.available();}
    @Override public com.unifiedmedia.cms.pipeline.core.VfsFile convert(com.unifiedmedia.cms.organizer.spi.BookConversionPlugin.Input input)throws java.io.IOException {
        if(input.document().sourceFormat()!=MediaFormat.PDF)return super.convert(input);
        input.cancellation().run();
        String name=input.document().logicalName().replaceFirst("\\.[^.]+$","")+".pdf";
        var archive=EpubBookConverter.emptyWorkspace(input.workspace(),"pdf-package-"+java.util.UUID.randomUUID()+".pdfbook");
        var source=EpubBookConverter.emptyWorkspace(input.workspace(),"pdf-source-"+java.util.UUID.randomUUID()+".pdf");
        var script=EpubBookConverter.emptyWorkspace(input.workspace(),"pdf-tool-"+java.util.UUID.randomUUID()+".py");
        var metadata=EpubBookConverter.emptyWorkspace(input.workspace(),"pdf-metadata-"+java.util.UUID.randomUUID()+".json");
        var target=EpubBookConverter.emptyWorkspace(input.workspace(),name);
        try {
            input.document().packageReference().copyTo(archive);
            com.unifiedmedia.cms.document.pdf.PdfBookPackage.copyPdf(archive,source);
            PdfTool.run(script,source,target,null,metadata,null,input.metadata(),input.cancellation());
            return com.unifiedmedia.cms.pipeline.core.VfsFile.builder().fileName(name).remotePath(name).localPath(target.toString())
                    .format(MediaFormat.PDF).mimeType("application/pdf").providerType("LOCAL")
                    .size(java.nio.file.Files.size(target)).contentHash(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(target)).build();
        } finally {input.workspace().release(archive);input.workspace().release(source);input.workspace().release(script);input.workspace().release(metadata);}
    }
}
