package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import java.util.*;

/** Allowlisted metadata only: no plugin credentials, raw responses, or permanent field locks. */
public record SelectedMetadata(String source, String externalId, Map<String,FieldValue> fields) {
    public SelectedMetadata { fields=Map.copyOf(fields); }
    public static SelectedMetadata from(ScraperSearchResult result) {
        var a=Objects.requireNonNull(result.getAssetDraft());
        var values=new LinkedHashMap<String,Object>();
        values.put("title",a.getTitle()); values.put("author",a.getAuthor());
        values.put("summary",a.getSummary()); values.put("originalTitle",a.getOriginalTitle());values.put("aliases",a.getAliases());
        values.put("tagline",a.getTagline()); values.put("publishYear",a.getPublishYear());
        values.put("coverUrl",a.getCoverUrl()); values.put("tags",List.copyOf(a.getPendingTagNames()));
        values.put("categories",List.copyOf(a.getPendingCategoryNames()));
        values.put("creators",a.getPendingCreators().entrySet().stream().flatMap(e->e.getValue().stream()
                .map(name->Map.of("name",name,"role",e.getKey().name()))).toList());
        values.put("externalIds",a.getPendingExternalIds());
        values.put("ratings",a.getPendingRatings().stream().map(r->{var rating=new LinkedHashMap<String,Object>();
            rating.put("sourcePlatform",r.get("sourcePlatform"));rating.put("value",r.get("ratingValue"));
            rating.put("maxValue",r.get("maxValue"));rating.put("count",r.get("ratingCount"));return rating;}).toList());
        if(result.getDetailDraft() instanceof BookDetailDraft b) {
            values.put("subtitle",b.getSubtitle());values.put("publisher",b.getPublisher());values.put("publishedDate",b.getPublishedDate());
            values.put("language",b.getLanguage());values.put("pages",b.getPages());values.put("wordCount",b.getWordCount());
            values.put("chapterCount",b.getChapterCount());values.put("seriesName",b.getSeriesName());
            values.put("completionStatus",b.getCompletionStatus());values.put("rating",b.getRating());
            values.put("authorProfiles",AuthorProfiles.read(b.getExtraData()==null?null:b.getExtraData().get("authorProfiles")));
        }
        if(a.getPendingExternalIds().isEmpty()&&result.getExternalId()!=null)
            values.put("externalIds",List.of(Map.of("source",result.getSource(),"identifier",result.getExternalId())));
        var fields=new LinkedHashMap<String,FieldValue>();
        values.forEach((name,value)->{if(!MetadataCompletenessChecker.isMissing(value))
            fields.put(name,FieldValue.of(value,Confidence.HIGH,result.getExternalUrl()));});
        if(!fields.containsKey("title"))throw new IllegalArgumentException("候选资料缺少名称，不能采用");
        return new SelectedMetadata(result.getSource(),result.getExternalId(),
                BookTaxonomy.normalize(new EnrichmentResult(result.getSource(), fields), BookMetadataVocabulary.EMPTY).fields());
    }
}
