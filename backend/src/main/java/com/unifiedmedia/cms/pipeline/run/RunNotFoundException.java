package com.unifiedmedia.cms.pipeline.run;

/**
 * 目标 Run 不存在（DEV-06B.1）— 领域异常，取消接口阶段（DEV-06B.2）映射为 404。
 */
public class RunNotFoundException extends RuntimeException {
    public RunNotFoundException(String message) { super(message); }
}
