package com.unifiedmedia.cms.content;

import java.util.*;

/** Adapt nullable stored JSON properties to the non-null resolved-metadata contract. */
public final class BookMetadataValues {
    private BookMetadataValues() {}
    public static Map<String,Object> presentProperties(Map<String,?> raw) {
        Map<String,Object> copy=new LinkedHashMap<>();
        raw.forEach((key,value)->{if(value!=null)copy.put(key,presentValue(value));});
        return copy;
    }
    private static Object presentValue(Object value) {
        if(value instanceof Map<?,?> map) {
            Map<String,Object> copy=new LinkedHashMap<>();
            map.forEach((key,nested)->{
                if(!(key instanceof String field)||field.isBlank())throw new IllegalStateException("资料字段结构无效");
                if(nested!=null)copy.put(field,presentValue(nested));
            });return copy;
        }
        if(value instanceof List<?> list)return list.stream().map(BookMetadataValues::presentValue).toList();
        return value;
    }
}
