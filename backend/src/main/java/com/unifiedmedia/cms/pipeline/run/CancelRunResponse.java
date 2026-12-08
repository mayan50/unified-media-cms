package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.CancellationResult;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 取消 Run 成功响应（DEV-06B.2）— 稳定 DTO，不返回手工 Map、不暴露实体。
 * <p>
 * {@code status} 为 {@code PipelineRunStatus} 稳定枚举字符串：
 * QUEUED→CANCELLED（finishedAt 非空）、RUNNING→CANCELLING（finishedAt 为 null，
 * 真正停止由取消执行器 DEV-06C 在安全检查点完成）、幂等重复取消 transitioned=false。
 */
public record CancelRunResponse(
        UUID runId,
        UUID jobId,
        String status,
        LocalDateTime cancelRequestedAt,
        LocalDateTime finishedAt,
        String message,
        boolean transitioned,
        int cancelledTaskCount,
        int cancelledAttemptCount) {

    public static CancelRunResponse from(CancellationResult result) {
        return new CancelRunResponse(
                result.getRunId(),
                result.getJobId(),
                result.getStatus().name(),
                result.getCancelRequestedAt(),
                result.getFinishedAt(),
                result.getMessage(),
                result.isTransitioned(),
                result.getCancelledTaskCount(),
                result.getCancelledAttemptCount());
    }
}
