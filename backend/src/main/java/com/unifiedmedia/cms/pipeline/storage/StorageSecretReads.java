package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.Optional;

/** Storage sessions may renew in REQUIRES_NEW; do not read the caller's stale JPA credential snapshot. */
@Service
@RequiredArgsConstructor
public class StorageSecretReads {
    private final PipelineSecretResolver secrets;

    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW)
    public Optional<PipelineResolvedSecret> resolve(Object reference) {
        return secrets.resolveSensitiveValue(reference);
    }
}
