package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.nodes.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Public book subject evidence only. No inferred publication identity or cross-edition relation. */
final class DoubanDetailClient {
    private final MetadataLookupCache cache;
    private final DoubanSearchClient.Fetcher fetcher;
    DoubanDetailClient(MetadataLookupCache cache, DoubanSearchClient.Fetcher fetcher) {
        this.cache=Objects.requireNonNull(cache);this.fetcher=Objects.requireNonNull(fetcher);
    }
    ScrapeCandidate enrich(ScrapeCandidate candidate,byte[] cookie) {
        if(!"douban".equals(candidate.source()) || candidate.externalId()==null || !candidate.externalId().matches("[0-9]{1,20}"))
            throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
        java.util.function.Supplier<ScrapeCandidate> loader=()->load(candidate,cookie);
        if(cookie!=null)return loader.get();
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        return cache.getOrLoad(new MetadataLookupCache.Lookup("douban","detail","douban-detail-3",
            Map.of("id",candidate.externalId()),candidate.externalId()),MetadataJsonCodecs.<ScrapeCandidate>of(
                mapper::writeValueAsString,json->mapper.readValue(json,ScrapeCandidate.class),
                value->value!=null&&"douban".equals(value.source())&&candidate.externalId().equals(value.externalId())),loader);
    }
    private ScrapeCandidate load(ScrapeCandidate candidate,byte[] cookie) {
        try {
            String url="https://book.douban.com/subject/"+candidate.externalId()+"/";
            var doc=fetcher.fetch(url,cookie==null?"bid="+UUID.randomUUID().toString().replace("-","").substring(0,11):new String(cookie,StandardCharsets.UTF_8));
            MetadataSourceAccessGuard.check(doc.outerHtml(),doc.location());
            var info=doc.getElementById("info");var title=doc.selectFirst("h1 [property=v:itemreviewed]");
            if(info==null || title==null || title.text().isBlank())throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            var canonical=doc.selectFirst("link[rel=canonical]");
            if(canonical!=null && !canonical.attr("href").replaceAll("/$","").equals(url.replaceAll("/$","")))
                throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            Map<String,String> values=new LinkedHashMap<>();
            for(var label:info.select(".pl")) {
                String key=label.text().replace(":","").replace("：","").strip();
                StringBuilder value=new StringBuilder();
                for(Node next=label.nextSibling();next!=null;next=next.nextSibling()) {
                    if(next instanceof Element e && ("br".equals(e.tagName()) || e.hasClass("pl")))break;
                    if(next instanceof TextNode t)value.append(t.text());
                    else if(next instanceof Element e)value.append(e.text());
                }
                String text=value.toString().replaceFirst("^\\s*[:：]\\s*","").strip();
                if(!text.isBlank())values.put(key,text);
            }
            var extras=new LinkedHashMap<String,String>();
            Map.of("出版社","publisher","出版年","publishedDate","ISBN","isbn","页数","pages",
                "译者","translator","副标题","subtitle","丛书","seriesName","装帧","binding","定价","price","原作名","originalTitle")
                .forEach((label,key)->{if(values.containsKey(label))extras.put(key,values.get(label));});
            if(extras.containsKey("publishedDate")) {
                String raw=extras.remove("publishedDate");extras.put("sourcePublishedDateText",raw);
                String normalized=publicationDate(raw);if(normalized!=null)extras.put("publishedDate",normalized);
            }
            var rating=doc.selectFirst("strong[property=v:average]");
            if(rating!=null && rating.text().matches("(?:[0-9](?:\\.[0-9]+)?|10(?:\\.0+)?)"))extras.put("rating",rating.text());
            var votes=doc.selectFirst("[property=v:votes]");
            if(votes!=null && votes.text().matches("[0-9]{1,18}"))extras.put("ratingCount",votes.text());
            var intro=doc.select("#link-report .intro");
            String summary=intro.isEmpty()?null:intro.last().text();
            if(summary!=null && summary.length()>65536)throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            var image=doc.selectFirst("#mainpic img");
            String cover=image==null?candidate.coverUrl():image.absUrl("src");
            if(cover==null||cover.isBlank())cover=candidate.coverUrl();
            List<String> authors=candidate.authors();
            if(values.containsKey("作者"))authors=Arrays.stream(values.get("作者").split("[/、;；]")).map(String::strip).filter(s->!s.isBlank()).toList();
            // Only a single-author subject can unambiguously attribute its author-introduction block.
            if(authors!=null&&authors.size()==1) {
                for(var link:info.select("a[href]")) {
                    if(!com.unifiedmedia.cms.pipeline.core.AuthorProfiles.nameKey(authors.get(0)).equals(com.unifiedmedia.cms.pipeline.core.AuthorProfiles.nameKey(link.text())))continue;
                    String home=link.absUrl("href");
                    if(home.matches("https://(?:book|www)\\.douban\\.com/(?:author|celebrity)/[0-9]{1,20}/?")){extras.put("authorUrl",home);break;}
                }
                for(var heading:doc.select("h2"))if(heading.text().replaceAll("\\s+","").startsWith("作者简介")) {
                    var block=heading.nextElementSibling();
                    if(block!=null) {
                        var introductions=block.select(".intro");
                        if(!introductions.isEmpty()) {
                            String biography=introductions.last().wholeText().strip();
                            if(!biography.isBlank()&&biography.length()<=8000){
                                String translators=extras.get("translator");
                                boolean mixed=translators!=null&&Arrays.stream(translators.split("[/、;；]"))
                                        .filter(name->!name.isBlank()).anyMatch(name->com.unifiedmedia.cms.pipeline.core.AuthorProfiles.nameKey(biography)
                                                .contains(com.unifiedmedia.cms.pipeline.core.AuthorProfiles.nameKey(name)));
                                extras.put(mixed?"creatorIntroduction":"authorBiography",biography);
                            }
                        }
                    }
                    break;
                }
            }
            return new ScrapeCandidate("douban",candidate.externalId(),title.text().strip(),summary,cover,authors,candidate.tags(),Map.copyOf(extras));
        } catch(MetadataSourceException failure) {throw failure;}
        catch(org.jsoup.HttpStatusException failure) {throw MetadataSourceException.httpStatus(failure.getStatusCode());}
        catch(java.net.SocketTimeoutException failure) {throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(Exception failure) {throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);}
    }
    static String publicationDate(String text) {
        var match=java.util.regex.Pattern.compile("^(\\d{4})(?:-(\\d{1,2})(?:-(\\d{1,2}))?)?$").matcher(text);
        if(!match.matches())return null;
        try {
            int year=Integer.parseInt(match.group(1));
            if(match.group(2)==null)return java.time.Year.of(year).toString();
            int month=Integer.parseInt(match.group(2));
            return match.group(3)==null?java.time.YearMonth.of(year,month).toString()
                :java.time.LocalDate.of(year,month,Integer.parseInt(match.group(3))).toString();
        } catch(java.time.DateTimeException invalid) {return null;}
    }
}
