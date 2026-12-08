package com.unifiedmedia.cms.security;

/**
 * 主密钥未配置（SEC-01B.1）— 需要主密钥的能力在 disabled 状态被调用时抛出。
 * 消息固定且可诊断，不包含 key 或原始配置值。
 */
public class MasterKeyUnavailableException extends RuntimeException {
    public MasterKeyUnavailableException(String message) {
        super(message);
    }
}