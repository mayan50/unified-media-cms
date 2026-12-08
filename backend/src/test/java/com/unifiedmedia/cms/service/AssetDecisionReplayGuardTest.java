package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineAssetDecision;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.repository.PipelineAssetDecisionRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 封面裁决的凭据发放在生成端的反例回归（复核 P2-2）。
 *
 * <p>真实故障：{@code resolveBatch} 对旧封面请求的<b>同结果幂等重放</b>（没有写入任何
 * 新决策，{@code resolutions} 为空）在 {@code remaining == 0} 时仍无条件
 * {@link ResumeCredential#grant}——旧请求给任务当前所处的新等待阶段（例如必填资料）
 * 发出了"已确认"凭据，用户没有确认过的阶段变得可以自动续跑。
 *
 * <p>契约：只有<b>本次实际完成当前等待阶段的新决策</b>才发凭据；旧请求重放保持
 * no-op——不新发凭据、不替换已存在的合法凭据、不激活。本测试用真实
 * {@code AssetDecisionService.resolveBatch} 与受控仓库状态（同一锁序的 mock）复现。
 */
class AssetDecisionReplayGuardTest {

    private PipelineAssetDecisionRepository decisions;
    private PipelineTaskRepository tasks;
    private PipelineRunRepository runs;
    private com.unifiedmedia.cms.pipeline.run.PipelineRunService activator;
    private AssetDecisionService service;

    private UUID taskId;
    private UUID jobId;
    private UUID runId;

    @BeforeEach
    void setUp() {
        decisions = mock(PipelineAssetDecisionRepository.class);
        tasks = mock(PipelineTaskRepository.class);
        runs = mock(PipelineRunRepository.class);
        activator = mock(com.unifiedmedia.cms.pipeline.run.PipelineRunService.class);
        service = new AssetDecisionService(decisions, tasks, runs, new ObjectMapper(), activator);

        taskId = UUID.randomUUID();
        jobId = UUID.randomUUID();
        runId = UUID.randomUUID();
    }

    /** 任务停在指定等待阶段（无凭据）；Run 正被同作业其他任务执行。 */
    private PipelineTask taskWaiting(String kind) {
        PipelineTask task = PipelineTask.builder()
                .id(taskId).jobId(jobId).runId(runId)
                .status("PENDING_ARBITRATION")
                .organizationOutcome(new LinkedHashMap<>(Map.of("waiting", Map.of("kind", kind))))
                .build();
        var locator = mock(PipelineTaskRepository.RunJobLocator.class);
        when(locator.getJobId()).thenReturn(jobId);
        when(locator.getRunId()).thenReturn(runId);
        when(tasks.findRunJobLocatorById(taskId)).thenReturn(Optional.of(locator));
        when(runs.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        var run = PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.RUNNING).build();
        when(runs.lockById(runId)).thenReturn(Optional.of(run));
        when(tasks.lockById(taskId)).thenReturn(Optional.of(task));
        return task;
    }

    @Test
    void replayingAnOldCoverResolutionGrantsNoCredentialForTheNextWaitingPhase() {
        // 任务已进入"必填资料"等待（用户尚未确认），行上没有任何凭据
        var task = taskWaiting("METADATA");
        assertThat(ResumeCredential.holds(task)).isFalse();

        // 旧封面阶段已 DISMISSED 的裁决，用户（或重放的旧请求）再次提交完全相同的结果
        var old = PipelineAssetDecision.builder()
                .id(UUID.randomUUID()).taskId(taskId).runId(runId)
                .decisionId("old-cover")
                .status(PipelineAssetDecision.DecisionStatus.DISMISSED)
                .build();
        when(decisions.lockByTaskIdAndDecisionIdInOrderByDecisionId(taskId, List.of("old-cover")))
                .thenReturn(List.of(old));
        when(decisions.countByTaskIdAndStatus(taskId, PipelineAssetDecision.DecisionStatus.PENDING))
                .thenReturn(0L);

        var result = service.resolveBatch(taskId, List.of(new AssetDecisionService.ResolveRequest(
                "old-cover", List.of(), true, old.getId())));

        // 幂等结果语义保留：同结果重放不产生任何新决策写入
        assertThat(result.affected()).isEmpty();
        // 重放保持 no-op：不给"资料等待"发凭据，不替换/伪造任何授权，不激活
        assertThat(ResumeCredential.idOf(task)).isNull();
        assertThat(ResumeCredential.holds(task)).isFalse();
        assertThat(RunResumeHandover.awaitsResume(task)).isFalse();
        assertThat(result.activated()).isFalse();
        verify(activator, never()).activateLockedForResume(any(), any(), any());
    }

    @Test
    void resolvingARealNewCoverBatchStillGrantsTheCredentialExactlyOnce() {
        // 正向对照：用户对"封面等待"阶段提交了真实的新决策（本轮全部槽位确认完毕）
        var task = taskWaiting("COVER");
        var pending = PipelineAssetDecision.builder()
                .id(UUID.randomUUID()).taskId(taskId).runId(runId)
                .decisionId("cover-1")
                .status(PipelineAssetDecision.DecisionStatus.PENDING)
                .requiredSlot(false)
                .build();
        when(decisions.lockByTaskIdAndDecisionIdInOrderByDecisionId(taskId, List.of("cover-1")))
                .thenReturn(List.of(pending));
        when(decisions.countByTaskIdAndStatus(taskId, PipelineAssetDecision.DecisionStatus.PENDING))
                .thenReturn(0L);

        var result = service.resolveBatch(taskId, List.of(new AssetDecisionService.ResolveRequest(
                "cover-1", List.of(), true, pending.getId())));

        assertThat(result.affected()).hasSize(1);
        assertThat(pending.getStatus()).isEqualTo(PipelineAssetDecision.DecisionStatus.DISMISSED);
        // 真实的新决策照常发出绑定"封面等待"的续跑凭据；Run 正忙所以留在行上待接手
        assertThat(ResumeCredential.holds(task)).isTrue();
        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("COVER");
        assertThat(RunResumeHandover.awaitsResume(task)).isTrue();
        assertThat(result.activated()).isFalse();
    }
}
