package com.unifiedmedia.cms.security.store;

/**
 * 托管密钥不存在（SEC-01B.2）— resolve/replace 目标 ID 不存在时抛出。
 * 消息固定，不包含 UUID 或数据库内容。
 */
public class ManagedSecretNotFoundException extends RuntimeException {
    public ManagedSecretNotFoundException() {
        super("托管密钥不存在");
    }
}