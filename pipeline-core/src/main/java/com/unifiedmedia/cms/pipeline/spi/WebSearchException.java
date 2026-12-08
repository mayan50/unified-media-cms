package com.unifiedmedia.cms.pipeline.spi;

/** Fixed codes only; never propagate vendor bodies, request URLs or credentials. */
public final class WebSearchException extends RuntimeException {
    public enum Code { AUTH, RATE_LIMIT, QUOTA, NETWORK, TIMEOUT, SERVICE, INVALID_REQUEST, INVALID_RESPONSE }
    private final Code code;
    public WebSearchException(Code code){super("WEB_SEARCH_"+code.name());this.code=code;}
    public Code code(){return code;}
}
