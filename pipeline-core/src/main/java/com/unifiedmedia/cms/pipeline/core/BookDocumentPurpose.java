package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.regex.Pattern;

/** Recognizes companion documents from their contents; it never decides whether to import. */
public final class BookDocumentPurpose {
    private static final ObjectMapper JSON=new ObjectMapper();
    private BookDocumentPurpose() {}
    public record Assessment(String kind,List<String> reasons) {}
    public static java.util.Optional<Assessment> assess(BookDocument document) {
        String text=document.content().strip();
        // Short companion files have a different purpose from a whole textbook or narrative book.
        if(text.isEmpty()||document.nonWhitespaceCharCount()>12000)return java.util.Optional.empty();
        boolean instructionName=Pattern.compile("教程|使用方法|导入|说明|必看|须知").matcher(document.logicalName()).find();
        boolean resourceLink=text.matches("(?s)https?://[^\\s]+\\s*");
        if(instructionName&&resourceLink)return java.util.Optional.of(new Assessment("RESOURCE_LINK",List.of("正文仅包含资源链接")));
        boolean bookSections=Pattern.compile("(?im)^\\s*(?:第\\s*[零〇一二两三四五六七八九十百千万0-9]+\\s*[章回节]|Chapter\\s*\\d+(?:\\s|[：:]|$))").matcher(text).find();
        if(bookSections)return java.util.Optional.empty();
        if(text.startsWith("{")&&text.endsWith("}")){
            // Some exports contain several day/night themes separated by plain divider lines.
            String configurations=text.replaceAll("(?m)^[\\t ]*[-─—]{3,}[\\t ]*$","");
            try(var parser=JSON.createParser(configurations)){
                int themes=0;
                boolean themesOnly=true;
                while(parser.nextToken()!=null){
                    JsonNode theme=JSON.readTree(parser);
                    if(!theme.isObject()||theme.size()!=6||!theme.path("themeName").isTextual()
                            ||theme.path("themeName").asText().isBlank()||!theme.path("isNightTheme").isBoolean()){
                        themesOnly=false;
                        break;
                    }
                    for(String field:List.of("accentColor","backgroundColor","bottomBackground","primaryColor")){
                        if(!theme.path(field).isTextual()||!theme.path(field).asText().matches("#[0-9a-fA-F]{6}(?:[0-9a-fA-F]{2})?")){
                            themesOnly=false;
                            break;
                        }
                    }
                    if(!themesOnly)break;
                    themes++;
                }
                if(themesOnly&&themes>0)return java.util.Optional.of(new Assessment("CONFIGURATION",List.of("正文仅包含阅读主题配置")));
            }catch(java.io.IOException notConfiguration){
                // Invalid JSON or prose after an exported theme is not a pure configuration document.
            }
        }
        if(document.nonWhitespaceCharCount()<=160){
            String notice=text.replaceFirst("^[【\\[]", "").replaceFirst("[】\\]]$", "").strip();
            boolean switchSource=notice.matches("(?:没有内容(?:的话)?[，,]?\\s*)?(?:请)?(?:去|打开)[^。！？\\r\\n]{0,12}切换(?:下)?(?:线路|书源)[，,]?\\s*(?:再)?刷新[。！!]?");
            boolean softwareUpdate=notice.matches("(?:不定时|不定期|定期|持续)(?:更新|维护)(?:\\d{4})?(?:最新)?(?:软件|APP|app|应用)(?:版本)?[。！!]?");
            if(switchSource||softwareUpdate)return java.util.Optional.of(new Assessment("INSTRUCTIONS",List.of("正文仅包含软件操作或更新通知")));
        }
        if(Pattern.compile("主题曲|剧情歌|广播剧|原曲|原唱").matcher(text).find()){
            Pattern credit=Pattern.compile("^(策划|策编导|监制|统筹|原著|原曲|原唱|创意|作词|作曲|编曲|词作|演唱|歌基|配音|CV(?:[-—][^：:\\s]{1,20})?|混音|剧情后期|后期|视频|团标|标题设计|封面|美工)(?:[/／&＆][^：:\\s]{1,12})*[：:]\\s*\\S.{0,160}$");
            Pattern release=Pattern.compile("(?:主题曲|剧情歌|广播剧).*(?:联合出品|独家制作|来袭|上线|发布)");
            var roles=new java.util.HashSet<String>();
            int creditCharacters=0;
            for(String line:text.split("\\R")){
                String value=line.strip();
                var role=credit.matcher(value);
                if(role.matches()){
                    roles.add(role.group(1));
                    creditCharacters+=value.replaceAll("(?U)\\s","").length();
                }else if(value.length()<=250&&release.matcher(value).find()){
                    creditCharacters+=value.replaceAll("(?U)\\s","").length();
                }
            }
            // A few credits quoted inside a story do not make the whole document a credits sheet.
            if(roles.size()>=3&&creditCharacters*2>=document.nonWhitespaceCharCount())
                return java.util.Optional.of(new Assessment("CREDITS",List.of("正文主要是制作名单或发布说明")));
        }
        long operations=Pattern.compile("点击|打开|下载|复制|选择|导入|解压|长按|切换|滑动").matcher(text).results().count();
        if(operations<3)return java.util.Optional.empty();
        Pattern step=Pattern.compile("^第[0-9一二三四五六七八九十]+步[：:]");
        Pattern software=Pattern.compile("软件|浏览器|应用商店|管理器|文件(?:夹|选择器)|压缩包|屏幕|[左右][上下]角|后缀");
        Pattern sequence=Pattern.compile("接着|然后|随后|最后|依次|完成上述操作");
        Pattern directive=Pattern.compile("^(?:[0-9]+[.、][^：:\\r\\n。！？]{1,24}[：:])?(?:首先|接着|然后|随后|最后)?(?:请|我们)?(?:随便)?(?:打开|点击|选择|切换|长按|下载|复制|导入|解压|滑动)");
        int guidanceCharacters=0;
        boolean numberedSteps=false;
        // Context belongs to the same paragraph; a screen in a story cannot lend evidence to unrelated actions.
        for(String paragraph:text.split("(?U)\\R\\s*\\R")){
            boolean operationContext=software.matcher(paragraph).find()
                    &&(instructionName||sequence.matcher(paragraph).find());
            for(String part:paragraph.split("(?<=[。！？])|\\R")){
                String sentence=part.strip();
                boolean numbered=step.matcher(sentence).find();
                if(numbered||operationContext&&directive.matcher(sentence).find()){
                    guidanceCharacters+=sentence.replaceAll("(?U)\\s","").length();
                    numberedSteps|=numbered;
                }
            }
        }
        // An incidental operation scene does not make instructions the document's main purpose.
        if(guidanceCharacters*2>=document.nonWhitespaceCharCount())
            return java.util.Optional.of(new Assessment("INSTRUCTIONS",List.of(numberedSteps?"正文包含连续操作步骤":"正文主要说明软件或文件操作")));
        return java.util.Optional.empty();
    }
}
