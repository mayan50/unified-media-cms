package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PdfBookReaderTest {
    @TempDir Path root;

    @Test void originalPagesWithoutTextReturnManagedDocumentAndWarnings() throws Exception {
        assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        Path source=root.resolve("blank.pdf");
        assertEquals(0,BookToolProcess.run(List.of(PdfTool.python().toString(),"-c",
                "import pikepdf,sys; p=pikepdf.new(); p.add_blank_page(); p.save(sys.argv[1])",source.toString()),Map.of(),()->{},1));
        String hash=DigestUtil.computeContentHash(source);
        var input=new BookReaderPlugin.Input(source,"blank.pdf",Files.size(source),hash,
                Map.of("ocrMode","保留原页（不识别）"),this::allocate,MediaFormat.PDF,()->{});
        var result=new PdfBookReader().readBook(input);
        assertEquals("",result.document().content());
        assertNotNull(result.document().packageReference());
        assertEquals(1,result.metadata().get("pages").value());
        assertTrue(result.warnings().stream().anyMatch(warning->warning.contains("第1页")&&warning.contains("原页已保留")));
        assertEquals(hash,DigestUtil.computeContentHash(source));
        assertEquals(result.document().contentHash(),new PdfBookReader().readBook(input).document().contentHash());
    }

    @Test void cancellationIsNotReturnedAsSuccessfulOriginalPageFallback() throws Exception {
        assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        Path source=Files.writeString(root.resolve("source.pdf"),"not opened because cancelled");
        var input=new BookReaderPlugin.Input(source,"source.pdf",Files.size(source),null,
                Map.of(),this::allocate,MediaFormat.PDF,()->{throw new CancellationException();});
        assertThrows(CancellationException.class,()->new PdfBookReader().readBook(input));
    }

    private Path allocate(String name) {
        try { return Files.createTempFile(root,"pdf-reader-",name); }
        catch(IOException failure) { throw new UncheckedIOException(failure); }
    }
}
