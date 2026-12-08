package com.unifiedmedia.cms.pipeline.core;

import java.net.URI;
import java.text.Normalizer;
import java.util.*;

/** Source-attributed public author facts. Kept with work evidence, never merged into identities by a guessed name. */
public final class AuthorProfiles {
    private AuthorProfiles() {}
    public static String nameKey(String name) {
        return Normalizer.normalize(Objects.toString(name,""),Normalizer.Form.NFKC)
                .replaceAll("[\\s\\p{Z}]+"," ").strip().toLowerCase(Locale.ROOT);
    }
    public static List<Map<String,String>> read(Object value) {
        if(!(value instanceof List<?> list))return List.of();
        var result=new LinkedHashMap<String,Map<String,String>>();
        for(Object item:list.stream().limit(16).toList()) {
            if(!(item instanceof Map<?,?> map))continue;
            String name=text(map,"name",200),source=text(map,"source",64),url=safeUrl(text(map,"url",2000));
            if(name==null||source==null||!source.matches("[a-zA-Z0-9._-]+")||url==null)continue;
            var profile=new LinkedHashMap<String,String>();
            profile.put("name",name);profile.put("source",source);profile.put("url",url);
            for(String field:List.of("sourceId","biography","columnName","announcement","profileVersion")) {
                String text=text(map,field,switch(field){case "biography","announcement"->8000;case "columnName"->200;default->128;});
                if(text!=null)profile.put(field,text);
            }
            String avatar=safeUrl(text(map,"avatarUrl",2000));
            if(avatar!=null)profile.put("avatarUrl",avatar);
            String favorites=text(map,"favoriteCount",12);
            if(favorites!=null&&favorites.matches("[0-9]{1,12}"))profile.put("favoriteCount",favorites);
            result.compute(nameKey(name)+"\n"+source+"\n"+url,(key,old)->{
                if(old==null)return Map.copyOf(profile);
                if(old.containsKey("sourceId")&&profile.containsKey("sourceId")&&!old.get("sourceId").equals(profile.get("sourceId")))return old;
                var merged=new LinkedHashMap<>(profile);merged.putAll(old);return Map.copyOf(merged);
            });
        }
        return List.copyOf(result.values());
    }
    public static String safeUrl(String value) {
        if(value==null)return null;
        try {
            URI uri=URI.create(value);
            if(!("http".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme()))||uri.getHost()==null||uri.getUserInfo()!=null)return null;
            return uri.toASCIIString();
        }catch(IllegalArgumentException invalid){return null;}
    }
    private static String text(Map<?,?> map,String field,int max) {
        if(!(map.get(field) instanceof String text))return null;
        text=text.strip();return text.isEmpty()||text.length()>max?null:text;
    }
}
