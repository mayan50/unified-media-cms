package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Stable safe codes only; never wraps an upstream body, URL or throwable. */
public final class WebSearchFailure extends ResponseStatusException {
    private final String code;

    public WebSearchFailure(WebSearchException.Code code) {
        super(code == WebSearchException.Code.RATE_LIMIT || code == WebSearchException.Code.QUOTA
                ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.BAD_GATEWAY, "互联网搜索未完成");
        this.code = "WEB_SEARCH_" + code.name();
    }

    public String code() { return code; }
}
