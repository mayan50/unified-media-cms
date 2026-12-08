package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.MasterKeyUnavailableException;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 将一个已经由 schema 判定为 sensitive 的配置值转换成可持久化形态。
 * <p>输出只可能是 {@code null} 或精确的 {@code {$secretRef: ...}} 副本，绝不返回明文。
 * 本服务不判断字段是否敏感、不遍历 Graph，也不修改输入对象。</p>
 * <p>引用校验统一委托 {@link SecretConfigReferenceValidator}（与只读审计共享同一套规则，
 * SEC-01C.4A.1）。所有异常携带类型化 {@link SecretConfigErrorCode}，禁止按 message 分类。</p>
 * <p>事务使用默认 REQUIRED 传播；后续由 Template/Job 外层事务调用时，托管密钥创建与
 * 业务配置保存会处于同一事务。不得改为 REQUIRES_NEW。</p>
 */
@Service
public class SecretConfigWriteService {

    private final ManagedSecretStore managedSecretStore;
    private final SecretConfigReferenceValidator referenceValidator;

    public SecretConfigWriteService(ManagedSecretStore managedSecretStore,
                                    SecretConfigReferenceValidator referenceValidator) {
        this.managedSecretStore = managedSecretStore;
        this.referenceValidator = referenceValidator;
    }

    /**
     * 保护单个敏感配置值。
     *
     * @return {@code null}（未配置）或新的 secretRef Map
     */
    @Transactional
    public Map<String, Object> protectForPersistence(Object incomingValue) {
        if (incomingValue == null) return null;

        if (incomingValue instanceof String plaintext) {
            if (plaintext.isBlank()) return null;
            if (SensitiveConfigSanitizer.MASK.equals(plaintext)) {
                throw new SecretConfigWriteException("不能把脱敏占位符保存为密钥",
                        SecretConfigErrorCode.INVALID_SECRET_VALUE);
            }
            return createManagedReference(plaintext);
        }

        if (incomingValue instanceof Map<?, ?> map) {
            return validateExistingReference(map);
        }

        throw new SecretConfigWriteException("敏感配置值类型非法",
                SecretConfigErrorCode.INVALID_SECRET_VALUE);
    }

    /**
     * SEC-02：应用显式 KEEP / REPLACE / CLEAR 更新。
     * KEEP 不解析、不替换、不创建；REPLACE 优先复用已有 managed UUID；
     * CLEAR 只移除业务配置引用，不删除 ManagedSecret 记录。
     */
    @Transactional
    public Map<String, Object> protectForUpdate(Object existingValue, SecretFieldUpdate update) {
        if (update == null || update.action() == null) {
            throw new SecretConfigWriteException("敏感配置更新动作不能为空",
                    SecretConfigErrorCode.INVALID_SECRET_UPDATE);
        }
        return switch (update.action()) {
            case KEEP -> keepExisting(existingValue, update.value());
            case CLEAR -> clearExisting(update.value());
            case REPLACE -> replaceExisting(existingValue, update.value());
        };
    }

    private Map<String, Object> keepExisting(Object existingValue, String incomingValue) {
        if (incomingValue != null) {
            throw new SecretConfigWriteException("KEEP 不能同时提交敏感值",
                    SecretConfigErrorCode.INVALID_SECRET_UPDATE);
        }
        if (existingValue == null) return null;
        if (existingValue instanceof String s) {
            if (s.isBlank()) return null;
            throw new SecretConfigWriteException("已保存的敏感配置不是安全引用",
                    SecretConfigErrorCode.INVALID_SECRET_VALUE);
        }
        if (existingValue instanceof Map<?, ?> map) {
            return validateExistingReference(map);
        }
        throw new SecretConfigWriteException("已保存的敏感配置类型非法",
                SecretConfigErrorCode.INVALID_SECRET_VALUE);
    }

    private Map<String, Object> clearExisting(String incomingValue) {
        if (incomingValue != null) {
            throw new SecretConfigWriteException("CLEAR 不能同时提交敏感值",
                    SecretConfigErrorCode.INVALID_SECRET_UPDATE);
        }
        return null;
    }

