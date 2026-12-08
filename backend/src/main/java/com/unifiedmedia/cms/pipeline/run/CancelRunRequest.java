package com.unifiedmedia.cms.pipeline.run;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * POST /api/pipeline/runs/{runId}/cancel 请求体（DEV-06B.2）。
 * <p>
 * 允许省略整个请求体、传空对象或 {@code reason=null/空白} ——
 * 三种情况均由领域服务回退默认原因「用户请求取消」。
 * reason 最大长度 500 字符，超长由 Controller 返回 400（不进入领域服务）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CancelRunRequest(String reason) {
}
