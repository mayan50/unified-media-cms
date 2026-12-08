package com.unifiedmedia.cms.plugin;

import com.ibm.icu.text.Transliterator;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import java.text.Normalizer;
import java.util.Locale;

/** Comparison keys only. Never rewrites source quotations or the library's work/author identities. */
final class InternetBookEvidence {
    private InternetBookEvidence(){}
    // ICU transforms are not shared between concurrent extraction threads.
    private static final ThreadLocal<Transliterator> SIMPLIFIED=ThreadLocal.withInitial(()->Transliterator.getInstance("Traditional-Simplified"));
    static String simplified(String value){return value==null?"":SIMPLIFIED.get().transliterate(Normalizer.normalize(value,Normalizer.Form.NFKC));}
    static String key(String value){return TitleMatchUtil.normalizeForMatch(simplified(value));}
    static String titleKey(String value){return TitleMatchUtil.removeGenreSuffix(key(value));}
    static String authorKey(String value){return TitleMatchUtil.normalizeAuthor(simplified(value)).replace("_","");}
    static double titleSimilarity(String a,String b){return TitleMatchUtil.titleSimilarity(simplified(a),simplified(b));}
    static boolean sameIdentityField(String name,Object a,Object b){
        return name.equals("title")&&titleSimilarity(String.valueOf(a),String.valueOf(b))>=0.95
                ||name.equals("author")&&authorKey(String.valueOf(a)).equals(authorKey(String.valueOf(b)));
    }
    /** Catalog attribution is not a synopsis; normalize identity variants only for this comparison. */
    static boolean isCatalogSummary(String summary,String title,String author) {
        String remainder=key(summary).replace(titleKey(title),"");
        if(author!=null&&!author.isBlank())remainder=remainder.replace(authorKey(author),"");
        return remainder.replaceAll("(?i)(?:全本小说|完结小说|全文阅读|免费阅读|小说全集|在线阅读|最新章节|作者|书名|gl|bl)","")
                .replaceAll("[\\p{P}\\p{Z}\\s_]+","").isBlank();
    }
    static boolean relevant(InternetSearchService.Result hit,InternetEvidenceExtractor.Identity expected){
        if(!InternetPageEvidence.isMetadataUrl(hit.url()))return false;
        String wanted=titleKey(expected.title()),heading=key(hit.title());
        if(wanted.isBlank())return false;
        // Explicit reviews/resource requests and collection pages are not a work's metadata.
        // Compare the prefix to this title so real book names starting with 求/评 are not banned.
        for(String prefix:new String[]{"评","求","跪求","求书","求资源","求文"})if(heading.startsWith(prefix+wanted))return false;
        if(!titleKey(hit.title()).equals(wanted)&&(heading.contains("小说列表")||!heading.startsWith(wanted)
                &&(heading.contains("全部小说")||heading.contains("作品集")||heading.contains("作品列表")||heading.contains("作者主页"))))return false;
        return key(hit.title()+" "+hit.description()+" "+String.join(" ",hit.snippets())).contains(wanted);
    }
}
