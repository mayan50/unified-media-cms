package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One read-only search/parser implementation for automatic nodes and manual search. */
final class DoubanSearchClient {
    @FunctionalInterface interface Fetcher { Document fetch(String url, String cookie) throws java.io.IOException; }
    private final MetadataLookupCache cache;
    private final Fetcher fetcher;
    DoubanSearchClient(MetadataLookupCache cache, Fetcher fetcher) {
        this.cache=Objects.requireNonNull(cache); this.fetcher=Objects.requireNonNull(fetcher);
    }
    List<ScrapeCandidate> search(String title, byte[] cookie) {
        return search(title,cookie,()->uncached(title,cookie));
    }
    List<ScrapeCandidate> search(String title, byte[] cookie, java.util.function.Supplier<List<ScrapeCandidate>> loader) {
        return cached(title,cookie,"douban-search-3",loader);
    }
    List<ScrapeCandidate> fullSearch(String title, byte[] cookie) {
        return cached(title,cookie,"douban-book-search-2",()->uncachedFull(title,cookie));
    }
    private List<ScrapeCandidate> cached(String title, byte[] cookie,String version, java.util.function.Supplier<List<ScrapeCandidate>> loader) {
        if(cookie!=null) return loader.get();
        MetadataLookupCache.Lookup lookup;
        try { lookup=new MetadataLookupCache.Lookup("douban","search",version,Map.of("title",title),title); }
        catch(IllegalArgumentException invalid) { return loader.get(); }
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        return cache.getOrLoad(lookup,com.unifiedmedia.cms.pipeline.spi.MetadataJsonCodecs.<List<ScrapeCandidate>>of(
                mapper::writeValueAsString,
                json->mapper.readValue(json,new com.fasterxml.jackson.core.type.TypeReference<List<ScrapeCandidate>>() {}),
                value->!value.isEmpty()),loader);
    }
    /** Manual lookup reads the book search page, not the small autocomplete list. */
    List<ScrapeCandidate> uncachedFull(String title,byte[] cookie) {
        try {
            String url="https://book.douban.com/subject_search?search_text="+URLEncoder.encode(title,StandardCharsets.UTF_8)+"&cat=1001";
            String header=cookie==null?"bid="+UUID.randomUUID().toString().replace("-","").substring(0,11):new String(cookie,StandardCharsets.UTF_8);
            var document=fetcher.fetch(url,header);
            com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard.check(document.outerHtml(),document.location());
            var embedded=DoubanBookSearchPageParser.embedded(document);
            if(embedded.isPresent())return embedded.get();
            var items=document.select(".subject-list .subject-item,.item-root");
            if(items.isEmpty()&&document.select(".no-result,.no-results").isEmpty()
                    && !document.text().matches("(?s).*(没有找到|未找到|暂无相关|没有相关|没有匹配).*"))
                throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            var results=new LinkedHashMap<String,ScrapeCandidate>();
            for(var item:items) {
                var link=item.selectFirst(".info h2 a,a.title-text");
                String id=subjectId(link==null?null:link.attr("href"));
                if(id==null||link.text().isBlank())continue;
                var image=item.selectFirst(".pic img,img.cover");
                results.putIfAbsent(id,new ScrapeCandidate("douban",id,link.text().trim(),null,image==null?null:image.attr("src"),authors(text(item,".pub,.meta.abstract")),null,Map.of()));
                if(results.size()==20)break;
            }
            if(!items.isEmpty()&&results.isEmpty())throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            return List.copyOf(results.values());
        } catch(MetadataSourceException failure){throw failure;}
        catch(org.jsoup.HttpStatusException failure){throw MetadataSourceException.httpStatus(failure.getStatusCode());}
        catch(SocketTimeoutException failure){throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(Exception failure){throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);}
    }
    List<ScrapeCandidate> uncached(String title, byte[] cookie) {
        String header=null;
        try {
            String url="https://search.douban.com/book/subject_search?search_text="
                    +URLEncoder.encode(title,StandardCharsets.UTF_8)+"&cat=1001";
            header=cookie==null?"bid="+UUID.randomUUID().toString().replace("-","").substring(0,11)
                    :new String(cookie,StandardCharsets.UTF_8);
            // Official public autocomplete currently returns structured book evidence,
            // unlike the JS-only search page. Cookie requests use the same endpoint,
            // retain their credentials and still never enter the public cache.
            {
                try {
                    var response=fetcher.fetch("https://book.douban.com/j/subject_suggest?q="
                            +URLEncoder.encode(title,StandardCharsets.UTF_8),header);
                    com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard.check(response.outerHtml());
                    com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard.check(response.wholeText());
                    return suggestions(response.wholeText());
                } catch(MetadataSourceException unavailable) {
                    if(!unavailable.retryable() || unavailable.getReason()==MetadataSourceException.Reason.RATE_LIMITED) throw unavailable;
                } catch(org.jsoup.HttpStatusException unavailable) {
                    var classified=MetadataSourceException.httpStatus(unavailable.getStatusCode());
                    if(!classified.retryable() || classified.getReason()==MetadataSourceException.Reason.RATE_LIMITED) throw classified;
                } catch(Exception unavailable) {
                    // The established HTML parser remains a bounded fallback, not an
                    // empty result substituted for request failure.
                }
            }
            Document document=fetcher.fetch(url,header);
            com.unifiedmedia.cms.pipeline.spi.MetadataSourceAccessGuard.check(document.outerHtml());
            var items=document.select(".item-root");
            if(items.isEmpty() && document.select(".no-result,.no-results").isEmpty()
                    && !document.text().matches("(?s).*(没有找到|未找到|暂无相关|没有相关|没有匹配).*"))
                throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            var results=new LinkedHashMap<String,ScrapeCandidate>();
            for(Element item:items) {
                String name=text(item,".title-text");
                Element link=item.selectFirst("a.title-text");
                String id=subjectId(link==null?null:link.attr("href"));
                if(name==null || name.isBlank() || id==null) continue;
                Element image=item.selectFirst("img.cover");
                String cover=image==null?null:image.attr("src");
                results.putIfAbsent(id,new ScrapeCandidate("douban",id,name,null,cover,
                        authors(text(item,".meta.abstract")),null,Map.of()));
                if(results.size()==5) break;
            }
            if(!items.isEmpty() && results.isEmpty())
                throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            return List.copyOf(results.values());
        } catch(MetadataSourceException failure) { throw failure;
        } catch(org.jsoup.HttpStatusException failure) {
            throw MetadataSourceException.httpStatus(failure.getStatusCode());
        } catch(SocketTimeoutException timeout) {
            throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);
        } catch(Exception failure) {
            throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);
        } finally { header=null; }
    }
    static Document fetch(String url,String cookie) throws java.io.IOException {
        var response=Jsoup.connect(url).userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.0.0 Safari/537.36")
                .header("Accept","text/html,application/xhtml+xml")
                .header("Accept-Language","zh-CN,zh;q=0.9,en;q=0.8")
                .header("Cookie",cookie).timeout(15000).maxBodySize(2*1024*1024).ignoreContentType(true).ignoreHttpErrors(true).execute();
        DoubanRequestGate.checkResponse(response,response.url().toExternalForm());
        if(response.statusCode()>=400) throw MetadataSourceException.httpStatus(response.statusCode());
        if(url.startsWith("https://book.douban.com/j/subject_suggest?")) {
            var document=new Document(url); document.body().appendText(response.body()); return document;
        }
        return response.parse();
    }
    private static List<ScrapeCandidate> suggestions(String json) throws java.io.IOException {
        var values=new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
        if(values==null || !values.isArray()) throw new java.io.IOException("unexpected source structure");
        var results=new LinkedHashMap<String,ScrapeCandidate>();
        for(var item:values) {
            String id=item.path("id").asText(""); String title=item.path("title").asText("");
            String url=item.path("url").asText("");
            if(!"b".equals(item.path("type").asText()) || !id.matches("[0-9]{1,18}")
                    || title.isBlank() || !id.equals(subjectId(url))) continue;
            String author=item.path("author_name").asText("");
            var authors=authorNames(author);
            String cover=item.path("pic").asText(null);
            results.putIfAbsent(id,new ScrapeCandidate("douban",id,title,null,cover,authors,null,Map.of()));
            if(results.size()==5) break;
        }
        if(!values.isEmpty() && results.isEmpty()) throw new java.io.IOException("no valid source evidence");
        return List.copyOf(results.values());
    }
    private static String text(Element element,String selector) {
        Element found=element.selectFirst(selector); return found==null?null:found.text().trim();
    }
    static String subjectId(String url) {
        try {
            var uri=java.net.URI.create(url);
            if(!Set.of("https","http").contains(uri.getScheme())||uri.getUserInfo()!=null
                    ||(uri.getPort()!=-1&&uri.getPort()!=("https".equals(uri.getScheme())?443:80)))return null;
            if(!"book.douban.com".equalsIgnoreCase(uri.getHost())) return null;
            var match=java.util.regex.Pattern.compile("/subject/(\\d+)/?").matcher(uri.getPath());
            return match.matches()?match.group(1):null;
        } catch(RuntimeException invalid) { return null; }
    }
    static List<String> authors(String metadata) {
        if(metadata==null || !metadata.contains("/")) return List.of();
        return authorNames(metadata.split("/",2)[0]);
    }
    private static List<String> authorNames(String authorPart) {
        if(authorPart==null || authorPart.isBlank()) return List.of();
        String part=java.text.Normalizer.normalize(authorPart,java.text.Normalizer.Form.NFKC)
                .trim().replaceFirst("^\\[[^\\]]{1,12}\\]\\s*","").replaceFirst("\\s+(著|编著|编)$","").trim();
        if(part.isBlank() || part.matches("[\\d\\s.年月日-]+")) return List.of();
        return Arrays.stream(part.split("[、;；]")).map(String::trim).filter(s->!s.isBlank()).toList();
    }
}
