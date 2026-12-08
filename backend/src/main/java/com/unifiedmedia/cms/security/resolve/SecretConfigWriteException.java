package com.unifiedmedia.cms.security.resolve;

import java.util.Objects;

/**
 * 敏感配置值无法安全转换为持久化引用。
 * <p>
 * 消息固定，不包含明文、环境变量名、UUID、完整引用或底层持久化信息。
 * 携带类型化 {@link SecretConfigErrorCode}（SEC-01C.4A.1）：失败分类必须读取
 * 错误码，禁止按 message 文案判断。
 */
public class SecretConfigWriteException extends RuntimeException {

    private final SecretConfigErrorCode errorCode;

    /** 兼容旧构造器：错误码未知（UNEXPECTED_FAILURE）。新代码应使用带错误码的构造器。 */
    public SecretConfigWriteException(String message) {
        this(message, SecretConfigErrorCode.UNEXPECTED_FAILURE, null);
    }

    /** 兼容旧构造器：错误码未知（UNEXPECTED_FAILURE）。 */
    public SecretConfigWriteException(String message, Throwable cause) {
        this(message, SecretConfigErrorCode.UNEXPECTED_FAILURE, cause);
    }

    public SecretConfigWriteException(String message, SecretConfigErrorCode errorCode) {
        this(message, Objects.requireNonNull(errorCode, "errorCode"), null);
    }

    public SecretConfigWriteException(String message, SecretConfigErrorCode errorCode, Throwable cause) {
        super(message, cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    /** 类型化错误码（Coordinator 据此分类，不读 message）。 */
    public SecretConfigErrorCode getErrorCode() {
        return errorCode;
    }
}