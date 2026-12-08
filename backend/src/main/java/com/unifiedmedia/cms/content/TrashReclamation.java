package com.unifiedmedia.cms.content;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import com.unifiedmedia.cms.repository.TrashFileRepository;

/** One durable result per reclaim. Unverified legacy locations never authorize a physical delete. */
@Service @RequiredArgsConstructor
public class TrashReclamation {
    private final TrashFileRepository trash;
    private final ManagedResourceCleanup cleanup;
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public boolean reclaim(java.util.UUID id) {
        var record=trash.findById(id).orElse(null);
        if(record==null||!"PENDING".equals(record.getStatus()))return false;
        if(!ManagedResourceCleanup.handles(record.getSource()))return false;
        return cleanup.reclaim(id);
    }
}
