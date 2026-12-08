package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CalibreFormatRoundTripTest {
    @TempDir Path root;
    @Test void textExportIsActualUtf8AndCannotOverwriteOriginal()throws Exception {
        var document=BookDocument.utf8(MediaFormat.TXT,"样本.txt","第一章\n中文正文与 English。\n第二章\n结尾。");
        var input=input(document);
        var file=new TextBookConverter().convert(input);
        assertEquals(document.content(),Files.readString(Path.of(file.getLocalPath())));
        var original=Files.writeString(root.resolve("original.txt"),"original");
        var unsafe=new BookConversionPlugin.Workspace(){public Path create(String name){return original;}public void release(Path path){fail();}};
        assertThrows(IllegalStateException.class,()->new TextBookConverter().convert(new BookConversionPlugin.Input(document,input.chapters(),input.metadata(),null,unsafe,()->{})));
        assertEquals("original",Files.readString(original));
    }
    @Test void realToolsExportReopenAmazonAndKeepStableContentIdentity()throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        assertTrue(CalibreTool.available(),"Install the declared local conversion tool");
        var document=BookDocument.utf8(MediaFormat.TXT,"中文样本.txt","第一章 海边\n月亮照亮安静的海面。\n第二章 归来\n春天的故事到这里结束。 English remains readable.");
        Path evidence=Files.createDirectories(Path.of("/tmp/cms-format-roundtrip"));
        for(var converter:List.of(new EpubBookConverter(),new TextBookConverter(),new Azw3BookConverter(),new MobiBookConverter(),new PdfBookConverter())) {
            var file=converter.convert(input(document));
            Path copy=evidence.resolve("sample."+converter.outputFormat().name().toLowerCase(Locale.ROOT));
            Files.copy(Path.of(file.getLocalPath()),copy,StandardCopyOption.REPLACE_EXISTING);
            assertTrue(Files.size(copy)>0);
            if(Set.of(MediaFormat.MOBI,MediaFormat.AZW3).contains(file.getFormat())) {
                var reader=new AmazonBookReader();
                var request=new BookReaderPlugin.Input(copy,copy.getFileName().toString(),Files.size(copy),DigestUtil.computeContentHash(copy),Map.of(),
                        name->allocate(name),file.getFormat(),()->{});
                var parsed=reader.readBook(request);var again=reader.readBook(request);
                assertTrue(parsed.document().content().contains("月亮照亮安静的海面"));
                assertTrue(parsed.document().content().contains("English remains readable"));
                assertEquals(file.getFormat(),parsed.document().sourceFormat());
                assertEquals(parsed.document().contentHash(),again.document().contentHash(),"Repeated reads must not create new editions");
                assertEquals("海边与归来",parsed.metadata().get("title").value());
            }
        }
    }
    @Test void nativePdfAndScansKeepPagesStableAndExportReadableReflow()throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        assertTrue(PdfTool.available());
        var document=BookDocument.utf8(MediaFormat.TXT,"scan-source.txt","第一章 海边\n月亮照亮安静的海面。\n第二章 归来\n春天的故事到这里结束。 English remains readable.");
        var sourcePdf=new PdfBookConverter().convert(input(document));
        Path fixtures=Files.createDirectories(Path.of("/tmp/cms-format-roundtrip"));
        Path digital=fixtures.resolve("sample.pdf"),scan=fixtures.resolve("scanned.pdf");
        Files.copy(Path.of(sourcePdf.getLocalPath()),digital,StandardCopyOption.REPLACE_EXISTING);
        assertEquals(0,BookToolProcess.run(List.of(PdfTool.python().toString(),"-c",
                "import pypdfium2 as p,sys; from PIL import ImageDraw; d=p.PdfDocument(sys.argv[1]); image=d[0].render(scale=300/72).to_pil().convert('RGB'); pages=[image.copy() for _ in range(3)]; [ImageDraw.Draw(page).text((100,100),'SCAN PAGE '+word,fill='black',font_size=60) for page,word in zip(pages,['ONE','TWO','THREE'])]; pages[0].save(sys.argv[2],resolution=300,save_all=True,append_images=pages[1:])",digital.toString(),scan.toString()),Map.of(),()->{},1));
        for(String name:List.of("sample.pdf","scanned.pdf")) {
            Path source=Path.of("/tmp/cms-format-roundtrip",name);
            assertTrue(Files.exists(source),"Prepare the real PDF fixtures before this opt-in test");
            var reader=new PdfBookReader();
            var workingFiles = new HashMap<String, Path>();
            var workspace = new BookReaderPlugin.Workspace() {
                @Override public Path allocate(String fileName) {
                    Path file = CalibreFormatRoundTripTest.this.allocate(fileName);
                    workingFiles.put(fileName, file);
                    return file;
                }
                @Override public Optional<Path> find(String fileName) { return Optional.ofNullable(workingFiles.get(fileName)); }
            };
            var request=new BookReaderPlugin.Input(source,name,Files.size(source),DigestUtil.computeContentHash(source),Map.of(),workspace,MediaFormat.PDF,()->{});
            var first=reader.readBook(request);
            int allocated = workingFiles.size();
            var second=reader.readBook(request);
            assertEquals(allocated, workingFiles.size(), "Verified PDF read results must be reused without launching OCR again");
            assertEquals(first.warnings(), second.warnings());
            assertEquals(first.metadata(), second.metadata());
            first.document().packageReference().copyTo(fixtures.resolve(name+".first.pdfbook"));
            second.document().packageReference().copyTo(fixtures.resolve(name+".second.pdfbook"));
            assertEquals(first.document().contentHash(),second.document().contentHash(),name+": OCR execution time must not create a new edition");
            if(name.equals("scanned.pdf")) {
                String body=first.document().content().replaceAll("\\s","");
                int one=body.indexOf("SCANPAGEONE"),two=body.indexOf("SCANPAGETWO"),three=body.indexOf("SCANPAGETHREE");
                assertTrue(one>=0&&two>one&&three>two,"OCR must retain all pages in source order");
                assertEquals(request.expectedHash(),DigestUtil.computeContentHash(source),"OCR must retain the original bytes");
            }
            assertTrue(first.document().content().replaceAll("\\s","").contains("月亮照亮安静的海面"));
            assertTrue(new EpubBookConverter().supportsInput(MediaFormat.PDF));
            assertTrue(new Azw3BookConverter().supportsInput(MediaFormat.PDF));
            if(name.equals("scanned.pdf")) {
                assertThrows(java.io.IOException.class,()->new EpubBookConverter().convert(input(first.document())),
                        "Calibre ignores this scan's invisible OCR layer; never publish an empty EPUB");
            } else {
            var epub=new EpubBookConverter().convert(input(first.document()));
            var parsed=com.unifiedmedia.cms.document.epub.EpubDocumentCodec.read(Path.of(epub.getLocalPath()));
            assertTrue(parsed.text().replaceAll("\\s", "").contains("月亮照亮安静的海面"),parsed.text());
            assertEquals("海边与归来",parsed.metadata().get("title").value());
            assertEquals("林间",parsed.metadata().get("author").value());
            Files.copy(Path.of(epub.getLocalPath()),fixtures.resolve(name+".epub"),StandardCopyOption.REPLACE_EXISTING);
            var repeated=new EpubBookConverter().convert(input(first.document()));
            Files.copy(Path.of(repeated.getLocalPath()),fixtures.resolve(name+".repeated.epub"),StandardCopyOption.REPLACE_EXISTING);
            assertEquals(epub.getContentHash(),repeated.getContentHash(),"Repeated PDF conversion must have a stable output");
            }
            var pdf=new PdfBookConverter().convert(input(first.document()));
            var metadataCheck="import sys; from pypdf import PdfReader; m=PdfReader(sys.argv[1]).metadata; assert m.title=='海边与归来'; assert m.author=='林间'; assert m.subject=='完整简介'; assert m['/Publisher']=='测试出版社'; assert m['/Language']=='zh-CN'; assert m['/PublishedDate']=='2026-10'; assert m['/ISBN']=='9780131103627'; assert m['/Translator']=='译者甲'";
            assertEquals(0,BookToolProcess.run(List.of(PdfTool.python().toString(),"-c",metadataCheck,pdf.getLocalPath()),Map.of(),()->{},1));
            Files.copy(Path.of(pdf.getLocalPath()),Path.of("/tmp/cms-format-roundtrip","native-"+name),StandardCopyOption.REPLACE_EXISTING);
            var text=new TextBookConverter().convert(input(first.document()));
            assertEquals(first.document().content(),Files.readString(Path.of(text.getLocalPath())));
            if (name.equals("scanned.pdf")) {
                var packageFile = workingFiles.entrySet().stream().filter(file -> file.getKey().endsWith(".pdfbook"))
                        .findFirst().orElseThrow().getValue();
                Files.writeString(packageFile, "incomplete checkpoint");
                var rebuilt = reader.readBook(request);
                assertTrue(workingFiles.size() > allocated, "An invalid checkpoint must be rebuilt from the input");
                assertEquals(first.document().contentHash(), rebuilt.document().contentHash());

                Path changed = Files.writeString(root.resolve("changed-contents.pdf"), "bytes replaced after the previous read");
                var changedInput = new BookReaderPlugin.Input(changed, name, Files.size(changed), request.expectedHash(),
                        request.options(), workspace, MediaFormat.PDF, () -> {});
                assertEquals("PDF源文件校验不一致", assertThrows(java.io.IOException.class, () -> reader.readBook(changedInput)).getMessage());

                int beforeDifferentOptions = workingFiles.size();
                var preservePages = new BookReaderPlugin.Input(source, name, Files.size(source), request.expectedHash(),
                        Map.of("ocrMode", "保留原页（不识别）"), workspace, MediaFormat.PDF, () -> {});
                var preserved = reader.readBook(preservePages);
                assertTrue(workingFiles.size() > beforeDifferentOptions);
                assertTrue(preserved.document().content().isBlank(), "Original-page mode cannot reuse the OCR transcript");
            }
        }
        var broken=Files.writeString(root.resolve("broken.pdf"),"not a PDF");
        assertThrows(java.io.IOException.class,()->new PdfBookReader().readBook(new BookReaderPlugin.Input(broken,"broken.pdf",Files.size(broken),null,Map.of(),this::allocate)));
    }
    @Test void blankPdfKeepsPagesButCannotProduceEmptyTextBooks() throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        Path source=root.resolve("blank.pdf");
        assertEquals(0,BookToolProcess.run(List.of(PdfTool.python().toString(),"-c",
                "import pikepdf,sys; p=pikepdf.new(); p.add_blank_page(); p.save(sys.argv[1])",source.toString()),Map.of(),()->{},1));
        var read=new PdfBookReader().readBook(new BookReaderPlugin.Input(source,"blank.pdf",Files.size(source),null,
                Map.of("ocrMode","保留原页（不识别）"),this::allocate,MediaFormat.PDF,()->{}));
        assertFalse(read.warnings().isEmpty());
        assertTrue(Files.size(Path.of(new PdfBookConverter().convert(input(read.document())).getLocalPath()))>0);
        assertThrows(java.io.IOException.class,()->new TextBookConverter().convert(input(read.document())));
        assertThrows(java.io.IOException.class,()->new EpubBookConverter().convert(input(read.document())));
    }
    @Test void realTaggedBookKeepsPagesTablesNotesLinksAndOriginalBytes()throws Exception {
        String location=System.getenv("CMS_PDF_REAL_BOOK");
        Assumptions.assumeTrue(location!=null&&!location.isBlank());
        Path original=Path.of(location);String hash=DigestUtil.computeContentHash(original);
        var read=new PdfBookReader().readBook(new BookReaderPlugin.Input(original,"phenomenography.pdf",Files.size(original),hash,
                Map.of("ocrLanguage","英文"),this::allocate,MediaFormat.PDF,()->{}));
        var output=new PdfBookConverter().convert(input(read.document()));
        Path nativeBook=Path.of("/tmp/cms-format-roundtrip/real-book-native.pdf");
        Files.copy(Path.of(output.getLocalPath()),nativeBook,StandardCopyOption.REPLACE_EXISTING);
        String check="""
                import sys,pikepdf,pypdfium2,hashlib
                from collections import Counter
                def structure(path):
                  with pikepdf.open(path) as pdf:
                    tags=Counter()
                    def walk(node):
                      if isinstance(node,pikepdf.Array):
                        for child in node:walk(child)
                      elif isinstance(node,pikepdf.Dictionary):
                        if '/S' in node:tags[str(node['/S'])]+=1
                        if '/K' in node:walk(node['/K'])
                    walk(pdf.Root.get('/StructTreeRoot',{}))
                    links=[sum(str(a.get('/Subtype',''))=='/Link' for a in page.obj.get('/Annots',[])) for page in pdf.pages]
                    return len(pdf.pages),tags,links
                before=structure(sys.argv[1]);after=structure(sys.argv[2])
                assert before==after,(before,after)
                assert before[0]==314 and before[1]['/Table']>0
                a=pypdfium2.PdfDocument(sys.argv[1]);b=pypdfium2.PdfDocument(sys.argv[2])
                for page in [0,49,56,57,63]:
                  assert a[page].render(scale=1).to_pil().convert('RGB').tobytes()==b[page].render(scale=1).to_pil().convert('RGB').tobytes(),page
                """;
        assertEquals(0,BookToolProcess.run(List.of(PdfTool.python().toString(),"-c",check,original.toString(),nativeBook.toString()),Map.of(),()->{},3));
        assertEquals(hash,DigestUtil.computeContentHash(original));
    }
    private Path allocate(String name) {
        try{return Files.createTempFile(root,"workspace-",name);}catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
    }
    @Test void cancellationStopsTheActualLocalWorker()throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        Path pid=root.resolve("worker.pid");var calls=new java.util.concurrent.atomic.AtomicInteger();
        long start=System.nanoTime();
        assertThrows(java.util.concurrent.CancellationException.class,()->BookToolProcess.run(List.of(PdfTool.python().toString(),"-c",
                "import os,sys,time;open(sys.argv[1],'w').write(str(os.getpid()));time.sleep(30)",pid.toString()),Map.of(),
                ()->{if(calls.incrementAndGet()>3)throw new java.util.concurrent.CancellationException();},1));
        assertTrue(java.time.Duration.ofNanos(System.nanoTime()-start).toSeconds()<5);
        var process=ProcessHandle.of(Long.parseLong(Files.readString(pid)));
        if(process.isPresent())process.get().onExit().get(3,java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(process.isEmpty()||!process.get().isAlive());
    }

    private BookConversionPlugin.Input input(BookDocument document) {
        var workspace=new BookConversionPlugin.Workspace(){public Path create(String name){return allocate(name);}public void release(Path path){try{Files.deleteIfExists(path);}catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}}};
        return new BookConversionPlugin.Input(document,ChapterCatalog.of(document.contentHash(),List.of(),false),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("海边与归来",Confidence.HIGH),"author",FieldValue.of("林间",Confidence.HIGH),"summary",FieldValue.of("完整简介",Confidence.HIGH),
                        "publisher",FieldValue.of("测试出版社",Confidence.HIGH),"language",FieldValue.of("zh-CN",Confidence.HIGH),"publishedDate",FieldValue.of("2026-10",Confidence.HIGH),
                        "isbn",FieldValue.of("9780131103627",Confidence.HIGH),"translator",FieldValue.of("译者甲",Confidence.HIGH))),null,workspace,()->{});
    }
}
