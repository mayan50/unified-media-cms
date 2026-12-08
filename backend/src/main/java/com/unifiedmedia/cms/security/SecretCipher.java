package com.unifiedmedia.cms.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * AES-256-GCM 加密原语（SEC-01B.1）— 不依赖数据库的独立加密组件。
 * <p>
 * 算法严格为 {@code AES/GCM/NoPadding}、256-bit key、每次加密重新生成 12 字节随机 nonce
 * （{@link SecureRandom}）、128-bit authentication tag。不使用 ECB/固定 IV/CBC/XOR/Base64 冒充，
 * 不静默降级算法，不新增第三方加密依赖。
 * <p>
 * AAD 绑定：加密与解密必须使用完全相同的调用方 AAD（后续用于把密文绑定到
 * {@code managed-secret:<uuid>:v<keyVersion>} 形式的托管密钥 ID）；AAD 必填非空，
 * 不匹配时解密失败并统一转为 {@link SecretDecryptionException}。
 * <p>
 * 输入规则：优先 byte[]；空明文拒绝；明文大小上限 {@link #MAX_PLAINTEXT_BYTES}（64 KiB）。
 * 不修改调用方传入的明文数组；内部临时明文字节在 finally 中尽力清零（best effort——
 * Java 内存中的密钥/明文无法保证绝对擦除）。
 * <p><b>解密结果由调用方负责清零</b>（见 {@link #decrypt(EncryptedSecret, byte[])} Javadoc）。
 * <p>所有异常消息不包含明文/密文/nonce/AAD/key/底层异常原文。
 */
public final class SecretCipher {

    /** JCE 标准算法名。 */
    static final String JCE_TRANSFORMATION = "AES/GCM/NoPadding";
    /** GCM tag 长度（bit）。 */
    static final int GCM_TAG_BITS = 128;
    /** 明文大小上限：64 KiB（防止配置接口将超大数据误当密钥）。 */
    public static final int MAX_PLAINTEXT_BYTES = 64 * 1024;
    /** AAD 最小长度：非空。 */
    static final int MIN_AAD_BYTES = 1;

    private final SecretMasterKeyProvider masterKeyProvider;
    private final SecureRandom secureRandom;

    public SecretCipher(SecretMasterKeyProvider masterKeyProvider) {
        this(masterKeyProvider, new SecureRandom());
    }

    /** 测试可注入 SecureRandom（生产默认强随机源）。 */
    SecretCipher(SecretMasterKeyProvider masterKeyProvider, SecureRandom secureRandom) {
        this.masterKeyProvider = masterKeyProvider;
        this.secureRandom = secureRandom;
    }

    /**
     * 加密明文。
     *
     * @param plaintext 明文字节（不得为空、不超过 {@link #MAX_PLAINTEXT_BYTES}；本方法不修改该数组）
     * @param aad       附加认证数据（必填非空；加密与解密必须一致）
     * @return 加密结果（nonce/ciphertext 已防御性复制）
     * @throws SecretEncryptionException 主密钥不可用或加密过程失败
     */
    public EncryptedSecret encrypt(byte[] plaintext, byte[] aad) {
        validatePlaintext(plaintext);
        validateAad(aad);
        javax.crypto.SecretKey key = requireKeyForEncrypt();

        byte[] nonce = new byte[EncryptedSecret.NONCE_BYTES];
        secureRandom.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(JCE_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(aad.clone());
            byte[] ciphertext = cipher.doFinal(plaintext);
            return new EncryptedSecret(EncryptedSecret.ALGORITHM_AES_256_GCM,
                    EncryptedSecret.CURRENT_KEY_VERSION, nonce, ciphertext);
        } catch (GeneralSecurityException e) {
            throw new SecretEncryptionException("加密失败", e);
        } finally {
            // nonce 是本方法内部临时数组，尽力清零（best effort）
            Arrays.fill(nonce, (byte) 0);
        }
    }

    /**
     * 解密密文。
     *
     * @param encrypted 加密结果
     * @param aad       附加认证数据（必须与加密时完全一致；不匹配则认证失败）
     * @return 明文字节。<b>调用方负责用完后清零</b>（Java 无法保证自动擦除，best effort）
     * @throws SecretDecryptionException 主密钥不可用/AAD 不匹配/密文篡改/密钥不匹配/
     *                                   密钥版本不支持/输入结构非法
     */
    public byte[] decrypt(EncryptedSecret encrypted, byte[] aad) {
        if (encrypted == null) {
            throw new SecretDecryptionException("解密输入结构非法");
        }
        validateAadForDecrypt(aad);
        // keyVersion 边界（SEC-01B.1A）：当前只有 version 1 一把主密钥。
        // 非当前版本的密文绝不静默交给 version 1 key 解密——在调用 JCE 之前 fail closed。
        if (encrypted.getKeyVersion() != EncryptedSecret.CURRENT_KEY_VERSION) {
            throw new SecretDecryptionException("不支持的密钥版本");
        }
        javax.crypto.SecretKey key = requireKeyForDecrypt();
        try {
            Cipher cipher = Cipher.getInstance(JCE_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(GCM_TAG_BITS, encrypted.getNonce()));
            cipher.updateAAD(aad.clone());
            return cipher.doFinal(encrypted.getCiphertext());
        } catch (GeneralSecurityException e) {
            // 统一安全消息：不区分 AAD 不匹配/篡改/密钥不匹配细节，不拼底层异常原文
            throw new SecretDecryptionException("解密或认证失败");
        }
    }

    /** 加密路径取主密钥：不可用时抛 SecretEncryptionException。 */
    private javax.crypto.SecretKey requireKeyForEncrypt() {
        try {
            return masterKeyProvider.requireKey();
        } catch (MasterKeyUnavailableException e) {
            throw new SecretEncryptionException(e.getMessage(), e);
        }
    }

    /** 解密路径取主密钥：不可用时抛 SecretDecryptionException（SEC-01B.1A 语义修正）。 */
    private javax.crypto.SecretKey requireKeyForDecrypt() {
        try {
            return masterKeyProvider.requireKey();
        } catch (MasterKeyUnavailableException e) {
            throw new SecretDecryptionException(e.getMessage(), e);
        }
    }

    private void validatePlaintext(byte[] plaintext) {
        if (plaintext == null || plaintext.length == 0) {
            throw new SecretEncryptionException("明文不能为空");
        }
        if (plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new SecretEncryptionException("明文超过大小上限 " + MAX_PLAINTEXT_BYTES + " 字节");
        }
    }

    /** 加密路径 AAD 校验。 */
    private void validateAad(byte[] aad) {
        if (aad == null || aad.length < MIN_AAD_BYTES) {
            throw new SecretEncryptionException("AAD 必填且不能为空");
        }
    }

    /** 解密路径 AAD 校验：抛解密异常（SEC-01B.1A 语义修正）。 */
    private void validateAadForDecrypt(byte[] aad) {
        if (aad == null || aad.length < MIN_AAD_BYTES) {
            throw new SecretDecryptionException("AAD 必填且不能为空");
        }
    }
}