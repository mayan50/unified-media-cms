package com.unifiedmedia.cms.security.resolve;

/**
 * 密钥引用解析失败（SEC-01B.3）— 引用目标不存在/解析失败/scheme 不支持/结构非法时
 * 统一 fail closed。消息固定，不含明文/变量名/UUID/完整引用/密文/底层异常原文。
 */
public class SecretResolutionException extends RuntimeException {
    public SecretResolutionException(String message) {
        super(message);
    }

    public SecretResolutionException(String message, Throwable cause) {
        super(message, cause);
    }
}