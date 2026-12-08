package com.unifiedmedia.cms.ai;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Fixed codes only; never includes provider bodies, addresses, or credentials. */
public final class AiServiceException extends ResponseStatusException {
    public enum Code {
        AUTHENTICATION, BILLING, MODEL_LIST_UNSUPPORTED, INFERENCE_UNSUPPORTED, RATE_LIMITED,
        UPSTREAM_UNAVAILABLE, REQUEST_REJECTED, INVALID_RESPONSE, OUTPUT_LIMIT, EMPTY_RESPONSE, INTERRUPTED, TIMEOUT, CONNECTION
    }
    private final Code code;
    public AiServiceException(Code code){super(HttpStatus.BAD_GATEWAY,"模型服务请求未完成");this.code=code;}
    public String code(){return "AI_"+code.name();}
}
