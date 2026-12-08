package com.unifiedmedia.cms.security.store;

/**
 * 托管密钥库损坏或不可用（SEC-01B.2）— 密文篡改/数据损坏/主密钥不匹配等导致
 * 托管密钥库整体不可用。消息固定，不包含密文/nonce/AAD/ID/底层异常原文。
 */
public class ManagedSecretStoreException extends RuntimeException {
    public ManagedSecretStoreException(String message) {
        super(message);
    }

    public ManagedSecretStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}