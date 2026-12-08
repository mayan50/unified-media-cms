package com.unifiedmedia.cms.pipeline.spi;

/** Called by the host after ownership validation; plugins never construct credential clients. */
public interface AiCapabilityAware {
    void setAiCapability(AiCapability capability);
}
