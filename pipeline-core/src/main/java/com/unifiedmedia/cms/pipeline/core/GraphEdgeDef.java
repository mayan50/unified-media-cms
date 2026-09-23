package com.unifiedmedia.cms.pipeline.core;

/**
 * 图边定义 — 替代 Map<String, Object>，消除 unsafe cast。
 */
public record GraphEdgeDef(String source, String target) {
}
