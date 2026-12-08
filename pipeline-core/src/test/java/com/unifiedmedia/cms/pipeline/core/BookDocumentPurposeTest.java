package com.unifiedmedia.cms.pipeline.core;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BookDocumentPurposeTest {
    @Test void shortCompanionNoticesRequireAChoice(){
        for(String text:java.util.List.of("【没有内容的话，去我的切换下线路，再刷新】","不定时更新2026最新软件版本","不定期更新最新APP版本"))
            assertEquals("INSTRUCTIONS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"附录.txt",text)).orElseThrow().kind());
    }
    @Test void aNoticeQuotedInNarrativeDoesNotChangeItsPurpose(){
        String text="她看到屏幕上写着：不定时更新2026最新软件版本。然后她关掉手机，走出了那间屋子。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"更新通知.txt",text)).isEmpty());
    }
    @Test void anInstructionNameAloneIsNotAnInstruction(){
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"必看教程.txt","雨落在窗边，她一直在等那个没有回来的人。")).isEmpty());
    }
    @Test void completeReadingThemeConfigurationsRequireAChoice(){
        String theme="{\"accentColor\":\"#ff82866c\",\"backgroundColor\":\"#ffe8e8e2\",\"bottomBackground\":\"#ffc7c9b6\",\"isNightTheme\":false,\"primaryColor\":\"#ffbcbea8\",\"themeName\":\"春日\"}";
        for(String text:java.util.List.of(theme,theme+"\n\n"+theme,theme+"\n\n----------------\n\n"+theme))
            assertEquals("CONFIGURATION",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"附件.txt",text)).orElseThrow().kind());
    }
    @Test void aThemeQuotedInAStoryRemainsPartOfThatStory(){
        String theme="{\"accentColor\":\"#ff82866c\",\"backgroundColor\":\"#ffe8e8e2\",\"bottomBackground\":\"#ffc7c9b6\",\"isNightTheme\":false,\"primaryColor\":\"#ffbcbea8\",\"themeName\":\"春日\"}";
        for(String text:java.util.List.of("她在屏幕上写下了这段代码。\n"+theme,theme+"\n她保存了文件，回到了窗前。"))
            assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"主题代码.txt",text)).isEmpty());
    }
    @Test void invalidOrUnrelatedJsonIsNotAReadingTheme(){
        String theme="{\"accentColor\":\"#ff82866c\",\"backgroundColor\":\"#ffe8e8e2\",\"bottomBackground\":\"#ffc7c9b6\",\"isNightTheme\":false,\"primaryColor\":\"#ffbcbea8\",\"themeName\":\"春日\"}";
        for(String text:java.util.List.of(theme.substring(0,theme.length()-1),theme+"\n{}",theme.replace("false","\"false\""),theme.replace("#ffbcbea8","春天"),theme.replace("\"themeName\":\"春日\"","\"themeName\":\"春日\",\"story\":\"她走向远方。\""),"{\"title\":\"春日\",\"content\":\"她走向远方。\"}"))
            assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"主题代码.txt",text)).isEmpty());
    }
    @Test void soundtrackCreditsAndReleaseNoticeRequireAChoice(){
        String text="广播剧《雨夜》主题曲《远行》Intro 来袭！\n\n"
                +"=演唱组=\n阿宁：甲\n小叶：乙\n\n=制作组=\n"
                +"创意/后期：清风\n视频：白云\n团标&封面：远山\n标题设计：林间\n\n"
                +"广播剧《雨夜》主题曲《远行》完整版，明日上线！";
        for(String name:java.util.List.of("主题曲制作组.txt","附录.txt"))
            assertEquals("CREDITS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,name,text)).orElseThrow().kind());
    }
    @Test void songCreditsCanBeRecognizedWithoutAReleaseNotice(){
        String text="《雨夜》剧情歌\n策编导：清风\n词作：白云\n歌基：远山\n"
                +"CV-阿宁：小树\n混音：林间\n剧情后期：微光\n美工：星河\n原曲：《远行》\n原唱：归途";
        assertEquals("CREDITS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"SC.txt",text)).orElseThrow().kind());
    }
    @Test void aNovelNamedSoundtrackRemainsABook(){
        String text="作者：小雨\n第一章\n她听见广播剧的主题曲，想起从前一起唱歌的人。\n第二章\n他们再一次相遇。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"主题曲.txt",text)).isEmpty());
    }
    @Test void shortStoryWithIncidentalCreditsIsNotReclassified(){
        String text="主题曲明日上线，她反复看着海报上的名单。\n作词：阿甲\n作曲：阿乙\n演唱：阿丙\n\n"
                +"那是多年以前的一个约定。后来他们各自去了不同的城市，只有她仍然记得最后一次排练的日子。"
                +"天色渐渐暗下来，她把海报折好放进包里，沿着曾经一起走过的小路回家。"
                +"路边的树已经长高，街角的小店也换了招牌，可她仍然清楚地记得所有人的声音。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"旧歌.txt",text)).isEmpty());
    }
    @Test void narrativeChapterAfterCreditsStillProtectsTheBook(){
        String text="广播剧主题曲\n作词：阿甲\n作曲：阿乙\n演唱：阿丙\n第一章\n他们再次相遇。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"重逢.txt",text)).isEmpty());
    }
    @Test void operationStepsRequireAChoice(){
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"语音包使用教程.txt","第1步：下载语音包。第2步：打开软件。第3步：点击导入数据。")).isPresent());
    }
    @Test void companionResourceLinkRequiresAChoice(){
        assertEquals("RESOURCE_LINK",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"书源网络导入.txt","https://example.org/source.json\n")).orElseThrow().kind());
    }
    @Test void softwareInstructionsWithoutStepsRequireAChoice(){
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"排版导入方法.txt","打开小说，点击屏幕中间，选择系统文件夹，导入排版。")).isPresent());
    }
    @Test void companionImportInstructionsRecognizeTheSystemFileChooser(){
        String text="下载好替换净化，打开阅读，点击右下我的，点击替换净化，点击右上三个点，点击本地导入，选择系统文件选择器，点击左上三条横杠，选择自己手机型号，点击download，点击ucdownload，点击CloudDrive之后找到替换净化，点击导入即可。";
        assertEquals("INSTRUCTIONS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"⭐必看：替换净化食用方法.txt",text)).orElseThrow().kind());
    }
    @Test void sequentialSoftwareGuidanceDoesNotRequireTutorialInTheName(){
        String text="我们打开multitts，点击右上三点，打开软件设置，打开本地配置。\n接着我们打开阅读，点击屏幕中间，点击底部选项朗读，选择multitts。最后点击右下全局即可。";
        for(String name:java.util.List.of("⭐⭐⭐在线语音包延迟高？点我，有方法.txt","降低等待时间.txt"))
            assertEquals("INSTRUCTIONS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,name,text)).orElseThrow().kind());
    }
    @Test void narrativeSoftwareActionsAreNotCompanionInstructions(){
        String text="她打开软件，点击通知，选择了一张照片。然后他打开浏览器，两个人聊起了往事。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"日常生活.txt",text)).isEmpty());
    }
    @Test void aShortStoryCannotCombineUnrelatedScreenAndActionEvidence(){
        String text="马克拿起遥控器，打开电视。坐在沙发上，他不断调着台，屏幕上出现的人让他想起往事。\n\n"
                +"打开门，选择留下还是离开？他的话没有得到回答。\n\n"
                +"然后她走到窗前，望着楼下的人群。那封信一直放在桌上，直到天黑也没有人去碰。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"旧事.txt",text)).isEmpty());
    }
    @Test void incidentalFirstPersonSoftwareActionsDoNotMakeAStoryInstructions(){
        String text="我们打开软件，点击通知，选择文件夹。然后我们看见了一张旧照片。"
                +"照片上的人已经多年不见，他却还记得那天的雨。母亲把伞留在了车站，父亲一路跑着来接我们。"
                +"她说那时候谁也不知道，那个普通的下午会成为最后一次相聚。"
                +"我们沉默地坐了很久，窗外的灯一盏盏亮起，晚饭早已凉了。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"往事.txt",text)).isEmpty());
    }
    @Test void numberedOperationTopicsRemainInstructions(){
        String text="主题使用方法：\n\n"
                +"1.TXT使用方法：复制TXT全部内容，打开阅读，点击右下角我的，点击主题设置，选择剪切板导入，最后选择导入的主题名称。\n\n"
                +"2.背景使用方法：打开阅读，点击左下角我的，点击主题设置，选择背景图片导入即可。\n\n"
                +"3.封面使用方法：打开阅读，点击右下角我的，点击封面设置，导入图片即可。";
        assertEquals("INSTRUCTIONS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"主题使用方法.txt",text)).orElseThrow().kind());
    }
    @Test void casualOpeningStillAllowsOperationalGuidance(){
        String text="默认的阅读界面并不好看，但要自己调，又无从下手，没关系，这里有现成的排版。\n\n"
                +"随便打开一个小说，点击屏幕中间，点击下边界面，底部有圆形预设往左滑点击加号，然后选择系统文件，找到要导入的排版，导入即可。";
        assertEquals("INSTRUCTIONS",BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"排版导入方法.txt",text)).orElseThrow().kind());
    }
    @Test void bookSectionsAreNotReclassifiedBecauseTheyDescribeSoftwareSteps(){
        for(String name:java.util.List.of("反派养成教程.txt","程序设计教程.txt")){
            String text="第一章 开始\n我们打开软件，点击屏幕中间，选择文件夹。\n然后打开浏览器，切换到设置，点击确认。\n第二章 后续\n下面继续讲解。";
            assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,name,text)).isEmpty());
        }
    }
    @Test void compactChineseBookSectionsProtectNarrativeSoftwareActions(){
        for(String heading:java.util.List.of("第一章破门而入","第1章破门而入","第二回破门而入","第3节破门而入")){
            String text=heading+"\n我们打开软件，点击屏幕中间，选择文件夹。\n然后打开浏览器，切换到设置，点击确认。";
            assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"生活记事.txt",text)).isEmpty(),heading);
        }
    }
    @Test void englishBookSectionNumbersKeepTheirBoundary(){
        String guidance="\n我们打开软件，点击设置，选择文件夹。\n然后打开浏览器，点击确认。";
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"操作笔记.txt","Chapter 12 标题"+guidance)).isEmpty());
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"操作笔记.txt","Chapter 12a"+guidance)).isPresent());
    }
    @Test void aNovelNamedTutorialIsNotExcludedByItsName(){
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"反派养成教程.txt","作者：某某\n第一章\n他推开窗，看见雨中的来客。\n第二章\n他们决定一起踏上旅途。")).isEmpty());
    }
    @Test void aTextbookIsNotACompanionInstruction(){
        assertTrue(BookDocumentPurpose.assess(BookDocument.utf8(MediaFormat.TXT,"程序设计教程.txt","第一章 算法\n本章讨论递归的定义及其数学基础。")).isEmpty());
    }
}
