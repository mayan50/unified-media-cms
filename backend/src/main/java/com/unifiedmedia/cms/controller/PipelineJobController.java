package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.JobSubmitRequest;
import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.dto.TriggerCapabilities;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.run.RunDetailDTO;
import com.unifiedmedia.cms.pipeline.run.StartRunResponse;
import com.unifiedmedia.cms.pipeline.run.RunSummaryDTO;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.PipelineTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/pipeline/jobs")
public class PipelineJobController {

    private final PipelineJobService jobService;
    private final PipelineRunService runService;
    private final PipelineRunExecutor runExecutor;
    private final PipelineTaskService taskService;
    private final StorageNodeRepository storageNodeRepository;
    private final StorageAdapterRegistry storageAdapterRegistry;

    public PipelineJobController(PipelineJobService jobService,
                                 PipelineRunService runService,
                                 PipelineRunExecutor runExecutor,
                                 PipelineTaskService taskService,
                                 StorageNodeRepository storageNodeRepository) {
        this(jobService, runService, runExecutor, taskService, storageNodeRepository, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PipelineJobController(PipelineJobService jobService,
                                 PipelineRunService runService,
                                 PipelineRunExecutor runExecutor,
                                 PipelineTaskService taskService,
                                 StorageNodeRepository storageNodeRepository,
                                 StorageAdapterRegistry storageAdapterRegistry) {
        this.jobService = jobService;
        this.runService = runService;
        this.runExecutor = runExecutor;
        this.taskService = taskService;
        this.storageNodeRepository = storageNodeRepository;
        this.storageAdapterRegistry = storageAdapterRegistry;
    }

    @PostMapping
    public ResponseEntity<PipelineJobResponse> createJob(@RequestBody JobSubmitRequest req) {
        throw TemplateController.retired();
    }

    /**
     * 启动 Job（DEV-03）：同步事务创建新 Run（快照 + 并发防护），
     * 事务提交后异步执行，立即返回真实 runId。
     * 已有活跃 Run → 409。
     */
    @PostMapping("/{jobId}/start")
    public ResponseEntity<?> startJob(@PathVariable UUID jobId) {
        if (!jobService.getJob(jobId).isPresent()) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", "Job not found: " + jobId));
        }
        PipelineRun run;
        try {
            // startRun 事务在返回时提交；之后才调度异步执行（提交后语义）
            run = jobService.startRun(jobId, com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        } catch (PipelineRunService.ActiveRunExistsException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", e.getMessage()));
        }
        boolean submitted = runExecutor.dispatch("start", run.getId(), null,
                () -> runExecutor.executeRun(run.getId()));
        if (!submitted) {
            // ★ DEV-06C.3：status 反映派发后真实 Run 终态（取消竞态 → CANCELLING/CANCELLED 而非 FAILED）
            String finalRunStatus = readRunStatus(run.getId());
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable", "message", "start 异步任务提交被拒绝",
                    "jobId", jobId.toString(), "runId", run.getId().toString(),
                    "status", finalRunStatus));
        }
        return ResponseEntity.ok(new StartRunResponse(jobId, run.getId(),
                com.unifiedmedia.cms.entity.PipelineRunStatus.QUEUED.name()));
    }

