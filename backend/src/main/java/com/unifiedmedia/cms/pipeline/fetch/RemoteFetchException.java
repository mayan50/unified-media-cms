package com.unifiedmedia.cms.pipeline.fetch;

/**
 * 远程下载受控失败（REMOTE-01 第八节）— 稳定错误分类，绝不携带原始 URL、
 * query、userinfo、本机路径或底层异常 message/cause。
 * <p>
 * {@code toString()} 只输出错误码与脱敏 detail；分类供 Task/Run 错误字段与
 * 日志使用（PLUGIN-01C.3 脱敏契约的延伸）。
 */
public final class RemoteFetchException extends RuntimeException {

    public enum Code {
        /** URI 非法：相对地址、非 HTTP(S)、userinfo、控制字符、空主机等。 */
        INVALID_URI,
        /** 目标主机/IP 落入禁止范围（loopback/私网/link-local/保留段）且不在可信名单。 */
        FORBIDDEN_TARGET,
        /** DNS 解析失败或解析结果为空 —— fail closed。 */
        DNS_FAILURE,
        /** 重定向缺失/非法 Location、目标未通过策略。 */
        REDIRECT_REJECTED,
        /** 重定向跳数超过上限。 */
        TOO_MANY_REDIRECTS,
        /** Content-Length 或实际流超过大小上限。 */
        RESPONSE_TOO_LARGE,
        /** 连接或请求超时。 */
        TIMEOUT,
        /** 最终响应非 2xx。 */
        HTTP_STATUS,
        /** 其他下载失败（IO 等）。 */
        DOWNLOAD_FAILED
    }

    private final Code code;

    public RemoteFetchException(Code code, String safeDetail) {
        super(safeDetail);
        this.code = code;
    }

    public Code code() { return code; }

    /** 稳定错误码字符串（供 Task/Run 错误字段使用）。 */
    public String codeName() { return code.name(); }

    @Override
    public String toString() {
        return "RemoteFetchException{" + code.name() + ": " + getMessage() + "}";
    }

    /** 便捷工厂：URI 结构非法。 */
    public static RemoteFetchException invalidUri(String safeDetail) {
        return new RemoteFetchException(Code.INVALID_URI, safeDetail);
    }

    /** 便捷工厂：目标被禁止（detail 只含 scheme://host[:port] 形态）。 */
    public static RemoteFetchException forbiddenTarget(String safeDetail) {
        return new RemoteFetchException(Code.FORBIDDEN_TARGET, safeDetail);
    }
}
