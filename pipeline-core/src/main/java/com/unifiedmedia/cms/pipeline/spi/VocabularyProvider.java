package com.unifiedmedia.cms.pipeline.spi;

import org.pf4j.ExtensionPoint;

import java.util.List;

/**
 * 受控词表提供者 SPI — 为 LLM 打标节点提供分类/标签字典。
 * <p>
 * 主程序实现（查询 categories/tags 表），插件通过 TaskContext.getExtensionService() 获取。
 * 设计原则：分类控死（严格受控词表），标签放养（允许 LLM 自由推测）。
 */
public interface VocabularyProvider extends ExtensionPoint {

    /**
     * 获取指定媒体类型下的分类名称列表。
     *
     * @param mediaType 媒体类型（如 "BOOK"）
     * @return 分类名称列表；无数据时返回空 List
     */
    List<String> getCategoryNames(String mediaType);

    /**
     * 获取指定媒体类型下的标签词表（含描述，供 LLM Prompt 使用）。
     *
     * @param mediaType 媒体类型
     * @return 标签词表列表；无数据时返回空 List
     */
    List<TagVocabulary> getTagVocabularies(String mediaType);

    /**
     * 标签词表条目
     */
    record TagVocabulary(String name, String description) {}
}
