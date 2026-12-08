package com.unifiedmedia.cms.pipeline.spi;

import java.util.Map;
import java.util.Set;

/** Optional model use: inactive strategies must not require credentials or freeze a model. */
public interface ConditionalAiModelUsage {
    /** Return declared ai_model field keys, validating active strategy prerequisites without I/O. */
    Set<String> activeAiModelFields(Map<String,Object> effectiveConfiguration);
}
