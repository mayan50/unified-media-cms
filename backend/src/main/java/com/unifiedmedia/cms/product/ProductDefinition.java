package com.unifiedmedia.cms.product;

import java.util.List;

/** 用户可直接运行的成品定义。 */
public record ProductDefinition(
        String id,
        int version,
        String name,
        String description,
        String icon,
        boolean defaultProduct,
        List<ProductComponentDefinition> components) {

    public ProductDefinition {
        components = components == null ? List.of() : List.copyOf(components);
    }
}
