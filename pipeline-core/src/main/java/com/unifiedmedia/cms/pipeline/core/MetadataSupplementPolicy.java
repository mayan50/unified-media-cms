package com.unifiedmedia.cms.pipeline.core;

import java.text.Normalizer;
import java.util.*;

/** Decides whether to try supplementary metadata, NOT whether a task may publish. */
public record MetadataSupplementPolicy(boolean enabled,List<String> requiredFields) {
    public static final List<String> DEFAULT_FIELDS=List.of("summary","tags","categories");
    public static final Set<String> SUPPORTED_FIELDS=Set.of("author","summary","tags","categories");
    public MetadataSupplementPolicy {
        requiredFields=List.copyOf(requiredFields);
        if(!SUPPORTED_FIELDS.containsAll(requiredFields)||new HashSet<>(requiredFields).size()!=requiredFields.size())
            throw new IllegalArgumentException("资料完整性检查字段无效");
    }
    public static MetadataSupplementPolicy defaults(){return new MetadataSupplementPolicy(false,DEFAULT_FIELDS);}
    public List<String> missingFields(Map<String,?> values){
        Objects.requireNonNull(values);
        return requiredFields.stream().filter(field->!present(values.get(field))).toList();
    }
    public boolean needsSupplement(Map<String,?> values){return enabled&&!missingFields(values).isEmpty();}
    /** Only fill gaps. Identity is checked upstream; this never replaces the known title or locks. */
    public static EnrichmentResult missingOnly(EnrichmentResult patch,Map<String,?> current,Set<String> lockedFields){
        Objects.requireNonNull(patch);Objects.requireNonNull(current);Objects.requireNonNull(lockedFields);
        var fields=new LinkedHashMap<String,FieldValue>();
        patch.fields().forEach((name,value)->{
            if(Set.of("author","summary","tags","categories","publisher","language","completionStatus").contains(name)
                    &&!lockedFields.contains(name)&&!present(current.get(name))&&value!=null
                    &&present(value.value()))fields.put(name,new FieldValue(value.value(),value.confidence(),value.sourceUrl(),false));
        });
        return new EnrichmentResult(patch.source(),Collections.unmodifiableMap(fields),patch.sourcePriority());
    }
    private static boolean present(Object value){
        if(value instanceof String text)return !Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]+","").isEmpty();
        if(value instanceof Collection<?> list)return list.stream().anyMatch(MetadataSupplementPolicy::present);
        return false;
    }
}
