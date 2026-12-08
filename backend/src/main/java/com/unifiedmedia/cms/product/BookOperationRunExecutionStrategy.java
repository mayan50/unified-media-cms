package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationException;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.run.RunExecutionStrategy;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;

/** 图书独立操作（格式转换、封面刷新等）运行期执行策略。 */
@Component
@Order(10)
@RequiredArgsConstructor
public class BookOperationRunExecutionStrategy implements RunExecutionStrategy {

    private final BookOperationExecution bookOperations;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunService runService;

    @Override
    public boolean supports(PipelineRun run) {
        return run != null && run.getBookOperation() != null;
    }

    @Override
    public void execute(PipelineRun run, UUID onlyTaskId) {
        try {
            bookOperations.execute(run.getId(), Objects.requireNonNull(run.getExecutionOwner()), onlyTaskId);
        } catch (PipelineCancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException failure) {
            // 独立操作只有单一目标：onlyTaskId 为空时定位该 Run 唯一任务，
            // 在 begin 之前被拒绝也算"本次尝试的目标自身失败" → FAILED（非 CANCELLED）。
            UUID targetId = onlyTaskId != null ? onlyTaskId : taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())
                    .stream().findFirst().map(PipelineTask::getId).orElse(null);
            runService.failAttemptedTask(run.getId(), targetId, failure.getMessage());
            throw failure;
        }
    }
}
