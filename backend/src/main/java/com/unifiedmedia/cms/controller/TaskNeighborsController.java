package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.PipelineTaskService;
import com.unifiedmedia.cms.entity.PipelineTask;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

/** Adjacent files in the task's authoritative run; no first-page/100-file cutoff or client run override. */
@RestController @RequestMapping("/api/pipeline/tasks") @RequiredArgsConstructor
public class TaskNeighborsController {
    private final PipelineTaskRepository tasks;
    private final JdbcTemplate jdbc;
    private final PipelineTaskService taskQueries;
    public record Neighbor(UUID id,String filePath,String status,String displayFileName) {}
    public record Neighbors(
            Neighbor previous,
            Neighbor next,
            Neighbor previousPending,
            Neighbor nextPending,
            int remainingPendingCount) {
        public Neighbors(Neighbor previous, Neighbor next) {
            this(previous, next, null, null, 0);
        }
    }
    @GetMapping("/{id}/neighbors")
    public Neighbors neighbors(@PathVariable UUID id) {
        var task=tasks.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"任务记录不存在"));
        // Use the same saved-version / observation / frozen-input names as the task page,
        // including failures before parsing. Neither neighbor requires a cloud lookup.
        org.springframework.jdbc.core.RowMapper<Neighbor> readNeighbor=(rs,index)-> {
            UUID neighborId=rs.getObject("id",UUID.class);
            String name=taskQueries.getTask(neighborId).map(PipelineTask::getDisplayFileName).orElse(null);
            return new Neighbor(neighborId,rs.getString("file_path"),rs.getString("status"),name);
        };
        var previous=jdbc.query("SELECT id,file_path,status FROM pipeline_tasks WHERE run_id=? AND (created_at,id)<(?,?) ORDER BY created_at DESC,id DESC LIMIT 1",
            readNeighbor,task.getRunId(),java.sql.Timestamp.valueOf(task.getCreatedAt()),id);
        var next=jdbc.query("SELECT id,file_path,status FROM pipeline_tasks WHERE run_id=? AND (created_at,id)>(?,?) ORDER BY created_at ASC,id ASC LIMIT 1",
            readNeighbor,task.getRunId(),java.sql.Timestamp.valueOf(task.getCreatedAt()),id);

        // B04：同一 Run 内真正待裁决的上一条/下一条（严格跳过已完成/失败/处理中以及已提交排队续跑的条目）
        List<UUID> pendingIds = task.getRunId() == null ? List.of() : jdbc.query(
                "SELECT id FROM pipeline_tasks WHERE run_id=? AND status='PENDING_ARBITRATION' ORDER BY created_at ASC,id ASC",
                (rs, idx) -> rs.getObject("id", UUID.class),
                task.getRunId());
        Neighbor previousPending = null;
        Neighbor nextPending = null;
        int remainingPendingCount = 0;
        if (!pendingIds.isEmpty()) {
            Map<UUID, PipelineTask> byId = new HashMap<>();
            for (PipelineTask candidate : tasks.findAllById(pendingIds)) {
                byId.put(candidate.getId(), candidate);
            }
            List<PipelineTask> before = new ArrayList<>();
            List<PipelineTask> after = new ArrayList<>();
            for (UUID candidateId : pendingIds) {
                if (id.equals(candidateId)) continue;
                PipelineTask candidate = byId.get(candidateId);
                if (candidate == null
                        || !"PENDING_ARBITRATION".equals(candidate.getStatus())
                        || com.unifiedmedia.cms.service.RunResumeHandover.awaitsResume(candidate)) {
                    continue;
                }
                remainingPendingCount++;
                int cmp = compareOrder(candidate, task);
                if (cmp < 0) before.add(candidate);
                else if (cmp > 0) after.add(candidate);
            }
            if (!before.isEmpty()) {
                previousPending = toNeighbor(before.get(before.size() - 1));
            }
            if (!after.isEmpty()) {
                nextPending = toNeighbor(after.get(0));
            } else if (!before.isEmpty()) {
                // 到达末尾时回绕到本批次最早的待裁决项，方便一次性清完混态批次
                nextPending = toNeighbor(before.get(0));
            }
        }

        return new Neighbors(
                previous.isEmpty()?null:previous.get(0),
                next.isEmpty()?null:next.get(0),
                previousPending,
                nextPending,
                remainingPendingCount);
    }

    private Neighbor toNeighbor(PipelineTask candidate) {
        String name = taskQueries.getTask(candidate.getId()).map(PipelineTask::getDisplayFileName).orElse(null);
        return new Neighbor(candidate.getId(), candidate.getFilePath(), candidate.getStatus(), name);
    }

    private static int compareOrder(PipelineTask a, PipelineTask b) {
        if (a.getCreatedAt() != null && b.getCreatedAt() != null) {
            int cmp = a.getCreatedAt().compareTo(b.getCreatedAt());
            if (cmp != 0) return cmp;
        }
        return a.getId().compareTo(b.getId());
    }
}
