package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.store.ManagedSecretNotFoundException;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 密钥引用解析器（SEC-01B.3）— 运行时 provider allowlist 层。
 * <p>
 * {@code SecretRef} 语法层允许未来扩展 scheme，但本 Resolver 只接受当前两个：
 * {@code env} 与 {@code managed}（规范小写；{@code ENV}/{@code MANAGED} 拒绝）。
 * 任何失败均 fail closed，不回退为原始引用字符串；不缓存解析结果；
 * 不把解析结果写回 SecretRef 或配置 Map。
 * <p>异常消息固定，不含 ref/UUID/变量名/完整 scheme:reference/密文/底层 message。</p>
 */
public class DefaultSecretReferenceResolver implements SecretReferenceResolver {

    /** 运行时 provider allowlist（规范小写）。 */
    static final Set<String> SUPPORTED_SCHEMES = Set.of("env", "managed");

    private final EnvironmentSecretLookup envLookup;
    private final ManagedSecretStore managedSecretStore;

    public DefaultSecretReferenceResolver(EnvironmentSecretLookup envLookup,
                                          ManagedSecretStore managedSecretStore) {
        this.envLookup = envLookup;
        this.managedSecretStore = managedSecretStore;
    }
    @Override
    public ResolvedSecret resolve(SecretRef ref) {
        if (ref == null) {
            throw new SecretResolutionException("密钥引用不能为空");
        }
        String scheme = ref.getScheme().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_SCHEMES.contains(scheme)) {
            throw new SecretResolutionException("不支持的密钥引用 scheme");
        }
        if (!scheme.equals(ref.getScheme())) {
            // 规范小写语义：非小写 scheme（如 ENV）拒绝，避免不同模块行为不一致
            throw new SecretResolutionException("不支持的密钥引用 scheme");
        }
        if (scheme.equals("env")) {
            return resolveEnv(ref.getReference());
        }
        return resolveManaged(ref.getReference());
    }

    // ==================== env ====================

    private ResolvedSecret resolveEnv(String reference) {
        if (!EnvironmentSecretLookup.isValidName(reference)) {
            throw new SecretResolutionException("环境变量引用名称非法");
        }
        String value = envLookup.find(reference)
                .orElseThrow(() -> new SecretResolutionException("环境变量密钥不存在或为空"));
        byte[] temp = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            // 转移进 ResolvedSecret（内部复制），原临时数组 finally 清零。
            // 如实声明：环境变量原始 String 无法从 JVM/OS 环境擦除（进程级只读副本）。
            try {
                return ResolvedSecret.of(temp, ResolvedSecret.Source.ENV);
            } catch (IllegalArgumentException e) {
                throw new SecretResolutionException("环境变量密钥值非法");
            }
        } finally {
            Arrays.fill(temp, (byte) 0);
        }
    }

    // ==================== managed ====================

    private ResolvedSecret resolveManaged(String reference) {
        // 只接受 canonical lowercase UUID：fromString 后必须与 toString() 一致
        // （拒绝缩写、大写、首尾空格、额外路径/查询参数/第二个冒号）
        UUID id;
        try {
            id = UUID.fromString(reference);
        } catch (IllegalArgumentException e) {
            // UUID.fromString 的异常消息通常包含原始输入，不能把它保留为 cause。
            throw new SecretResolutionException("托管密钥引用格式非法");
        }
        if (!id.toString().equals(reference)) {
            throw new SecretResolutionException("托管密钥引用格式非法");
        }
        // 直接 resolve（不做 exists 预检查，避免 TOCTOU）；领域异常统一收敛
        byte[] plaintext = null;
        try {
            plaintext = managedSecretStore.resolve(id);
        } catch (ManagedSecretNotFoundException e) {
            throw new SecretResolutionException("引用的托管密钥不存在", e);
        } catch (ManagedSecretStoreException e) {
            throw new SecretResolutionException("托管密钥解析失败", e);
        }
        try {
            // Store 返回数组安全转移进 ResolvedSecret（内部复制），原数组 finally 清零
            try {
                return ResolvedSecret.of(plaintext, ResolvedSecret.Source.MANAGED);
            } catch (IllegalArgumentException e) {
                throw new SecretResolutionException("托管密钥值非法");
            }
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }
}
