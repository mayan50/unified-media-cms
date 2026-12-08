package com.unifiedmedia.cms.pipeline.nodes.metadata;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class BookIdentityRoleReviewTest {
    @Test void aSignedDualNameKeepsTheExplicitFilenamePrimary() {
        var result=new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,
                "《陈年烈苟》作者：不问三九.txt","《陈年烈狗/陈年烈苟》作者：不问三九\n第一章\n正文",Map.of()));
        assertEquals("陈年烈苟",result.metadata().fields().get("title").value());
        assertEquals(List.of("陈年烈狗"),result.metadata().fields().get("aliases").value());
    }
    @Test void aLabelFullStopDoesNotExtendTheMatchingExplicitFilename() {
        var result=new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,
                "GL《炮灰死后成了女主的白月光》作者：潜寐.txt","书名：炮灰死后成了女主的白月光。\n作者：潜寐\n第一章\n正文",Map.of()));
        assertEquals("炮灰死后成了女主的白月光",result.metadata().fields().get("title").value());
    }
    @Test void punctuationInsideBothExplicitTitlesIsPreserved() {
        var result=new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,
                "《我爱你。》作者：某作者.txt","《我爱你。》作者：某作者\n第一章\n正文",Map.of()));
        assertEquals("我爱你。",result.metadata().fields().get("title").value());
    }
    @Test void genrePrefixedUnderscoreBylineIsSplit(){
        var result=new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"BL从众_常叁思.txt","",Map.of()));
        assertEquals("从众",result.metadata().fields().get("title").value());
        assertEquals("常叁思",result.metadata().fields().get("author").value());
        assertEquals(List.of("BL"),result.metadata().fields().get("categories").value());
    }
    @Test void trailingOrientationIsRetainedAsRawCategory(){
        var result=new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"[娱乐圈]《风水大师是网红BL》作者：醉又何妨.txt","《风水大师是网红》作者：醉又何妨\n第一章\n正文",Map.of()));
        assertEquals("风水大师是网红",result.metadata().fields().get("title").value());
        assertEquals(List.of("娱乐圈","BL"),result.metadata().fields().get("categories").value());
    }
    @Test void modelRelationshipIsATaglineAndOtherTagsSurvive(){
        String note="闷骚偏执狂vs敢爱敢恨大美人";
        var result=ModelBasicMetadataExtraction.parse("{\"tags\":[\"暗恋\",\""+note+"\"]}",new BasicMetadataExtractor.Input(MediaFormat.TXT,"测试.txt","标签：暗恋\n"+note,Map.of()));
        assertEquals(List.of("暗恋"),result.metadata().fields().get("tags").value());
        assertEquals(note,result.metadata().fields().get("tagline").value());
    }
    @Test void localRawTermsHaveTheirOwnSourceAndAreNotCalledAiChecked(){
        var result=new BookIdentityExtraction().extract(BookDocument.utf8(MediaFormat.TXT,"BL从众_常叁思.txt","类型：BL\n第一章\n正文"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("NOT_CHECKED",result.review().get("categories"));
        var observations=BookTaxonomy.observations(result.metadata().fields().get(BookTaxonomy.SOURCES).value());
        assertEquals("basic_metadata_rules",observations.get(0).source());
        assertEquals(List.of("BL"),observations.get(0).terms());
    }
}
