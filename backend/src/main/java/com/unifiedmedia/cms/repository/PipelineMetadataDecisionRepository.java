package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineMetadataDecision;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineMetadataDecisionRepository extends JpaRepository<PipelineMetadataDecision, UUID> {

    Optional<PipelineMetadataDecision> findByTaskId(UUID taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM PipelineMetadataDecision d WHERE d.taskId = :taskId")
    Optional<PipelineMetadataDecision> lockByTaskId(@Param("taskId") UUID taskId);

    List<PipelineMetadataDecision> findByRunIdOrderByCreatedAtAsc(UUID runId);

    List<PipelineMetadataDecision> findByRunIdAndStatus(UUID runId, String status);

    List<PipelineMetadataDecision> findByTaskIdAndStatus(UUID taskId, String status);
}
