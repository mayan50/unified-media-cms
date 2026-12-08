package com.unifiedmedia.cms.pipeline.nodes.metadata;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookIdentityRulesRegressionTest {
    BookDocument contextWith(String name,String body){return BookDocument.utf8(MediaFormat.TXT,name,body);}
    EnrichmentResult runEnrich(BookDocument document){
        return new BookIdentityExtraction().extract(document,Map.of(),Map.of(),null,null,null,null).metadata();
    }
    @Test
    void collectionIndexOutsideMarkedTitleDoesNotPolluteIdentity() {
        for(String prefix:List.of("14", "014. ", "１４、")) {
            var result=runEnrich(contextWith(prefix+"《我要这盛世美颜有何用》作者：拉棉花糖的兔子.txt","第一章\n正文"));
            assertEquals("我要这盛世美颜有何用",result.fields().get("title").value());
            assertEquals("拉棉花糖的兔子",result.fields().get("author").value());
        }
        for(String title:List.of("1984","2001太空漫游","14号门")) {
            var result=runEnrich(contextWith("《"+title+"》作者：某作者.txt","第一章\n正文"));
            assertEquals(title,result.fields().get("title").value());
        }
        var unmarked=runEnrich(contextWith("1984作者：乔治·奥威尔.txt","第一章\n正文"));
        assertEquals("1984",unmarked.fields().get("title").value());
    }
    @Test
    void numericDashSuffixIsNotAnInferredAuthor() {
        for(String name:List.of("CMS-batch-02.txt","普通书名-01.txt","普通书名-０１.txt")) {
            var result=runEnrich(contextWith(name,"第一章\n正文"));
            assertTrue(result==null||!result.fields().containsKey("author"));
        }
        var explicit=runEnrich(contextWith("《书名》作者：123.txt","第一章\n正文"));
        assertEquals("123",explicit.fields().get("author").value());
    }
    @Test
    void conflictingFrontMatterDoesNotOverrideExplicitFilenameOrBecomeLockedEvidence() throws Exception {
        var result=runEnrich(contextWith("《文件名标题》作者：文件名作者.txt","《正文标题》\n作者：正文作者\n第一章\n正文"));
        assertEquals("文件名标题",result.fields().get("title").value());
        assertEquals("文件名作者",result.fields().get("author").value());
        assertEquals(Confidence.MEDIUM,result.fields().get("title").confidence());
        assertFalse(result.fields().get("title").locked());
        assertFalse(result.fields().get("author").locked());
    }
    @Test
    void editionAnnotationAndExplicitAuthorNeverBecomePartOfMarkedTitle() throws Exception {
        for(String suffix:List.of("（精校版全本+番外完）", "[校对版][全本+番外完]", "(精校版)(全本)", "（整理未校对精校版全本）")) {
            var result=runEnrich(contextWith("《桃李不言gl》"+suffix+" 作者：一盏夜灯.txt","第一章\n正文"));
            assertEquals("桃李不言gl",result.fields().get("title").value());
            assertEquals("一盏夜灯",result.fields().get("author").value());
            assertFalse(result.fields().get("title").locked());
        }
    }

    @Test
    void unlabelledCastNamesDoNotBecomeOneInventedAuthor() {
        for (String suffix : List.of("严峋  傅菁菁", "严峋、傅菁菁")) {
            var unknown = runEnrich(contextWith("《他生故》" + suffix + ".txt", "第一章\n正文"));
            assertEquals("他生故", unknown.fields().get("title").value());
            assertFalse(unknown.fields().containsKey("author"));
            var header = runEnrich(contextWith("《他生故》" + suffix + ".txt", "作者：明确作者\n第一章\n正文"));
            assertEquals("明确作者", header.fields().get("author").value());
        }
        var labelled = runEnrich(contextWith("《书名》作者：甲作者  乙作者.txt", "第一章\n正文"));
        assertEquals("甲作者  乙作者", labelled.fields().get("author").value());
        var english = runEnrich(contextWith("《The Book》J. R. R. Tolkien.txt", "第一章\n正文"));
        assertEquals("J. R. R. Tolkien", english.fields().get("author").value());
    }

    @Test
    void packagingAndAliasNotesDoNotBecomeThePrimaryTitle() {
        for (String prefix : List.of("【整理热文】", "【推文】", "【独家整理】", "【付费独家】", "【付费热文】", "【14w收藏】", "【1.5万收藏】", "【推荐】【2w收藏】", "【推荐++】【4.2w收藏】", "【起点老文】")) {
            var result = runEnrich(contextWith(prefix + "《主要书名》又名《另一个名字》甲、乙 作者：某作者.txt", "第一章\n正文"));
            assertEquals("主要书名", result.fields().get("title").value());
            assertEquals("某作者", result.fields().get("author").value());
        }
        var characters = runEnrich(contextWith("【付费热文】《主要书名》甲、乙 作者：某作者.txt", "第一章\n正文"));
        assertEquals("主要书名", characters.fields().get("title").value());
        var genre = runEnrich(contextWith("GL《主要书名》作者：某作者.txt", "第一章\n正文"));
        assertEquals("主要书名", genre.fields().get("title").value());
        assertEquals(List.of("GL"), genre.fields().get("categories").value());
        var essay = runEnrich(contextWith("论《红楼梦》作者：某作者.txt", "第一章\n正文"));
        assertEquals("论《红楼梦》", essay.fields().get("title").value());
        var unmarked = runEnrich(contextWith("【14w收藏】作者：某作者.txt", "第一章\n正文"));
        assertEquals("【14w收藏】", unmarked.fields().get("title").value());
        var sequel = runEnrich(contextWith("《甲书》第二卷作者：某作者.txt", "第一章\n正文"));
        assertEquals("《甲书》第二卷", sequel.fields().get("title").value());
        var collection = runEnrich(contextWith("《甲书》与《乙书》作者：某作者.txt", "第一章\n正文"));
        assertEquals("《甲书》与《乙书》", collection.fields().get("title").value());
    }

    @Test
    void sourceChannelAndRevisionRangeAreNotAuthors() {
        for (String name : List.of("《卧底黑帮》（修订版23—24）.txt", "冰箱贴里的情话（公众号）.txt")) {
            var result = runEnrich(contextWith(name, "第一章\n正文"));
            assertNull(result.fields().get("author"));
        }
        var unmarked = runEnrich(contextWith("【付费独家】换命 作者：饮月.txt", "第一章\n正文"));
        assertEquals("换命", unmarked.fields().get("title").value());
        assertEquals("饮月", unmarked.fields().get("author").value());
        var genre = runEnrich(contextWith("BG不侍寝？砍了!.txt", "第一章\n正文"));
        assertEquals("不侍寝？砍了!", genre.fields().get("title").value());
        var english = runEnrich(contextWith("GLORY与故事.txt", "第一章\n正文"));
        assertEquals("GLORY与故事", english.fields().get("title").value());
    }

    @Test
    void bracketedCollectionGenreAndPublicationNotesRemainSeparateFromIdentity() {
        for(String prefix:List.of("【校园】","［娱乐圈］","[BL]","【快穿】","[重生]")) {
            var result=runEnrich(contextWith(prefix+"《主要书名》作者：某作者.txt","第一章\n正文"));
            assertEquals("主要书名",result.fields().get("title").value());
            assertEquals("某作者",result.fields().get("author").value());
            assertNotNull(result.fields().get("categories"));
        }
        var edition=runEnrich(contextWith("《主要书名》作者：某作者（台版无删减，实体书版隐含的片段，小番外特典）.txt","第一章\n正文"));
        assertEquals("某作者",edition.fields().get("author").value());
        var realTitle=runEnrich(contextWith("《[校园]那些故事》作者：某作者（别名）.txt","第一章\n正文"));
        assertEquals("[校园]那些故事",realTitle.fields().get("title").value());
        assertEquals("某作者（别名）",realTitle.fields().get("author").value());
        var unknown=runEnrich(contextWith("【研究】《甲书》作者：某作者.txt","第一章\n正文"));
        assertEquals("【研究】《甲书》",unknown.fields().get("title").value());
    }

    @Test
    void byAuthorMarkerAcceptsFilenameBoundariesWithoutSplittingWordsOrPenNames() {
        for(String name:List.of("《主要书名》 by 某作者（古代 灵异 温馨 HE）.txt","【快穿】《主要书名》by 某作者.txt","主要书名_by某作者_青春校园爆笑.txt")) {
            var result=runEnrich(contextWith(name,"第一章\n正文"));
            assertEquals("主要书名",result.fields().get("title").value());
            assertEquals("某作者",result.fields().get("author").value());
        }
        var underscore=runEnrich(contextWith("《主要书名》by 蓝_汐.txt","第一章\n正文"));
        assertEquals("蓝_汐",underscore.fields().get("author").value());
        var title=runEnrich(contextWith("Ruby与红宝石作者：某作者.txt","第一章\n正文"));
        assertEquals("Ruby与红宝石",title.fields().get("title").value());
        var penName=runEnrich(contextWith("《主要书名》作者：某作者（古代作家）.txt","第一章\n正文"));
        assertEquals("某作者（古代作家）",penName.fields().get("author").value());
    }

    @Test
    void authorDoesNotConsumeEditionNotesOrTranslator() {
        var castNote = runEnrich(contextWith("《书名》作者：某作者（高岭之花下神坛，男主非好人，清冷型疯批）.txt", "第一章\n正文"));
        assertEquals("某作者", castNote.fields().get("author").value());
        var pairingNote = runEnrich(contextWith("《书名》作者：某作者（切开黑的戏精攻X游乐人间佛系受）.txt", "第一章\n正文"));
        assertEquals("某作者", pairingNote.fields().get("author").value());
        var reversedPairing = runEnrich(contextWith("《书名》作者：某作者（病美人江故受vs室友司珩攻）.txt", "第一章\n正文"));
        assertEquals("某作者", reversedPairing.fields().get("author").value());
        var characterPairing = runEnrich(contextWith("《书名》作者：某作者（校园声控甜文，暴躁学霸VS高冷新生）.txt", "第一章\n正文"));
        assertEquals("某作者", characterPairing.fields().get("author").value());
        var unlabelledPairing = runEnrich(contextWith("【推荐】【2w收藏】书名（主攻，温润败类攻+疯批美人受）.txt", "第一章\n正文"));
        assertEquals("书名", unlabelledPairing.fields().get("title").value());
        assertNull(unlabelledPairing.fields().get("author"));
        var descriptivePairing = runEnrich(contextWith("《书名》作者：某作者（先婚后爱，直球爱撩x矜贵粘人）.txt", "第一章\n正文"));
        assertEquals("某作者", descriptivePairing.fields().get("author").value());
        var doubledSeparator = runEnrich(contextWith("【推荐】教授，抑制剂要吗--荒川黛.txt", "第一章\n正文"));
        assertEquals("教授，抑制剂要吗", doubledSeparator.fields().get("title").value());
        assertEquals("荒川黛", doubledSeparator.fields().get("author").value());
        var annotated = runEnrich(contextWith("《破云2.吞海》作者：淮上（补肉版+5番外）.txt", "第一章\n正文"));
        assertEquals("淮上", annotated.fields().get("author").value());
        var translated = runEnrich(contextWith("《阴阳师》作者：（日）梦枕獏／译者：茂吕美耶.txt", "第一章\n正文"));
        assertEquals("（日）梦枕獏", translated.fields().get("author").value());
        var penName = runEnrich(contextWith("《普通书名》作者：作者（别名）.txt", "第一章\n正文"));
        assertEquals("作者（别名）", penName.fields().get("author").value());
    }

    @Test
    void unmarkedTitleCanHaveExplicitAuthorAfterEditionNote() throws Exception {
        var result=runEnrich(contextWith("桃李不言（精校版全本+番外完）作者：一盏夜灯.txt","第一章\n正文"));
        assertEquals("桃李不言",result.fields().get("title").value());
        assertEquals("一盏夜灯",result.fields().get("author").value());
    }

    @Test
    void statusWordsInsideRealTitleAreNotDeleted() throws Exception {
        for(String name:List.of("《全本人生》.txt","全本人生.txt","《完结之后》[精校版].txt")) {
            var result=runEnrich(contextWith(name,"第一章\n正文"));
            assertEquals(name.startsWith("《完结")?"完结之后":"全本人生",result.fields().get("title").value());
            assertFalse(result.fields().containsKey("author"));
        }
    }

    @Test
    void emptyAuthorMarkerDoesNotConsumeNextLineOrMetadata() throws Exception {
        var result=runEnrich(contextWith("普通书名.txt","作者：\n第一章\n正文"));
        assertFalse(result.fields().containsKey("author"));
        result=runEnrich(contextWith("普通书名.txt","作者：J. R. R. Tolkien  字数：12345\n第一章\n正文"));
        assertEquals("J. R. R. Tolkien",result.fields().get("author").value());
    }

    @Test
    void storyBodyMentionsAreNotFrontMatterIdentity() throws Exception {
        var result=runEnrich(contextWith("a1b2c3d4e5.txt","第一章 开始\n他说《另一本书》很好看\n作者：故事里的角色"));
        assertNull(result);
        result=runEnrich(contextWith("a1b2c3d4e5.txt","推荐阅读《别的作品》\n第一章\n正文"));
        assertNull(result);
    }

    @Test
    void markedTitleAndAuthorInternalUnderscore() throws Exception {
        var result = runEnrich(contextWith("《贤妻良妇》蓝_汐.txt", "第一章\n正文"));
        assertEquals("贤妻良妇", result.fields().get("title").value());
        assertEquals("蓝_汐", result.fields().get("author").value());
    }

    @Test
    void malformedCompletionSuffixDoesNotPolluteTitle() throws Exception {
        var result = runEnrich(contextWith("拉模拉样完结)(GL).txt", "作者：蓝汐\n第一章\n正文"));
        assertEquals("拉模拉样", result.fields().get("title").value());
        assertEquals("蓝汐", result.fields().get("author").value());
    }

    @Test
    void markedTitleGenreLabelIsNotAnAuthor() throws Exception {
        var result = runEnrich(contextWith("《书名》(GL).txt", "第一章\n正文"));
        assertEquals("书名", result.fields().get("title").value());
        assertFalse(result.fields().containsKey("author"));
        assertNotNull(result.fields().get("categories"));
        assertFalse(result.fields().containsKey("tags"));
    }


    @Test
    @DisplayName("文件名书名_作者（书名以》结尾）")
    void underscoreSeparator() throws Exception {
        BookDocument ctx = contextWith("《余生为期》_闵然.txt", "第一章 开始\n正文");
        EnrichmentResult r = runEnrich(ctx);
        assertNotNull(r);
        assertEquals("book_identity", r.source());
        assertEquals("余生为期", r.fields().get("title").value());
        assertEquals("闵然", r.fields().get("author").value());
        // 推断值不锁定
        assertFalse(r.fields().get("title").locked());
        assertEquals(Confidence.MEDIUM, r.fields().get("title").confidence());
    }

    @Test
    @DisplayName("文件名 书名(作者)")
    void parenthesizedAuthor() throws Exception {
        BookDocument ctx = contextWith("余生为期(闵然).txt", "第一章 开始\n正文");
        EnrichmentResult r = runEnrich(ctx);
        assertEquals("余生为期", r.fields().get("title").value());
        assertEquals("闵然", r.fields().get("author").value());
    }

    @Test
    @DisplayName("正文明确标记：作者：XXX")
    void authorFromContent() throws Exception {
        BookDocument ctx = contextWith("流水过客.txt", "作者：冷千山\n\n第一章 开始\n正文");
        EnrichmentResult r = runEnrich(ctx);
        assertNotNull(r.fields().get("title"), "中文文件名兜底可提取书名");
        assertEquals("冷千山", r.fields().get("author").value(), "正文标记提取作者");
    }

    @Test
    @DisplayName("无意义文件名 → 正文《书名》fallback")
    void meaninglessFilenameFallback() throws Exception {
        BookDocument ctx = contextWith("a1b2c3d4e5.txt", "《虚构之书》\n作者：某人\n第一章 开始\n正文");
        EnrichmentResult r = runEnrich(ctx);
        assertEquals("虚构之书", r.fields().get("title").value());
    }

    @Test
    @DisplayName("GL 文件名类型 → categories + genreHints 字段")
    void genreHintTags() throws Exception {
        BookDocument ctx = contextWith("流水过客GL.txt", "第一章 开始\n正文");
        EnrichmentResult r = runEnrich(ctx);
        assertEquals(List.of("GL"), r.fields().get("categories").value());
        assertEquals("GL", r.fields().get("genreHints").value());
    }


    @Test void embeddedMetadataKeepsItsOriginalEvidenceAndLock(){
        var title=FieldValue.locked("嵌入标题",Confidence.HIGH);
        var result=new BookIdentityExtraction().extract(contextWith("《文件标题》作者：文件作者.txt","书名：正文标题\n作者：正文作者\n正文"),
                Map.of("title",title,"author",FieldValue.of("嵌入作者",Confidence.HIGH)),Map.of(),null,null,null,null);
        assertEquals(title,result.metadata().fields().get("title"));
        assertEquals("嵌入作者",result.metadata().fields().get("author").value());
    }
    @Test void nativeEpubInputIsAccepted(){
        assertEquals("电子书",runEnrich(BookDocument.utf8(MediaFormat.EPUB,"电子书.epub","第一章\n正文")).fields().get("title").value());
    }
    @Test void messagesDoNotExposeBodyOrInventUnknownIdentity(){
        var result=new BookIdentityExtraction().extract(contextWith("a1b2c3d4e5.txt","绝密正文标记XYZ"),Map.of(),Map.of(),null,null,null,null);
        assertNull(result.metadata());
        for(var message:result.messages()){assertFalse(message.text().contains("绝密正文标记XYZ"));assertFalse(message.text().contains("Unknown"));}
    }
}
