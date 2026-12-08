package com.unifiedmedia.cms.pipeline.executor;

import java.util.UUID;

/**
 * 目标路径存在同名文件且无法低成本确认内容一致、当前策略要求询问用户时抛出；
 * 任务将停在 {@code PENDING_ARBITRATION}（{@code waiting.kind = TARGET_CONFLICT}）等待用户选择。
 */
public final class TargetConflictPendingException extends RuntimeException {

    public record ConflictSnapshot(
            UUID storageNodeId,
            String plannedDestination,
            String canonicalDestination,
            String fileName,
            String inputHash,
            long incomingSize,
            String incomingModifiedAt,
            long existingSize,
            String existingModifiedAt,
            Boolean contentMatches,
            String decision
    ) {}

    private final ConflictSnapshot snapshot;

    public TargetConflictPendingException(ConflictSnapshot snapshot) {
        super("目标位置已存在同名文件，等待确认处理方式");
        this.snapshot = snapshot;
    }

    public ConflictSnapshot snapshot() {
        return snapshot;
    }
}
