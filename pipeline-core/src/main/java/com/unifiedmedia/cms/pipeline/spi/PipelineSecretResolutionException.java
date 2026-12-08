package com.unifiedmedia.cms.pipeline.spi;

/** 密钥解析不可用或失败。消息不得包含明文、引用、变量名或托管记录 ID。 */
public class PipelineSecretResolutionException extends RuntimeException {

    public PipelineSecretResolutionException(String message) {
        super(message);
    }
}
