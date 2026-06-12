package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

/**
 * 运维任务批次状态 — SysOpsJob 的状态生命周期。
 */
@Getter
public enum OpsJobStatus {
    PENDING("等待中", false, false),
    RUNNING("迁移中", false, false),
    COMPLETED("已完成", true, false),
    COMPLETED_WITH_ERRORS("完成(有错误)", true, false),
    FAILED("失败", true, true),
    PAUSED("已暂停", false, false),
    CANCELLED("已取消", true, false);

    private final String label;
    private final boolean isTerminal;
    private final boolean isError;

    OpsJobStatus(String label, boolean isTerminal, boolean isError) {
        this.label = label;
        this.isTerminal = isTerminal;
        this.isError = isError;
    }
}
