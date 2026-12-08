package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;

import java.util.Map;
import java.util.Optional;

/**
 * 单个敏感配置值解析器（SEC-01B.3）。
 * <p>
 * 只处理<b>已经由 schema 判定为 sensitive 的单个配置值</b>，不负责判断字段是否敏感、
 * 不递归搜索 Map、不按字段名猜测。输入分类（fail closed）：
 * <ul>
 *   <li>{@code null} / 空白 String → {@link Optional#empty()}（未配置）；</li>
 *   <li>非空 String → 拒绝；DB-01 后不再兼容持久化明文；</li>
 *   <li>Map 含 {@code $secretRef} → {@link SecretRef#fromMap} 严格解析后交给
 *       {@link SecretReferenceResolver}；畸形/额外字段 fail closed；</li>
 *   <li>Map 不含 {@code $secretRef} → 拒绝；</li>
 *   <li>其他类型（数字/数组/任意对象）→ 拒绝，不自动转字符串。</li>
 * </ul>
 * 不修改原 String/Map；不缓存解析结果；不自动写入 ManagedSecretStore。
 */
public class SecretConfigValueResolver {

    private final SecretReferenceResolver referenceResolver;

    public SecretConfigValueResolver(SecretReferenceResolver referenceResolver) {
        this.referenceResolver = referenceResolver;
    }

    /**
     * 解析一个已确认 sensitive 的配置值。
     *
     * @throws SecretResolutionException 结构非法/引用畸形/解析失败（fail closed）
     */
    public Optional<ResolvedSecret> resolveSensitiveValue(Object configuredValue) {
        // A. null → 未配置
        if (configuredValue == null) {
            return Optional.empty();
        }
        // B/C. String：空白 → 未配置；非空 → 明文持久化违规，fail closed。
        if (configuredValue instanceof String s) {
            if (s.isBlank()) {
                return Optional.empty();
            }
            throw new SecretResolutionException("敏感配置值必须使用 secretRef 引用");
        }
        // D/F. Map：只接受恰好含 $secretRef 的合法引用（不递归搜索）
        if (configuredValue instanceof Map<?, ?> m) {
            if (!m.containsKey(SecretRef.REF_KEY)) {
                throw new SecretResolutionException("敏感配置值结构非法");
            }
            SecretRef ref;
            try {
                ref = SecretRef.fromMap(m);
            } catch (IllegalArgumentException e) {
                // 畸形引用/额外字段：fail closed，不回退为 Map 或 toString()
                throw new SecretResolutionException("敏感配置值引用结构非法", e);
            }
            return Optional.of(referenceResolver.resolve(ref));
        }
        // E. 其他类型明确拒绝
        throw new SecretResolutionException("敏感配置值类型非法");
    }
}
