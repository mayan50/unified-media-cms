package com.unifiedmedia.cms.pipeline.payload;

/**
 * 网页内容 — 搜索结果 + 正文提取后的完整内容。
 *
 * @param url     页面链接
 * @param title   页面标题
 * @param snippet 搜索引擎摘要
 * @param content 正文提取结果（可能等于 snippet，如果提取失败）
 * @param engine  来源引擎标识
 */
public record WebPageContent(String url, String title, String snippet, String content, String engine) {}
