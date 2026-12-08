package com.unifiedmedia.cms.pipeline.core;

import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Separates a corroborated title from appended prose without normalizing the original metadata. */
public final class EmbeddedTitleEvidence {
    private static final Pattern SEPARATOR=Pattern.compile("[\\t ]+[-—–－][\\t ]+");
    private static final Pattern BLURB_MARKER=Pattern.compile(
            "(?:^|(?<=[。！？\\s]))(?:公告|接档文|已完结旧文|文案|简介|我正在日更的新文)\\s*[:：]");

    private static final Pattern PROMOTIONAL_PROSE=Pattern.compile(
            "欢迎.{0,16}(?:收藏|订阅)|点进.{0,12}收藏|(?:禁止|谢绝|请勿)转载|开[ \t]*VIP|立即删文|坑品有保证",
            Pattern.CASE_INSENSITIVE);

    private EmbeddedTitleEvidence() {}

    public record Assessment(String corroboratedTitle, boolean suspectedBlurb) {}

    public static Assessment assess(String title, Predicate<String> corroboratesHead, String... proseSources) {
        if(title==null)return new Assessment(null,false);
        var separators=SEPARATOR.matcher(title);
        String confirmed=null;
        boolean suspected=false;
        while(separators.find()){
            String head=title.substring(0,separators.start()).strip();
            String tail=title.substring(separators.end()).strip();
            if(head.isBlank()||tail.length()<8)continue;
            boolean repeatedProse=matchesProse(tail,proseSources);
            var marker=BLURB_MARKER.matcher(tail);
            boolean labeled=marker.find();
            if(!labeled&&!repeatedProse)continue;
            suspected=true;
            // A label alone is ambiguous, and a later announcement cannot justify
            // deleting an earlier subtitle at a different separator.
            boolean promotional=labeled && !SEPARATOR.matcher(tail.substring(0,marker.start())).find()
                    && PROMOTIONAL_PROSE.matcher(tail.substring(marker.end())).find();
            if((repeatedProse||promotional)&&corroboratesHead.test(head))confirmed=head;
        }
        return new Assessment(confirmed,suspected);
    }

    private static boolean matchesProse(String tail,String[] sources) {
        String evidence=tail.replaceAll("\\s+","");
        for(String source:sources)
            if(source!=null && source.replaceAll("\\s+","").contains(evidence))return true;
        return false;
    }
}
