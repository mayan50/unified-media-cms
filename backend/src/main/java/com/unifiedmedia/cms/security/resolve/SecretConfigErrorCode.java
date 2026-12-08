package com.unifiedmedia.cms.security.resolve;

/**
 * 敏感配置写入/校验失败的类型化错误码（SEC-01C.4A.1）。
 * <p>
 * 写入边界和启动只读校验均依据本错误码，而不是解析异常 message 文案。
 */
public enum SecretConfigErrorCode {
    /** 主密钥未配置或不可用（底层 cause 为 MasterKeyUnavailableException）。 */
    MASTER_KEY_UNAVAILABLE,
    /** Graph 包含未注册节点。 */
    UNKNOWN_NODE,
    /** Graph 结构非法（重复 ID、键类型、嵌套超限、循环引用等）。 */
    INVALID_GRAPH,
    /** 敏感值类型非法（脱敏占位符、数字/数组/任意对象、超长明文）。 */
    INVALID_SECRET_VALUE,
    /** KEEP/REPLACE/CLEAR 更新结构或动作组合非法。 */
    INVALID_SECRET_UPDATE,
    /** secretRef 结构非法：畸形/额外字段/未支持 scheme/非法 env 名/非规范 UUID。 */
    INVALID_SECRET_REFERENCE,
    /** 引用的 managed secret 记录不存在。 */
    MISSING_MANAGED_SECRET,
    /** 敏感配置值超过大小上限。 */
    VALUE_TOO_LARGE,
    /** 数据库持久化失败。 */
    PERSISTENCE_FAILURE,
    /** 未预期的其他失败。 */
    UNEXPECTED_FAILURE
}
