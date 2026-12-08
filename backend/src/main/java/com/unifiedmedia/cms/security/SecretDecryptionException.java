package com.unifiedmedia.cms.security;

/**
 * 解密或认证失败（SEC-01B.1）— 密文篡改、AAD 不匹配、密钥不匹配、nonce 非法等，
 * 统一转换为安全的领域异常。消息不包含明文/密文/nonce/AAD/key，也不拼接底层异常原文。
 */
public class SecretDecryptionException extends RuntimeException {
    public SecretDecryptionException(String message) {
        super(message);
    }

    public SecretDecryptionException(String message, Throwable cause) {
        super(message, cause);
    }
}