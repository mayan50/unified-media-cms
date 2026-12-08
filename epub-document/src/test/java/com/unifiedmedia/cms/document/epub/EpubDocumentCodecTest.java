package com.unifiedmedia.cms.document.epub;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

class EpubDocumentCodecTest {
    @TempDir Path directory;

    private Map<String,byte[]> entries(String version) {
        var entries=new LinkedHashMap<String,byte[]>();
        put(entries,"mimetype","application/epub+zip");
        put(entries,"META-INF/container.xml","<container><rootfiles><rootfile full-path='Book/package.opf'/></rootfiles></container>");
        put(entries,"Book/package.opf","""
                <package version='%s' unique-identifier='book-id' xmlns='http://www.idpf.org/2007/opf' xmlns:dc='http://purl.org/dc/elements/1.1/' xmlns:opf='http://www.idpf.org/2007/opf'>
                <metadata><dc:identifier id='book-id' opf:scheme='ISBN'>9787506365437</dc:identifier><dc:title>旧书名</dc:title>
                <dc:creator opf:role='aut'>原作者</dc:creator><dc:contributor opf:role='trl'>译者</dc:contributor><dc:language>zh</dc:language>
                <meta name='cover' content='cover'/></metadata>
                <manifest><item id='body' href='body.xhtml' media-type='application/xhtml+xml'/><item id='notes' href='notes.xhtml' media-type='application/xhtml+xml'/>
                <item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/><item id='css' href='style.css' media-type='text/css'/>
                <item id='cover' href='images/cover.png' media-type='image/png'/><item id='picture' href='images/picture.png' media-type='image/png'/>
                <item id='cover-page' href='cover.xhtml' media-type='application/xhtml+xml'/></manifest>
                <spine><itemref idref='cover-page'/><itemref idref='body'/></spine><guide><reference type='cover' href='cover.xhtml'/></guide></package>
                """.formatted(version));
        put(entries,"Book/body.xhtml","""
                <html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><head><title>章节</title><link rel='stylesheet' href='style.css'/></head>
                <body><h1 id='first'>第一章</h1><p>真实正文<img src='images/picture.png'/><a epub:type='noteref' href='notes.xhtml#note'>注一</a></p>
                <table><tr><th>项目</th><td>表格内容</td></tr></table></body></html>
                """);
        put(entries,"Book/notes.xhtml","<html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><body><aside epub:type='footnote' id='note'>脚注内容<a href='body.xhtml#first'>返回</a></aside></body></html>");
        put(entries,"Book/cover.xhtml","<html xmlns='http://www.w3.org/1999/xhtml'><body><img src='images/cover.png'/></body></html>");
        put(entries,"Book/nav.xhtml","<html xmlns:epub='http://www.idpf.org/2007/ops'><body><nav epub:type='toc'><ol><li><a href='body.xhtml#first'>第一章</a></li></ol></nav></body></html>");
        put(entries,"Book/style.css","table { border: 1px solid black; } img { max-width:100%; }");
        entries.put("Book/images/cover.png",new byte[]{1,2,3,4});entries.put("Book/images/picture.png",new byte[]{5,6,7,8});
        return entries;
    }
    private static void put(Map<String,byte[]> entries,String key,String value){entries.put(key,value.getBytes(StandardCharsets.UTF_8));}
    private Path write(String name,Map<String,byte[]> entries) throws IOException {
        Path path=directory.resolve(name);try(var zip=new ZipOutputStream(Files.newOutputStream(path))){
            for(var entry:entries.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}
        }return path;
    }
    private BookPackageReference reference(Path path) throws IOException{return new BookPackageReference(DigestUtil.computeContentHash(path),Files.size(path),()->Files.newInputStream(path));}
    private byte[] resource(Path path,String key) throws IOException {try(var zip=new ZipFile(path.toFile());var input=zip.getInputStream(zip.getEntry(key))){return input.readAllBytes();}}

