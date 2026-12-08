package com.unifiedmedia.cms.pipeline.spi;

import java.util.Optional;

/**
 * 流水线插件的敏感配置解析 SPI。
 * <p>
 * 输入是持久化配置中的单个敏感值（legacy 明文或结构化 secretRef）；实现负责 fail closed，
 * 不得把引用 Map 直接转成字符串，也不得缓存解析结果。
 */
@FunctionalInterface
public interface PipelineSecretResolver {

    /** null/空白值返回 empty；已配置值返回一次性的临时密钥。 */
    Optional<PipelineResolvedSecret> resolveSensitiveValue(Object configuredValue);
}
