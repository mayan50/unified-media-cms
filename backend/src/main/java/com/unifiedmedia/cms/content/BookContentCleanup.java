package com.unifiedmedia.cms.content;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import java.util.UUID;

/** Same trash queue, one serialized managed-body deletion boundary. Failures retain the locator. */
@Service @RequiredArgsConstructor
public class BookContentCleanup {
    private final JdbcTemplate jdbc;
    private final ManagedResourceCleanup cleanup;

    @EventListener(ApplicationReadyEvent.class)
    public void recoverIncompleteWrites() {
        // STAGED is never consumed during normal execution. At startup the preceding process is gone.
        jdbc.update("""
            UPDATE trash_files t SET status=CASE WHEN EXISTS (
                SELECT 1 FROM asset_files f WHERE f.storage_node_id=t.storage_node_id AND f.remote_path=t.file_path
            ) OR EXISTS (
                SELECT 1 FROM asset_attachments a WHERE a.storage_node_id=t.storage_node_id AND a.relative_path=t.file_path
            ) OR EXISTS (
                SELECT 1 FROM cover_background_resources b WHERE b.storage_node_id=t.storage_node_id AND b.resource_address=t.file_path
            ) THEN 'RETAINED' ELSE 'PENDING' END
            WHERE t.source IN ('BOOK_CONTENT','MANAGED_ARTIFACT') AND t.status='STAGED'
            """);
    }

    @Transactional
    public boolean reclaim(UUID id) {
        return cleanup.reclaim(id);
    }
}
