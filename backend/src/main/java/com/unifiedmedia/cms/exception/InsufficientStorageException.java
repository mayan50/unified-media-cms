package com.unifiedmedia.cms.exception;

import java.util.UUID;

/**
 * 存储容量熔断异常。
 * 当所有存储节点剩余容量均低于安全阈值时抛出。
 */
public class InsufficientStorageException extends RuntimeException {

    private final UUID targetNodeId;
    private final long requiredBytes;
    private final long availableBytes;

    public InsufficientStorageException(UUID targetNodeId, long requiredBytes, long availableBytes) {
        super(String.format("[FATAL] 所有存储节点容量均已触达安全红线，写操作已被拦截。" +
                "目标节点: %s, 需要: %d bytes, 可用: %d bytes",
                targetNodeId, requiredBytes, availableBytes));
        this.targetNodeId = targetNodeId;
        this.requiredBytes = requiredBytes;
        this.availableBytes = availableBytes;
    }

    public UUID getTargetNodeId() { return targetNodeId; }
    public long getRequiredBytes() { return requiredBytes; }
    public long getAvailableBytes() { return availableBytes; }
}
