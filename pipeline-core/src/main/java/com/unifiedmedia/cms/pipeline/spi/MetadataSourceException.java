package com.unifiedmedia.cms.pipeline.spi;

import java.time.Duration;

/** Provider request failures are not successful searches with zero candidates. */
public final class MetadataSourceException extends RuntimeException {
    public enum Reason { REQUEST_FAILED, TIMEOUT, INVALID_RESPONSE, AUTHENTICATION, ACCESS_DENIED, RATE_LIMITED, COOLDOWN, UPSTREAM_UNAVAILABLE, INTERRUPTED }
    private final Reason reason;
    private final Duration retryAfter;

    public MetadataSourceException(Reason reason) {
        this(reason, Duration.ZERO);
    }

    public MetadataSourceException(Reason reason, Duration retryAfter) {
        super(switch (java.util.Objects.requireNonNull(reason)) {
            case REQUEST_FAILED -> "元数据来源请求失败，请稍后重试或检查来源配置";
            case TIMEOUT -> "元数据来源请求超时，请稍后重试";
            case INVALID_RESPONSE -> "元数据来源响应不符合预期，请稍后重试或检查来源状态";
            case AUTHENTICATION -> "元数据来源要求认证，请检查来源凭据配置";
            case ACCESS_DENIED -> "元数据来源拒绝访问，可能受权限或风控限制，请检查来源配置后重试";
            case RATE_LIMITED -> "元数据来源请求过于频繁，请稍后重试";
            case COOLDOWN -> "来源网站限制了访问，已暂停向该网站发起新请求，请稍后再试";
            case UPSTREAM_UNAVAILABLE -> "元数据来源服务暂时不可用，请稍后重试";
            case INTERRUPTED -> "元数据来源请求已中断";
        });
        this.reason = reason;
        this.retryAfter = java.util.Objects.requireNonNull(retryAfter);
    }

    public Reason getReason() { return reason; }
    public Duration retryAfter() { return retryAfter; }

    public boolean retryable() {
        return reason != Reason.AUTHENTICATION && reason != Reason.ACCESS_DENIED && reason != Reason.COOLDOWN && reason != Reason.INTERRUPTED;
    }

    /** Classify only the HTTP status, never upstream response bodies or exception messages. */
    public static MetadataSourceException httpStatus(int status) {
        return new MetadataSourceException(switch(status) {
            case 401 -> Reason.AUTHENTICATION;
            case 403 -> Reason.ACCESS_DENIED;
            case 429 -> Reason.RATE_LIMITED;
            case 408,504 -> Reason.TIMEOUT;
            default -> status>=500 ? Reason.UPSTREAM_UNAVAILABLE : Reason.REQUEST_FAILED;
        });
    }
}
