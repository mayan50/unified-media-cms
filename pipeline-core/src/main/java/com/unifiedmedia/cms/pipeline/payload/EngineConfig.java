package com.unifiedmedia.cms.pipeline.payload;

import java.util.Map;

/**
 * 搜索引擎配置 — 描述一个搜索引擎的连接参数。
 *
 * @param id      引擎标识（如 "baidu", "bing"）
 * @param enabled 是否启用
 * @param timeout 超时秒数
 * @param priority 优先级（1=首选，2=备选…）
 */
public record EngineConfig(String id, boolean enabled, int timeout, int priority) {

    /**
     * 从 Map 配置构建 EngineConfig。
     * Map 格式：{ "enabled": true, "timeout": 15, "priority": 1 }
     */
    public static EngineConfig fromMap(String id, Map<String, Object> map) {
        boolean enabled = map.get("enabled") instanceof Boolean b ? b : true;
        int timeout = map.get("timeout") instanceof Number n ? n.intValue() : 15;
        int priority = map.get("priority") instanceof Number n ? n.intValue() : 1;
        return new EngineConfig(id, enabled, timeout, priority);
    }
}
