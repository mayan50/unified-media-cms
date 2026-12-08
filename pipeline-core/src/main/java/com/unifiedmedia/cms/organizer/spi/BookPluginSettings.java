package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import java.util.Objects;

/** Persisted configuration identity and schema; never an executable node identifier. */
public record BookPluginSettings(String id, PluginConfigurationSpec schema) {
    public BookPluginSettings {
        if(id==null || !id.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}"))
            throw new IllegalArgumentException("插件配置标识无效");
        Objects.requireNonNull(schema);
    }
}
