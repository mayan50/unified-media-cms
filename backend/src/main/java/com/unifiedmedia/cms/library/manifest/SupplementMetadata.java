package com.unifiedmedia.cms.library.manifest;

import java.util.*;

/** Only these descriptive fields belong to the portable supplement contract. */
public final class SupplementMetadata {
    private SupplementMetadata() {}
    public static final Set<String> KINDS=Set.of("SOUNDTRACK","TRAILER","INTERVIEW","AFTERWORD","BONUS","OTHER");
    public static Map<String,Object> from(Object value) {
        if(value==null)return Map.of();
        if(!(value instanceof Map<?,?> map))throw new IllegalArgumentException("附属资源说明必须是对象");
        if(map.isEmpty())return Map.of();
        if(!(map.get("kind") instanceof String kind)||!KINDS.contains(kind))throw new IllegalArgumentException("附属资源类型不受支持");
        var result=new LinkedHashMap<String,Object>();result.put("kind",kind);
        for(String key:List.of("title","description")) {
            Object field=map.get(key);if(field==null)continue;
            if(!(field instanceof String text)||text.length()>(key.equals("title")?500:2000))throw new IllegalArgumentException("附属资源说明不合法");
            if(!text.isBlank())result.put(key,text);
        }
        return Collections.unmodifiableMap(result);
    }
}
