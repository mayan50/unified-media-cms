package com.unifiedmedia.cms.pipeline.executor;

/**
 * 按用户配置或决定跳过目标同名文件写入时抛出；目标文件与原来源均保持不动。
 */
public final class TargetConflictSkippedException extends RuntimeException {
    private final String destination;

    public TargetConflictSkippedException(String destination) {
        super("目标位置已存在同名文件，已按策略跳过保存并保留现有文件");
        this.destination = destination;
    }

    public String destination() {
        return destination;
    }
}
