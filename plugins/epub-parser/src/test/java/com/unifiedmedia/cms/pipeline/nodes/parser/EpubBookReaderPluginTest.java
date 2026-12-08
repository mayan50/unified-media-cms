package com.unifiedmedia.cms.pipeline.nodes.parser;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class EpubBookReaderPluginTest {
    @TempDir Path directory;
    final EpubBookReaderPlugin plugin=new EpubBookReaderPlugin();

    Path book(String date)throws Exception {
        Path source=directory.resolve(UUID.randomUUID()+".epub");
        try(var zip=new ZipOutputStream(Files.newOutputStream(source))){
            put(zip,"mimetype","application/epub+zip");
            put(zip,"META-INF/container.xml","""
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                  <rootfiles><rootfile full-path="OEBPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""");
            put(zip,"OEBPS/book.opf","""
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="id">fixture</dc:identifier><dc:title>三体</dc:title>
                    <dc:creator>刘慈欣</dc:creator><dc:language>zh</dc:language>
                    <dc:description>地球往事三部曲之一</dc:description><dc:date>%s</dc:date>
                  </metadata>
                  <manifest><item id="body" href="body.xhtml" media-type="application/xhtml+xml"/></manifest>
                  <spine><itemref idref="body"/></spine>
                </package>""".formatted(date));
            put(zip,"OEBPS/body.xhtml","<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>第一章</title></head><body><h1>第一章</h1><p>原始正文。</p></body></html>");
        }
        return source;
    }
    static void put(ZipOutputStream zip,String path,String text)throws Exception {
        zip.putNextEntry(new ZipEntry(path));zip.write(text.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
    }
    BookReaderPlugin.Input input(Path source,String hash) {
        return new BookReaderPlugin.Input(source,"测试.epub",null,hash,Map.of(),
                name->{try{return Files.createFile(directory.resolve(name));}catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}});
    }
    @Test void readsBodyAndMetadataTogetherWithoutGraphOrDraftMutation()throws Exception {
        Path source=book("2020-06-15");byte[] original=Files.readAllBytes(source);
        var result=plugin.readBook(input(source,null));
        assertEquals(Set.of(MediaFormat.EPUB),plugin.formats());
        assertEquals("三体",result.metadata().get("title").value());
        assertEquals("刘慈欣",result.metadata().get("author").value());
        assertEquals("地球往事三部曲之一",result.metadata().get("summary").value());
        assertTrue(result.document().content().contains("原始正文。"));
        assertNotNull(result.document().packageReference());
        assertArrayEquals(original,Files.readAllBytes(source));
    }
    @Test void changedIdentityIsRejectedAndSourceIsNotOverwritten()throws Exception {
        Path source=book("2020");byte[] original=Files.readAllBytes(source);
        assertThrows(Exception.class,()->plugin.readBook(input(source,"0".repeat(64))));
        assertArrayEquals(original,Files.readAllBytes(source));
    }
    @Test void malformedPackageFailsInsteadOfInventingMetadata()throws Exception {
        Path source=directory.resolve("invalid.epub");Files.writeString(source,"not an epub");
        assertThrows(Exception.class,()->plugin.readBook(input(source,null)));
        assertEquals("not an epub",Files.readString(source));
    }
}
