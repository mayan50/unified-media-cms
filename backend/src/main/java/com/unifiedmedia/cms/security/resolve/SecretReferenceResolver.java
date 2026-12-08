package com.unifiedmedia.cms.security.resolve;

/**
 * 密钥引用解析器窄接口（SEC-01B.3）。
 * <p>
 * 实现只允许当前两个 scheme（env / managed，规范小写），运行时执行 provider allowlist。
 * 返回的 {@link ResolvedSecret} 由调用方负责及时 {@code close()}。
 */
public interface SecretReferenceResolver {

    /**
     * 解析结构化密钥引用为临时明文值。
     *
     * @throws SecretResolutionException null ref / 不支持 scheme / 引用非法 / 目标不存在 / 解析失败
     */
    ResolvedSecret resolve(com.unifiedmedia.cms.pipeline.core.SecretRef ref);
}