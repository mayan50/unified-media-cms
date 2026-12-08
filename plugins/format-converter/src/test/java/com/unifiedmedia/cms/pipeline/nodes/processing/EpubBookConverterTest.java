package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.BookConversionPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class EpubBookConverterTest {
    @TempDir Path root;
    final EpubBookConverter converter=new EpubBookConverter();
    final BookDocument document=BookDocument.utf8(MediaFormat.TXT,"正文.txt","第一章\n直接转换的正文。");
    BookConversionPlugin.Workspace workspace() {
        return new BookConversionPlugin.Workspace() {
            public Path create(String name) throws IOException { return Files.createTempFile(root,"owned-",".epub"); }
            public void release(Path path) { try { Files.delete(path); } catch(IOException e) { throw new IllegalStateException(e); } }
        };
    }
    BookConversionPlugin.Input input(BookConversionPlugin.Workspace files,Runnable cancellation) {
        return new BookConversionPlugin.Input(document,ChapterCatalog.of(document.contentHash(),List.of(),false),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("直接转换",Confidence.HIGH))),null,files,cancellation);
    }
    @Test void convertsWithoutNodeContextAndProducesDeterministicBytes() throws Exception {
        var first=converter.convert(input(workspace(),()->{}));
        var second=converter.convert(input(workspace(),()->{}));
        assertEquals(MediaFormat.EPUB,first.getFormat());
        assertEquals(first.getContentHash(),second.getContentHash());
        assertArrayEquals(Files.readAllBytes(Path.of(first.getLocalPath())),Files.readAllBytes(Path.of(second.getLocalPath())));
        try(var zip=new java.util.zip.ZipFile(first.getLocalPath())) {
            assertNotNull(zip.getEntry("OEBPS/content.opf"));
        }
    }
    /** 2026-11-23 目录名污染轮第三入口：系统生成 EPUB 的 dc:title 只写已定案题名，
     *  文案/简介走独立的 dc:description——重新入库时内嵌题名保持干净，不会把文案带回书名。 */
    @Test void titleAndBlurbAreWrittenToSeparateOpfFields() throws Exception {
        var metadata=ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("余生为期",Confidence.HIGH),
                "summary",FieldValue.of("接档文：余情可待 重生 ，欢迎小可爱点进专栏收藏。",Confidence.HIGH)));
        var result=converter.convert(new BookConversionPlugin.Input(document,ChapterCatalog.of(document.contentHash(),List.of(),false),
                metadata,null,workspace(),()->{}));
        try(var zip=new java.util.zip.ZipFile(result.getLocalPath())) {
            String opf=new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(opf.contains("<dc:title>余生为期</dc:title>"),"dc:title 只含干净题名");
            assertTrue(opf.contains("<dc:description>接档文：余情可待"),"文案写入独立的 dc:description");
            assertFalse(opf.matches("(?s).*<dc:title>[^<]*接档文.*"),"文案不得混入 dc:title");
        }
        var reread = new com.unifiedmedia.cms.document.epub.EpubFileReader().read(
                Path.of(result.getLocalPath()), "余生为期.epub", result.getContentHash(), root.resolve("reimport.epub"));
        assertEquals("余生为期", reread.metadata().get("title").value());
        assertEquals(metadata.fields().get("summary").value(), reread.metadata().get("summary").value());
        assertTrue(reread.document().content().contains("直接转换的正文。"));
    }
    @Test void refusesToOverwriteExistingBytes() throws Exception {
        var original=Files.writeString(root.resolve("original.txt"),"原件");
        var unsafe=new BookConversionPlugin.Workspace() {
            public Path create(String name) { return original; }
            public void release(Path path) { fail("原件不应进入释放流程"); }
        };
        assertThrows(IllegalStateException.class,()->converter.convert(input(unsafe,()->{})));
        assertEquals("原件",Files.readString(original));
    }
    @Test void cancellationPreventsAllocation() {
        var workspace=new BookConversionPlugin.Workspace() {
            public Path create(String name) { fail("取消后不得创建产物");return null; }
            public void release(Path path) { fail(); }
        };
        assertThrows(java.util.concurrent.CancellationException.class,()->converter.convert(input(workspace,
                ()->{throw new java.util.concurrent.CancellationException();})));
    }
}
