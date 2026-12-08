package com.unifiedmedia.cms.plugin;

/**
 * 插件清单缺失或非法（PLUGIN-01A）— 加载阶段 fail closed。
 * <p>消息只指出缺陷字段与插件 ID，不回显未经信任的清单原始值。</p>
 */
public class PluginMetadataException extends RuntimeException {

    public PluginMetadataException(String message) {
        super(message);
    }

    public PluginMetadataException(String message, Throwable cause) {
        super(message, cause);
    }
}
