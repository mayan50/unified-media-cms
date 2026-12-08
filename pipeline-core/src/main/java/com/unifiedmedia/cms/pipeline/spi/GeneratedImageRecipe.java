package com.unifiedmedia.cms.pipeline.spi;

import java.util.*;

/** Persisted actual producer identity and scalar parameters, independent of style enums. */
public record GeneratedImageRecipe(String pluginId,String pluginVersion,String nodeType,Map<String,Object> parameters) {
    public GeneratedImageRecipe {
        if(pluginId==null||!pluginId.matches("[a-z][a-z0-9-]{1,63}")||pluginVersion==null||pluginVersion.isBlank()||pluginVersion.length()>128
            ||pluginVersion.codePoints().anyMatch(Character::isISOControl)||nodeType==null||!nodeType.matches("[A-Za-z][A-Za-z0-9_]{0,127}"))
            throw new IllegalArgumentException("图片生成器标识不合法");
        parameters=Map.copyOf(parameters);
        if(parameters.size()>64||parameters.entrySet().stream().anyMatch(e->!e.getKey().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")
            ||!(e.getValue() instanceof String||e.getValue() instanceof Boolean||e.getValue() instanceof Number)
            ||e.getValue().toString().length()>4096))throw new IllegalArgumentException("图片生成参数不合法");
    }
}
