package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.pipeline.sync.*;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Ratings, reviews and characters belong to the independently managed work, not each body. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class BookVersionSourceDataService {
    private final MediaRatingRepository ratings;
    private final MediaReviewRepository reviews;
    private final AssetCharacterRepository characters;
    private final MediaRatingSynchronizer ratingSync;
    private final MediaReviewSynchronizer reviewSync;
    private final AssetCharacterSynchronizer characterSync;

    public void initialize(Asset owner,BookMetadataAccess version,ResolvedMetadata metadata) {
        Map<String,FieldValue> fields=metadata==null?Map.of():metadata.fields();
        var sourceFields=new LinkedHashMap<String,FieldValue>();
        for(String key:List.of("ratings","reviews","characters")) if(fields.containsKey(key)) sourceFields.put(key,fields.get(key));
        var draft=new AssetDraft();
        new DefaultMetadataMergeStrategy().merge(draft,new BookDetailDraft(),new EnrichmentResult("version-registration",sourceFields),Confidence.LOW);
        // Registration is automatic even when this is the first body of the work.
        write(owner,version,draft,false);
    }

    public void write(Asset owner,BookMetadataAccess version,AssetDraft draft,boolean manual) {
        if(draft==null || !manual && Boolean.TRUE.equals(owner.getAutomationLocked())) return;
        if(manual || !version.getLockedFields().contains("ratings")) ratingSync.synchronize(draft,owner);
        if(manual || !version.getLockedFields().contains("reviews")) reviewSync.synchronize(draft,owner);
        if(manual || !version.getLockedFields().contains("characters")) characterSync.synchronize(draft,owner);
    }

    public void restore(BookMetadataAccess version,AssetDraft draft) {
        draft.setCurrentRatings(ratings.findByAssetId(version.getAssetId()).stream().filter(r->r.getContentVersionId()==null).toList().stream().map(r->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("source",r.getSourcePlatform());
            item.put("value",r.getRatingValue());item.put("max",r.getMaxValue());item.put("count",r.getRatingCount());return item;
        }).toList());
        draft.setCurrentReviews(reviews.findByAssetIdOrderByCreatedAtDesc(version.getAssetId()).stream().filter(r->r.getContentVersionId()==null).toList().stream().map(r->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("author",r.getAuthor());item.put("content",r.getContent());
            item.put("rating",r.getRating());item.put("source",r.getSourcePlatform());return item;
        }).toList());
        draft.setCurrentCharacters(characters.findByAssetIdOrderBySortOrder(version.getAssetId()).stream().filter(r->r.getContentVersionId()==null).toList().stream().map(c->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("name",c.getCharacterName());item.put("type",c.getCharacterType().name());
            item.put("avatarUrl",c.getAvatarUrl());item.put("description",c.getDescription());item.put("source",c.getSource());return item;
        }).toList());
    }

    public Map<String,Object> fields(BookMetadataAccess version) {
        var draft=new AssetDraft();restore(version,draft);
        Map<String,Object> out=new LinkedHashMap<>();
        if(!draft.getCurrentRatings().isEmpty()) out.put("ratings",draft.getCurrentRatings().stream().map(r->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("sourcePlatform",r.get("source"));
            item.put("value",r.get("value"));item.put("maxValue",r.get("max"));
            if(r.get("count")!=null) item.put("count",r.get("count"));return item;
        }).toList());
        if(!draft.getCurrentReviews().isEmpty()) out.put("reviews",draft.getCurrentReviews().stream().map(r->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("author",r.get("author"));
            if(r.get("rating")!=null) item.put("rating10",r.get("rating"));item.put("comment",r.get("content"));
            item.put("source",r.get("source"));return item;
        }).toList());
        if(!draft.getCurrentCharacters().isEmpty()) out.put("characters",draft.getCurrentCharacters().stream().map(c->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("name",c.get("name"));item.put("role",c.get("type"));
            for(String key:List.of("avatarUrl","description","source")) if(c.get(key)!=null) item.put(key,c.get(key));return item;
        }).toList());
        return out;
    }
}
