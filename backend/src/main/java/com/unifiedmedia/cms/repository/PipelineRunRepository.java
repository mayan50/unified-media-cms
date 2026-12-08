package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.lang.Nullable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface PipelineRunRepository extends JpaRepository<PipelineRun, UUID> {

    /** Run 列表：按创建时间倒序分页 */
    Page<PipelineRun> findByJobIdOrderByCreatedAtDesc(UUID jobId, Pageable pageable);

    /** Job 的最新 Run（兼容状态投影、continue、tasks 默认查询） */
    Optional<PipelineRun> findFirstByJobIdOrderByCreatedAtDesc(UUID jobId);

    /** Job 是否存在活跃（QUEUED/RUNNING）Run — start 前置校验 */
    boolean existsByJobIdAndStatusIn(UUID jobId, List<String> statuses);

    /** 启动恢复：遗留的活跃 Run */
    List<PipelineRun> findByStatusIn(List<String> statuses);

    /** Job 下活跃 Run（调度跳过判断） */
    List<PipelineRun> findByJobIdAndStatusIn(UUID jobId, List<String> statuses);

    long countByJobId(UUID jobId);

    /** Job 删除时级联清理其全部 Run（Task/NodeLog 由 PipelineJobService 统一处理） */
    void deleteByJobId(UUID jobId);

    /**
     * 锁定 Job 行（PESSIMISTIC_WRITE）— 并发 start 时串行化"查活跃 Run → 建 Run"，
     * 防止双击/竞态创建两个活跃 Run。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT j.id FROM PipelineJob j WHERE j.id = :jobId")
    Optional<UUID> lockJobForUpdate(@Param("jobId") UUID jobId);

    /**
     * 锁定 Run 行（PESSIMISTIC_WRITE）并返回该行的权威实体 — 取消领域服务（DEV-06B.1）：
     * 在 Job 行锁之后锁定目标 Run，串行化"取消请求 vs 执行器状态写入"，
     * 保证取消与执行权领取（claimForExecution）在锁上互斥，迟到的 worker
     * 不可能把已取消的 QUEUED Run 覆盖回 RUNNING。
     * <p>
     * ★ DEV-06B.1A：返回的是 {@code SELECT ... FOR UPDATE} 结果行水合出的实体。
     * 调用方（cancel）在预读阶段只取 jobId 标量、不缓存 Run 实体，因此本查询
     * 水合时持久化上下文中不存在同一实体的陈旧副本 —— 即使 worker 领取事务在
     * "预读 → 拿行锁"之间提交了 QUEUED → RUNNING，这里读到的也必然是 RUNNING。
     * （若返回 UUID 投影 + 事后 {@code findById} 重读，则会被一级缓存中的
     * 预读陈旧实体污染 —— 并发测试场景4实证过该缺陷。）
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM PipelineRun r WHERE r.id = :id")
    Optional<PipelineRun> lockById(@Param("id") UUID id);

    /**
     * 无锁预读 Run 的 jobId 标量（DEV-06B.1A）— 取消领域服务定位 Job 行锁用。
     * 刻意不加载 Run 实体：预读只做定位，绝不把可能在锁等待期间过期的
     * 实体放进持久化上下文（否则锁后重读会被一级缓存污染）。
     */
    @Query("SELECT r.jobId FROM PipelineRun r WHERE r.id = :id")
    Optional<UUID> findJobIdById(@Param("id") UUID id);

    /**
     * 只读状态投影（DEV-06C.1）— 取消检查器安全检查点用。
     * 只查 status 标量，不把整条 Run 实体放进可能陈旧的持久化上下文；
     * Run 不存在返回 empty（检查器不得假装取消）。
     */
    @Query("SELECT r.status FROM PipelineRun r WHERE r.id = :id")
    Optional<PipelineRunStatus> findStatusById(@Param("id") UUID id);

    /**
     * 启动恢复（DEV-06D.1）：把单个 QUEUED/RUNNING Run 原子置为 FAILED
     * （服务重启导致执行中断）。条件更新在写锁下重查状态 —— 与并发取消互斥：
     * CANCELLING/CANCELLED 及其他终态不命中（返回 0），绝不把取消态改写成 FAILED。
     *
     * @return 更新行数（0 = 状态已离开 QUEUED/RUNNING，调用方应改走取消恢复）
     */
    @org.springframework.data.jpa.repository.Modifying(
            clearAutomatically = true, flushAutomatically = true)
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE PipelineRun r SET r.status = com.unifiedmedia.cms.entity.PipelineRunStatus.FAILED, " +
            "r.errorMessage = :message, r.statusMessage = :message, r.finishedAt = :now, r.updatedAt = :now " +
            "WHERE r.id = :id AND r.status IN (" +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.QUEUED, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.RUNNING)")
    int failQueuedOrRunningById(@Param("id") UUID id, @Param("message") String message,
                                @Param("now") java.time.LocalDateTime now);

    /**
     * 启动恢复（DEV-06D.1）：指定状态集合内 Run 的 id 标量投影。刻意不加载 Run 实体 ——
     * 恢复器对 Run 的分类只依赖标量，Run 实体一律由
     * {@link #lockById(UUID)} 在行锁下首次水合（避免一级缓存预读陈旧实体污染）。
     */
    @Query("SELECT r.id FROM PipelineRun r WHERE r.status IN :statuses")
    List<UUID> findIdsByStatusIn(@Param("statuses") List<String> statuses);

    /**
     * 执行权领取（DEV-06B.1）：仅 QUEUED → RUNNING（填写 startedAt）或
     * RUNNING → RUNNING（已激活但尚无 worker）允许领取；已有 executionOwner 一律拒绝。
     * CANCELLING/CANCELLED
     * 及其他终态条件不命中（返回 0），迟到的 worker 静默退出，
     * 已取消的 Run 不可能被复活为 RUNNING。
     * <p>
     * ★ DEV-06B.1A：{@code clearAutomatically=true} 在批量 UPDATE 后清空持久化上下文，
     * 否则 JPQL 批量更新绕过一级缓存，紧随其后的 {@code findById} 仍会返回缓存中的
     * 旧 QUEUED 实体（而非数据库中的 RUNNING）——调用方拿到的就不是权威状态。
     * {@code flushAutomatically=true} 保证更新前落库挂起的变更（本路径无挂起变更，防御性保留）。
     *
     * @return 更新行数（0 = 不可领取）
     */
    @org.springframework.data.jpa.repository.Modifying(
            clearAutomatically = true, flushAutomatically = true)
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE PipelineRun r SET r.status = com.unifiedmedia.cms.entity.PipelineRunStatus.RUNNING, " +
            "r.startedAt = CASE WHEN r.status = com.unifiedmedia.cms.entity.PipelineRunStatus.QUEUED " +
            "THEN :startedAt ELSE r.startedAt END, r.updatedAt = :startedAt, r.executionOwner = :owner " +
            "WHERE r.id = :id AND r.executionOwner IS NULL AND r.status IN (" +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.QUEUED, " +
            "com.unifiedmedia.cms.entity.PipelineRunStatus.RUNNING)")
    int claimForExecution(@Param("id") UUID id, @Param("startedAt") java.time.LocalDateTime startedAt,
                          @Param("owner") UUID owner);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE PipelineRun r SET r.executionOwner = NULL WHERE r.id = :id AND r.executionOwner = :owner")
    int releaseExecution(@Param("id") UUID id, @Param("owner") UUID owner);

    /**
     * FIX-01 复核三轮（Codex 实测边界）：扫描计划固化＝字段级更新，只写
     * jobConfigsSnapshot＋updatedAt 两列。修前「重取新行＋saveAndFlush」的整行
     * 合并在 Hibernate 默认 UPDATE（携带全部列）下，落在「第二次读取与落库之间」
     * 的并发取消会被以陈旧值覆写回 RUNNING／null（取消被整体抹掉）——
     * 字段级更新不携带状态／取消列，取消意图与取消时间不可能被本写抹除。
     */
    @org.springframework.data.jpa.repository.Modifying(
            clearAutomatically = true, flushAutomatically = true)
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE PipelineRun r SET r.jobConfigsSnapshot = :snapshot, r.updatedAt = :now " +
            "WHERE r.id = :id")
    int updateJobConfigsSnapshotById(@Param("id") UUID id, @Param("snapshot") Map<String,Object> snapshot,
            @Param("now") java.time.LocalDateTime now);

    /** Only the single-instance startup recovery may abandon crashed workers; never a time-based takeover. */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PipelineRun r SET r.executionOwner = NULL WHERE r.executionOwner IS NOT NULL")
    int clearInterruptedExecutionOwners();

    /** 存量敏感配置迁移（SEC-01C.4A）：迁移事务内按主键悲观写锁加载（锁内重读最新 Graph）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PipelineRun e where e.id = :id")
    Optional<PipelineRun> findByIdForUpdate(@Param("id") UUID id);

    /** keyset 分页：只取 ID（不加载 Graph 列），按 ID 升序，游标为上一页最大 ID。 */
    @Query("select e.id from PipelineRun e where (:lastSeenId is null or e.id > :lastSeenId) order by e.id asc")
    List<UUID> findIdsAfter(@Nullable UUID lastSeenId, Pageable pageable);
}
