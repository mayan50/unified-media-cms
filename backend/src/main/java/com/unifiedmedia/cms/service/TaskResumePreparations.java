package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/**
 * 内置的任务恢复前状态清理策略集合：
 * <ol>
 *   <li>失败重试（{@code FAILED}）：清除上次错误信息；</li>
 *   <li>各人工审核服务（如文档用途确认、目标文件冲突及未来新增审核）可各自实现 {@link TaskResumePreparation} 并调用 {@link #clearWaitingOutcome}；</li>
 *   <li>兜底选源/资料仲裁：标记 {@code ARBITRATION_RESOLVED}（保留 {@code organizationOutcome.waiting} 供下游推进）。</li>
 * </ol>
 */
public final class TaskResumePreparations {
    private TaskResumePreparations() {}

    /** 清除 {@code organizationOutcome["waiting"]} 负载的公共工具方法，供各类人工确认恢复策略复用。 */
    public static void clearWaitingOutcome(PipelineTask task) {
        if (task != null && task.getOrganizationOutcome() != null && task.getOrganizationOutcome().containsKey("waiting")) {
            var outcome = new LinkedHashMap<>(task.getOrganizationOutcome());
            outcome.remove("waiting");
            task.setOrganizationOutcome(outcome);
        }
    }

    /** 供非 Spring 构造的单测使用，保持与容器内完全一致的默认策略顺序。 */
    public static List<TaskResumePreparation> defaults() {
        return List.of(
                new FailedRetryPreparation(),
                forWaitingKinds(Set.of("DOCUMENT_PURPOSE", "TARGET_CONFLICT")),
                new ScrapeArbitrationFallbackPreparation()
        );
    }

    /** 按 waitingKind 集合构造“清理 organizationOutcome.waiting”策略。 */
    public static TaskResumePreparation forWaitingKinds(Set<String> kinds) {
        Set<String> allowed = Set.copyOf(kinds);
        return new TaskResumePreparation() {
            @Override
            public boolean supports(PipelineTask task, String previousStatus, String waitingKind) {
                return waitingKind != null && allowed.contains(waitingKind);
            }

            @Override
            public void prepare(PipelineTask task, String waitingKind) {
                clearWaitingOutcome(task);
            }
        };
    }

    @Component
    @Order(10)
    public static final class FailedRetryPreparation implements TaskResumePreparation {
        @Override
        public boolean supports(PipelineTask task, String previousStatus, String waitingKind) {
            return PipelineTaskStatus.FAILED.name().equals(previousStatus);
        }

        @Override
        public void prepare(PipelineTask task, String waitingKind) {
            task.setErrorMessage(null);
        }
    }

    @Component
    @Order(Ordered.LOWEST_PRECEDENCE)
    public static final class ScrapeArbitrationFallbackPreparation implements TaskResumePreparation {
        @Override
        public boolean supports(PipelineTask task, String previousStatus, String waitingKind) {
            return true;
        }

        @Override
        public void prepare(PipelineTask task, String waitingKind) {
            task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
        }
    }
}
