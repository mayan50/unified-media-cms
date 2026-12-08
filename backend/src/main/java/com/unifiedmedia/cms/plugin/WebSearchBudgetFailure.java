package com.unifiedmedia.cms.plugin;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A local monthly cap is not a vendor rate limit. Callers must not infer either from HTTP 429. */
public final class WebSearchBudgetFailure extends ResponseStatusException {
    public enum Kind { MONTHLY, HOURLY }
    private final Kind kind;
    public WebSearchBudgetFailure(Kind kind) {
        super(HttpStatus.TOO_MANY_REQUESTS, kind == Kind.MONTHLY
                ? "已达到设置的本系统月上限；本次未发送搜索"
                : "已达到当前套餐的每小时请求上限，请稍后重试；本次未发送搜索");
        this.kind = kind;
    }
    public Kind kind(){return kind;}
}
