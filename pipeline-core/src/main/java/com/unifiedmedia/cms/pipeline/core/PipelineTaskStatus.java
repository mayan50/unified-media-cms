package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

/**
 * 流水线任务状态 — PipelineTask 实体的状态生命周期。
 */
@Getter
public enum PipelineTaskStatus {
    PENDING("待执行", false, false),
    QUEUED("排队中", false, false),
    RUNNING("执行中", false, false),
    SUCCESS("成功", true, false),
    WARN("警告", true, false),
    FAILED("失败", true, true),
    SKIPPED("跳过", true, false),
    PENDING_ARBITRATION("待裁决", true, false),
    /** 已取消（DEV-06A）：终态、非错误状态；由所属 Run 的 CANCELLING 推进而来 */
    CANCELLED("已取消", true, false);

    /** 中文标签 */
    private final String label;
    /** 是否为终态（不会再变化） */
    private final boolean isTerminal;
    /** 是否为错误状态 */
    private final boolean isError;

    PipelineTaskStatus(String label, boolean isTerminal, boolean isError) {
        this.label = label;
        this.isTerminal = isTerminal;
        this.isError = isError;
    }
}
