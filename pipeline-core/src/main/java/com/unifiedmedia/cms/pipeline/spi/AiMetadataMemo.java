package com.unifiedmedia.cms.pipeline.spi;

import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import java.util.function.Supplier;

/** Host-owned, task/input-bound memo for validated metadata, not raw model text or body content. */
public interface AiMetadataMemo {
    EnrichmentResult once(AiCapability.Context context,String inputHash,String requestFingerprint,Supplier<EnrichmentResult> computation);
}
