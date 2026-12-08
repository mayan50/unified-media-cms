package com.unifiedmedia.cms.pipeline.payload;

import java.util.*;

/** Explicit per-input correction, frozen with its bytes; never a global setting or field lock. */
public final class ManualIdentityCorrection {
    public static final String KEY="product.manualIdentity";
    private ManualIdentityCorrection(){}
    public static Map<String,Object> freeze(String path,String hash,Map<String,String> values){
        if(path==null||path.isBlank()||hash==null||hash.isBlank())throw new IllegalArgumentException("人工纠正缺少文件身份，请重新选择文件");
        return Map.of("path",path,"contentHash",hash,"fields",validate(values));
    }
    public static Map<String,String> validate(Map<String,String> values){
        if(values==null||values.isEmpty())return Map.of();
        var result=new LinkedHashMap<String,String>();
        values.forEach((key,value)->{
            if(!Set.of("title","author").contains(key)||value==null||value.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("人工纠正字段无效");
            String clean=value.trim();if(clean.length()>(key.equals("title")?512:256))throw new IllegalArgumentException("人工纠正内容过长");
            if(!clean.isEmpty())result.put(key,clean);
        });return Map.copyOf(result);
    }
}
