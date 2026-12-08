package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MetadataSupplementPolicyTest {
    @Test void defaultIsOffAndDoesNotInspectInput(){assertFalse(MetadataSupplementPolicy.defaults().needsSupplement(null));assertEquals(List.of("summary","tags","categories"),MetadataSupplementPolicy.defaults().requiredFields());}
    @Test void eachSelectedMissingFieldTriggersButAuthorIsNotRequiredByDefault(){
        var policy=new MetadataSupplementPolicy(true,MetadataSupplementPolicy.DEFAULT_FIELDS);
        var complete=Map.of("summary","简介","tags",List.of("爱情"),"categories",Set.of("现代"));
        assertFalse(policy.needsSupplement(complete));
        for(String field:MetadataSupplementPolicy.DEFAULT_FIELDS){var missing=new HashMap<String,Object>(complete);missing.remove(field);assertTrue(policy.needsSupplement(missing));assertEquals(List.of(field),policy.missingFields(missing));}
        assertEquals(List.of("summary","tags","categories"),policy.missingFields(Map.of("author","蓝_汐")));
    }
    @Test void usersCanRequireOnlySummaryOrIncludeAuthorAndNeedNotFillEveryPossibleField(){
        assertFalse(new MetadataSupplementPolicy(true,List.of("summary")).needsSupplement(Map.of("summary","简介")));
        assertTrue(new MetadataSupplementPolicy(true,List.of("author","summary")).needsSupplement(Map.of("summary","简介")));
        assertFalse(new MetadataSupplementPolicy(true,List.of()).needsSupplement(Map.of()));
    }
    @Test void blanksAndEmptyCollectionsAreMissingButOneValidCategoryOrTagIsEnough(){
        var policy=new MetadataSupplementPolicy(true,List.of("summary","tags","categories"));
        assertEquals(policy.requiredFields(),policy.missingFields(Map.of("summary","\u00a0　\n","tags",List.of(" "),"categories",Set.of())));
        assertFalse(policy.needsSupplement(Map.of("summary","简介","tags",List.of(" ","爱情"),"categories",Set.of("现代"))));
        assertTrue(policy.needsSupplement(Map.of("summary",42,"tags",false,"categories",Map.of("a","b"))));
    }
    @Test void unknownOrDuplicateFieldsAreRejected(){assertThrows(IllegalArgumentException.class,()->new MetadataSupplementPolicy(true,List.of("coverUrl")));assertThrows(IllegalArgumentException.class,()->new MetadataSupplementPolicy(true,List.of("summary","summary")));}
    @Test void completionStatusFillsOnlyAnUnlockedGap(){
        var patch=new EnrichmentResult("internet-metadata",Map.of("completionStatus",FieldValue.of("完结",Confidence.MEDIUM,"https://example.org")),-1000);
        assertEquals("完结",MetadataSupplementPolicy.missingOnly(patch,Map.of(),Set.of()).fields().get("completionStatus").value());
        assertTrue(MetadataSupplementPolicy.missingOnly(patch,Map.of("completionStatus","连载"),Set.of()).fields().isEmpty());
        assertTrue(MetadataSupplementPolicy.missingOnly(patch,Map.of(),Set.of("completionStatus")).fields().isEmpty());
    }
    @Test void supplementOnlyFillsGapsAndNeverSetsLocksOrReplacesIdentity(){
        var fields=new LinkedHashMap<String,FieldValue>();
        fields.put("title",FieldValue.of("New title",Confidence.HIGH,"https://example.org"));
        fields.put("author",FieldValue.of("New author",Confidence.HIGH,"https://example.org"));
        fields.put("summary",new FieldValue("New summary",Confidence.MEDIUM,"https://example.org",true));
        fields.put("tags",FieldValue.of(List.of("new tag"),Confidence.MEDIUM,"https://example.org"));
        fields.put("categories",FieldValue.of(List.of("new category"),Confidence.MEDIUM,"https://example.org"));
        fields.put("language",FieldValue.of("　",Confidence.MEDIUM,"https://example.org"));
        fields.put("isbn",FieldValue.of("123",Confidence.HIGH,"https://example.org"));
        var patch=new EnrichmentResult("internet-metadata",fields,-1000);
        var result=MetadataSupplementPolicy.missingOnly(patch,Map.of("author","Known author","summary","　","tags",List.of("existing")),Set.of("categories"));
        assertEquals(Set.of("summary"),result.fields().keySet());assertFalse(result.fields().get("summary").locked());
        assertEquals("https://example.org",result.fields().get("summary").sourceUrl());assertEquals(-1000,result.sourcePriority());
        assertEquals(7,patch.fields().size());assertTrue(patch.fields().get("summary").locked());
    }
}
