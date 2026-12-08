package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretDecryptionException;
import com.unifiedmedia.cms.security.SecretEncryptionException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.UUID;

/**
 * {@link ManagedSecretStore} 默认实现（SEC-01B.2）。
 * <p>
 * 安全边界：对外只暴露明文进/明文出与引用语义；不暴露 JPA Entity、SQL、密文、nonce、
 * 完整 AAD 或底层异常原文。异常消息固定，不在 catch 中拼接任何敏感值。
 * 不日志记录 plaintext/ciphertext/nonce；不缓存解密结果。
 */
@Service
public class DbManagedSecretStore implements ManagedSecretStore {

    private final ManagedSecretRepository repository;
    private final SecretCipher cipher;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private CredentialVaultState vaultState;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.unifiedmedia.cms.security.SecretMasterKeyProvider masterKeyProvider;

    private void requireWritable() {
        if(vaultState!=null)vaultState.requireWritable();
        if(masterKeyProvider instanceof com.unifiedmedia.cms.security.FileSecretMasterKeyProvider file && !file.filePresent())
            throw new ManagedSecretStoreException("主密钥文件缺失，凭据未保存；请恢复原文件并重启服务");
    }

    public DbManagedSecretStore(ManagedSecretRepository repository, SecretCipher cipher) {
        this.repository = repository;
        this.cipher = cipher;
    }

    // ==================== create ====================

    /**
     * 单事务：生成 UUID → AAD → 加密 → 落库 → 返回引用。
     * 数据库保存失败时抛异常，绝不返回不存在的引用。
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public SecretRef create(byte[] plaintext) {
        requireWritable();
        validatePlaintext(plaintext);
        // 1. 先生成 UUID（AAD 绑定 ID，不能等 @PrePersist）
        UUID id = UUID.randomUUID();
        // 2. ID + version 1 生成 AAD（唯一来源）
        byte[] aad = ManagedSecretAad.forRecord(id, EncryptedSecret.CURRENT_KEY_VERSION);
        try {
            // 3. 加密（复用 SecretCipher；明文校验也在 cipher 内）
            EncryptedSecret encrypted = cipher.encrypt(plaintext, aad);
            // 4. 落库（saveAndFlush：约束/持久化错误在本事务边界内可观察；
            //    DataAccessException 统一转换为固定消息的 Store 异常）
            repository.saveAndFlush(new ManagedSecret(id, encrypted));
            // 5. 返回 managed: 结构化引用（保存失败时不会走到这里）
            return SecretRef.parse(ManagedSecretAad.refValue(id));
        } catch (DataAccessException e) {
            // 不拼 SQL/实体/UUID/密文/底层 message；事务随异常回滚
            throw new ManagedSecretStoreException("托管密钥创建失败", e);
        } catch (SecretEncryptionException | IllegalArgumentException e) {
            throw new ManagedSecretStoreException("托管密钥创建失败", e);
        } finally {
            Arrays.fill(aad, (byte) 0);
        }
    }

    // ==================== resolve ====================

    /**
     * 读取 → 重建 EncryptedSecret（结构校验）→ 同一 AAD 规则解密 → 返回新数组。
     * 返回的明文由调用方负责清零；本方法不缓存解密结果。
     */
    @Override
    @Transactional(readOnly = true)
    public byte[] resolve(UUID id) {
        if (id == null) {
            throw new ManagedSecretStoreException("托管密钥解析需要非空 ID");
        }
        ManagedSecret entity;
        try {
            entity = repository.findById(id)
                    .orElseThrow(ManagedSecretNotFoundException::new);
        } catch (ManagedSecretNotFoundException e) {
            throw e;
        } catch (DataAccessException e) {
            throw new ManagedSecretStoreException("托管密钥读取失败", e);
        }
        return decryptEntity(entity);
    }

    // ==================== replace ====================

    /**
     * 单事务：悲观写锁加载 → 同 ID 重新加密（新 nonce）→ 覆盖密文材料 →
     * rowVersion 递增（@Version）。旧引用继续有效；并发替换由行锁 + @Version 防丢失更新；
     * 事务保证不留部分字段更新。
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void replace(UUID id, byte[] plaintext) {
        requireWritable();
        validatePlaintext(plaintext);
        if (id == null) {
            throw new ManagedSecretStoreException("托管密钥替换需要非空 ID");
        }
        ManagedSecret entity;
        try {
            entity = repository.findByIdForUpdate(id)
                    .orElseThrow(ManagedSecretNotFoundException::new);
        } catch (ManagedSecretNotFoundException e) {
            throw e;
        } catch (DataAccessException e) {
            throw new ManagedSecretStoreException("托管密钥替换失败", e);
        }
        byte[] aad = ManagedSecretAad.forRecord(entity.getId(), EncryptedSecret.CURRENT_KEY_VERSION);
        try {
            // 使用当前写入版本 1 重新加密，新 nonce 由 cipher 生成
            EncryptedSecret encrypted = cipher.encrypt(plaintext, aad);
            entity.applyReplacement(encrypted);
            // saveAndFlush：持久化错误在事务边界内可观察，绝不误报成功
            repository.saveAndFlush(entity);
        } catch (DataAccessException e) {
            // 不拼 SQL/实体/UUID/密文/底层 message；事务随异常回滚，不留部分更新
            throw new ManagedSecretStoreException("托管密钥替换失败", e);
        } catch (SecretEncryptionException | IllegalArgumentException e) {
            throw new ManagedSecretStoreException("托管密钥替换失败", e);
        } finally {
            Arrays.fill(aad, (byte) 0);
        }
    }

    // ==================== exists ====================

    @Override
    @Transactional(readOnly = true)
    public boolean exists(UUID id) {
        if (id == null) return false;
        try {
            return repository.existsById(id);
        } catch (DataAccessException e) {
            throw new ManagedSecretStoreException("托管密钥存在性检查失败", e);
        }
    }

    // ==================== 内部 ====================

    private byte[] decryptEntity(ManagedSecret entity) {
        if (entity == null || entity.getId() == null || entity.getKeyVersion() == null) {
            throw new ManagedSecretStoreException("托管密钥数据结构非法");
        }
        // 重建 EncryptedSecret：复用其校验拒绝畸形结构（非法算法/版本/长度）
        EncryptedSecret encrypted;
        try {
            encrypted = entity.toEncryptedSecret();
        } catch (IllegalArgumentException e) {
            throw new ManagedSecretStoreException("托管密钥数据结构非法");
        }
        byte[] aad;
        try {
            aad = ManagedSecretAad.forRecord(entity.getId(), entity.getKeyVersion());
        } catch (IllegalArgumentException e) {
            throw new ManagedSecretStoreException("托管密钥数据结构非法");
        }
        try {
            // 同一 AAD 规则解密；篡改/AAD 不匹配/错误 key 统一 fail closed
            return cipher.decrypt(encrypted, aad);
        } catch (SecretDecryptionException e) {
            throw new ManagedSecretStoreException("托管密钥解密或认证失败", e);
        } finally {
            Arrays.fill(aad, (byte) 0);
        }
    }

    private void validatePlaintext(byte[] plaintext) {
        if (plaintext == null || plaintext.length == 0) {
            throw new IllegalArgumentException("托管密钥明文不能为空");
        }
        if (plaintext.length > SecretCipher.MAX_PLAINTEXT_BYTES) {
            throw new IllegalArgumentException("托管密钥明文超过大小上限");
        }
    }
}
