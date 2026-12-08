package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.CollectionMetadataRevision;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CollectionMetadataRevisionRepository extends JpaRepository<CollectionMetadataRevision, UUID> {
    List<CollectionMetadataRevision> findByGroupIdOrderByRevisionDesc(UUID groupId);
    java.util.Optional<CollectionMetadataRevision> findByGroupIdAndRevision(UUID groupId, int revision);
    boolean existsByGroupIdAndState(UUID groupId, String state);
}
