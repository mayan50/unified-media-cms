package com.unifiedmedia.cms.pipeline.spi;

/** Injected only after plugin ownership validation. */
public interface AiMetadataMemoAware {
    void setAiMetadataMemo(AiMetadataMemo memo);
}
