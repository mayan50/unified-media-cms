package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiCapabilityException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;
import java.net.URI;
import java.util.*;

/** Reads only structured bibliography from already matched evidence pages. Never follows
 * chapter/download links, executes scripts, or sends credentials to evidence URLs. */
@Service
public class InternetBookDetails {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private InternetPageEvidence pageEvidence;
    private final RemoteArtifactDownloader downloader;
    private final ObjectMapper json;
    public InternetBookDetails(RemoteArtifactDownloader downloader,ObjectMapper json){this.downloader=downloader;this.json=json;}
    public record Receipt(int attempted,int failed,List<String> fields,List<String> covers,boolean unavailable) {
        public Receipt(int attempted,int failed,List<String> fields,List<String> covers){this(attempted,failed,fields,covers,false);}
        public Receipt {fields=List.copyOf(fields);covers=List.copyOf(covers);}
        public static Receipt empty(){return new Receipt(0,0,List.of(),List.of());}
    }
    public record Result(InternetEvidenceExtractor.Report report,Receipt receipt) {}

    public Result read(InternetEvidenceExtractor.Identity identity,InternetEvidenceExtractor.Report report,AiCapability.Cancellation cancellation) {
        return read(identity,report,cancellation,List.of());
    }
    public Result read(InternetEvidenceExtractor.Identity identity,InternetEvidenceExtractor.Report report,AiCapability.Cancellation cancellation,List<String> verifiedPages) {
        if(report.status()!=InternetEvidenceExtractor.Status.MATCHED)return new Result(report,Receipt.empty());
        var candidate=report.candidates().get(report.selectedIndex());
        var fields=new LinkedHashMap<>(candidate.fields());
        // Title evidence establishes which pages refer to this work. Do not follow model-supplied URLs.
        var urls=java.util.stream.Stream.concat(verifiedPages.stream(),candidate.fields().get("title").evidence().stream().map(InternetEvidenceExtractor.Evidence::url))
                .filter(InternetPageEvidence::isMetadataUrl).distinct().limit(3).toList();
        var added=new LinkedHashSet<String>();var covers=new LinkedHashSet<String>();int attempted=0,failed=0;
        for(String url:urls) {
            check(cancellation);attempted++;
            RemoteArtifactDownloader.DownloadedArtifact downloaded=null;
            try {
                Document page;
                String landingUrl;
                if(pageEvidence!=null) {
                    page=pageEvidence.load(url);landingUrl=page.baseUri();
                } else {
                    downloaded=downloader.download(url,1024*1024,10);
                    check(cancellation);
                    String mime=Objects.toString(downloaded.detectedContentType(),"").toLowerCase(Locale.ROOT);
                    if(!mime.startsWith("text/html")&&!mime.startsWith("application/xhtml+xml")){failed++;continue;}
                    landingUrl=downloaded.finalUrl()==null?url:downloaded.finalUrl();
                    page=Jsoup.parse(downloaded.tempFile().toFile(),null,landingUrl);
                }
                check(cancellation);
                var detail=parse(page,identity,landingUrl);
                if(detail.isEmpty()){failed++;continue;}
                detail.forEach((name,value)->{
                    if(name.equals("coverUrl"))covers.add(value);
                    else if(!fields.containsKey(name) || name.equals("summary") && extendsSummary(fields.get(name).value(),value)) {
                        fields.put(name,new InternetEvidenceExtractor.Finding(value,List.of(new InternetEvidenceExtractor.Evidence("detail",url,value))));
                        added.add(name);
                    }
                });
            }catch(RuntimeException|java.io.IOException failure){check(cancellation);failed++;}
            finally {if(downloaded!=null)downloader.deleteTempFile(downloaded.tempFile());}
            // One verified bibliography and usable cover is sufficient; no crawling.
            if(fields.containsKey("summary")&&!covers.isEmpty())break;
        }
        var candidates=new ArrayList<>(report.candidates());
        candidates.set(report.selectedIndex(),new InternetEvidenceExtractor.Candidate(fields));
        return new Result(new InternetEvidenceExtractor.Report(report.status(),candidates,report.selectedIndex(),report.reason(),
                report.conflictingFields(),report.alternatives(),report.includedSources(),report.omittedSources(),report.rejectedFields(),report.usage()),
                new Receipt(attempted,failed,new ArrayList<>(added),new ArrayList<>(covers)));
    }

    private static boolean extendsSummary(Object oldValue,String value) {
        String old=Objects.toString(oldValue,"").replaceAll("\\s+","");
        String full=value.replaceAll("\\s+","");
        return !old.isBlank() && full.length()>old.length() && full.startsWith(old);
    }

