package com.unifiedmedia.cms.pipeline.core;

import java.util.Map;
import java.util.UUID;

/** Read-only storage port. No ORM entity, persistence lifecycle or mutable setters cross this boundary. */
public interface StorageConnection {
    UUID getId();
    String getName();
    String getProviderType();
    Boolean getIsReadonly();
    Boolean getIsMaintaining();
    /** Opaque connection identity input; never log or expose it in plugin results. */
    String getConnectionConfig();
    Map<String,Object> getConfig();
}
