package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineSourceArbitration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineSourceArbitrationRepository extends JpaRepository<PipelineSourceArbitration, UUID> {

    List<PipelineSourceArbitration> findByTaskIdOrderByCreatedAtAsc(UUID taskId);

    Optional<PipelineSourceArbitration> findByTaskIdAndSourceId(UUID taskId, String sourceId);

    List<PipelineSourceArbitration> findByTaskIdAndStatus(UUID taskId, String status);

    List<PipelineSourceArbitration> findByRunIdOrderByCreatedAtAsc(UUID runId);

    long countByTaskIdAndStatus(UUID taskId, String status);
}
