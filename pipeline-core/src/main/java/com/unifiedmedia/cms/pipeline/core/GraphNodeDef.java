package com.unifiedmedia.cms.pipeline.core;

/**
 * 图节点定义 — 替代 Map<String, Object>，消除 unsafe cast。
 */
public record GraphNodeDef(String id, String name, String type, java.util.Map<String, Object> config, String condition) {
}
