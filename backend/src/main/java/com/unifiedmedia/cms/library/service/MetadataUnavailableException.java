package com.unifiedmedia.cms.library.service;

/** 缓存未命中且正式位置当前不可取；控制器转为明确的 409 提示，不伪装空资料。 */
public class MetadataUnavailableException extends RuntimeException {
    public MetadataUnavailableException(String message) { super(message); }
    public MetadataUnavailableException(String message, Throwable cause) { super(message, cause); }
}
