package com.unifiedmedia.cms.security;

/**
 * 加密失败（SEC-01B.1）— AES-GCM 加密过程异常。
 * 消息不包含明文/密文/nonce/AAD/key。
 */
public class SecretEncryptionException extends RuntimeException {
    public SecretEncryptionException(String message) {
        super(message);
    }

    public SecretEncryptionException(String message, Throwable cause) {
        super(message, cause);
    }
}