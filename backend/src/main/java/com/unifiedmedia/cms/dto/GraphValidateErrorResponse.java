package com.unifiedmedia.cms.dto;

/** Graph V2 请求体无法解码时的固定错误信封。 */
public record GraphValidateErrorResponse(String error, String message) { }
