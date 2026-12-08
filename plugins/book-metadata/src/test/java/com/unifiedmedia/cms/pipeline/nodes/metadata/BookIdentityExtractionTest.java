package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookIdentityExtractionTest {
    @Test void unlabelledDialogueCannotReplaceFilenameTitle() {
        var extractor=new BookIdentityExtraction();
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"江湖故事.txt","「此人可是山庄的客人？」\n她转身离开。"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("江湖故事",result.metadata().fields().get("title").value());
        var labelled=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"待识别.txt","书名：「谁是客人？」\n作者：笔名\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("谁是客人？",labelled.metadata().fields().get("title").value());
    }
    @Test void explicitHeaderCorrectsFilenameCopyWithoutAi() {
        var source=BookDocument.utf8(MediaFormat.TXT,"和校草同桌后我考上了清北(炸毛小少爷校霸受and男神转学生学霸攻).txt",
                "《和校草同桌后我考上了清北》作者：写舟\n第一章\n正文");
        var result=new BookIdentityExtraction().extract(source,Map.of(),Map.of(),null,null,null,null);
        assertEquals("和校草同桌后我考上了清北",result.metadata().fields().get("title").value());
        assertEquals("写舟",result.metadata().fields().get("author").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,result.evidence().get("author").get(0).source());
    }

    @Test void duplicateFileNumberAndTropeAreNotAuthors() {
        for(String name:List.of("新建 文本文档(6).txt","魔道祖师(重生).txt")) {
            var result=new BookIdentityExtraction().extract(BookDocument.utf8(MediaFormat.TXT,name,"第一章\n正文"),Map.of(),Map.of(),null,null,null,null);
            assertTrue(result.metadata()==null || !result.metadata().fields().containsKey("author"));
        }
    }

    @Test void volumePackagingAndPlaceholderAreNotWorkIdentity() {
        var volume=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"《狂龙诛神》（1-4卷12）.txt","作者：万丈寒冰\n第一章\n正文"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("狂龙诛神",volume.metadata().fields().get("title").value());
        var placeholder=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"新建 文本文档(8).txt","第八章 另一个科学家\n作者：银色眼眸\n正文\n作者：故事人物"),Map.of(),Map.of(),null,null,null,null);
        assertFalse(placeholder.metadata().fields().containsKey("title"));
        assertEquals("银色眼眸",placeholder.metadata().fields().get("author").value());
        var notes=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"普通书名.txt","作者：墨香铜臭【肉全+番外全】\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("墨香铜臭",notes.metadata().fields().get("author").value());
        var realTitle=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"人生（第一卷）.txt","第一章\n正文"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("人生（第一卷）",realTitle.metadata().fields().get("title").value());
    }

    @Test void labelledSignedTitleAndDistributionNotesStayInTheirFields() {
        var signed=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"【推荐】成为海底领主后.txt","　　书名：《成为海底领主后》作者：岐山娘\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("成为海底领主后",signed.metadata().fields().get("title").value());
        assertEquals("岐山娘",signed.metadata().fields().get("author").value());
        var completed=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"普通作品 作者：淘醉（完）.txt","第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("淘醉",completed.metadata().fields().get("author").value());
        var instruction=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"书源导入（禁止倒卖）.txt","导入说明"),Map.of(),Map.of(),null,null,null,null);
        assertFalse(instruction.metadata().fields().containsKey("author"));
    }

    @Test void matchingBylineSupportsHeaderCorrectionAndPreservesTitleVariants() {
        var typo=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"《重生之贵难求》作者：千山茶客.txt","《重生之贵女难求》作者：千山茶客（完结\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("重生之贵女难求",typo.metadata().fields().get("title").value());
        assertEquals("千山茶客",typo.metadata().fields().get("author").value());
        var variant=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"《魔道祖师》by墨香铜臭.txt","书名：魔道祖师[重生]\n作者：墨香铜臭\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("魔道祖师",variant.metadata().fields().get("title").value());
        assertEquals(List.of("魔道祖师[重生]"),variant.metadata().fields().get("aliases").value());
        var unquoted=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"魔道祖师 by墨香铜臭.txt","书名：魔道祖师[重生]\n作者：墨香铜臭\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("魔道祖师",unquoted.metadata().fields().get("title").value());
        assertEquals(List.of("魔道祖师[重生]"),unquoted.metadata().fields().get("aliases").value());
        var conflict=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"《甲书》by甲作者.txt","《乙书》作者：乙作者\n第一章"),Map.of(),Map.of(),null,null,null,null);
        assertEquals("甲书",conflict.metadata().fields().get("title").value());
    }

    @Test void conflictingExplicitAuthorsAreNotSilentlyReplaced() {
        var source=BookDocument.utf8(MediaFormat.TXT,"《普通书名》by甲作者.txt","作者：乙作者\n第一章\n正文");
        var result=new BookIdentityExtraction().extract(source,Map.of(),Map.of(),null,null,null,null);
        assertEquals("甲作者",result.metadata().fields().get("author").value());
    }

    @Test void signedDoubleTitleHasOnePrimaryAndSearchableAliases() {
        var source=BookDocument.utf8(MediaFormat.TXT,"病弱夫妻互演日常.txt",
                "《病弱夫妻互演日常/继母她有两副面孔》作者：盛世清歌\n第一章\n正文");
        var result=new BookIdentityExtraction().extract(source,Map.of(),Map.of(),null,null,null,null);
        assertEquals("病弱夫妻互演日常",result.metadata().fields().get("title").value());
        assertEquals(List.of("继母她有两副面孔"),result.metadata().fields().get("aliases").value());
        assertEquals("盛世清歌",result.metadata().fields().get("author").value());
    }

    @Test void slashFilenameAndCollectionDoNotInventAliases() {
        for(var source:List.of(
                BookDocument.utf8(MediaFormat.TXT,"春天／秋天.txt","第一章\n正文"),
                BookDocument.utf8(MediaFormat.TXT,"春天合集.txt","《春天/秋天合集》作者：甲作者\n第一章\n正文"))) {
            var result=new BookIdentityExtraction().extract(source,Map.of(),Map.of(),null,null,null,null);
            assertFalse(result.metadata().fields().containsKey("aliases"));
        }
    }

    @Test void modelAliasesRequireLiteralEvidenceAndKeepLockedValues() {
        var source=BookDocument.utf8(MediaFormat.TXT,"主名字.txt","书名：主名字\n又名：旧名字\n作者：甲作者\n第一章");
        var ai=modelAnswer("{\"title\":\"主名字\",\"aliases\":[\"旧名字\",\"凭空名字\"]}",new java.util.concurrent.atomic.AtomicInteger());
        var result=extractor.extract(source,Map.of(),Map.of(),model,ai,(c,h,f,compute)->compute.get(),
                new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals(List.of("旧名字"),result.metadata().fields().get("aliases").value());
        assertTrue(result.evidence().containsKey("aliases"));
        var locked=extractor.extract(source,Map.of("aliases",new FieldValue(List.of("人工别名"),Confidence.HIGH,null,true)),Map.of(),model,ai,
                (c,h,f,compute)->compute.get(),new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals(List.of("人工别名"),locked.metadata().fields().get("aliases").value());
    }

    @Test void compositeNameCanBecomePrimaryAndAliasWithoutFalseConflict() {
        var source=BookDocument.utf8(MediaFormat.TXT,"失控臣服／所有人都在等他们离婚.txt","作者：三生糖\n第一章");
        var result=extractor.extract(source,Map.of(),Map.of(),model,
                modelAnswer("{\"title\":\"失控臣服\",\"aliases\":[\"所有人都在等他们离婚\"],\"author\":\"三生糖\"}",new java.util.concurrent.atomic.AtomicInteger()),
                (c,h,f,compute)->compute.get(),new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals("失控臣服",result.metadata().fields().get("title").value());
        assertEquals(List.of("所有人都在等他们离婚"),result.metadata().fields().get("aliases").value());
        assertNotEquals(BookIdentityExtraction.Assistance.CONFLICT,result.assistance());
    }

    private final BookIdentityExtraction extractor = new BookIdentityExtraction();
    private final BookDocument document = BookDocument.utf8(MediaFormat.TXT, "普通书名.txt", "第一章\n正文");
    private final String model = UUID.randomUUID() + "/test";

    @Test void rulesWorkWithoutNodeOrAiServices() {
        var result = extractor.extract(document, Map.of(), Map.of(), null, null, null, null);
        assertEquals("普通书名", result.metadata().fields().get("title").value());
        assertTrue(result.metadata()==null || !result.metadata().fields().containsKey("author"));
        assertEquals(BookIdentityExtraction.Assistance.NOT_CONFIGURED, result.assistance());
    }

    @Test void manualIdentityWinsEvenWhenConfiguredModelIsUnavailable() {
        var result = extractor.extract(document, Map.of("title", FieldValue.of("嵌入标题", Confidence.HIGH)),
                Map.of("title", "人工作品", "author", "人工作者"), model, null, null, null);
        assertEquals("人工作品", result.metadata().fields().get("title").value());
        assertEquals("人工作者", result.metadata().fields().get("author").value());
        assertFalse(result.metadata().fields().get("title").locked());
        assertEquals(BookIdentityExtraction.Assistance.FAILED, result.assistance());
    }

    @Test void completeRuleIdentityIsVerifiedBySelectedModel() {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var source=BookDocument.utf8(MediaFormat.TXT,"《贤妻良妇》蓝_汐.txt","第一章\n正文");
        var result=extractor.extract(source,Map.of(),Map.of(),model,modelAnswer("{\"title\":\"贤妻良妇\",\"author\":\"蓝_汐\"}",calls),
                (context,hash,fingerprint,compute)->compute.get(),new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals(1,calls.get());
        assertEquals("贤妻良妇",result.metadata().fields().get("title").value());
        assertEquals(BookIdentityExtraction.Assistance.VERIFIED,result.assistance());
    }

    @Test void genreSuffixReportedByModelDoesNotCreateFalseTitleConflict() {
        var source=BookDocument.utf8(MediaFormat.TXT,"清明上河图GL.txt","第一章\n正文");
        var result=extractor.extract(source,Map.of(),Map.of(),model,
                modelAnswer("{\"title\":\"清明上河图GL\"}",new java.util.concurrent.atomic.AtomicInteger()),
                (context,hash,fingerprint,compute)->compute.get(),new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals("清明上河图",result.metadata().fields().get("title").value());
        assertEquals(BookIdentityExtraction.Assistance.VERIFIED,result.assistance());
    }

    @Test void conflictingModelDoesNotOverwriteManualIdentity() {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var result=extractor.extract(document,Map.of(),Map.of("title","人工标题"),model,
                modelAnswer("{\"title\":\"普通书名\"}",calls),(context,hash,fingerprint,compute)->compute.get(),
                new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals(1,calls.get());
        assertEquals("人工标题",result.metadata().fields().get("title").value());
        assertEquals(BookIdentityExtraction.Assistance.CONFLICT,result.assistance());
    }

    @Test void malformedEmbeddedIdentityDoesNotDefeatMatchingFilenameOrAi() {
        var source=BookDocument.utf8(MediaFormat.EPUB,"《贤妻良妇》蓝汐.epub","第一章\n正文");
        var embedded=Map.of("title",FieldValue.of("《贤妻良妇》蓝汐",Confidence.HIGH),
                "author",FieldValue.of("Unknown Author",Confidence.HIGH),
                "authors",FieldValue.of(List.of("Unknown Author"),Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("name","Unknown Author","role","AUTHOR"),
                        Map.of("name","译者甲","role","TRANSLATOR")),Confidence.HIGH));
        var result=extractor.extract(source,embedded,Map.of(),model,
                modelAnswer("{\"title\":\"贤妻良妇\",\"author\":\"蓝汐\"}",new java.util.concurrent.atomic.AtomicInteger()),
                (context,hash,fingerprint,compute)->compute.get(),new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        assertEquals("贤妻良妇",result.metadata().fields().get("title").value());
        assertEquals("蓝汐",result.metadata().fields().get("author").value());
        assertFalse(result.metadata().fields().containsKey("authors"));
        assertEquals(List.of(Map.of("name","译者甲","role","TRANSLATOR")),result.metadata().fields().get("creators").value());
        assertEquals(BookIdentityExtraction.Assistance.VERIFIED,result.assistance());
    }

    @Test void realEmbeddedTitleAndAnonymousAttributionRemainAuthoritative() {
        var result=extractor.extract(BookDocument.utf8(MediaFormat.EPUB,"《文件标题》文件作者.epub","正文"),
                Map.of("title",FieldValue.of("真实标题",Confidence.HIGH),"author",FieldValue.of("佚名",Confidence.HIGH)),
                Map.of(),null,null,null,null);
        assertEquals("真实标题",result.metadata().fields().get("title").value());
        assertEquals("佚名",result.metadata().fields().get("author").value());
    }

    @Test void datedAfterwordSignatureSuppliesMissingAuthorBeforeInternetLookup() {
        String body="第一章\n"+"正文".repeat(40000)+"\n——完——\n作者有话要说：又完结了。\n写作后记\n\n蓝汐\n\n2011年6月28日\n\n本文由论坛提供下载";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"清明上河图GL.txt",body),Map.of(),Map.of(),null,null,null,null);
        assertEquals("清明上河图",result.metadata().fields().get("title").value());
        assertEquals("蓝汐",result.metadata().fields().get("author").value());
        assertEquals(List.of("GL"),result.metadata().fields().get("categories").value());
        assertEquals(BasicMetadataExtractor.EvidenceSource.END_MATTER,result.evidence().get("author").get(0).source());
        for(String different:List.of(body.replace("作者有话要说：又完结了。","人物日记"),body.replace("2011年6月28日","某年某月"))) {
            assertFalse(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"清明上河图GL.txt",different),Map.of(),Map.of(),null,null,null,null).metadata().fields().containsKey("author"));
        }
        var corrected=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"清明上河图GL.txt",body),Map.of(),Map.of("author","人工作者"),null,null,null,null);
        assertEquals("人工作者",corrected.metadata().fields().get("author").value());
    }

    private AiCapability modelAnswer(String answer,java.util.concurrent.atomic.AtomicInteger calls) {
        return new AiCapability() {
            public List<Model> models(){return List.of();}
            public Session open(ModelRef ref,Context context){return new Session(){
                public Model model(){return new Model(ref,"test","test",65536,32768,Set.of());}
                public Result complete(Request request,Cancellation cancellation){calls.incrementAndGet();return new Result(answer,null,"stop",1);}
                public void close(){}
            };}
        };
    }

    @Test void failedOptionalAssistanceKeepsKnownFields() {
        var result = extractor.extract(document, Map.of(), Map.of(), model, null, null, null);
        assertEquals("普通书名", result.metadata().fields().get("title").value());
        assertEquals(BookIdentityExtraction.Assistance.FAILED, result.assistance());
        assertTrue(result.messages().stream().anyMatch(message -> message.level().equals("warn")));
    }

    @Test void cancellationIsNotReportedAsSuccessfulFallback() {
        AiCapability capability = new AiCapability() {
            public List<Model> models() { return List.of(); }
            public Session open(ModelRef ref, Context context) {
                throw new AiCapabilityException(AiCapabilityException.Code.CANCELLED);
            }
        };
        AiMetadataMemo memo = (context, hash, fingerprint, computation) -> computation.get();
        var failure = assertThrows(AiCapabilityException.class, () -> extractor.extract(document, Map.of(), Map.of(),
                model, capability, memo, new AiCapability.Context(UUID.randomUUID(), UUID.randomUUID(), "basic-identity")));
        assertEquals(AiCapabilityException.Code.CANCELLED, failure.code());
    }

    @Test void invalidCorrectionIsRejectedBeforeAssistance() {
        assertThrows(IllegalArgumentException.class, () -> extractor.extract(document, Map.of(), Map.of("publisher", "不允许"),
                model, null, null, null));
    }
}
