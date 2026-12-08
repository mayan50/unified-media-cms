package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineTask;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineTaskRepository extends JpaRepository<PipelineTask, UUID>, JpaSpecificationExecutor<PipelineTask> {
    @Query(value="SELECT count(*) FROM pipeline_tasks t WHERE t.run_id=:runId AND t.status='WARN' AND NOT EXISTS(SELECT 1 FROM pipeline_task_warning_acknowledgements a WHERE a.task_id=t.id AND a.fingerprint=cms_task_warning_fingerprint(t.current_attempt_no,t.organization_outcome,t.error_message))",nativeQuery=true)
    long countOutstandingWarnings(@Param("runId") UUID runId);
    /** 资源回收使用标量权威状态，不加载可能陈旧的 Task 实体。 */
    @Query("SELECT t.status FROM PipelineTask t WHERE t.id = :id")
    Optional<String> findStatusById(@Param("id") UUID id);

    /** 无锁定位投影：协调事务拿 Job 锁前不可水合 Task 实体。 */
    interface RunJobLocator { UUID getRunId(); UUID getJobId(); }

    @Query("SELECT t.runId as runId, t.jobId as jobId FROM PipelineTask t WHERE t.id = :id")
    Optional<RunJobLocator> findRunJobLocatorById(@Param("id") UUID id);
    List<PipelineTask> findByJobIdOrderByCreatedAtAsc(UUID jobId);
    void deleteByJobId(UUID jobId);

    /** 精确查询：同一个 Job 下相同 filePath 的 Task（兼容保留；执行链路应使用 runId 版本） */
    Optional<PipelineTask> findByJobIdAndFilePath(UUID jobId, String filePath);

    /** 精确查询：同一 Run 内相同 filePath 的 Task（DEV-03 权威定位方式，(run_id, file_path) 唯一） */
    @Query(value = "SELECT * FROM pipeline_tasks WHERE run_id = :runId "
            + "AND cms_resource_address_key(file_path) = cms_resource_address_key(CAST(:filePath AS text)) "
            + "AND file_path = :filePath", nativeQuery = true)
    Optional<PipelineTask> findByRunIdAndFilePath(@Param("runId") UUID runId, @Param("filePath") String filePath);

    List<PipelineTask> findByRunIdOrderByCreatedAtAsc(UUID runId);

    long countByRunId(UUID runId);

    interface StatusCount { String getStatus(); long getAmount(); }
    String PRESENTATION_STATUS_SQL = """
            CASE
                WHEN cms_task_resume_queued(t.status, t.resume_request, t.organization_outcome) THEN 'QUEUED_RESUME'
                WHEN t.status = 'WARN' AND EXISTS (
                    SELECT 1 FROM pipeline_task_warning_acknowledgements a
                    WHERE a.task_id=t.id AND a.fingerprint=cms_task_warning_fingerprint(t.current_attempt_no,t.organization_outcome,t.error_message)
                ) THEN 'SUCCESS'
                ELSE t.status
            END
            """;

    /** Whole-run counts use the same display categories as the paged list and processing history. */
    @Query(value = "SELECT " + PRESENTATION_STATUS_SQL + " AS status, count(*) AS amount "
            + "FROM pipeline_tasks t WHERE t.run_id=:runId GROUP BY 1", nativeQuery = true)
    List<StatusCount> countStatusesByRunId(@Param("runId") UUID runId);

    void deleteByRunId(UUID runId);

    List<PipelineTask> findByRunIdIn(List<UUID> runIds);

    /** 按状态列表查询（启动恢复用） */
    List<PipelineTask> findByStatusIn(List<String> statuses);

    /**
     * 取消领域服务（DEV-06B.2）：Run 内处于给定状态（PENDING/QUEUED）的 Task 快照。
     * 在批量条件更新 {@link #cancelUnstartedByRunId} 之前调用（同事务、Run 行锁内），
     * 作为"本次真实命中集合"的事件发布依据 —— 批量 UPDATE 只返回行数不返回行。
     */
    List<PipelineTask> findByRunIdAndStatusIn(UUID runId, List<String> statuses);

    /**
     * 取消收敛检查（DEV-06C.1）：Run 内是否仍存在指定状态（RUNNING）的 Task。
     * 收敛入口据此决定 Run 保持 CANCELLING 还是推进为 CANCELLED。
     */
    boolean existsByRunIdAndStatus(UUID runId, String status);

    /**
     * 行锁查询 Task（DEV-05）：taskAttemptNo / 检查点等轮次分配必须在持有
     * 该行锁的事务内进行，保证两个并发 retry 不会拿到相同轮次。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM PipelineTask t WHERE t.id = :id")
    Optional<PipelineTask> lockById(@Param("id") UUID id);

    boolean existsByContentVersionIdAndStatusIn(UUID contentVersionId,List<String> statuses);

    @Modifying
    @Query(value="UPDATE pipeline_tasks SET asset_id=null,content_version_snapshot=COALESCE(content_version_snapshot,'{}'::jsonb)||jsonb_build_object('deletedWorkTitle',CAST(:title AS text),'deletedWorkSummary',CAST(:summary AS jsonb)) WHERE asset_id=:assetId",nativeQuery=true)
    int detachDeletedWork(@Param("assetId") UUID assetId,@Param("title") String title,@Param("summary") String summary);

    List<PipelineTask> findByAssetId(UUID assetId);

    /** Run 级取消/裁决协调的 Task 锁，保证 Decision 之前先锁 Task。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM PipelineTask t WHERE t.runId = :runId ORDER BY t.id ASC")
    List<PipelineTask> lockByRunIdOrderById(@Param("runId") UUID runId);

    /** 恢复僵尸 Task（启动恢复用） */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'FAILED', t.errorMessage = :message " +
            "WHERE t.status IN :statuses")
    int failByStatusIn(@Param("statuses") List<String> statuses, @Param("message") String message);

    /**
     * 取消领域服务（DEV-06B.1）：把 Run 内未启动（PENDING/QUEUED）的 Task
     * 原子置为 CANCELLED。条件更新保证终态/执行中 Task 不被覆盖，
     * 不删除任何历史字段、不递增 attemptNo。
     *
     * @return 命中行数（= 本次直接取消的 Task 数）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'CANCELLED', t.updatedAt = :now " +
            "WHERE t.runId = :runId AND t.status IN ('PENDING', 'QUEUED')")
    int cancelUnstartedByRunId(@Param("runId") UUID runId, @Param("now") java.time.LocalDateTime now);

    /**
     * 取消领域服务（DEV-06C.2）：把单个活动（PENDING/QUEUED/RUNNING）Task
     * 原子置为 CANCELLED。条件更新保证终态（SUCCESS/WARN/FAILED/SKIPPED/
     * PENDING_ARBITRATION/CANCELLED）不被覆盖；不写 errorMessage、
     * 不删除历史字段、不递增 attemptNo。
     *
     * @return 命中行数（0 = 已是终态，幂等跳过）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'CANCELLED', t.updatedAt = :now " +
            "WHERE t.id = :taskId AND t.status IN ('PENDING', 'QUEUED', 'RUNNING')")
    int cancelActiveById(@Param("taskId") UUID taskId, @Param("now") java.time.LocalDateTime now);

    /**
     * 终态运行内"从未开始"任务的显式结束：仅 PENDING/QUEUED → CANCELLED。
     * 与 {@link #cancelActiveById} 的区别是绝不命中 RUNNING —— 活动执行保护，
     * 无中断机制时不得强改写执行中任务。条件更新保证终态不被覆盖、重复调用幂等。
     *
     * @return 命中行数（0 = 已终态，幂等跳过）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'CANCELLED', t.updatedAt = :now " +
            "WHERE t.id = :taskId AND t.status IN ('PENDING', 'QUEUED')")
    int cancelUnstartedById(@Param("taskId") UUID taskId, @Param("now") java.time.LocalDateTime now);

    /**
     * 派发层"已尝试但未开始"目标任务的失败收口：仅 PENDING/QUEUED → FAILED 并写安全
     * 原因。RUNNING 受活动执行保护不命中，终态任务不被覆盖（幂等）；不删除历史字段、
     * 不递增 attemptNo、不触碰其他 Run。与 {@link #cancelUnstartedById} 的区别：
     * 本方法表达"本次尝试的目标自身失败（如来源缺失）"，不是"从未到达的兄弟任务"。
     *
     * @return 命中行数（0 = 已开始或已终态，调用方按漂移处理）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'FAILED', t.errorMessage = :message, t.updatedAt = :now " +
            "WHERE t.id = :taskId AND t.status IN ('PENDING', 'QUEUED')")
    int failUnstartedById(@Param("taskId") UUID taskId, @Param("message") String message,
                          @Param("now") java.time.LocalDateTime now);

    /**
     * PLUGIN-01C.2 六：仲裁挂起 Run 取消 —— 把该 Run 下待裁决 Task 收敛为 CANCELLED
     * （条件更新：仅 PENDING_ARBITRATION 命中；不写 errorMessage —— 取消不是错误）。
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'CANCELLED', t.updatedAt = :now " +
            "WHERE t.runId = :runId AND t.status = 'PENDING_ARBITRATION'")
    int cancelPendingArbitrationByRunId(@Param("runId") UUID runId,
                                        @Param("now") java.time.LocalDateTime now);

    /**
     * 启动恢复（DEV-06D.1）：把单个活动（PENDING/QUEUED/RUNNING）Task
     * 原子置为 FAILED（服务重启导致执行中断）。条件更新保证终态
     * （SUCCESS/WARN/FAILED/SKIPPED/PENDING_ARBITRATION/CANCELLED）不被覆盖；
     * 不删除历史字段、不递增 attemptNo。
     *
     * @return 命中行数（0 = 已是终态，幂等跳过）
     */
    @Modifying
    @Transactional
    @Query("UPDATE PipelineTask t SET t.status = 'FAILED', t.errorMessage = :message, t.updatedAt = :now " +
            "WHERE t.id = :taskId AND t.status IN ('PENDING', 'QUEUED', 'RUNNING')")
    int failActiveById(@Param("taskId") UUID taskId, @Param("message") String message,
                       @Param("now") java.time.LocalDateTime now);

    /** 启动恢复（DEV-06D.1）：LEGACY（runId 为空的遗留）活跃 Task 快照 */
    List<PipelineTask> findByRunIdIsNullAndStatusIn(List<String> statuses);

    /**
     * 启动恢复（DEV-06D.1）：仍存在活动（PENDING/QUEUED/RUNNING）Task 的 Run 集合。
     * 供恢复器定位"已 CANCELLED 但残留活动子项"的 Run（崩溃遗留）；
     * LEGACY（runId 为空）不参与。只返回 runId 标量，不加载实体。
     */
    @Query("SELECT DISTINCT t.runId FROM PipelineTask t WHERE t.runId IS NOT NULL " +
            "AND t.status IN ('PENDING', 'QUEUED', 'RUNNING')")
    List<UUID> findRunIdsOfActiveTasks();

    /**
     * 启动恢复（DEV-06D.1）：终态 Run（SUCCESS/FAILED/PENDING_ARBITRATION/SKIPPED，
     * 不含 CANCELLED —— 残留已被幂等清理）名下仍处于活动状态的 Task 数。
     * 供恢复汇总报告"未能收敛的记录"；只读标量，不加载实体。
     */
    @Query("SELECT COUNT(t) FROM PipelineTask t WHERE t.runId IS NOT NULL " +
            "AND t.status IN ('PENDING', 'QUEUED', 'RUNNING') " +
            "AND EXISTS (SELECT r.id FROM PipelineRun r WHERE r.id = t.runId AND r.status IN " +
            "(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.WARN, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.FAILED, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.PENDING_ARBITRATION, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.SKIPPED))")
    long countActiveTasksOfTerminalRuns();

    /**
     * 查询某存储节点上正在执行的 Pipeline Task 数量（防呆检查）。
     * 通过 PipelineTask.assetId 关联 AssetFile/AssetAttachment 的 storageNodeId。
     * 活跃状态：PENDING / QUEUED / RUNNING / PENDING_ARBITRATION
     * 注意：AssetFile.assetId 是 UUID 字段，AssetAttachment.asset 是 ManyToOne 对象关联。
     */
    @Query("SELECT COUNT(DISTINCT t.id) FROM PipelineTask t " +
            "WHERE t.status IN :activeStatuses " +
            "AND (t.assetId IN (SELECT f.assetId FROM AssetFile f WHERE f.storageNodeId = :nodeId) " +
            "     OR t.assetId IN (SELECT a.asset.id FROM AssetAttachment a WHERE a.storageNode.id = :nodeId))")
    long countActiveTasksOnStorageNode(@Param("nodeId") UUID nodeId, @Param("activeStatuses") List<String> activeStatuses);

    /** 批量更新 assetId — 合并资产时迁移 Task 关联 */
    @Modifying
    @Query("UPDATE PipelineTask t SET t.assetId = :targetId WHERE t.assetId = :sourceId")
    void bulkUpdateAssetId(@Param("sourceId") UUID sourceId, @Param("targetId") UUID targetId);
}
