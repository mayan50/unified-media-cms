package com.unifiedmedia.cms.product;

import java.util.List;

/** 稳定功能块。Component 是产品配置的主要边界，内部节点结构不是公共契约。 */
public record ProductComponentDefinition(
        String id,
        String name,
        String description,
        List<ProductFeatureDefinition> features) {

    public ProductComponentDefinition {
        features = features == null ? List.of() : List.copyOf(features);
    }
}
