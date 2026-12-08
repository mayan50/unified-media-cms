package com.unifiedmedia.cms.pipeline.payload;

/**
 * 搜索引擎返回的单条结果。
 *
 * @param url     结果链接
 * @param title   结果标题
 * @param snippet 搜索引擎返回的摘要片段
 * @param engine  来源引擎标识（如 "baidu", "bing"）
 */
public record SearchResult(String url, String title, String snippet, String engine) {}
