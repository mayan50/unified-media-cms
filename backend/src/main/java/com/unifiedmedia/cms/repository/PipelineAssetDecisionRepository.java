package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineAssetDecision;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 通用资产裁决仓储（PLUGIN-01C）。
 * <p>
 * 幂等与并发语义：
 * <ul>
 *   <li>{@code findByTaskIdAndDecisionId} — 幂等 resolve 的查找入口；</li>
 *   <li>唯一约束 {@code ux_asset_decision(task_id, decision_id)} 兜底并发重复创建；</li>
 *   <li>实体 {@code @Version} 乐观锁保证并发重复裁决只有一方生效。</li>
 * </ul>
 */
@Repository
public interface PipelineAssetDecisionRepository extends JpaRepository<PipelineAssetDecision, UUID> {

    Optional<PipelineAssetDecision> findByTaskIdAndDecisionId(UUID taskId, String decisionId);

    List<PipelineAssetDecision> findByTaskIdOrderByCreatedAtAsc(UUID taskId);

    List<PipelineAssetDecision> findByTaskIdAndStatus(UUID taskId, String status);

    long countByTaskIdAndStatus(UUID taskId, PipelineAssetDecision.DecisionStatus status);

    long countByRunIdAndStatus(UUID runId, PipelineAssetDecision.DecisionStatus status);

    List<PipelineAssetDecision> findByRunIdAndStatus(UUID runId, PipelineAssetDecision.DecisionStatus status);

    /** 锁序最后一级：Task 已锁定后，再按稳定 decision_id 锁裁决行。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from PipelineAssetDecision d where d.taskId = :taskId and d.decisionId in :decisionIds order by d.decisionId asc")
    List<PipelineAssetDecision> lockByTaskIdAndDecisionIdInOrderByDecisionId(
            @Param("taskId") UUID taskId, @Param("decisionIds") List<String> decisionIds);

    /** 仲裁 Run 同步取消：Task 已全部加锁后，以稳定 ID 顺序锁定所有 pending decisions。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from PipelineAssetDecision d where d.runId = :runId and d.status = com.unifiedmedia.cms.entity.PipelineAssetDecision.DecisionStatus.PENDING order by d.id asc")
    List<PipelineAssetDecision> lockPendingByRunIdOrderById(@Param("runId") UUID runId);

    long deleteByTaskId(UUID taskId);
}
