package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BasicMetadataExtractionTest {
    private final BasicMetadataExtractors extractors=new BasicMetadataExtractors(List.of(new TextBasicMetadataExtractor(),new EpubBasicMetadataExtractor()));
    @Test void onePluginRoutesTwoFormatsAndDoesNotAdvertiseVideo() {
        assertEquals(Set.of(MediaFormat.TXT,MediaFormat.EPUB),extractors.formats());
        assertThrows(IllegalArgumentException.class,()->extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.MP4,"movie.mp4","",Map.of())));
        assertThrows(IllegalArgumentException.class,()->new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.EPUB,"book.epub","",Map.of())));
    }
    @Test void epubRetainsEmbeddedFieldsEvidenceAndLocksAndOnlyFillsGaps() {
        var title=FieldValue.locked("嵌入书名",Confidence.HIGH);
        var result=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.EPUB,"《文件书名》作者：文件作者.epub","作者：头部作者",Map.of("title",title,"publisher",FieldValue.of("出版社",Confidence.HIGH))));
        assertEquals(title,result.metadata().fields().get("title"));
        assertEquals("文件作者",result.metadata().fields().get("author").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA,result.evidence().get("title").get(0).source());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FILE_NAME,result.evidence().get("author").get(0).source());
    }
    @Test void txtUsesFrontMatterOnlyBeforeChapterAndReportsEvidence() {
        var result=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"a1b2c3d4e5.txt","《清晨来信》\n作者：林间\n第一章\n作者：角色",Map.of()));
        assertEquals("林间",result.metadata().fields().get("author").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,result.evidence().get("author").get(0).source());
        var empty=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"a1b2c3d4e5.txt","第一章\n《故事提到的书》\n作者：角色",Map.of()));
        assertTrue(empty.metadata().fields().isEmpty());
    }
    @Test void emptyEpubTextCanStillUseEmbeddedMetadataWithoutOpeningPackage() {
        var result=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.EPUB,"book.epub","",Map.of("author",FieldValue.of("作者",Confidence.HIGH))));
        assertEquals("作者",result.metadata().fields().get("author").value());
    }
    @Test void embeddedTagsAreNotReplacedByFilenameHintsAndHeaderOffsetsUseOriginalInput() {
        var tags=FieldValue.locked(List.of("原标签"),Confidence.HIGH);
        String header="   《清晨来信》\r\n作者：林间\r\n第一章\r\n正文";
        var result=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.EPUB,"a1b2c3d4e5GL.epub",header,Map.of("tags",tags)));
        assertEquals(tags,result.metadata().fields().get("tags"));
        var author=result.evidence().get("author").get(0);
        assertEquals("林间",header.substring(author.start(),author.end()));
    }
    @Test void explicitUnquotedTitleHeadersRecoverMeaninglessNamesWithRealEvidence() {
        for(String label:List.of("书名：","作品名: ","作品名称：","Title: ")){
            String header=label+"WebDAV浏览器验收\n作者：林间\n第一章\n其他书名：不能用";
            var result=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"browser.txt",header,Map.of()));
            assertEquals("WebDAV浏览器验收",result.metadata().fields().get("title").value());
            var evidence=result.evidence().get("title").get(0);
            assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,evidence.source());
            assertEquals("WebDAV浏览器验收",header.substring(evidence.start(),evidence.end()));
        }
    }
    @Test void headerFallbackDoesNotOverrideMeaningfulFilenameOrEmbeddedTitle() {
        String header="书名：头部书名\n作者：头部作者\n第一章\n正文";
        var named=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"《文件书名》作者：文件作者.txt",header,Map.of()));
        assertEquals("文件书名",named.metadata().fields().get("title").value());
        var locked=FieldValue.locked("嵌入书名",Confidence.HIGH);
        var embedded=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.EPUB,"browser.epub",header,Map.of("title",locked)));
        assertEquals(locked,embedded.metadata().fields().get("title"));
    }
    @Test void contradictoryAndStoryTitleMentionsAreNotUsedAsFallback() {
        for(String header:List.of("书名：甲\n书名：乙\n第一章\n正文","第一章\n书名：角色所说的书","这篇介绍中书名：无关推荐\n第一章\n正文")){
            var result=extractors.extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"browser.txt",header,Map.of()));
            assertFalse(result.metadata().fields().containsKey("title"));
            assertFalse(result.evidence().containsKey("title"));
        }
    }
}
