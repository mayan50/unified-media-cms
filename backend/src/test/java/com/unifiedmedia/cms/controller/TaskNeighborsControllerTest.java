package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.PipelineTaskService;
import com.unifiedmedia.cms.service.ResumeCredential;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * B04 混态批次连续裁决导航回归：
 * - previous / next 保留原有相邻任务行为；
 * - nextPending / previousPending / remainingPendingCount 严格跳过已完成、失败、处理中以及已提交排队续跑（resumeQueued）的任务，
 *   直接落到下一条真正待裁决的任务，末尾可回绕到同批次最早待裁决项。
 */
class TaskNeighborsControllerTest {

    @Test
    @SuppressWarnings("unchecked")
    void mixedStatusBatchSkipsNonPendingAndQueuedResumeTasks() {
        UUID runId = UUID.randomUUID();
        LocalDateTime base = LocalDateTime.of(2026, 11, 29, 10, 0, 0);

        PipelineTask t1Pending = task(runId, "/books/1-pending.txt", "PENDING_ARBITRATION", base.plusSeconds(1), false);
        PipelineTask t2Success = task(runId, "/books/2-done.txt", "SUCCESS", base.plusSeconds(2), false);
        PipelineTask t3Queued = task(runId, "/books/3-queued.txt", "PENDING_ARBITRATION", base.plusSeconds(3), true);
        PipelineTask t4Failed = task(runId, "/books/4-failed.txt", "FAILED", base.plusSeconds(4), false);
        PipelineTask t5Pending = task(runId, "/books/5-pending-next.txt", "PENDING_ARBITRATION", base.plusSeconds(5), false);

        Map<UUID, PipelineTask> all = Map.of(
                t1Pending.getId(), t1Pending,
                t2Success.getId(), t2Success,
                t3Queued.getId(), t3Queued,
                t4Failed.getId(), t4Failed,
                t5Pending.getId(), t5Pending
        );

        PipelineTaskRepository repo = mock(PipelineTaskRepository.class);
        when(repo.findById(any())).thenAnswer(inv -> Optional.ofNullable(all.get(inv.getArgument(0))));
        when(repo.findAllById(any())).thenAnswer(inv -> {
            List<PipelineTask> out = new ArrayList<>();
            for (UUID id : (Iterable<UUID>) inv.getArgument(0)) {
                if (all.containsKey(id)) out.add(all.get(id));
            }
            return out;
        });

        PipelineTaskService queries = mock(PipelineTaskService.class);
        when(queries.getTask(any())).thenAnswer(inv -> Optional.ofNullable(all.get(inv.getArgument(0))));

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(contains("(created_at,id)<(?,?)"), any(RowMapper.class), any(), any(), any()))
                .thenReturn(List.of());
        when(jdbc.query(contains("(created_at,id)>(?,?)"), any(RowMapper.class), any(), any(), any()))
                .thenReturn(List.of(new TaskNeighborsController.Neighbor(t2Success.getId(), t2Success.getFilePath(), "SUCCESS", "2-done.txt")));
        when(jdbc.query(contains("status='PENDING_ARBITRATION'"), any(RowMapper.class), eq(runId)))
                .thenReturn(List.of(t1Pending.getId(), t3Queued.getId(), t5Pending.getId()));

        var controller = new TaskNeighborsController(repo, jdbc, queries);

        // 从 t1 查询：相邻 next 是 t2（SUCCESS），但 nextPending 直接跳过 t2(SUCCESS)、t3(已排队)、t4(FAILED) 落到 t5！
        var fromT1 = controller.neighbors(t1Pending.getId());
        assertThat(fromT1.next().id()).isEqualTo(t2Success.getId());
        assertThat(fromT1.previousPending()).isNull();
        assertThat(fromT1.nextPending()).isNotNull();
        assertThat(fromT1.nextPending().id()).isEqualTo(t5Pending.getId());
        assertThat(fromT1.remainingPendingCount()).isEqualTo(1);

        // 从 t5 查询：末尾回绕到本批次仍在等待的 t1，previousPending 也是 t1，严格忽略已排队的 t3
        var fromT5 = controller.neighbors(t5Pending.getId());
        assertThat(fromT5.previousPending()).isNotNull();
        assertThat(fromT5.previousPending().id()).isEqualTo(t1Pending.getId());
        assertThat(fromT5.nextPending()).isNotNull();
        assertThat(fromT5.nextPending().id()).isEqualTo(t1Pending.getId());
        assertThat(fromT5.remainingPendingCount()).isEqualTo(1);
    }

    private static PipelineTask task(UUID runId, String path, String status, LocalDateTime createdAt, boolean queuedResume) {
        PipelineTask t = PipelineTask.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .filePath(path)
                .status(status)
                .createdAt(createdAt)
                .organizationOutcome(new LinkedHashMap<>(Map.of("waiting", Map.of("kind", "SOURCE"))))
                .build();
        if (queuedResume) {
            ResumeCredential.grant(t);
        }
        return t;
    }
}
