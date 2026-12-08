package com.unifiedmedia.cms.pipeline.run;

import java.util.UUID;

/**
 * 取消 Run 错误响应（DEV-06B.2）— 稳定错误 DTO。
 * <p>
 * 错误码固定三种：{@code RUN_NOT_FOUND}（404）、{@code RUN_NOT_CANCELLABLE}（409）、
 * {@code INVALID_CANCEL_REQUEST}（400）。不暴露 Java 类名、堆栈或数据库异常。
 */
public record CancelRunErrorResponse(String code, String message, UUID runId) {

    public static final String CODE_RUN_NOT_FOUND = "RUN_NOT_FOUND";
    public static final String CODE_RUN_NOT_CANCELLABLE = "RUN_NOT_CANCELLABLE";
    public static final String CODE_INVALID_CANCEL_REQUEST = "INVALID_CANCEL_REQUEST";

    public static CancelRunErrorResponse of(String code, String message, UUID runId) {
        return new CancelRunErrorResponse(code, message, runId);
    }
}
