package com.unifiedmedia.cms.pipeline.spi;

import org.pf4j.ExtensionPoint;

import java.util.List;

/**
 * 受控词表提供者 SPI — 为 LLM 打标节点提供分类/标签字典。
 * <p>
 * 主程序实现（查询 categories/tags 表），固定分析阶段将只读词表交给插件。
 * 分类与标签优先复用库内名称，允许有依据的新词；不作为封闭白名单。
 */
public interface VocabularyProvider extends ExtensionPoint {

    default com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary snapshot(String mediaType) {
        return new com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary(
                getCategoryNames(mediaType).stream().sorted().toList(),
                getTagVocabularies(mediaType).stream().map(TagVocabulary::name).sorted().toList());
    }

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
