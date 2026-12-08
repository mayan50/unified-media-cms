package com.unifiedmedia.cms.pipeline.nodes.metadata;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-23 目录名污染轮的最小反例：转换工具把「文件名主干 - 文案/公告/正文首行」
 * 整段写进 dc:title（HIGH）。规则层曾无条件采用内嵌题名，污染随之进入搜索词、
 * 作品题名与发布目录。本组用例先固定污染行为，再要求按独立证据采用干净题名。
 */
class EmbeddedTitlePollutionRegressionTest {
    BookDocument epub(String name,String body){return BookDocument.utf8(MediaFormat.EPUB,name,body);}

    EnrichmentResult run(BookDocument document,String embeddedTitle){
        return new BookIdentityExtraction().extract(document,
                embeddedTitle==null?Map.of():Map.of("title",FieldValue.of(embeddedTitle,Confidence.HIGH)),
                Map.of(),null,null,null,null).metadata();
    }

    @Test void punctuationInLegitimateSubtitleIsNotBlurbEvidence() {
        String title = "大明 - 朱元璋，朱棣与帝国的形成";
        assertEquals(title, run(epub("大明.epub","第一章\n正文"),title).fields().get("title").value());
    }

    @Test void independentlyNamedHyphenatedTitleKeepsItsFullStem() {
        String title = "大明 - 朱元璋与帝国的历史起点";
        assertEquals(title, run(epub(title + ".epub","第一章\n正文"),
                title + " - 公告：欢迎收藏。").fields().get("title").value());
    }

    // ---- 污染样本（来自 11-23 EPUB 轮实测的四本，文案已截短） ----
    @Test @DisplayName("内嵌题名混入接档文案：采用文件名干净题名")
    void blurbAfterCleanHeadIsNotAdoptedIntoTitle() {
        var result=run(epub("余生为期.epub","第一章\n正文"),
                "余生为期 - 接档文：余情可待 重生 ，欢迎小可爱点进专栏收藏。 已完结旧文：孤掷温柔");
        assertEquals("余生为期",result.fields().get("title").value());
        assertEquals(Confidence.MEDIUM,result.fields().get("title").confidence());
        assertFalse(result.fields().get("title").locked());
    }

    @Test @DisplayName("内嵌题名混入正文首行：同样按文件名干净题名")
    void firstBodyLineAppendedToTitleIsNotAdopted() {
        String prose="系统九一：……你有没有发现你师尊不是搞事就是搞你？ 宿主月白：……";
        var result=run(epub("师尊你离我远点.epub",prose+"\n第一章\n正文"),"师尊你离我远点 - "+prose);
        assertEquals("师尊你离我远点",result.fields().get("title").value());
    }

    @Test @DisplayName("文件名主干带题材后缀（穿书）：头段与主干一致即可拆")
    void filenameTailTagTravelsWithTheCleanHead() {
        var result=run(epub("认错女主的代价 穿书.epub","第一章\n正文"),
                "认错女主的代价 穿书 - 我正在日更的新文：《某某某》，坑品有保证，欢迎收藏");
        assertEquals("认错女主的代价 穿书",result.fields().get("title").value());
    }

    @Test @DisplayName("头段含 GL 题材标记：干净题名仍成立并保留类型线索")
    void genreBracketInsideTheHeadIsSeparated() {
        var result=run(epub("纯属意外.epub","第一章\n正文"),
                "纯属意外 GL - 我是个驸马，专职小白脸。 公告：本文于十一月一日开VIP");
        assertEquals("纯属意外",result.fields().get("title").value());
        assertNotNull(result.fields().get("categories"));
        assertTrue(((List<?>)result.fields().get("categories").value()).contains("GL"));
    }

    @Test @DisplayName("文件名无意义时，正文《标记》题名可作为独立证据")
    void markedHeaderTitleIsIndependentEvidence() {
        var result=run(epub("a1b2c3d4e5.epub","《余生为期》\n作者：闵然\n第一章\n正文"),
                "余生为期 - 接档文：余情可待 重生 ，欢迎小可爱点进专栏收藏。");
        assertEquals("余生为期",result.fields().get("title").value());
        assertEquals("闵然",result.fields().get("author").value());
    }

    // ---- 不得误伤的既有行为 ----
    @Test @DisplayName("人工锁定的内嵌题名原样保留，即使混入文案")
    void lockedEmbeddedTitleStaysVerbatim() {
        var locked=FieldValue.locked("余生为期 - 混入文案的锁定题名",Confidence.HIGH);
        var result=new BookIdentityExtraction().extract(epub("余生为期.epub","第一章\n正文"),
                Map.of("title",locked),Map.of(),null,null,null,null).metadata();
        assertEquals(locked,result.fields().get("title"));
    }

    @Test @DisplayName("无文案特征的内嵌题名（含连字符副标题、正常长题名）继续采用")
    void legitimateEmbeddedTitlesKeepCurrentAdoption() {
        var subtitle=run(epub("指环王.epub","第一章\n正文"),"The Lord of the Rings - The Return of the King");
        assertEquals("The Lord of the Rings - The Return of the King",subtitle.fields().get("title").value());
        var volume=run(epub("某书.epub","第一章\n正文"),"某书 - 上册");
        assertEquals("某书 - 上册",volume.fields().get("title").value());
        var longTitle=run(epub("短名.epub","第一章\n正文"),"这是一本正常且相当长的正式中文书名（全一册）");
        assertEquals("这是一本正常且相当长的正式中文书名（全一册）",longTitle.fields().get("title").value());
        // 既有行为（作者名匹配拆分分支，早于本轮）：内嵌题名与文件名主干+署名完全一致时，
        // 已经采用文件名主干，本轮修复不得改变该行为。
        var hyphenated=run(epub("余生为期-完结篇.epub","第一章\n正文"),"余生为期 - 完结篇");
        assertEquals("余生为期",hyphenated.fields().get("title").value());
    }

    @Test void labelAloneCannotConfirmThatATitleTailIsProse() {
        var result=new BookIdentityExtraction().extract(epub("大明.epub","第一章\n正文"),
                Map.of("title",FieldValue.of("大明 - 简介：从实录到帝国史",Confidence.HIGH)),
                Map.of(),null,null,null,null);
        assertEquals(com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.TITLE_CONFIRMATION_REQUIRED,result.review().get("title"));
    }

    @Test void shortFilenameCannotCorroborateRemovalOfALegitimateSubtitleBeforeBlurb() {
        var result=new BookIdentityExtraction().extract(epub("大明.epub","第一章\n正文"),
                Map.of("title",FieldValue.of("大明 - 朱元璋与帝国的历史起点 - 公告：欢迎收藏。",Confidence.HIGH)),
                Map.of(),null,null,null,null);
        assertEquals(com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.TITLE_CONFIRMATION_REQUIRED,result.review().get("title"));
    }

    @Test void uncorroboratedBlurbRequiresTitleConfirmation() {
        var result=new BookIdentityExtraction().extract(epub("别的书.epub","第一章\n正文"),
                Map.of("title",FieldValue.of("余生为期 - 接档文：余情可待 重生 ，欢迎小可爱点进专栏收藏。",Confidence.HIGH)),
                Map.of(),null,null,null,null);
        assertTrue(result.metadata()==null||!result.metadata().fields().containsKey("title"));
        assertEquals(com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.TITLE_CONFIRMATION_REQUIRED,result.review().get("title"));
    }
}
