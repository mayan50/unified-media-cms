package com.unifiedmedia.cms.product;

/** 用户可理解的组件功能；feature 不等同于某个具体 Node。 */
public record ProductFeatureDefinition(
        String id,
        String name,
        String description,
        boolean enabledByDefault,
        boolean configurable,
        boolean available) {
}
