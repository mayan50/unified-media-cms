package com.unifiedmedia.cms.pipeline.nodes.parser;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookChapterStagePluginTest {
    final BookChapterStagePlugin plugin=new BookChapterStagePlugin();
    BookDocument document(String text){return BookDocument.utf8(MediaFormat.TXT,"book.txt",text);}
    @Test void chapterOffsetsAndLinesMatchEverySupportedLineEnding(){
        for(String separator:List.of("\n","\r","\r\n","\u0085","\u2028","\u2029")){
            String text=String.join(separator,"第一章 甲","正文","第二章 乙","内容");
            var document=document(text);var catalog=plugin.extract(document,null,null);
            assertEquals(document.contentHash(),catalog.sourceDocumentHash());
            assertFalse(catalog.customPatternUsed());assertEquals(2,catalog.chapters().size());
            assertEquals(0,catalog.chapters().get(0).charOffset());
            assertEquals(text.indexOf("第二章"),catalog.chapters().get(1).charOffset());
            assertEquals(3,catalog.chapters().get(1).lineNumber());
            assertEquals(text,document.content());
        }
    }
    @Test void decoratedExportHeadingsAreRecognizedButNarrativeIsNot(){
        String text="　1、第 1 章 ...\r\n第一段正文。\r\n2、第 2 章 ...\r\n另一段正文。\r\n☆、第 3 章\r\n最后正文。";
        var chapters=plugin.extract(document(text),null,null).chapters();
        assertEquals(3,chapters.size());assertEquals(List.of(1,3,5),chapters.stream().map(ChapterInfo::lineNumber).toList());
        assertEquals(text.indexOf("2、第"),chapters.get(1).charOffset());
        assertEquals("1、第 1 章 ...",chapters.get(0).title());
        var plain=document("1、我今天出门了\n☆、\n他提到了第 1 章但这是正文。");
        var empty=plugin.extract(plain,null,null);
        assertTrue(empty.chapters().isEmpty());assertEquals(plain.contentHash(),empty.sourceDocumentHash());
    }
    @Test void customPatternUsesExplicitConfigurationAndRejectsInvalidInput(){
        var document=document("卷一 风起\n内容\n卷二 云涌\n内容");
        var catalog=plugin.extract(document,null,"^卷[一二三四五六七八九十]+.*");
        assertTrue(catalog.customPatternUsed());assertEquals(2,catalog.chapters().size());
        assertEquals("custom",catalog.chapters().get(0).format());
        for(Object invalid:List.of("([","x".repeat(513),42)){
            var failure=assertThrows(IllegalStateException.class,()->new BookChapterExtractor().extract(document,null,invalid));
            assertFalse(failure.getMessage().contains(String.valueOf(invalid)));
        }
    }
    @Test void nativeCatalogIsAuthoritativeAndMustMatchDocument(){
        var document=BookDocument.utf8(MediaFormat.EPUB,"book.epub","第一章 开始\n正文\n第二章 结束\n内容");
        var nativeCatalog=ChapterCatalog.of(document.contentHash(),List.of(new ChapterInfo("原书目录",1,0,"native")),false);
        assertSame(nativeCatalog,plugin.extract(document,nativeCatalog,null));
        assertThrows(IllegalArgumentException.class,()->plugin.extract(document,nativeCatalog,".*"));
        assertThrows(IllegalStateException.class,()->plugin.extract(document,ChapterCatalog.of("a".repeat(64),List.of(),false),null));
        var outside=ChapterCatalog.of(document.contentHash(),List.of(new ChapterInfo("越界",99,999,"native")),false);
        assertThrows(IllegalStateException.class,()->plugin.extract(document,outside,null));
        assertEquals(2,plugin.extract(document,null,null).chapters().size());
    }
    @Test void missingDocumentCannotBeInvented(){assertThrows(NullPointerException.class,()->plugin.extract(null,null,null));}
    @Test void catalogStringDoesNotExposeTitleOrFullHash(){
        var catalog=ChapterCatalog.of("a".repeat(64),List.of(new ChapterInfo("第一章 绝密标题",1,0,"chapter")),false);
        assertFalse(catalog.toString().contains("绝密"));assertTrue(catalog.toString().contains("chapters=1"));
        assertFalse(catalog.toString().contains("a".repeat(13)));
    }
}
