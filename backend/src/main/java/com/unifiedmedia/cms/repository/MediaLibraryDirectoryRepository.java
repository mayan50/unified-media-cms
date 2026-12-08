package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MediaLibraryDirectoryRepository extends JpaRepository<MediaLibraryDirectory, UUID> {
    List<MediaLibraryDirectory> findByLibraryId(UUID libraryId);
    List<MediaLibraryDirectory> findByStorageNodeId(UUID storageNodeId);
    List<MediaLibraryDirectory> findByLibraryIdAndRole(UUID libraryId, String role);
}
