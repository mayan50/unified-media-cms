package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineTaskNodeLogRepository extends JpaRepository<PipelineTaskNodeLog, UUID> {
    List<PipelineTaskNodeLog> findByTaskIdOrderByStartTimeAsc(UUID taskId);
    List<PipelineTaskNodeLog> findByTaskIdInAndStatus(Collection<UUID> taskIds,String status);

    // ===== DEV-05 NodeAttempt 查询 =====

    /** Task 全部 Attempt，按轮次 + 顺序稳定排序（轮次升序、sequence 升序） */
    List<PipelineTaskNodeLog> findByTaskIdOrderByTaskAttemptNoAscSequenceNoAscIdAsc(UUID taskId);

    /** 某一轮次内的 Attempt（稳定顺序） */
    List<PipelineTaskNodeLog> findByTaskIdAndTaskAttemptNoOrderBySequenceNoAscIdAsc(UUID taskId, int taskAttemptNo);

    /** 某节点（nodeId）的最新 Attempt；LEGACY（nodeId 为空）不参与 */
    Optional<PipelineTaskNodeLog> findFirstByTaskIdAndNodeIdOrderByTaskAttemptNoDescNodeAttemptNoDescIdDesc(
            UUID taskId, String nodeId);

    /** 某节点（nodeId）的全部 Attempt */
    List<PipelineTaskNodeLog> findByTaskIdAndNodeIdOrderByTaskAttemptNoAscNodeAttemptNoAsc(UUID taskId, String nodeId);

    /** RUNNING Attempt（终态更新只允许命中当前 RUNNING 记录） */
    Optional<PipelineTaskNodeLog> findByIdAndStatus(UUID id, String status);

    /** 节点重试资格复核：遵循 Job → Task → Attempt 的统一悲观锁顺序。 */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM PipelineTaskNodeLog a WHERE a.id = :id")
    Optional<PipelineTaskNodeLog> lockById(@Param("id") UUID id);

    /**
     * 原子条件终态更新（DEV-05.1）：只有当前状态仍为 RUNNING 时才写入终态，
     * 消除"读-改-写"窗口，终态不可被并发覆盖。
     *
     * @return 更新的行数（0 = Attempt 不存在或已被并发终结，幂等跳过）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTaskNodeLog a SET a.status = :status, " +
            "a.scrapeStatus = COALESCE(:scrapeStatus, a.scrapeStatus), " +
            "a.endTime = :endTime, a.durationMs = :durationMs, " +
            "a.logOutput = COALESCE(:logOutput, a.logOutput), " +
            "a.errorMessage = COALESCE(:errorMessage, a.errorMessage), " +
            "a.updatedAt = :now " +
            "WHERE a.id = :id AND a.status = 'RUNNING'")
    int finishRunningAttempt(@Param("id") UUID id,
                             @Param("status") String status,
                             @Param("scrapeStatus") String scrapeStatus,
                             @Param("endTime") java.time.LocalDateTime endTime,
                             @Param("durationMs") Long durationMs,
                             @Param("logOutput") String logOutput,
                             @Param("errorMessage") String errorMessage,
                             @Param("now") java.time.LocalDateTime now);

    /** 分页查询（NodeAttempt API），稳定排序：轮次降序、sequence 升序 */
    Page<PipelineTaskNodeLog> findByTaskId(UUID taskId, Pageable pageable);

    long countByTaskIdAndStatus(UUID taskId, String status);

    /** 启动恢复：所有 RUNNING Attempt（跨 Task） */
    List<PipelineTaskNodeLog> findByStatus(String status);

    /** 启动恢复（DEV-06D.1）：LEGACY（runId 为空的遗留）RUNNING Attempt */
    List<PipelineTaskNodeLog> findByRunIdIsNullAndStatus(String status);

    /**
     * 启动恢复（DEV-06D.1）：仍存在未完成（PENDING/RUNNING）Attempt 的 Run 集合。
     * 供恢复器定位"已 CANCELLED 但残留活动 Attempt"的 Run（崩溃遗留）；
     * LEGACY（runId 为空）不参与。只返回 runId 标量，不加载实体。
     */
    @Query("SELECT DISTINCT a.runId FROM PipelineTaskNodeLog a WHERE a.runId IS NOT NULL " +
            "AND a.status IN ('PENDING', 'RUNNING')")
    List<UUID> findRunIdsOfActiveAttempts();

    /**
     * 启动恢复（DEV-06D.1）：终态 Run（SUCCESS/FAILED/PENDING_ARBITRATION/SKIPPED，
     * 不含 CANCELLED —— 残留已被幂等清理）名下仍处于未完成状态的 Attempt 数。
     * 供恢复汇总报告"未能收敛的记录"；只读标量，不加载实体。
     */
    @Query("SELECT COUNT(a) FROM PipelineTaskNodeLog a WHERE a.runId IS NOT NULL " +
            "AND a.status IN ('PENDING', 'RUNNING') " +
            "AND EXISTS (SELECT r.id FROM PipelineRun r WHERE r.id = a.runId AND r.status IN " +
            "(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.WARN, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.FAILED, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.PENDING_ARBITRATION, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.SKIPPED))")
    long countActiveAttemptsOfTerminalRuns();

    /** 启动恢复：指定 Task 的 RUNNING Attempt */
    List<PipelineTaskNodeLog> findByTaskIdAndStatus(UUID taskId, String status);

    /**
     * 取消领域服务（DEV-06B.1）：Run 内处于给定状态（PENDING/RUNNING）的未完成 Attempt。
     * 终态 Attempt 不会被本查询返回（配合条件更新实现"只取消未完成"）。
     */
    List<PipelineTaskNodeLog> findByRunIdAndStatusIn(UUID runId, List<String> statuses);

    /**
     * 取消收敛检查（DEV-06C.1）：Run 内是否仍存在指定状态（RUNNING）的 Attempt。
     * 收敛入口据此决定 Run 保持 CANCELLING 还是推进为 CANCELLED。
     */
    boolean existsByRunIdAndStatus(UUID runId, String status);

    /**
     * 取消领域服务（DEV-06B.1）：把单条未完成 Attempt 原子置为 CANCELLED
     * （endTime=取消时刻、durationMs 由调用方按 startTime 计算）。
     * 条件更新（status IN PENDING/RUNNING）保证终态 Attempt 不被覆盖；
     * 不修改历史字段（errorMessage/logOutput 原样保留）。
     *
     * @return 命中行数（0 = 已被并发终结，幂等跳过）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTaskNodeLog a SET a.status = 'CANCELLED', a.endTime = :endTime, " +
            "a.durationMs = :durationMs, a.updatedAt = :now " +
            "WHERE a.id = :id AND a.status IN ('PENDING', 'RUNNING')")
    int cancelUnfinishedById(@Param("id") UUID id,
                             @Param("endTime") java.time.LocalDateTime endTime,
                             @Param("durationMs") Long durationMs,
                             @Param("now") java.time.LocalDateTime now);

    @Modifying
    @Transactional
    @Query("DELETE FROM PipelineTaskNodeLog t WHERE t.taskId = :taskId")
    void deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying
    @Transactional
    @Query("DELETE FROM PipelineTaskNodeLog l WHERE l.taskId IN :taskIds")
    void deleteByTaskIdIn(Collection<UUID> taskIds);
}
