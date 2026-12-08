package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.LibraryScanItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LibraryScanItemRepository extends JpaRepository<LibraryScanItem, UUID> {
    List<LibraryScanItem> findByJobIdOrderByRelativePathAsc(UUID jobId);
    List<LibraryScanItem> findByJobIdAndStateInOrderByRelativePathAsc(UUID jobId, List<String> states);
    Optional<LibraryScanItem> findByJobIdAndRelativePath(UUID jobId, String relativePath);
    long countByJobIdAndState(UUID jobId, String state);
}
