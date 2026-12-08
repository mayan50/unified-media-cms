package com.unifiedmedia.cms.plugin;

import org.springframework.http.HttpStatus;

/** 插件管理稳定错误契约。 */
public class PluginOperationException extends RuntimeException {
    private final String code;
    private final HttpStatus status;

    public PluginOperationException(String code, HttpStatus status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public PluginOperationException(String code, HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.status = status;
    }

    public String getCode() { return code; }
    public HttpStatus getStatus() { return status; }
}
