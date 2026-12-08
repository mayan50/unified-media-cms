package com.unifiedmedia.cms.entity;

import java.util.List;

/**
 * PipelineRun 状态生命周期（DEV-03；DEV-06A 补充取消状态契约）。
 * <p>
 * 取消语义（DEV-06A，仅状态与持久化基础，取消接口/执行器在后续阶段）：
 * <ul>
 *   <li>{@link #CANCELLING}：活动态 —— 已请求取消，等待执行器在安全检查点结束；
 *       占用"同一 Job 至多一个活跃 Run"的唯一约束语义；</li>
 *   <li>{@link #CANCELLED}：终态 —— 取消已完成；非错误状态（isError=false）；
 *       不再占用活跃 Run 槽位（可创建下一次 Run）；不可被 continue/retry/resume 恢复。</li>
 * </ul>
 */
public enum PipelineRunStatus {
    QUEUED("已排队", false, false),
    RUNNING("执行中", false, false),
    CANCELLING("取消中", false, false),
    SUCCESS("成功", true, false),
    /** PLUGIN-03A：完成但存在 WARN Task（BEST_EFFORT 降级等）；终态、非错误。 */
    WARN("警告完成", true, false),
    FAILED("失败", true, true),
    PENDING_ARBITRATION("待裁决", true, false),
    SKIPPED("跳过", true, false),
    CANCELLED("已取消", true, false);

    private final String label;
    private final boolean isTerminal;
    private final boolean isError;

    PipelineRunStatus(String label, boolean isTerminal, boolean isError) {
        this.label = label;
        this.isTerminal = isTerminal;
        this.isError = isError;
    }

    public String getLabel() { return label; }
    public boolean isTerminal() { return isTerminal; }
    public boolean isError() { return isError; }

    /** 是否活跃（阻塞同一 Job 创建新 Run；CANCELLING 属于活动态） */
    public static boolean isActive(String status) {
        return QUEUED.name().equals(status)
                || RUNNING.name().equals(status)
                || CANCELLING.name().equals(status);
    }

    /**
     * 活跃状态名列表 — 集中供给 existsByJobIdAndStatusIn / findByStatusIn /
     * ux_pipeline_runs_active 部分唯一索引，避免 IN ('QUEUED','RUNNING',...) 字符串散落。
     */
    public static List<String> activeStatusNames() {
        return List.of(QUEUED.name(), RUNNING.name(), CANCELLING.name());
    }

    /**
     * 是否可恢复（continue/retry 语义）— PLUGIN-03A.1 六：按真实语义显式枚举，
     * 不再依赖"所有非 CANCELLED 终态都 recoverable"的隐式判断。
     * <ul>
     *   <li>FAILED / SKIPPED / SUCCESS / WARN — 可 continue/retry（WARN 是完成但存在
     *       警告 Task，continue 语义与 SUCCESS 一致：只处理未完成/失败文件）；</li>
     *   <li>PENDING_ARBITRATION — 不走本入口（resume 有专用 activateRunForResume）；</li>
     *   <li>CANCELLED — 用户明确的取消决定，不可恢复（DEV-06A）。</li>
     * </ul>
     */
    public boolean isRecoverable() {
        return this == FAILED || this == SKIPPED || this == SUCCESS || this == WARN;
    }
}
