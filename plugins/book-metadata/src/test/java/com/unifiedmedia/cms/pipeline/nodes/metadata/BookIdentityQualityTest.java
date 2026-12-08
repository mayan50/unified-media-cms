package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class BookIdentityQualityTest {
    private final BookIdentityExtraction extractor = new BookIdentityExtraction();

    @Test void explicitFrontMatterTypesAndTagsAreExtractedWithTheirOwnEvidence() {
        var result=extract("《贤妻良妇》by蓝_汐.txt",
                "《贤妻良妇》\n作者：蓝_汐\n类型：原创-百合-近代现代-爱情\n内容标签：情有独钟 青梅竹马\n搜索关键字：主角：甲、乙 ┃ 配角：丙\n第一章\n标签：不是书籍标签",null);
        assertEquals("蓝_汐",result.metadata().fields().get("author").value());
        assertEquals(List.of("原创","百合","近代现代","爱情"),result.metadata().fields().get("categories").value());
        assertEquals(List.of("情有独钟","青梅竹马"),result.metadata().fields().get("tags").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,result.evidence().get("tags").get(0).source());
    }

    @Test void labelledFilenameThemesAreNotPartOfTheAuthorAndStoryWordsAreNotTags() {
        var result=extract("19班爆笑录_by魅宠小巫_青春校园爆笑.txt","第一章\n他是科幻作家，喜欢青梅竹马。",null);
        assertEquals("19班爆笑录",result.metadata().fields().get("title").value());
        assertEquals("魅宠小巫",result.metadata().fields().get("author").value());
        assertEquals(List.of("青春校园","爆笑"),result.metadata().fields().get("tags").value());
        assertFalse(result.metadata().fields().containsKey("categories"));
        assertFalse(extract("青梅竹马的故事.txt","第一章\n类型：人物的对话",null).metadata().fields().containsKey("tags"));
        assertEquals("蓝_汐",extract("《某本书》by蓝_汐.txt","第一章",null).metadata().fields().get("author").value());
        assertEquals("蓝_校园",extract("《某本书》by蓝_校园.txt","第一章",null).metadata().fields().get("author").value());
    }

    @Test void modelThemesNeedLiteralEvidenceAndMergeAlongsideRuleThemes() {
        var result=extract("[校园]《清晨来信》.txt","由林间创作。\n内容标签：青梅竹马\n本书含有日久生情元素。\n第一章",
                "{\"title\":\"清晨来信\",\"author\":\"林间\",\"categories\":[\"校园\"],\"tags\":[\"日久生情\",\"星际\"]}");
        assertEquals(List.of("校园"),result.metadata().fields().get("categories").value());
        assertEquals(List.of("青梅竹马","日久生情"),result.metadata().fields().get("tags").value());
        assertEquals("林间",result.metadata().fields().get("author").value());
        assertEquals(BookIdentityExtraction.Assistance.SUPPLEMENTED,result.assistance());
        var conflicting=extract("《甲书》.txt","另有乙书，又有青梅竹马情节。\n第一章",
                "{\"title\":\"乙书\",\"tags\":[\"青梅竹马\"]}");
        assertFalse(conflicting.metadata().fields().containsKey("tags"));
    }

    @Test void extractionPreservesRawTermsAndEmbeddedLockedTermsWithoutNormalizingThem() {
        var result=extract("《某本书》.txt","类型：Girls’ Love\n标签：青梅竹馬、慢热\n第一章",null);
        assertEquals(List.of("Girls’ Love"),result.metadata().fields().get("categories").value());
        assertEquals(List.of("青梅竹馬","慢热"),result.metadata().fields().get("tags").value());
        var separated=extract("《某本书》.txt","标签：竹马 - 追夫 - 酸甜口、赛博朋克-蒸汽幻想\n第一章",null);
        assertEquals(List.of("竹马","追夫","酸甜口","赛博朋克-蒸汽幻想"),separated.metadata().fields().get("tags").value());
        var locked=new FieldValue(List.of("人工分类"),com.unifiedmedia.cms.pipeline.core.Confidence.HIGH,null,true);
        var rules=new BookIdentityRules().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,"[校园]《某本书》.txt",
                "类型：百合\n标签：慢热",Map.of("categories",locked)));
        assertEquals(locked,rules.metadata().fields().get("categories"));
        assertEquals(BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA,rules.evidence().get("categories").get(0).source());
    }

    @Test void bookPrefixedHeadersSupplyIdentityWithoutReadingTheStory() {
        var result = extract("我在无限流降维打击.txt",
                "本书名称: 我在无限流降维打击\n本书作者: 伸出圆手\n本书简介: 推预收《另一部作品》\n第一章\n正文", null);
        assertEquals("我在无限流降维打击", result.metadata().fields().get("title").value());
        assertEquals("伸出圆手", result.metadata().fields().get("author").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER, result.evidence().get("author").get(0).source());
    }

    @Test void explicitBylinesAcceptNameLabelsAndDecorationsWithoutMatchingAuthorCommentary() {
        for (var sample : List.of(
                List.of("我的路.txt", "我的路   作者miaomiao", "miaomiao"),
                List.of("第三类幸福人生.txt", "第三类幸福人生（1-12） 作者：twubird", "twubird"),
                List.of("不可思议的萝变7.txt", "作者名称：ＬＯＳly.Hoy", "ＬＯＳly.Hoy"),
                List.of("穿成被卖原女主以后.txt", "————————————————————《穿成被卖原女主以后》作者：启夫微安", "启夫微安"),
                List.of("朕狠起来会欺师的.txt", "朕狠起来会欺师的[重生] 作者：云非邪", "云非邪"))) {
            var result = extract(sample.get(0), sample.get(1) + "\n第一章\n正文", null);
            assertEquals(sample.get(2), result.metadata().fields().get("author").value(), sample.get(0));
        }
        for (String commentary : List.of("此书作者思维比较混乱", "作者有话要说：开新文", "前言 作者有话要说：开新文", "大家搜书名或者新号的作者名：皇澈。")) {
            var result = extract("某本书.txt", commentary + "\n第一章\n正文", null);
            assertFalse(result.metadata().fields().containsKey("author"), commentary);
        }
    }

    @Test void adjacentSignedTitleOutranksARecommendedBookInTheSynopsis() {
        var result = extract("[附带番外]替嫁太子妃的娇宠日常（锦朝）.txt",
                "替嫁太子妃的娇宠日常\n作者：锦朝\n简介：隔壁新文已开\n《咸鱼贵妃（双重生）》\n第一章\n正文", null);
        assertEquals("替嫁太子妃的娇宠日常", result.metadata().fields().get("title").value());
        assertEquals("锦朝", result.metadata().fields().get("author").value());
        assertFalse(result.metadata().fields().containsKey("aliases"));
    }

    @Test void shortStoryCollectionPrefixIsPackagingOnlyOutsideTheTitle() {
        for (String prefix : List.of("【短故事】", "[短故事]", "【推荐】【短故事】")) {
            var result = extract(prefix + "赠你一世深情.txt", "一段故事正文", "{\"title\":\"赠你一世深情\"}");
            assertEquals("赠你一世深情", result.metadata().fields().get("title").value());
            assertEquals(BookIdentityExtraction.Assistance.VERIFIED, result.assistance());
        }
        assertEquals("【短故事】里的秘密", extract("《【短故事】里的秘密》.txt", "正文", null).metadata().fields().get("title").value());
    }

    @Test void decoratedFirstChapterStillBoundsIdentityEvidence() {
        for (String heading : List.of("——第一章——", "☆、第一章 开始", "☆、重回高二")) {
            var result = extract("没有署名的作品.txt", heading + "\n故事正文\n作者：故事中的人", null);
            assertFalse(result.metadata().fields().containsKey("author"), heading);
        }
    }

    @Test void nationalityAnnotationAloneIsNotAnAuthorConflictOrAnAutomaticRewrite() {
        var result = extract("《阴阳师》作者：（日）梦枕獏.txt", "《阴阳师》\n作者：（日）梦枕獏\n第一章",
                "{\"title\":\"阴阳师\",\"author\":\"梦枕獏\"}");
        assertEquals(BookIdentityExtraction.Assistance.VERIFIED, result.assistance());
        assertEquals("（日）梦枕獏", result.metadata().fields().get("author").value());
        var penName = extract("《某作品》作者：（别名）某作者.txt", "第一章",
                "{\"title\":\"某作品\",\"author\":\"某作者\"}");
        assertEquals(BookIdentityExtraction.Assistance.CONFLICT, penName.assistance());
        var differentCountries = extract("《某作品》作者：（英）某作者.txt", "作者：（美）某作者\n第一章",
                "{\"title\":\"某作品\",\"author\":\"（美）某作者\"}");
        assertEquals(BookIdentityExtraction.Assistance.CONFLICT, differentCountries.assistance());
    }

    @Test void filenameNotesAreNotAuthorsAndDoNotEraseExistingGenreHints() {
        for (String name : List.of("综漫之落羽悠然（非变身）.txt", "提线木偶（双性）.txt",
                "娼妓（改造版）.txt", "东予薏米-主题代码.txt", "罗小黑-主题代码.txt")) {
            var result = extract(name, "第一章\n正文", null);
            assertFalse(result.metadata().fields().containsKey("author"), name);
        }
        var result = extract("BL从众_常叁思.txt", "第一章\n正文", null);
        assertEquals(List.of("BL"), result.metadata().fields().get("categories").value());
        // The orientation prefix supplies a filename convention; a naked underscore still does not.
        assertEquals("常叁思",result.metadata().fields().get("author").value());
        assertFalse(extract("普通_文件.txt","第一章\n正文",null).metadata().fields().containsKey("author"));
        assertEquals("莉莉亚", extract("生化女仆（莉莉亚）.txt", "第一章", null)
                .metadata().fields().get("author").value());
    }

    @Test void stackedFilenameGenrePrefixesAreSeparatedFromTheTitle() {
        var result = extract("BG[都市]倾然自喜.txt", "第一章\n正文", null);
        assertEquals("倾然自喜", result.metadata().fields().get("title").value());
        assertEquals(List.of("BG", "都市"), result.metadata().fields().get("categories").value());
        var unknown = extract("[陌生词]书名.txt", "第一章", null);
        assertEquals("[陌生词]书名", unknown.metadata().fields().get("title").value());
        assertEquals("重生之门", extract("重生之门.txt", "第一章", null).metadata().fields().get("title").value());
    }

    @Test void fullWidthBylineIsRecognizedLocally() {
        var result = extract("提线木偶（双性）.txt", "提线木偶ＢＹ爱之舞者\n\n楔子\n正文", null);
        assertEquals("提线木偶", result.metadata().fields().get("title").value());
        assertEquals("爱之舞者", result.metadata().fields().get("author").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER, result.evidence().get("author").get(0).source());
    }

    @Test void modelCanSplitAnUnlabelledFilenameAtAnActualSeparator() {
        var result = extract("BL从众_常叁思.txt", "第一章\n正文", "{\"title\":\"从众\",\"author\":\"常叁思\"}");
        assertEquals("从众", result.metadata().fields().get("title").value());
        assertEquals("常叁思", result.metadata().fields().get("author").value());
        assertEquals(List.of("BL"), result.metadata().fields().get("categories").value());
        assertEquals(BookIdentityExtraction.Assistance.VERIFIED, result.assistance());
    }

    @Test void conflictingTitleDoesNotProduceAHybridIdentityFromAnUnsupportedAuthor() {
        var result = extract("花嫁胭脂碎七宝宝.txt", "《花嫁胭脂碎七宝宝》\n第一章\n正文",
                "{\"title\":\"花嫁胭脂碎\",\"author\":\"七宝宝\"}");
        assertEquals("花嫁胭脂碎七宝宝", result.metadata().fields().get("title").value());
        assertFalse(result.metadata().fields().containsKey("author"));
        assertEquals(BookIdentityExtraction.Assistance.CONFLICT, result.assistance());
        // A split must account for the whole old filename guess, not just substrings.
        var partial = extract("从众_常叁思_番外旁注.txt", "第一章",
                "{\"title\":\"从众\",\"author\":\"常叁思\"}");
        assertFalse(partial.metadata().fields().containsKey("author"));
    }

    @Test void independentBylineAndManualIdentityRemainProtected() {
        var result = extract("甲书.txt", "《甲书》\n作者：甲作者\n第一章",
                "{\"title\":\"甲\",\"author\":\"甲作者\"}");
        assertEquals("甲作者", result.metadata().fields().get("author").value());
        var document = BookDocument.utf8(MediaFormat.TXT, "从众_常叁思.txt", "第一章");
        var context = new AiCapability.Context(UUID.randomUUID(), UUID.randomUUID(), "identity-quality");
        var resultManual = extractor.extract(document, Map.of(), Map.of("title", "从众_常叁思"),
                UUID.randomUUID() + "/test", answer("{\"title\":\"从众\",\"author\":\"常叁思\"}"),
                (c,h,f,compute) -> compute.get(), context);
        assertEquals("从众_常叁思", resultManual.metadata().fields().get("title").value());
        assertFalse(resultManual.metadata().fields().containsKey("author"));
    }

    @Test void sourceTermsAndFieldCoverageRemainDistinct() {
        var result=extract("BL《测试作品》作者：某作者.txt","类型：BL\n标签：校园、轻松\n第一章\n正文",
                "{\"title\":\"测试作品\",\"author\":\"某作者\",\"tags\":[\"校园\"]}");
        assertEquals("NOT_RETURNED",result.review().get("categories"));
        assertEquals("PARTIAL",result.review().get("tags"));
        assertEquals("CONFIRMED",result.review().get("title"));
        var sources=BookTaxonomy.observations(result.metadata().fields().get(BookTaxonomy.SOURCES).value());
        assertTrue(sources.stream().anyMatch(item->item.source().equals("basic_metadata_rules")&&item.terms().equals(List.of("校园","轻松"))));
        assertTrue(sources.stream().anyMatch(item->item.source().equals("basic_metadata_model")&&item.terms().equals(List.of("校园"))));
        var normalized=BookTaxonomy.normalize(result.metadata(),BookMetadataVocabulary.EMPTY);
        assertEquals(List.of("耽美"),normalized.fields().get("categories").value());
        assertEquals(sources,BookTaxonomy.observations(normalized.fields().get(BookTaxonomy.SOURCES).value()));
    }

    private BookIdentityExtraction.Result extract(String name, String content, String modelAnswer) {
        return extractor.extract(BookDocument.utf8(MediaFormat.TXT, name, content), Map.of(), Map.of(),
                modelAnswer == null ? null : UUID.randomUUID() + "/test", modelAnswer == null ? null : answer(modelAnswer),
                (c,h,f,compute) -> compute.get(), new AiCapability.Context(UUID.randomUUID(), UUID.randomUUID(), "identity-quality"));
    }

    private AiCapability answer(String text) {
        return new AiCapability() {
            public List<Model> models() { return List.of(); }
            public Session open(ModelRef ref, Context context) {
                return new Session() {
                    public Model model() { return new Model(ref, "test", "test", 65536, 32768, Set.of()); }
                    public Result complete(Request request, Cancellation cancellation) { return new Result(text, null, "stop", 1); }
                    public void close() {}
                };
            }
        };
    }
}
