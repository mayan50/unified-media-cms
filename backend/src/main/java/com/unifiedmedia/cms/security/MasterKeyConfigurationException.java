package com.unifiedmedia.cms.security;

/**
 * 主密钥配置非法（SEC-01B.1）— 配置了主密钥但 Base64 非法或解码长度不是 32 字节时，
 * 构造阶段直接失败（fail closed）。错误消息只说明格式要求，不包含原始配置值。
 */
public class MasterKeyConfigurationException extends RuntimeException {
    public MasterKeyConfigurationException(String message) {
        super(message);
    }
}