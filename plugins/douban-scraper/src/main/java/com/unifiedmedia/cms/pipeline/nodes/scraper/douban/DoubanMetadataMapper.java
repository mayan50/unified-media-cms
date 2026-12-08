package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import java.util.*;

/** Source fields without node context or persistence side effects. */
public final class DoubanMetadataMapper {
    private DoubanMetadataMapper() {}
    public static Map<String, FieldValue> fields(ScrapeCandidate result) {
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        if(result.summary()!=null&&!result.summary().isBlank())fields.put("summary",FieldValue.of(result.summary(),Confidence.HIGH));
        if(result.extraData()!=null) {
            for(String key:List.of("publisher","publishedDate","isbn","translator","subtitle","seriesName","originalTitle"))
                if(result.extraData().containsKey(key))fields.put(key,FieldValue.of(result.extraData().get(key),Confidence.HIGH));
            String pages=result.extraData().get("pages");
            if(pages!=null&&pages.matches("[0-9]{1,7}"))fields.put("pages",FieldValue.of(Integer.valueOf(pages),Confidence.HIGH));
            String rating=result.extraData().get("rating");
            if(rating!=null) {
                fields.put("rating",FieldValue.of(new java.math.BigDecimal(rating),Confidence.HIGH));
                var sourceRating=new LinkedHashMap<String,Object>();sourceRating.put("sourcePlatform","douban");sourceRating.put("value",new java.math.BigDecimal(rating));sourceRating.put("maxValue",10.0);
                String count=result.extraData().get("ratingCount");if(count!=null)sourceRating.put("count",Long.valueOf(count));
                fields.put("ratings",FieldValue.of(List.of(sourceRating),Confidence.HIGH));
            }
            fields.put("extraData",FieldValue.of(new LinkedHashMap<>(result.extraData()),Confidence.HIGH));
        }
        if (result.title() != null && !result.title().isBlank()) {
            // 豆瓣数据半准确：title 用 HIGH（非锁）
            fields.put("title", FieldValue.of(result.title(), Confidence.HIGH));
        }
        if (result.authors() != null) {
            String authors=result.authors().stream().filter(Objects::nonNull).filter(author->!author.isBlank()).collect(java.util.stream.Collectors.joining("、"));
            if(!authors.isBlank())fields.put("author",FieldValue.of(authors,Confidence.HIGH));
        }
        var creators=new ArrayList<Map<String,String>>();
        if(result.authors()!=null)result.authors().stream().filter(Objects::nonNull).filter(s->!s.isBlank())
            .forEach(name->creators.add(Map.of("name",name,"role","AUTHOR")));
        if(result.extraData()!=null&&result.extraData().containsKey("translator"))creators.add(Map.of("name",result.extraData().get("translator"),"role","TRANSLATOR"));
        if(!creators.isEmpty())fields.put("creators",FieldValue.of(creators,Confidence.HIGH));
        if(result.authors()!=null&&result.authors().size()==1&&result.extraData()!=null) {
            var profile=new LinkedHashMap<String,String>();
            profile.put("name",result.authors().get(0));profile.put("source","douban");
            // A subject page is also a valid citation when no separate author homepage is available.
            profile.put("url",result.extraData().getOrDefault("authorUrl","https://book.douban.com/subject/"+result.externalId()+"/"));
            String authorUrl=result.extraData().get("authorUrl");
            if(authorUrl!=null)profile.put("sourceId",authorUrl.replaceAll("/$","").replaceFirst(".*/",""));
            String biography=result.extraData().get("authorBiography");
            if(biography!=null)profile.put("biography",biography);
            if(biography!=null||result.extraData().containsKey("authorUrl"))fields.put("authorProfiles",FieldValue.of(List.of(profile),Confidence.HIGH));
        }
        if (result.externalId() != null && !result.externalId().isBlank()) {
            // PLUGIN-03B.1 七：来源 scoped externalIds（类型化结构）
            fields.put("externalIds", FieldValue.of(List.of(Map.of(
                    "source", "douban",
                    "identifier", result.externalId(),
                    "url", "https://book.douban.com/subject/" + result.externalId())),
                    Confidence.HIGH));
        }
        return Collections.unmodifiableMap(fields);
    }
}