    @Test void readsNativeMetadataTextAndNavigationWithoutDiscardingRichPackage() throws Exception {
        Path source=write("input.epub",entries("3.0"));var parsed=EpubDocumentCodec.read(source);var document=parsed.document("input.epub",reference(source));
        assertEquals(MediaFormat.EPUB,document.sourceFormat());assertNotNull(document.packageReference());
        assertTrue(document.content().contains("表格内容"));assertTrue(document.content().contains("脚注内容"));
        assertEquals("原作者",parsed.metadata().get("author").value());assertEquals("9787506365437",parsed.metadata().get("isbn").value());
        assertEquals("译者",parsed.metadata().get("translator").value());assertEquals("第一章",parsed.chapters(document).chapters().get(0).title());
        var saved=directory.resolve("managed.epub");document.packageReference().copyTo(saved);
        assertArrayEquals(Files.readAllBytes(source),Files.readAllBytes(saved));
    }
    @Test void terminalImageOnlyAnchorStaysInPackageButNotTextChapterCatalog() throws Exception {
        var resources=entries("3.0");
        String opf=new String(resources.get("Book/package.opf"),StandardCharsets.UTF_8);
        put(resources,"Book/package.opf",opf.replace("</manifest>","<item id='empty' href='empty.xhtml' media-type='application/xhtml+xml'/></manifest>"));
        put(resources,"Book/empty.xhtml","<html><body><img id='empty-notes' src='images/picture.png'/></body></html>");
        String nav=new String(resources.get("Book/nav.xhtml"),StandardCharsets.UTF_8);
        put(resources,"Book/nav.xhtml",nav.replace("</ol>","<li><a href='empty.xhtml#empty-notes'>脚注</a></li></ol>"));
        var source=write("empty-notes.epub",resources);
        var parsed=EpubDocumentCodec.read(source);
        assertTrue(parsed.sections().stream().allMatch(section->section.offset()<parsed.text().length()));
        try(var zip=new ZipFile(source.toFile())){assertNotNull(zip.getEntry("Book/empty.xhtml"));}
    }

