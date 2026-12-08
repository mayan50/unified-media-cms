package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 节点执行 Attempt 记录（DEV-05）。
 * <p>
 * 沿用原 pipeline_task_node_logs 表演进为 NodeAttempt 存储：每次节点执行
 * （含 SKIPPED）先落库 RUNNING，结束后更新同一条记录为终态；Task retry /
 * resume / node retry 追加新轮次，绝不删除旧记录。
 * <p>
 * 字段语义（DEV-05）：
 * <ul>
 *   <li>runId — 执行归属 Run（LEGACY 历史可能为空，不伪造）</li>
 *   <li>nodeId — DAG 图节点实例 ID；历史数据允许为空，禁止用 nodeName 冒充</li>
 *   <li>taskAttemptNo — Task 第几次执行轮次（retry/resume/node retry 递增）</li>
 *   <li>nodeAttemptNo — 同一 Task、同一 nodeId 的第几次尝试</li>
 *   <li>sequenceNo — 本次轮次内的稳定顺序（从 1 开始）</li>
 *   <li>triggerType — INITIAL / TASK_RETRY / RESUME / NODE_RETRY / LEGACY</li>
 * </ul>
 */
@Entity
@Table(name = "pipeline_task_node_logs")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineTaskNodeLog extends BaseTimedEntity {

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    /** 执行归属的 Run（DEV-05；LEGACY 历史由迁移从 Task 回填，可能为空） */
    @Column(name = "run_id")
    private UUID runId;

    /** DAG 图节点实例 ID；PreCheck 使用合成 ID __precheck__；历史数据允许为空 */
    @Column(name = "node_id", length = 100)
    private String nodeId;

    @Column(name = "task_attempt_no", nullable = false)
    @Builder.Default
    private Integer taskAttemptNo = 1;

    /** 同一 Task、同一 nodeId 的第几次实际尝试 */
    @Column(name = "node_attempt_no", nullable = false)
    @Builder.Default
    private Integer nodeAttemptNo = 1;

    /** 本次 Task 执行轮次内的稳定顺序（从 1 开始） */
    @Column(name = "sequence_no")
    private Integer sequenceNo;

    /** 触发来源：INITIAL / TASK_RETRY / RESUME / NODE_RETRY / LEGACY */
    @Column(name = "trigger_type", nullable = false, length = 20)
    @Builder.Default
    private String triggerType = "INITIAL";

    @Column(name = "node_name", nullable = false, length = 100)
    private String nodeName;

    @Column(name = "node_label", length = 100)
    private String nodeLabel;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "scrape_status", length = 20)
    private String scrapeStatus;

    @Column(name = "start_time")
    private LocalDateTime startTime;

    @Column(name = "end_time")
    private LocalDateTime endTime;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "log_output", columnDefinition = "TEXT")
    private String logOutput;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    public String getErrorMessage() {
        return com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(errorMessage);
    }

    /** PLUGIN-03A：本次尝试解析出的失败策略（REQUIRED / BEST_EFFORT；历史行回填 REQUIRED） */
    @Column(name = "failure_mode", nullable = false, length = 20)
    @Builder.Default
    private String failureMode = "REQUIRED";

    /** PLUGIN-03A：本次真实执行的尝试序号（1..executionTryLimit，含首次执行） */
    @Column(name = "execution_try_no", nullable = false)
    @Builder.Default
    private Integer executionTryNo = 1;

    /** 本节点本轮次配置的总尝试上限（包含首次执行）。 */
    @Column(name = "execution_try_limit", nullable = false)
    @Builder.Default
    private Integer executionTryLimit = 1;
}
