package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded, non-executing public page evidence. No link crawling, cookies or chapter downloads. */
@Service
public class InternetPageEvidence {
    private final RemoteArtifactDownloader downloader;
    private final InternetEvidenceCache cache;
    private final ObjectMapper mapper;
    public InternetPageEvidence(RemoteArtifactDownloader downloader,InternetEvidenceCache cache,ObjectMapper mapper) {
        this.downloader=downloader;this.cache=cache;this.mapper=mapper;
    }
    public record Page(String html,String url) {}
    static boolean isDetailCandidate(InternetSearchService.Result result,InternetEvidenceExtractor.Identity identity) {
        if(!isMetadataUrl(result.url()))return false;
        return InternetBookEvidence.relevant(result,identity);
    }
    static boolean isMetadataUrl(String value) {
        if(value==null)return false;
        String url=value.toLowerCase(Locale.ROOT);
        // Exclude recognisable chapter, author-index and Q&A links before downloading anything.
        return !url.matches(".*(?:/author/|/ask/|/question/|tagarticle|/view/|chapterid=[1-9]|/book-\\d+-\\d+\\.html).*" );
    }
    public Document load(String url) {
        String value=cache.readThrough(InternetEvidenceCache.key("page-v1\n"+url),()->{
            var file=downloader.download(url,1024*1024,10);
            try {
                String mime=Objects.toString(file.detectedContentType(),"").toLowerCase(Locale.ROOT);
                if(!mime.startsWith("text/html")&&!mime.startsWith("application/xhtml+xml"))throw new IllegalArgumentException("页面不是 HTML");
                String landing=file.finalUrl()==null?url:file.finalUrl();
                var doc=Jsoup.parse(file.tempFile().toFile(),null,landing);
                doc.select("script:not([type=application/ld+json]),style,iframe,noscript,form").remove();
                return mapper.writeValueAsString(new Page(doc.outerHtml(),landing));
            } catch(java.io.IOException invalid) {throw new IllegalStateException("页面读取失败");}
            finally {downloader.deleteTempFile(file.tempFile());}
        });
        try {var page=mapper.readValue(value,Page.class);return Jsoup.parse(page.html(),page.url());}
        catch(java.io.IOException invalid) {throw new IllegalStateException("页面缓存无效");}
    }
    public String metadataText(Document page,InternetEvidenceExtractor.Identity expected) {
        var copy=page.clone();
        copy.select("script,style,nav,header,footer,aside,form,iframe,noscript,.newNav,.readNav,.menNav,.book_list,.booktips,.copyright").remove();
        // A chapter heading alone must never qualify as a work detail page.
        boolean title=copy.select("h1,[itemprop=name]").stream()
                .anyMatch(e->InternetBookEvidence.titleSimilarity(expected.title(),e.text())>=0.95);
        if(!title) {
            String name=copy.select("meta[property=og:novel:book_name],meta[property=book:title]").attr("content");
            title=!name.isBlank()&&InternetBookEvidence.titleSimilarity(expected.title(),name)>=0.95;
        }
        String text=copy.body().text();
        if(!title || expected.author()!=null&&!expected.author().isBlank()&&!InternetBookEvidence.authorKey(text).contains(InternetBookEvidence.authorKey(expected.author())))return "";
        // Prefer explicit description containers before general bibliographical page text.
        var blocks=new LinkedHashSet<String>();
        copy.select("h1,[itemprop=name]").forEach(e->blocks.add(e.text()));
        for(var element:copy.select("[itemprop=description],#intro,.intro,#description,.description,.book-intro,.bookintro,.summary"))
            if(!element.text().isBlank())blocks.add(element.text());
        // Common book-information containers include the author and unabridged introduction,
        // while the rest of the page may be a very large chapter index.
        copy.select(".book_info,.book-info,.bookinfo").forEach(e->blocks.add(e.text()));
        blocks.add(text);
        var out=new StringBuilder();
        for(String block:blocks) {
            if((out.toString()+block).getBytes(StandardCharsets.UTF_8).length>16000) {
                // Do not cut a description mid-sentence and pretend it is complete.
                continue;
            }
            out.append(block).append('\n');
        }
        return out.toString();
    }
}
