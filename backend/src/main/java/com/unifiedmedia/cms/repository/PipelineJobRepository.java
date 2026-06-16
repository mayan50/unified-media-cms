package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.UUID;

public interface PipelineJobRepository extends JpaRepository<PipelineJob, UUID>, JpaSpecificationExecutor<PipelineJob> {
    boolean existsByName(String name);
    boolean existsByNameAndIdNot(String name, UUID id);
    long countByStatus(String status);
    long countByStatusIn(List<String> statuses);
    List<PipelineJob> findByStatus(String status);
}