    /**
     * 继续 Job 的最新 Run（不创建新 Run，使用原 Run 快照）。
     * 无 Run 或活跃 Run 冲突 → 409。
     */
    /**
     * 继续 Job 的最新 Run（DEV-03.1）：原子激活（行锁并发保护，清空过时终态字段）→
     * 提交后异步执行；只处理失败/未完成/尚未创建的文件。活跃 Run 存在 → 409。
     */
    @PostMapping("/{jobId}/continue")
    public ResponseEntity<?> continueJob(@PathVariable UUID jobId) {
        if (!jobService.getJob(jobId).isPresent()) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", "Job not found: " + jobId));
        }
        com.unifiedmedia.cms.entity.PipelineRun run;
        try {
            // activateRun 事务在返回时提交；之后才调度异步执行（提交后语义）
            run = jobService.continueLatestRun(jobId);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        } catch (PipelineRunService.ActiveRunExistsException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", e.getMessage()));
        }
        boolean submitted = runExecutor.dispatch("continue", run.getId(), null,
                () -> runExecutor.executeRun(run.getId()));
        if (!submitted) {
            // ★ DEV-06C.3：status 反映派发后真实 Run 终态（取消竞态 → CANCELLING/CANCELLED 而非 FAILED）
            String finalRunStatus = readRunStatus(run.getId());
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable", "message", "continue 异步任务提交被拒绝",
                    "jobId", jobId.toString(), "runId", run.getId().toString(),
                    "status", finalRunStatus));
        }
        return ResponseEntity.ok(new StartRunResponse(jobId, run.getId(),
                com.unifiedmedia.cms.entity.PipelineRunStatus.RUNNING.name()));
    }

    @PostMapping("/{jobId}/stop")
    public ResponseEntity<Map<String, Object>> stopJob(@PathVariable UUID jobId) {
        var result=jobService.stopJob(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "runId", result.getRunId(), "status", result.getStatus().name()));
    }

    /**
     * DEV-06C.3：读取 Run 当前权威状态（DB 唯一取消权威）— 503 响应体不再硬编码 FAILED。
     * Run 已消失 / 查询异常 → FAILED（保持旧行为兜底）。
     */
    private String readRunStatus(UUID runId) {
        try {
            return runService.getRun(runId).status();
        } catch (Exception e) {
            return com.unifiedmedia.cms.entity.PipelineRunStatus.FAILED.name();
        }
    }

    /**
     * reset（DEV-03）：兼容接口，只清理 Job 兼容状态投影，不删除任何运行历史。
     */
    @PostMapping("/{jobId}/reset")
    public ResponseEntity<Map<String, Object>> resetJob(@PathVariable UUID jobId) {
        jobService.resetJob(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "status", "PENDING"));
    }

    @PutMapping("/{jobId}")
    public ResponseEntity<PipelineJobResponse> updateJob(@PathVariable UUID jobId, @RequestBody Map<String, Object> body) {
        // Record naming remains available; old input/trigger/node configuration editing does not.
        if (!java.util.Set.of("name").containsAll(body.keySet())) throw TemplateController.retired();
        jobService.updateJob(jobId, body);
        return jobService.getJob(jobId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{jobId}")
    public ResponseEntity<?> deleteJob(@PathVariable UUID jobId,
            @RequestParam(required = false, defaultValue = "false") boolean deleteAssets,
            @RequestParam(required = false, defaultValue = "false") boolean deleteSourceFiles) {
        try {
            jobService.deleteJob(jobId, deleteAssets, deleteSourceFiles);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/count")
    public ResponseEntity<Map<String, Object>> getPendingCount() {
        return ResponseEntity.ok(jobService.getPendingCount());
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listJobs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return ResponseEntity.ok(jobService.getJobsPaged(page, size, search, status, sort));
    }

    @GetMapping("/trigger-capabilities")
    public ResponseEntity<TriggerCapabilities> getTriggerCapabilities(
            @RequestParam UUID storageNodeId) {
        StorageNode node = storageNodeRepository.findById(storageNodeId).orElseThrow();
        String pt = node.getProviderType();
        TriggerCapabilities caps = buildCapabilities(pt);
        return ResponseEntity.ok(caps);
    }

    private TriggerCapabilities buildCapabilities(String providerType) {
        StorageAdapter.WatchCapabilities caps;
        try {
            caps = storageAdapterRegistry.getAdapter(providerType).watchCapabilities();
        } catch (RuntimeException unavailable) {
            caps = new StorageAdapter.WatchCapabilities(
                    List.of("POLL"), 300, 60, "默认使用轮询模式。", false, null);
        }
        return TriggerCapabilities.builder()
                .providerType(providerType)
                .supportedWatchModes(caps.supportedWatchModes())
                .defaultIntervalSeconds(caps.defaultIntervalSeconds())
                .minIntervalSeconds(caps.minIntervalSeconds())
                .recommendation(caps.recommendation())
                .webhookSupported(caps.webhookSupported())
                .webhookDocUrl(caps.webhookDocUrl())
                .build();
    }

    @GetMapping("/{jobId}")
    public ResponseEntity<PipelineJobResponse> getJob(@PathVariable UUID jobId) {
        return jobService.getJob(jobId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    /**
     * 兼容接口：默认返回该 Job 最新 Run 的任务；没有 Run 时返回空分页。
     * 可选 runId 参数（必须校验该 Run 属于该 Job）。
     */
    @GetMapping("/{jobId}/tasks")
    public ResponseEntity<?> getJobTasks(
            @PathVariable UUID jobId,
            @RequestParam(required = false) UUID runId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        if (!jobService.getJob(jobId).isPresent()) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", "Job not found: " + jobId));
        }
        UUID effectiveRunId;
        if (runId != null) {
            try {
                effectiveRunId = runService.getRunForJob(jobId, runId).getId();
            } catch (IllegalArgumentException e) {
                return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", e.getMessage()));
            }
        } else {
            effectiveRunId = runService.getLatestRun(jobId).map(PipelineRun::getId).orElse(null);
        }
        if (effectiveRunId == null) {
            // 无 Run：空分页（兼容旧分页结构）
            return ResponseEntity.ok(Map.of("items", List.of(), "total", 0,
                    "page", page, "size", size));
        }
        return ResponseEntity.ok(taskService.getRunTasksPaged(effectiveRunId, page, size));
    }

    // ==================== Run API（DEV-03） ====================

    /** GET /api/pipeline/jobs/{jobId}/runs — Run 列表，按 createdAt desc 分页 */
    @GetMapping("/{jobId}/runs")
    public ResponseEntity<?> getJobRuns(
            @PathVariable UUID jobId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        try {
            return ResponseEntity.ok(runService.getRunsPaged(jobId, page, size));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", e.getMessage()));
        }
    }
}
