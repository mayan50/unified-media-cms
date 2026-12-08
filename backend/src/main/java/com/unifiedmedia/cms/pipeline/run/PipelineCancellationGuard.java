package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * 取消检查器（DEV-06C.1）— 执行器安全检查点的只读查询入口。
 * <p>
 * ★ 权威事实源是数据库 Run 状态，不是内存 boolean / 线程中断标记 /
 * ConcurrentHashMap —— 进程内多实例、重启后语义一致。
 * <p>
 * 状态语义：
 * <ul>
 *   <li>{@code CANCELLING}：取消已请求 → {@link #throwIfCancellationRequested} 抛
 *       {@link PipelineCancellationException}；</li>
 *   <li>{@code CANCELLED}：已取消 → 同样停止继续执行；</li>
 *   <li>其他状态：正常返回（不取消）；</li>
 *   <li>Run 不存在：不能假装取消（返回 false / 不抛取消异常），
 *       按现有执行异常语义由调用方处理。</li>
 * </ul>
 * <p>
 * 查询使用只读状态投影（{@code SELECT r.status}），不把整条 Run 实体
 * 放进可能陈旧的持久化上下文。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineCancellationGuard {

    private final PipelineRunRepository runRepository;

    /**
     * 该 Run 是否已请求取消（CANCELLING / CANCELLED）。
     * Run 不存在 → false（不假装取消）。
     */
    public boolean isCancellationRequested(UUID runId) {
        return currentStatus(runId)
                .map(s -> s == PipelineRunStatus.CANCELLING || s == PipelineRunStatus.CANCELLED)
                .orElse(false);
    }

    /**
     * 取消已请求时抛出 {@link PipelineCancellationException}（协作式退出）；
     * Run 不存在或其他状态 → 正常返回。
     */
    public void throwIfCancellationRequested(UUID runId) {
        Optional<PipelineRunStatus> status = currentStatus(runId);
        if (status.isPresent()
                && (status.get() == PipelineRunStatus.CANCELLING
                || status.get() == PipelineRunStatus.CANCELLED)) {
            log.info("[CancellationGuard] run {} cancellation requested ({}), cooperative exit",
                    runId, status.get());
            throw new PipelineCancellationException(runId, status.get(),
                    "Run 取消已请求（" + status.get() + "），停止继续调度");
        }
    }

    /** 只读状态投影 —— 不加载 Run 实体、不污染持久化上下文 */
    private Optional<PipelineRunStatus> currentStatus(UUID runId) {
        return runRepository.findStatusById(runId);
    }
}
