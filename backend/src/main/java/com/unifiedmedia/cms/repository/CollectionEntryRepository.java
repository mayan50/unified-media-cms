package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.CollectionEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CollectionEntryRepository extends JpaRepository<CollectionEntry, UUID> {
    List<CollectionEntry> findByGroupIdOrderByPositionAsc(UUID groupId);
    Optional<CollectionEntry> findByGroupIdAndSourceKey(UUID groupId, String sourceKey);
    long countByGroupId(UUID groupId);
    void deleteByGroupId(UUID groupId);
}