    Map<String,String> parse(Document page,InternetEvidenceExtractor.Identity expected,String url) {
        var books=new ArrayList<Map<String,String>>();
        for(var script:page.select("script[type=application/ld+json]")) {
            if(script.data().length()>128*1024)continue;
            try {collect(json.readTree(script.data()),books,0);}catch(Exception ignored){/* malformed third-party metadata */}
        }
        for(var scope:page.select("[itemscope][itemtype]")) {
            if(Arrays.stream(scope.attr("itemtype").split("\\s+")).noneMatch(type->
                    Set.of("http://schema.org/Book","https://schema.org/Book","http://schema.org/Novel","https://schema.org/Novel").contains(type)))continue;
            var book=new LinkedHashMap<String,String>();
            var properties=Map.of("name","title","author","author","description","summary",
                    "publisher","publisher","inLanguage","language","image","coverUrl","creativeWorkStatus","completionStatus");
            for(var property:properties.entrySet())for(var element:scope.select("[itemprop~="+property.getKey()+"]")) {
                // A nested chapter/recommendation owns its fields; never fill a
                // book's missing author or introduction from a different scope.
                if(element.parents().stream().filter(parent->parent.hasAttr("itemscope")).findFirst().orElse(null)!=scope)continue;
                String value=element.hasAttr("content")?element.attr("content"):
                        property.getKey().equals("image")?element.attr("src"):element.text();
                if(!value.isBlank()){put(book,property.getValue(),value);break;}
            }
            books.add(book);
        }
        var meta=new LinkedHashMap<String,String>();
        put(meta,"title",meta(page,"og:novel:book_name","og:book:book_name","book:title"));
        put(meta,"author",meta(page,"og:novel:author","book:author","author"));
        // og:title is allowed only with an explicit author; generic site headings are not identity.
        if(!meta.containsKey("title")&&meta.containsKey("author"))put(meta,"title",meta(page,"og:title"));
        put(meta,"summary",meta(page,"og:novel:description","og:description","description"));
        put(meta,"coverUrl",meta(page,"og:novel:image","og:image"));books.add(meta);
        put(meta,"completionStatus",meta(page,"og:novel:status"));
        for(var book:books) {
            String title=book.get("title"),author=book.get("author");
            // The landing page must independently confirm identity, including the author when known.
            if(title==null||InternetBookEvidence.titleSimilarity(expected.title(),title)<0.95)continue;
            if(expected.author()!=null&&!expected.author().isBlank()&&!normalize(expected.author()).equals(normalize(author)))continue;
            var out=new LinkedHashMap<String,String>();
            for(String field:List.of("author","summary","publisher","language","completionStatus")) {
                String value=book.get(field);
                if(value!=null&&!value.isBlank()&&value.length()<=(field.equals("summary")?12000:500)
                        &&(!field.equals("summary")||!InternetBookEvidence.isCatalogSummary(value,title,author)))out.put(field,value);
            }
            String image=book.get("coverUrl");
            if(image!=null)try {
                String absolute=URI.create(url).resolve(image).toString();
                String safe=InternetSearchService.canonical(absolute);
                if(safe!=null)out.put("coverUrl",safe);
            }catch(IllegalArgumentException ignored){}
            if(!out.isEmpty())return out;
        }
        return Map.of();
    }
    private static String meta(Document page,String... names) {
        for(String name:names)for(var element:page.select("meta[property],meta[name]"))
            if(name.equalsIgnoreCase(element.attr("property"))||name.equalsIgnoreCase(element.attr("name"))) {
                String value=element.attr("content").strip();if(!value.isEmpty())return value;
            }
        return null;
    }
    private static void put(Map<String,String> out,String key,String value){if(value!=null&&!value.isBlank())out.put(key,value.strip());}
    private static String normalize(String value){return InternetBookEvidence.authorKey(value);}
    private static String text(JsonNode value){return value.isTextual()?value.asText():value.isObject()?text(value.path("name")):null;}
    private static void collect(JsonNode node,List<Map<String,String>> books,int depth) {
        if(node==null||depth>8||books.size()>=12)return;
        if(node.isArray()){node.forEach(item->collect(item,books,depth+1));return;}
        if(!node.isObject())return;
        boolean book="Book".equals(node.path("@type").asText());
        if(node.path("@type").isArray())for(var type:node.path("@type"))book|="Book".equals(type.asText());
        if(book) {
            var values=new LinkedHashMap<String,String>();put(values,"title",text(node.path("name")));
            var author=node.path("author");put(values,"author",text(author.isArray()&&author.size()==1?author.get(0):author));
            put(values,"summary",text(node.path("description")));put(values,"publisher",text(node.path("publisher")));
            put(values,"language",text(node.path("inLanguage")));
            var image=node.path("image");put(values,"coverUrl",image.isObject()?text(image.path("url")):text(image));books.add(values);
        }
        if(node.has("@graph"))collect(node.get("@graph"),books,depth+1);
    }
    private static void check(AiCapability.Cancellation cancellation){if(cancellation.cancelled()||Thread.currentThread().isInterrupted())throw new AiCapabilityException(AiCapabilityException.Code.CANCELLED);}
}