    private Map<String, Object> replaceExisting(Object existingValue, String plaintext) {
        validateReplacementValue(plaintext);
        if (existingValue == null || (existingValue instanceof String s && s.isBlank())) {
            return createManagedReference(plaintext);
        }
        if (existingValue instanceof String) {
            throw new SecretConfigWriteException("已保存的敏感配置不是安全引用",
                    SecretConfigErrorCode.INVALID_SECRET_VALUE);
        }
        if (!(existingValue instanceof Map<?, ?> map)) {
            throw new SecretConfigWriteException("已保存的敏感配置类型非法",
                    SecretConfigErrorCode.INVALID_SECRET_VALUE);
        }

        SecretRef existing;
        try {
            existing = SecretRef.fromMap(map);
        } catch (IllegalArgumentException e) {
            throw new SecretConfigWriteException("已保存的敏感配置引用结构非法",
                    SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
        }
        if ("env".equals(existing.getScheme())) {
            return createManagedReference(plaintext);
        }
        if (!"managed".equals(existing.getScheme())) {
            throw new SecretConfigWriteException("已保存的敏感配置引用 scheme 不受支持",
                    SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
        }

        UUID id = canonicalManagedId(existing.getReference());
        if (id == null) {
            throw new SecretConfigWriteException("已保存的托管密钥引用格式非法",
                    SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
        }
        replaceManaged(id, plaintext);
        return existing.toMap();
    }

    private void validateReplacementValue(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            throw new SecretConfigWriteException("REPLACE 必须提供非空敏感值",
                    SecretConfigErrorCode.INVALID_SECRET_UPDATE);
        }
        if (SensitiveConfigSanitizer.MASK.equals(plaintext)) {
            throw new SecretConfigWriteException("不能把脱敏占位符保存为密钥",
                    SecretConfigErrorCode.INVALID_SECRET_VALUE);
        }
    }

    private void replaceManaged(UUID id, String plaintext) {
        byte[] temporary = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            if (temporary.length > SecretCipher.MAX_PLAINTEXT_BYTES) {
                throw new SecretConfigWriteException("敏感配置值超过大小上限",
                        SecretConfigErrorCode.VALUE_TOO_LARGE);
            }
            try {
                managedSecretStore.replace(id, temporary);
            } catch (com.unifiedmedia.cms.security.store.ManagedSecretNotFoundException e) {
                throw new SecretConfigWriteException("引用的托管密钥不存在",
                        SecretConfigErrorCode.MISSING_MANAGED_SECRET, e);
            } catch (ManagedSecretStoreException | IllegalArgumentException e) {
                if (hasCauseOfType(e, MasterKeyUnavailableException.class)) {
                    throw new SecretConfigWriteException("敏感配置值保存失败：主密钥不可用",
                            SecretConfigErrorCode.MASTER_KEY_UNAVAILABLE, e);
                }
                throw new SecretConfigWriteException("敏感配置值保存失败",
                        SecretConfigErrorCode.PERSISTENCE_FAILURE, e);
            }
        } finally {
            Arrays.fill(temporary, (byte) 0);
        }
    }

    private Map<String, Object> createManagedReference(String plaintext) {
        byte[] temporary = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            if (temporary.length > SecretCipher.MAX_PLAINTEXT_BYTES) {
                throw new SecretConfigWriteException("敏感配置值超过大小上限",
                        SecretConfigErrorCode.VALUE_TOO_LARGE);
            }
            SecretRef created;
            try {
                created = managedSecretStore.create(temporary);
            } catch (ManagedSecretStoreException | IllegalArgumentException e) {
                // 主密钥缺失（cause chain 精确归类），其余为持久化失败
                if (hasCauseOfType(e, MasterKeyUnavailableException.class)) {
                    throw new SecretConfigWriteException("敏感配置值保存失败：主密钥不可用",
                            SecretConfigErrorCode.MASTER_KEY_UNAVAILABLE, e);
                }
                throw new SecretConfigWriteException("敏感配置值保存失败",
                        SecretConfigErrorCode.PERSISTENCE_FAILURE, e);
            }
            if (created == null || !"managed".equals(created.getScheme())
                    || canonicalManagedId(created.getReference()) == null) {
                throw new SecretConfigWriteException("密钥库返回了非法引用",
                        SecretConfigErrorCode.INVALID_SECRET_REFERENCE);
            }
            return created.toMap();
        } finally {
            Arrays.fill(temporary, (byte) 0);
        }
    }

    /** 引用校验：统一走共享验证器（provider allowlist / env 名称 / canonical UUID / exists）。 */
    private Map<String, Object> validateExistingReference(Map<?, ?> map) {
        SecretRef validated = referenceValidator.validate(map);
        return validated.toMap();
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

    private static boolean hasCauseOfType(Throwable t, Class<? extends Throwable> type) {
        while (t != null) {
            if (type.isInstance(t)) return true;
            t = t.getCause();
        }
        return false;
    }
}
