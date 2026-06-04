package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineJob;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface PipelineJobRepository extends JpaRepository<PipelineJob, UUID> {
    List<PipelineJob> findByStatus(String status);
    boolean existsByName(String name);
    boolean existsByNameAndIdNot(String name, UUID id);
}