    @Test void directReaderReturnsStructuredResultsAndKeepsRichPackageIndependentOfSource() throws Exception {
        Path source = write("direct.epub", entries("3.0"));
        byte[] original = Files.readAllBytes(source);
        Path snapshot = directory.resolve("snapshot.epub");
        var result = new EpubFileReader().read(source, "direct.epub", DigestUtil.computeContentHash(source), snapshot);
        assertEquals("原作者", result.metadata().get("author").value());
        assertEquals("第一章", result.chapters().chapters().get(0).title());
        assertEquals("image/png", result.cover().mime());
        assertArrayEquals(original, Files.readAllBytes(source));
        assertArrayEquals(original, Files.readAllBytes(snapshot));
        Files.write(source, new byte[]{9});
        Path output = directory.resolve("preserved.epub");
        result.document().packageReference().copyTo(output);
        assertArrayEquals(original, Files.readAllBytes(output));
    }
    @Test void directReaderRejectsChangedIdentityAndNeverOverwritesExistingFiles() throws Exception {
        Path source = write("identity.epub", entries("3.0"));
        byte[] original = Files.readAllBytes(source);
        var reader = new EpubFileReader();
        assertThrows(IOException.class, () -> reader.read(source, "identity.epub", "changed", directory.resolve("bad-hash.epub")));
        assertThrows(IOException.class, () -> reader.read(source, "identity.epub", null, source));
        Path existing = directory.resolve("existing.epub");
        Files.write(existing, new byte[]{42});
        assertThrows(IOException.class, () -> reader.read(source, "identity.epub", null, existing));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(existing));
        assertArrayEquals(original, Files.readAllBytes(source));
    }
    @Test void directReaderUsesRegisteredEmptyWorkspaceButRejectsPopulatedWorkspace() throws Exception {
        Path source = write("allocated.epub", entries("3.0"));
        Path workspace = Files.createFile(directory.resolve("allocated-copy.epub"));
        var reader = new EpubFileReader();
        var result = reader.readAllocatedWorkspace(source, "allocated.epub", null, workspace);
        assertEquals(DigestUtil.computeContentHash(source), result.document().packageReference().contentHash());
        assertThrows(IOException.class, () -> reader.readAllocatedWorkspace(source, "allocated.epub", null, workspace));
        assertThrows(IOException.class, () -> reader.readAllocatedWorkspace(source, "allocated.epub", null, source));
    }
    @Test void rewritingKeepsIllustrationsTablesFootnotesAndStylesAndUsesCurrentMetadata() throws Exception {
        for(String version:List.of("2.0","3.0")) {
            var originalEntries=entries(version);Path source=write("input-"+version+".epub",originalEntries),output=directory.resolve("output-"+version+".epub");
            var metadata=ResolvedMetadata.of(Map.of("title",FieldValue.of("新书名",Confidence.HIGH),"author",FieldValue.of("新作者",Confidence.HIGH),
                    "summary",FieldValue.of("最新简介",Confidence.HIGH),"language",FieldValue.of("zh",Confidence.HIGH),"isbn",FieldValue.of("9787506365437",Confidence.HIGH)));
            var cover=new EpubDocumentCodec.Cover(new byte[]{9,8,7},"image/png","png");EpubDocumentCodec.rewrite(source,output,metadata,cover);
            for(String key:List.of("Book/body.xhtml","Book/notes.xhtml","Book/style.css","Book/images/picture.png"))assertArrayEquals(originalEntries.get(key),resource(output,key),key);
            var parsed=EpubDocumentCodec.read(output);assertEquals("新书名",parsed.metadata().get("title").value());assertEquals("新作者",parsed.metadata().get("author").value());
            assertEquals("最新简介",parsed.metadata().get("summary").value());assertArrayEquals(cover.bytes(),EpubDocumentCodec.readCover(output,parsed.coverEntry()));
            String coverPage=new String(resource(output,"Book/cover.xhtml"),StandardCharsets.UTF_8);assertTrue(coverPage.contains("_unified_media/cover-"));
            assertTrue(parsed.text().contains("表格内容"));assertTrue(parsed.text().contains("脚注内容"));
            Path repeat=directory.resolve("repeat-"+version+".epub");EpubDocumentCodec.rewrite(source,repeat,metadata,cover);assertArrayEquals(Files.readAllBytes(output),Files.readAllBytes(repeat));
        }
    }
    @Test void changedIllustrationChangesContentIdentityEvenWhenTextDoesNotChange() throws Exception {
        var original=entries("3.0");Path first=write("first.epub",original);original.put("Book/images/picture.png",new byte[]{99});Path second=write("second.epub",original);
        var a=EpubDocumentCodec.read(first).document("book.epub",reference(first));var b=EpubDocumentCodec.read(second).document("book.epub",reference(second));
        assertEquals(a.content(),b.content());assertNotEquals(a.contentHash(),b.contentHash());
    }
    @Test void exportingUsesAllCurrentAuthorsAndContributorsWithoutKeepingStaleKnownRoles() throws Exception {
        Path source=write("authors.epub",entries("3.0")),output=directory.resolve("updated-authors.epub");
        var metadata=ResolvedMetadata.of(Map.of("title",FieldValue.of("新书名",Confidence.HIGH),
                "authors",FieldValue.of(List.of("第一作者","第二作者"),Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("name","新译者","role","TRANSLATOR"),Map.of("name","新编者","role","EDITOR")),Confidence.HIGH)));
        EpubDocumentCodec.rewrite(source,output,metadata,null);
        var parsed=EpubDocumentCodec.read(output);
        assertEquals(List.of("第一作者","第二作者"),parsed.metadata().get("authors").value());
        assertEquals("新译者",parsed.metadata().get("translator").value());
        String opf=new String(resource(output,"Book/package.opf"),StandardCharsets.UTF_8);
        assertTrue(opf.contains("新编者"));assertFalse(opf.contains("原作者"));assertFalse(opf.contains(">译者<"));
    }
    @Test void rejectsEncryptedPackagesAndUnsafeResourcesRatherThanFlattening() throws Exception {
        var encrypted=entries("3.0");put(encrypted,"META-INF/encryption.xml","<encryption/>");assertThrows(IOException.class,()->EpubDocumentCodec.read(write("encrypted.epub",encrypted)));
        var unsafe=entries("3.0");put(unsafe,"../escape","unsafe");assertThrows(IOException.class,()->EpubDocumentCodec.read(write("unsafe.epub",unsafe)));
    }
    @Test void packageReferenceRefusesChangedOriginal() throws Exception {
        Path source=write("source.epub",entries("3.0"));var reference=reference(source);Files.write(source,new byte[]{1,2});
        assertThrows(IOException.class,()->reference.copyTo(directory.resolve("copy.epub")));
    }
}
