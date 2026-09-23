package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

/**
 * 运维任务子项状态 — SysOpsTask 的状态生命周期。
 */
@Getter
public enum OpsTaskStatus {
    PENDING("等待", false, false),
    RUNNING("执行中", false, false),
    COMPLETED("完成", true, false),
    FAILED("失败", true, true),
    CANCELLED("已取消", true, false);

    private final String label;
    private final boolean isTerminal;
    private final boolean isError;

    OpsTaskStatus(String label, boolean isTerminal, boolean isError) {
        this.label = label;
        this.isTerminal = isTerminal;
        this.isError = isError;
    }
}
