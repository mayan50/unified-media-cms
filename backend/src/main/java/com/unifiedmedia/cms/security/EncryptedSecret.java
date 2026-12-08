package com.unifiedmedia.cms.security;

import java.util.Arrays;

/**
 * AES-GCM 加密结果模型（SEC-01B.1）。
 * <p>
 * 字段：
 * <ul>
 *   <li>{@code algorithm} — 当前固定 {@code "AES-256-GCM"}；</li>
 *   <li>{@code keyVersion} — 当前固定正整数 {@code 1}（保留字段，为未来密钥轮换留边界；
 *       本阶段不实现自动轮换）；</li>
 *   <li>{@code nonce} — 12 字节随机值（构造/访问均防御性复制）；</li>
 *   <li>{@code ciphertext} — 含 128-bit GCM authentication tag（构造/访问均防御性复制）。</li>
 * </ul>
 * <p>不保存明文。{@code toString()} 不输出 nonce/ciphertext/任何明文。
 * 校验失败抛 {@link IllegalArgumentException}。</p>
 */
public final class EncryptedSecret {

    /** 当前支持的算法标识。 */
    public static final String ALGORITHM_AES_256_GCM = "AES-256-GCM";
    /** GCM 标准 nonce 长度（字节）。 */
    public static final int NONCE_BYTES = 12;
    /** GCM authentication tag 长度（字节，128-bit）。 */
    public static final int MIN_CIPHERTEXT_BYTES = 16;
    /** 当前密钥版本。 */
    public static final int CURRENT_KEY_VERSION = 1;

    private final String algorithm;
    private final int keyVersion;
    private final byte[] nonce;
    private final byte[] ciphertext;

    public EncryptedSecret(String algorithm, int keyVersion, byte[] nonce, byte[] ciphertext) {
        if (!ALGORITHM_AES_256_GCM.equals(algorithm)) {
            throw new IllegalArgumentException("不支持的加密算法标识");
        }
        if (keyVersion <= 0) {
            throw new IllegalArgumentException("keyVersion 必须为正整数");
        }
        if (nonce == null || nonce.length != NONCE_BYTES) {
            throw new IllegalArgumentException("nonce 必须严格为 12 字节");
        }
        if (ciphertext == null || ciphertext.length < MIN_CIPHERTEXT_BYTES) {
            throw new IllegalArgumentException("ciphertext 为空或短于 GCM tag 长度");
        }
        this.algorithm = algorithm;
        this.keyVersion = keyVersion;
        this.nonce = Arrays.copyOf(nonce, nonce.length);
        this.ciphertext = Arrays.copyOf(ciphertext, ciphertext.length);
    }

    public String getAlgorithm() {
        return algorithm;
    }

    public int getKeyVersion() {
        return keyVersion;
    }

    /** 防御性复制：调用方修改返回数组不影响内部状态。 */
    public byte[] getNonce() {
        return Arrays.copyOf(nonce, nonce.length);
    }

    /** 防御性复制：调用方修改返回数组不影响内部状态。 */
    public byte[] getCiphertext() {
        return Arrays.copyOf(ciphertext, ciphertext.length);
    }

    /** 不输出 nonce/ciphertext/明文。 */
    @Override
    public String toString() {
        return "EncryptedSecret{algorithm=" + algorithm + ", keyVersion=" + keyVersion
                + ", nonce=***, ciphertext=***}";
    }

    /** 基于内容比较（内部数组快照），不受外部可变数组影响。 */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EncryptedSecret that)) return false;
        return keyVersion == that.keyVersion
                && algorithm.equals(that.algorithm)
                && Arrays.equals(nonce, that.nonce)
                && Arrays.equals(ciphertext, that.ciphertext);
    }

    @Override
    public int hashCode() {
        int result = algorithm.hashCode();
        result = 31 * result + keyVersion;
        result = 31 * result + Arrays.hashCode(nonce);
        result = 31 * result + Arrays.hashCode(ciphertext);
        return result;
    }
}