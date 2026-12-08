package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.jsoup.nodes.Document;
import java.util.*;
import java.util.regex.Pattern;

/** Reads JSON bootstrap data; never executes page scripts or account data. */
final class DoubanBookSearchPageParser {
    private static final Pattern DATA=Pattern.compile("(?:^|[;\\s])(?:window\\.)?__DATA__\\s*=\\s*(\\{)");
    private static final ObjectMapper JSON=new ObjectMapper();
    private DoubanBookSearchPageParser() {}

    static Optional<List<ScrapeCandidate>> embedded(Document document) {
        for(var script:document.select("script")) {
            var matcher=DATA.matcher(script.data());
            if(!matcher.find())continue;
            try {
                // Read the first JSON object only; later __USER__ or JS is ignored.
                var data=JSON.readTree(script.data().substring(matcher.start(1)));
                var items=data.path("items");
                var error=data.path("error_info");
                if(!items.isArray()||(!error.isNull()&&!error.isMissingNode()&&(!error.isTextual()||!error.asText().isBlank())))throw invalid();
                var result=new LinkedHashMap<String,ScrapeCandidate>();
                boolean subjectSeen=false;
                for(var item:items) {
                    if(!"search_subject".equals(item.path("tpl_name").asText()))continue;
                    subjectSeen=true;
                    String id=scalar(item,"id"),url=scalar(item,"url"),title=scalar(item,"title");
                    if(id==null||!id.matches("[0-9]{1,18}")||!id.equals(DoubanSearchClient.subjectId(url))||title==null||title.isBlank())continue;
                    title=org.jsoup.Jsoup.parseBodyFragment(title).text();
                    if(title.isBlank())continue;
                    String description=scalar(item,"abstract");
                    var extras=publication(description);
                    JsonNode rating=item.path("rating").path("value");
                    if((rating.isTextual()||rating.isNumber())&&rating.asText().matches("(?:[0-9](?:\\.[0-9]+)?|10(?:\\.0+)?)"))extras.put("rating",rating.asText());
                    result.putIfAbsent(id,new ScrapeCandidate("douban",id,title,null,scalar(item,"cover_url"),DoubanSearchClient.authors(description),null,extras));
                    if(result.size()==20)break;
                }
                if(subjectSeen&&result.isEmpty())throw invalid();
                return Optional.of(List.copyOf(result.values()));
            } catch(MetadataSourceException failure){throw failure;}
            catch(Exception malformed){throw invalid();}
        }
        return Optional.empty();
    }
    private static String scalar(JsonNode item,String key){var value=item.path(key);return value.isTextual()||value.isNumber()?value.asText():null;}
    private static LinkedHashMap<String,String> publication(String description) {
        var values=new LinkedHashMap<String,String>();
        if(description==null)return values;
        String[] parts=description.split("\\s*/\\s*");
        for(int index=2;index<parts.length;index++) {
            String date=DoubanDetailClient.publicationDate(parts[index]);
            if(date==null)continue;
            if(!parts[index-1].isBlank())values.put("publisher",parts[index-1].strip());
            values.put("publishedDate",date);values.put("sourcePublishedDateText",parts[index].strip());
            if(index+1<parts.length&&parts[index+1].matches("[0-9]+(?:\\.[0-9]+)?\\s*元"))values.put("price",parts[index+1].strip());
            break;
        }
        return values;
    }
    private static MetadataSourceException invalid(){return new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);}
}
