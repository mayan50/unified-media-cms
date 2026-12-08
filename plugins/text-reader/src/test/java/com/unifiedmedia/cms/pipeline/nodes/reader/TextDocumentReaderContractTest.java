package com.unifiedmedia.cms.pipeline.nodes.reader;

import com.unifiedmedia.cms.organizer.spi.TextDocumentReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

/** The new business API must work without a task context, registry, ports or graph. */
class TextDocumentReaderContractTest {
    @TempDir Path directory;
    private final TextDocumentReader reader = new TxtFileReader();

    @Test void sizeConfigurationKeepsExactBoundsAndRejectsMalformedValues() {
        assertEquals(64L*1024*1024,TxtFileReader.resolveMaxBytes(null));
        for(Object valid:java.util.List.of(32*1024*1024,32L*1024*1024,"33554432"))
            assertEquals(32L*1024*1024,TxtFileReader.resolveMaxBytes(valid));
        assertEquals(1024*1024,TxtFileReader.resolveMaxBytes(1024*1024));
        assertEquals(256L*1024*1024,TxtFileReader.resolveMaxBytes(256L*1024*1024));
        for(Object invalid:java.util.List.of(1.5,true,java.util.List.of("67108864"),"64MB",0,-1,1023*1024,256L*1024*1024+1))
            assertThrows(IllegalStateException.class,()->TxtFileReader.resolveMaxBytes(invalid));
    }

    @Test void streamBoundRejectsGrowthAndAllowsExactLimit() throws Exception {
        Path source=directory.resolve("growing.txt");
        Files.write(source,new byte[]{'a','b'});
        assertArrayEquals(new byte[]{'a','b'},TxtFileReader.readBounded(source,2));
        Files.write(source,new byte[]{'a','b','c'});
        assertThrows(IllegalStateException.class,()->TxtFileReader.readBounded(source,2));
    }

    @Test void actualDiskSizeCannotBypassSmallerDeclaration() throws Exception {
        Path source=directory.resolve("large.txt");
        byte[] bytes=new byte[2*1024*1024];java.util.Arrays.fill(bytes,(byte)'a');Files.write(source,bytes);
        assertThrows(IllegalStateException.class,()->reader.read(new TextDocumentReader.Request(source,"large.txt",1L,null,1024*1024,"AUTO")));
        assertArrayEquals(bytes,Files.readAllBytes(source));
    }

    @Test void utf8BomWhitespaceStatisticsAndRawHashArePreserved() throws Exception {
        Path source=directory.resolve("book.txt");
        String body="  \n第一章 开始\n正文\n\t";
        byte[] text=body.getBytes(StandardCharsets.UTF_8);
        byte[] bytes=new byte[text.length+3];bytes[0]=(byte)0xef;bytes[1]=(byte)0xbb;bytes[2]=(byte)0xbf;
        System.arraycopy(text,0,bytes,3,text.length);Files.write(source,bytes);
        var result=reader.read(new TextDocumentReader.Request(source,"book.txt",null,null,1024*1024,"UTF-8"));
        assertEquals(body,result.document().content());
        assertEquals("UTF-8",result.document().charsetName());
        assertEquals("book.txt",result.document().logicalName());
        assertEquals(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT,result.document().sourceFormat());
        assertEquals(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(source),result.contentHash());
        assertArrayEquals(bytes,Files.readAllBytes(source));
    }

    @Test void invalidEncodingAndMissingFileFailWithoutExposingBodyOrPath() throws Exception {
        Path source=directory.resolve("private-source.txt");
        Files.write(source,new byte[]{(byte)0xc3,0x28});
        assertThrows(IllegalStateException.class,()->reader.read(new TextDocumentReader.Request(source,"book.txt",null,null,null,"UTF-8")));
        Path missing=directory.resolve("private-missing.txt");
        var failure=assertThrows(IllegalStateException.class,()->reader.read(new TextDocumentReader.Request(missing,"book.txt",null,null,null,"AUTO")));
        assertFalse(failure.getMessage().contains(missing.toString()));
    }

