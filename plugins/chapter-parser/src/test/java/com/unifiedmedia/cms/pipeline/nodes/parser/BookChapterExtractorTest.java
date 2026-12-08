package com.unifiedmedia.cms.pipeline.nodes.parser;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BookChapterExtractorTest {
    private final BookChapterExtractor extractor = new BookChapterExtractor();

    @Test void trailingArabicOrdinalsRequireNarrativeLayoutAndKeepOriginalJumps() {
        var titles=List.of("雾城01","雾城02","雾城03","雾城85","雾城02","雾城03");
        String body="\n　　夜色笼罩着安静的街道。\n\n　　两人沿着河岸走向远处。\n\n　　他们决定在天亮前找到旅店。\n\n\n";
        String content="旅行者\n　　故事从远处开始。\n\n"+String.join(body,titles)+body;
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"suffix.txt",content),null,null);
        assertEquals(titles,result.chapters().stream().map(ChapterInfo::title).toList());
        int after=-1;
        for(var chapter:result.chapters()){
            int expected=content.indexOf(chapter.title(),after+1);
            assertEquals(expected,chapter.charOffset());after=expected;
        }
    }

    @Test void trailingArabicOrdinalsRejectListsCodeSentencesAndWeakSeries() {
        String narrative="\n　　夜色笼罩着安静的街道。\n\n　　两人沿着河岸走向远处。\n\n　　他们决定在天亮前找到旅店。\n\n\n";
        String code="\n  int value = 1;\n\n  if (value > 0) {\n\n  return value;\n\n\n";
        String ordinary="\n夜色笼罩着安静的街道。\n\n两人沿着河岸走向远处。\n\n他们决定在天亮前找到旅店。\n\n\n";
        for(String content:List.of("步骤1\n步骤2\n步骤3",
                String.join(code,List.of("变量1","变量2","变量3"))+code,
                String.join(ordinary,List.of("他们听见风声1","他们听见风声2","他们听见风声3"))+ordinary,
                String.join(narrative,List.of("雨城1","雨城2"))+narrative,
                String.join(narrative,List.of("雨城1","雨城3","雨城5"))+narrative))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"ordinary.txt",content),null,null).chapters().isEmpty());
    }

    @Test void adjacentCompositeSeriesRemainSingleUnchangedChapterTitles() {
        var titles=List.of("雨城11/风声前奏1","雨城12/风声前奏2","雨城（完）/风声前奏3");
        String body="\n　　夜色笼罩着安静的街道。\n\n　　两人沿着河岸走向远处。\n\n　　他们决定在天亮前找到旅店。\n\n\n";
        String content=String.join(body,titles)+body;
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"bridge.txt",content),null,null);
        assertEquals(titles,result.chapters().stream().map(ChapterInfo::title).toList());
        for(var chapter:result.chapters())assertEquals(content.indexOf(chapter.title()),chapter.charOffset());
    }

    @Test void compositeSeriesRejectDenseListsAndUnconfirmedLeftHandNumbers() {
        String body="\n　　夜色笼罩着安静的街道。\n\n　　两人沿着河岸走向远处。\n\n　　他们决定在天亮前找到旅店。\n\n\n";
        for(String content:List.of("商品1/商品2\n商品2/商品3\n商品3/商品4",
                String.join(body,List.of("雨城1/风声前奏1","雨城4/风声前奏2","雨城7/风声前奏3"))+body))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"ordinary.txt",content),null,null).chapters().isEmpty());
    }

    @Test void trailingArabicOrdinalsAreNotPeersOfExplicitChapterParents() {
        String body="\n　　夜色笼罩着安静的街道。\n\n　　两人沿着河岸走向远处。\n\n　　他们决定在天亮前找到旅店。\n\n\n";
        String content="第一章 总览\n"+String.join(body,List.of("雾城1","雾城2","雾城3"))+body+"第二章 后续\n正文";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"subsections.txt",content),null,null);
        assertEquals(List.of("第一章 总览","第二章 后续"),result.chapters().stream().map(ChapterInfo::title).toList());
    }

    @Test void namedBracketedOrdinalsKeepLockMarkersFinalesAndSourceOffsets() {
        var titles=List.of("雨后（一）","🔒雨后（二）","🔒雨后（四）","🔒雨后（完）","风起（一）","风起（二）","风起（完）");
        String content=String.join("\n第一段\n\n第二段\n\n",titles)+"\n末段";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"named.txt",content),null,null);
        assertEquals(titles,result.chapters().stream().map(ChapterInfo::title).toList());
        for(var chapter:result.chapters())assertEquals(content.indexOf(chapter.title()),chapter.charOffset());
    }

    @Test void namedBracketedOrdinalsRequireARepeatedBodySeparatedSeries() {
        for(String content:List.of("日常（一）\n正文\n\n正文\n\n日常（完）\n正文",
                "打开软件（一）\n打开软件（二）\n打开软件（完）",
                "雨后（一）\n\n\n\n\n雨后（二）",
                "雨后（一）\n正文\n\n正文\n\n风起（二）\n正文"))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"ordinary.txt",content),null,null).chapters().isEmpty());
    }

    @Test void namedBracketedSubsectionsDoNotBecomePeersOfExplicitChapters() {
        String content="第一章 总览\n步骤（一）\n第一段\n\n第二段\n\n步骤（二）\n第三段\n\n第四段\n\n步骤（完）\n结束\n第二章 后续\n正文";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"sections.txt",content),null,null);
        assertEquals(List.of("第一章 总览","第二章 后续"),result.chapters().stream().map(ChapterInfo::title).toList());
    }

    @Test void starCommaHeadingsNeedRepeatedSpacedSectionsAndKeepSourceOffsets() {
        String content = "书名\n☆、投资宴\n第一段\n\n第二段\n\n☆、社会我沉哥\n第三段\n\n第四段\n\n☆、送你回去\n第五段";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "stars.txt", content), null, null);
        assertEquals(List.of("☆、投资宴", "☆、社会我沉哥", "☆、送你回去"), result.chapters().stream().map(ChapterInfo::title).toList());
        for (var chapter : result.chapters()) assertEquals(content.indexOf(chapter.title()), chapter.charOffset());
        for (String ordinary : List.of("☆、普通装饰行\n正文", "☆、打开软件\n☆、导入文件\n☆、完成"))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT, "instructions.txt", ordinary), null, null).chapters().isEmpty());
    }

    @Test void dashWrappedChapterMarkersRemainChaptersWithoutChangingTheTitle() {
        String content = "——第一章——\n正文\n——第二章 相逢——\n正文\n——第三章——\n正文";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "dashes.txt", content), null, null);
        assertEquals(List.of("——第一章——", "——第二章 相逢——", "——第三章——"), result.chapters().stream().map(ChapterInfo::title).toList());
        for (var chapter : result.chapters()) assertEquals(content.indexOf(chapter.title()), chapter.charOffset());
        assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT, "decoration.txt", "——普通装饰——\n正文"), null, null).chapters().isEmpty());
    }

    @Test void namedStarHeadingAndItsPrintedCounterAreOneChapter() {
        String content = "☆、2他乡遇故知\n\n1\n第一段\n\n第二段\n\n☆、3重逢\n\n2\n第三段\n\n第四段\n\n☆、第3章 归来\n第3章归来\n第五段"
                + "\n正文\n".repeat(6) + "☆、后续一" + "\n正文\n".repeat(6) + "☆、后续二" + "\n正文\n".repeat(6) + "☆、后续三\n正文";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "export.txt", content), null, null);
        assertEquals(List.of("☆、2他乡遇故知", "☆、3重逢", "☆、第3章 归来", "☆、后续一", "☆、后续二", "☆、后续三"), result.chapters().stream().map(ChapterInfo::title).toList());
        for (var chapter : result.chapters()) assertEquals(content.indexOf(chapter.title()), chapter.charOffset());
        String separate = "☆、第一章 开始\n正文\n第1章开始\n另一节正文";
        assertEquals(2, extractor.extract(BookDocument.utf8(MediaFormat.TXT, "separate.txt", separate), null, null).chapters().size());
    }
    @Test void enclosedOrdinalsAndBareChineseNumbersNeedBodyAndSequence() {
        for (var headings : List.of(List.of("（1）", "（2）", "（3）"),
                List.of("（一）开始", "（二）后来", "（三）再会"),
                List.of("【一】", "【二】", "【三】"), List.of("一", "二", "三"))) {
            String content = String.join("\n正文第一段\n\n正文第二段\n\n", headings) + "\n结尾正文";
            var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "enclosed.txt", content), null, null);
            assertEquals(headings, result.chapters().stream().map(ChapterInfo::title).toList());
            for (var chapter : result.chapters()) {
                int offset = content.startsWith(chapter.title() + "\n") ? 0 : content.indexOf("\n" + chapter.title() + "\n") + 1;
                assertEquals(offset, chapter.charOffset());
            }
        }
        for (String ordinary : List.of("（1）打开软件\n（2）导入文件\n（3）结束", "【一】\n【二】\n【三】", "一\n二\n三", "（1）只有一个编号\n普通正文"))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT, "instructions.txt", ordinary), null, null).chapters().isEmpty());
    }

    @Test void enclosedCatalogPreservesSourceGapsOnceItsSequenceIsEstablished() {
        var headings = List.of("（一）开始", "（二）继续", "（四）原文跳号");
        String content = String.join("\n正文第一段\n\n正文第二段\n\n", headings) + "\n结束";
        assertEquals(headings, extractor.extract(BookDocument.utf8(MediaFormat.TXT,"gaps.txt",content),null,null)
                .chapters().stream().map(ChapterInfo::title).toList());
    }

    @Test void nestedSectionsAreNotPromotedToPeerChapters() {
        var headings = List.of("第1章 正文", "【一】", "【二】", "第2章 后续", "【一】", "【二】");
        String content = String.join("\n正文第一段\n\n正文第二段\n\n", headings) + "\n结束";
        assertEquals(List.of("第1章 正文", "第2章 后续"), extractor.extract(BookDocument.utf8(MediaFormat.TXT,"nested.txt",content),null,null)
                .chapters().stream().map(ChapterInfo::title).toList());
        String continued = content.replace("第2章 后续\n正文第一段\n\n正文第二段\n\n【一】", "第2章 后续\n正文第一段\n\n正文第二段\n\n【三】").replaceAll("【二】\\n结束$", "【四】\n结束");
        assertEquals(List.of("第1章 正文", "第2章 后续"), extractor.extract(BookDocument.utf8(MediaFormat.TXT,"continued.txt",continued),null,null)
                .chapters().stream().map(ChapterInfo::title).toList());
        var mixed = List.of("第1章 正文", "（2）", "（3）", "第4章 后续");
        String mixedContent = String.join("\n正文第一段\n\n正文第二段\n\n", mixed) + "\n结束";
        assertEquals(mixed, extractor.extract(BookDocument.utf8(MediaFormat.TXT,"mixed.txt",mixedContent),null,null)
                .chapters().stream().map(ChapterInfo::title).toList());
    }
    @Test void numberedTitlesWithoutSpacesAreNotLostAndDecimalTextIsNotAHeading() {
        String content="1、流年不利\n正文\n\n第二段\n\n2、新的转折\n正文\n\n第二段\n\n3.长标题\n正文\n\n第二段\n\n4、【全文完】番外\n正文\n3.14159\n1.25 米";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"numbered.txt",content),null,null);
        assertEquals(List.of("1、流年不利","2、新的转折","3.长标题","4、【全文完】番外"),result.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(content.indexOf("4、【全文完】番外"),result.chapters().get(3).charOffset());
        assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"list.txt","1、准备材料\n2、开始操作\n3、完成检查"),null,null).chapters().isEmpty());
    }
    @Test void bareNumbersAndSpacedTitlesRequireASequenceWithBody() {
        String content="1\n正文一\n\n正文二\n\n2\n正文三\n\n正文四\n\n3 校园故事\n正文五";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"number-only.txt",content),null,null);
        assertEquals(List.of("1","2","3 校园故事"),result.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(content.indexOf("3 校园故事"),result.chapters().get(2).charOffset());
        for(String ordinary:List.of("1\n2\n3", "2026\n普通正文", "1 普通清单\n2 下一项\n3 结束", "3.14159\n普通正文"))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"ordinary.txt",ordinary),null,null).chapters().isEmpty());
    }

    @Test void colonHeadingsDeduplicateExportedCopiesWithoutChangingBodyOffsets() {
        String content="001:开始\n正文\n\n下一段\n\n002:相遇\n002:相遇\n正文\n\n下一段\n\n003：归来 003：归来\n正文";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"colon.txt",content),null,null);
        assertEquals(List.of("001:开始","002:相遇","003：归来"),result.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(content.indexOf("002:相遇"),result.chapters().get(1).charOffset());
        assertEquals(content.indexOf("003：归来"),result.chapters().get(2).charOffset());
        for(String ordinary:List.of("12:30\n正文\n\n正文\n\n13:30", "1:打开软件\n2:导入文件\n3:完成"))
            assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"list.txt",ordinary),null,null).chapters().isEmpty());
    }

    @Test void ideographicHeadingSpacesAreRealWhitespace() {
        var document=BookDocument.utf8(MediaFormat.TXT,"spaces.txt","第二百零八章　神力\n正文\n第332章　标题\n正文");
        assertEquals(2,extractor.extract(document,null,null).chapters().size());
    }

    @Test void mixedDecoratedEnglishHeadingsRemainCompleteAndKeepOffsets() {
        String content="书名\n☆、chapter1\n正文\n\n第二段\n\n第2章 chapter2 [VIP]\n正文\n\n第二段\n\n☆、第3章 chapter3\n正文\n\n第二段\n\n4、chapter4\n正文\n\n第二段\n\n5.chapter5\n正文\n\n第二段\n\n1、普通编号清单\n☆、普通装饰行";
        var doc=BookDocument.utf8(MediaFormat.TXT,"mixed.txt",content);
        var result=extractor.extract(doc,null,null);
        assertEquals(List.of("☆、chapter1","第2章 chapter2 [VIP]","☆、第3章 chapter3","4、chapter4","5.chapter5"),result.chapters().stream().map(ChapterInfo::title).toList());
        for(var chapter:result.chapters())assertTrue(content.substring(chapter.charOffset()).startsWith(chapter.title()));
    }

    @Test void compactAndAbbreviatedHeadingsAreNotDiscarded() {
        String content = "第1章进组\n正文\n\n第二段\n\n第2章研读会\n正文\n\n第二段\n\n【第一卷】卷名  chap.1 搭讪教程\n正文\n\n第二段\n\n【第一卷】卷名  chap.2 推理教程\n正文";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "compact.txt", content), null, null);
        assertEquals(4, result.chapters().size());
        var rawTitles = List.of("第1章进组", "第2章研读会", "【第一卷】卷名  chap.1 搭讪教程", "【第一卷】卷名  chap.2 推理教程");
        for (int i = 0; i < rawTitles.size(); i++) assertEquals(content.indexOf(rawTitles.get(i)), result.chapters().get(i).charOffset());
        assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT, "chat.txt", "【小明】：chapter1不是当前章节标题\n第一天他去上学"), null, null).chapters().isEmpty());
    }

    @Test void gluedChapterMarkerCannotTurnANarrativeSentenceIntoAHeading() {
        // 「第二章的正文。」是正文句（句末句号、章序后直接接叙述成分），
        // 不能仅因行首是「第二章」就被切成章节；紧贴式无标点标题仍须保留。
        String content = "书名：整理闭环测试\n作者：试用作者\n第一章 初见\n这是正常流程的正文。\n第二章 再会\n第二章的正文。\n";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "narrative.txt", content), null, null);
        assertEquals(List.of("第一章 初见", "第二章 再会"), result.chapters().stream().map(ChapterInfo::title).toList());
        int headingOffset = content.indexOf("第二章 再会");
        assertEquals(headingOffset, result.chapters().get(1).charOffset());
        assertTrue(content.indexOf("第二章的正文。") > headingOffset);
        // 紧贴式合法标题（无句末标点）不受影响
        var compact = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "compact-narr.txt",
                "第1章进组\n正文\n\n第二段\n\n第2章研读会\n正文"), null, null);
        assertEquals(List.of("第1章进组", "第2章研读会"), compact.chapters().stream().map(ChapterInfo::title).toList());
    }

    @Test void punctuatedGluedHeadingsAreRecognizedForFirstAndMiddleChapters() {
        // 句末问号/感叹号不再全行封禁：紧贴式短标题在章序连续且夹有正文时成立。
        // 覆盖首章、中间章、问句/感叹标题混排，以及原始字符偏移不被标点改动。
        String content = "第1章你是谁？\n这是第一章的正文。\n\n第2章出发！\n这是第二章的正文。\n\n第3章真的？\n这是第三章的正文。";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "punct.txt", content), null, null);
        var titles = List.of("第1章你是谁？", "第2章出发！", "第3章真的？");
        assertEquals(titles, result.chapters().stream().map(ChapterInfo::title).toList());
        for (var chapter : result.chapters())
            assertEquals(content.indexOf(chapter.title()), chapter.charOffset());
    }

    @Test void punctuatedGluedHeadingContinuesSpacedCatalogAndSameOrdinalBodyEchoIsNotADuplicate() {
        // 与带空格的常规标题混排时仍按章序接续；同序号正文回声行不得生成第二个目录项。
        String echo = "第1章 初见\n这是第一章的正文。\n第2章 再会\n这是第二章的正文。\n第2章你好！\n这仍然是第二章正文。";
        var echoed = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "echo.txt", echo), null, null);
        assertEquals(List.of("第1章 初见", "第2章 再会"), echoed.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(echo.indexOf("第2章 再会"), echoed.chapters().get(1).charOffset());

        String mixed = "第1章 初见\n这是第一章的正文。\n\n第2章出发！\n这是第二章的正文。";
        var mixedResult = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "mixed.txt", mixed), null, null);
        assertEquals(List.of("第1章 初见", "第2章出发！"), mixedResult.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(mixed.indexOf("第2章出发！"), mixedResult.chapters().get(1).charOffset());
    }

    @Test void punctuatedGluedLineWithoutSequenceOrLayoutSupportStaysBody() {
        // 无章序承接：前面超过首章容许的短前文行数、又无下一章佐证时，问句行只是正文。
        String frontMatter = String.join("\n", List.of(
                "他醒来时窗外正下着雨。", "门口的风铃轻轻响了一声。", "桌上还放着没写完的信。",
                "巷子里传来脚步声。", "一只猫跳过了矮墙。", "远处的钟声敲了七下。",
                "她把围巾绕了两圈。")) + "\n第3章怎么办？\n他这样问自己。";
        assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT, "lonely.txt", frontMatter), null, null)
                .chapters().isEmpty());
        // 章序跳跃且无下一章佐证，即使后面有正文也不能单靠句末标点成章。
        String jump = "第1章初见\n这是第一章的正文。\n\n第5章怎么办？\n这不是连续的章节。";
        assertEquals(List.of("第1章初见"),
                extractor.extract(BookDocument.utf8(MediaFormat.TXT, "jump.txt", jump), null, null)
                        .chapters().stream().map(ChapterInfo::title).toList());
        // 标题后没有正文布局：紧邻结尾的孤行不成立。
        String trailing = "第1章你是谁？";
        assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT, "trailing.txt", trailing), null, null)
                .chapters().isEmpty());
    }

    @Test void repeatedPageHeadersProduceOneEntryPerActualChapter() {
        String content = "N-第一章-1\n正文\n\n第二段\n\nN-第一章-2\n正文\n\n第二段\n\n12-第二章-1\n正文\n\n第二段\n\nP-第2章-2\n正文";
        var result = extractor.extract(BookDocument.utf8(MediaFormat.TXT, "pages.txt", content), null, null);
        assertEquals(List.of("第一章", "第二章"), result.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(content.indexOf("12-第二章-1"), result.chapters().get(1).charOffset());
    }

    @Test void exportedCatalogLabelDoesNotHideInterleavedChapterHeadings() {
        String content="Chapter 7\n正文\n\n第二段\n\n章节目录 第8章 Chapter 8\n正文\n\n第二段\n\n章节目录 第9章Chapter 9\n正文\n\n第二段\n\n章节目录：Chapter 10\n正文\n\n第二段\n\n章节目录 11、Chapter 11\n正文\n\n第二段\n\n正文 Chapter 12\n正文\n章节目录在软件里查看\n正文的Chapter 13不是标题";
        var result=extractor.extract(BookDocument.utf8(MediaFormat.TXT,"catalog-label.txt",content),null,null);
        assertEquals(List.of("Chapter 7","第8章 Chapter 8","第9章Chapter 9","Chapter 10","11、Chapter 11","Chapter 12"),result.chapters().stream().map(ChapterInfo::title).toList());
        assertEquals(content.indexOf("章节目录 第8章"),result.chapters().get(1).charOffset());
        assertTrue(extractor.extract(BookDocument.utf8(MediaFormat.TXT,"body.txt","章节目录在软件里查看\n章节目录中有第一章的链接"),null,null).chapters().isEmpty());
    }

    @Test void extractsStructuredChaptersWithoutTaskOrPorts() {
        var doc = BookDocument.utf8(MediaFormat.TXT, "book.txt", "第一章 开始\r\n正文\r\n第二章 后续\n正文");
        var result = extractor.extract(doc, null, null);
        assertEquals(2, result.chapters().size());
        assertEquals(doc.contentHash(), result.sourceDocumentHash());
        assertEquals(doc.content().indexOf("第二章"), result.chapters().get(1).charOffset());
    }

    @Test void returnsEmptyResultRatherThanInventingChapters() {
        var doc = BookDocument.utf8(MediaFormat.TXT, "book.txt", "只有普通正文，没有章节标记。");
        assertTrue(extractor.extract(doc, null, null).chapters().isEmpty());
        assertThrows(IllegalStateException.class, () -> extractor.extract(doc, null, "["));
    }

    @Test void usesNativeCatalogOnlyForMatchingDocument() {
        var doc = BookDocument.utf8(MediaFormat.TXT, "book.txt", "第一章\n正文");
        var nativeCatalog = ChapterCatalog.of(doc.contentHash(), List.of(new ChapterInfo("原书目录", 1, 0, "epub")), false);
        assertSame(nativeCatalog, extractor.extract(doc, nativeCatalog, null));
        assertThrows(IllegalArgumentException.class, () -> extractor.extract(doc, nativeCatalog, ".*"));
        var other = BookDocument.utf8(MediaFormat.TXT, "other.txt", "另一份正文");
        assertThrows(IllegalStateException.class, () -> extractor.extract(other, nativeCatalog, null));
    }
}
