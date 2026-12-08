package com.unifiedmedia.cms.library.text;

import java.util.List;
import java.util.Set;

/** Evidence-based comparison only: no approximate similarity is permission to discard prose. */
public final class TextVariantComparison {
    private TextVariantComparison() {}
    public record Evidence(String kind, int leftCharacters, int rightCharacters, int leftAdLines, int rightAdLines,
                           Integer containedAt, int forwardOverlap, int reverseOverlap,
                           int firstDifference, String leftExcerpt, String rightExcerpt,
                           String recommendation, String explanation,
                           List<TextAssembly.Removal> leftAdExamples, List<TextAssembly.Removal> rightAdExamples) {}

    public static Evidence compare(String leftHash, String left, String rightHash, String right) {
        String l=left.replace("\r\n","\n").replace('\r','\n');
        String r=right.replace("\r\n","\n").replace('\r','\n');
        var lc=TextAssembly.assemble(List.of(new TextAssembly.Part("left",l)),true,Set.of(),false);
        var rc=TextAssembly.assemble(List.of(new TextAssembly.Part("right",r)),true,Set.of(),false);
        String kind, recommendation="NONE", explanation;Integer contained=null;
        int overlap=0,reverse=0;
        if(leftHash.equals(rightHash)) {kind="RAW_IDENTICAL";explanation="完整文件指纹一致；两处原件仍分别保留。";}
        else if(l.equals(r)) {kind="FORMATTING_ONLY";explanation="解码正文一致，字节／编码或换行形式不同，未当作同一原文件。";}
        else if(lc.text().isBlank()||rc.text().isBlank()) {
            kind="INSUFFICIENT_CONTENT";explanation="至少一份移除明确广告后没有可比较正文，不能只按广告数量推荐空文件；原件仍保留。";
        }
        else if(lc.text().equals(rc.text())) {
            kind="AD_ONLY";explanation="仅移除带网址的明确广告标记独立行后完全相同；未删除其他句子。";
            recommendation=lc.removed().size()<rc.removed().size()?"LEFT":rc.removed().size()<lc.removed().size()?"RIGHT":"NONE";
        } else if(!lc.text().isEmpty() && rc.text().contains(lc.text())) {
            kind="RIGHT_CONTAINS_LEFT";contained=rc.text().codePointCount(0,rc.text().indexOf(lc.text()));recommendation="RIGHT";
            explanation="右份精确包含左份正文；更多内容可能是增补，也可能是其他内容，不据此认定正版或完整。";
        } else if(!rc.text().isEmpty() && lc.text().contains(rc.text())) {
            kind="LEFT_CONTAINS_RIGHT";contained=lc.text().codePointCount(0,lc.text().indexOf(rc.text()));recommendation="LEFT";
            explanation="左份精确包含右份正文；更多内容可能是增补，也可能是其他内容，不据此认定正版或完整。";
        } else {
            int forwardUnits=TextAssembly.boundaryOverlap(new StringBuilder(lc.text()),rc.text());
            int reverseUnits=TextAssembly.boundaryOverlap(new StringBuilder(rc.text()),lc.text());
            overlap=rc.text().codePointCount(0,forwardUnits);if(overlap<64)overlap=0;
            reverse=lc.text().codePointCount(0,reverseUnits);if(reverse<64)reverse=0;
            kind=overlap>0||reverse>0?"BOUNDARY_OVERLAP":"DIFFERENT";
            explanation=kind.equals("BOUNDARY_OVERLAP")?"存在至少64字的精确首尾重叠，只证明边界相接，不证明中间完整。":"正文存在实质差异，保留为不同版本，不自动拼接、删减或推荐覆盖。";
        }
        int offset=0;while(offset<Math.min(lc.text().length(),rc.text().length())&&lc.text().charAt(offset)==rc.text().charAt(offset))offset++;
        if(offset==lc.text().length()&&offset==rc.text().length())offset=-1;
        return new Evidence(kind,l.codePointCount(0,l.length()),r.codePointCount(0,r.length()),lc.removed().size(),rc.removed().size(),contained,overlap,reverse,offset<0?-1:lc.text().codePointCount(0,Math.min(offset,lc.text().length())),
                excerpt(lc.text(),offset),excerpt(rc.text(),offset),recommendation,explanation,
                lc.removed().stream().limit(10).map(TextVariantComparison::boundedRemoval).toList(),
                rc.removed().stream().limit(10).map(TextVariantComparison::boundedRemoval).toList());
    }
    private static TextAssembly.Removal boundedRemoval(TextAssembly.Removal removal) {
        String text=removal.text();return new TextAssembly.Removal(removal.part(),removal.line(),text.length()>300?text.substring(0,300)+"…":text);
    }
    private static String excerpt(String text,int offset) {
        if(offset<0)return "";
        return text.substring(Math.max(0,Math.min(offset,text.length())-40),Math.min(text.length(),offset+100));
    }
}
