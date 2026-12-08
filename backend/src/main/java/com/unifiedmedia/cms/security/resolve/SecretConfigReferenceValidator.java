package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * 共享只读引用验证器（SEC-01C.4A.1）— 写入保护（SecretConfigWriteService）与
 * 凭据持久化只读审计共同调用的唯一判定来源。
 * <p>
 * 职责：
 * <ul>
 *   <li>解析精确 {@code $secretRef} 结构（SecretRef.fromMap）；</li>
 *   <li>provider allowlist：仅规范小写 {@code env} / {@code managed}；</li>
 *   <li>env 名称规则（[A-Za-z_][A-Za-z0-9_]{0,127}，完整匹配、大小写精确）；</li>
 *   <li>managed UUID 规范化（fromString 后必须等于 toString()）；</li>
 *   <li>调用 {@link ManagedSecretStore#exists} 验证记录存在。</li>
 * </ul>
 * 不调用 create/replace/resolve；不解密密钥；不记录引用内容；
 * 异常消息固定且不含输入值。
 */
@Component
public class SecretConfigReferenceValidator {

    private final ManagedSecretStore managedSecretStore;

    public SecretConfigReferenceValidator(ManagedSecretStore managedSecretStore) {
        this.managedSecretStore = managedSecretStore;
    }

    /** 验证结果：合法且存在 → 规范化引用副本；非法 → 抛带错误码的异常。 */
    public SecretRef validate(Map<?, ?> referenceMap) {
        SecretRef ref;
        try {
            ref = SecretRef.fromMap(referenceMap);
        } catch (IllegalArgumentException e) {
            throw new SecretConfigWriteException("敏感配置引用结构非法",
                    SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
        }

        String scheme = ref.getScheme();
        if ("env".equals(scheme)) {
            if (!EnvironmentSecretLookup.isValidName(ref.getReference())) {
                throw new SecretConfigWriteException("环境变量密钥引用非法",
                        SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
            }
            return ref;
        }

        if ("managed".equals(scheme)) {
            UUID id = canonicalManagedId(ref.getReference());
            if (id == null) {
                throw new SecretConfigWriteException("托管密钥引用格式非法",
                        SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
            }
            final boolean exists;
            try {
                exists = managedSecretStore.exists(id);
            } catch (ManagedSecretStoreException e) {
                throw new SecretConfigWriteException("托管密钥引用校验失败",
                        SecretConfigErrorCode.PERSISTENCE_FAILURE, e);
            }
            if (!exists) {
                throw new SecretConfigWriteException("引用的托管密钥不存在",
                        SecretConfigErrorCode.MISSING_MANAGED_SECRET);
            }
            return ref;
        }

        // SecretRef 语法层允许扩展；运行时/写入/审计均只允许已实现 provider
        throw new SecretConfigWriteException("不支持的密钥引用 scheme",
                SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
    }

    /** 不抛带原始输入的 UUID 解析（canonical lowercase 校验）。 */
    private UUID canonicalManagedId(String reference) {
        if (reference == null) return null;
        try {
            UUID id = UUID.fromString(reference);
            return id.toString().equals(reference) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