    @Test void stagePluginReadsWithoutGraphAndDoesNotAllocateAnUnusedWorkspace() throws Exception {
        Path source=directory.resolve("plugin.txt");
        Files.writeString(source,"第一章\n插件直接读取正文");
        var plugin=new TextBookReaderPlugin();
        var result=plugin.readBook(new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(
                source,"plugin.txt",null,null,java.util.Map.of("textEncoding","AUTO"),
                name->{throw new AssertionError("TXT must not allocate an EPUB copy");}));
        assertEquals(Files.readString(source),result.document().content());
        assertEquals(Files.size(source),result.sourceBytes());
        assertNull(result.cover());
        assertNull(result.nativeChapters());
    }

    @Test void readsWithoutGraphAndPreservesSource() throws Exception {
        Path source = directory.resolve("样本.txt");
        byte[] original = "书名：样本\n作者：测试\n第一章\n正文内容。".getBytes(StandardCharsets.UTF_8);
        Files.write(source, original);
        var result = reader.read(new TextDocumentReader.Request(source, "样本.txt", (long) original.length, null, null, "AUTO"));
        assertEquals(new String(original, StandardCharsets.UTF_8), result.document().content());
        assertEquals(original.length, result.bytesRead());
        assertFalse(result.contentHash().isBlank());
        assertArrayEquals(original, Files.readAllBytes(source));
        var repeated = reader.read(new TextDocumentReader.Request(source, "样本.txt", null, result.contentHash(), null, "AUTO"));
        assertEquals(result.contentHash(), repeated.contentHash());
    }

    @Test void recoveredDamagePreservesRawHashAndReachesThePluginWarning() throws Exception {
        byte[] body="第一章\r\n普通中文正文，保留原文字句。\r\n".repeat(1000).getBytes(java.nio.charset.Charset.forName("GB18030"));
        byte[] bytes=java.util.Arrays.copyOf(body,body.length*2+2);
        bytes[body.length]=(byte)0xb9;bytes[body.length+1]='?';System.arraycopy(body,0,bytes,body.length+2,body.length);
        Path source=directory.resolve("legacy.txt");Files.write(source,bytes);
        var read=reader.read(new TextDocumentReader.Request(source,"legacy.txt",(long)bytes.length,null,null,"AUTO"));
        assertEquals(1,read.issues().size());assertEquals(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeBytesHash(bytes),read.contentHash());
        assertTrue(read.document().content().contains("\ufffd?"));assertArrayEquals(bytes,Files.readAllBytes(source));
        var plugin=new TextBookReaderPlugin().readBook(new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(
                source,"legacy.txt",(long)bytes.length,read.contentHash(),java.util.Map.of(),name->{throw new AssertionError("No workspace needed");}));
        assertEquals(java.util.List.of("正文有1处编码损坏，已用�标记，请核对"),plugin.warnings());
    }

    @Test void changedSourceIsRejectedWithoutProducingPartialResult() throws Exception {
        Path source = directory.resolve("sample.txt");
        Files.writeString(source, "original text");
        var before = reader.read(new TextDocumentReader.Request(source,"sample.txt",null,null,null,"AUTO"));
        Files.writeString(source, "changed text");
        assertThrows(IllegalStateException.class, () -> reader.read(new TextDocumentReader.Request(
                source,"sample.txt",null,before.contentHash(),null,"AUTO")));
        assertEquals("changed text", Files.readString(source));
    }

    @Test void preservesSizeAndEmptyDocumentGuards() throws Exception {
        Path source = directory.resolve("sample.txt");
        Files.writeString(source,"valid text");
        assertThrows(IllegalStateException.class, () -> reader.read(new TextDocumentReader.Request(
                source,"sample.txt",2L*1024*1024,null,1024*1024,"AUTO")));
        Files.writeString(source,"   \n");
        assertThrows(IllegalStateException.class, () -> reader.read(new TextDocumentReader.Request(
                source,"sample.txt",null,null,null,"AUTO")));
    }
}
