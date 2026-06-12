package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.JobSubmitRequest;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.pipeline.engine.PipelineGraphParser;
import com.unifiedmedia.cms.service.PipelineTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/pipeline/jobs")
@RequiredArgsConstructor
public class PipelineJobController {

    private final PipelineJobService jobService;
    private final PipelineTaskService taskService;
    private final PipelineGraphParser graphParser;

    @PostMapping
    public ResponseEntity<PipelineJob> createJob(@RequestBody JobSubmitRequest req) {
        return ResponseEntity.ok(jobService.submitJob(req.getName(), req.getTemplateId(), req.getInputPath(), req.getOutputPath(), req.getSourceFileAction()));
    }

    @PostMapping("/{jobId}/start")
    public ResponseEntity<Map<String, Object>> startJob(@PathVariable UUID jobId) {
        // 同步状态校验：只有 PENDING 的 Job 可以启动
        PipelineJob job = jobService.getJob(jobId).orElseThrow();
        if (!PipelineTaskStatus.PENDING.name().equals(job.getStatus())) {
            return ResponseEntity.status(409).body(Map.of("error", "Job cannot be started in status: " + job.getStatus() + ". Use continue or reset first."));
        }
        jobService.startJob(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "status", PipelineTaskStatus.RUNNING.name()));
    }

    @PostMapping("/{jobId}/continue")
    public ResponseEntity<Map<String, Object>> continueJob(@PathVariable UUID jobId) {
        // 同步状态校验：只有 SUCCESS（有待裁决任务）或 FAILED 的 Job 可以继续
        PipelineJob job = jobService.getJob(jobId).orElseThrow();
        String status = job.getStatus();
        if (!PipelineTaskStatus.SUCCESS.name().equals(status)
                && !PipelineTaskStatus.FAILED.name().equals(status)) {
            return ResponseEntity.status(409).body(Map.of("error", "Job cannot be continued in status: " + status));
        }
        jobService.continueJob(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "status", PipelineTaskStatus.RUNNING.name()));
    }

    @PostMapping("/{jobId}/stop")
    public ResponseEntity<Map<String, Object>> stopJob(@PathVariable UUID jobId) {
        jobService.stopJob(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "status", PipelineTaskStatus.FAILED.name()));
    }

    @PostMapping("/{jobId}/reset")
    public ResponseEntity<Map<String, Object>> resetJob(@PathVariable UUID jobId) {
        jobService.resetJob(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "status", PipelineTaskStatus.PENDING.name()));
    }

    @PutMapping("/{jobId}")
    public ResponseEntity<PipelineJob> updateJob(@PathVariable UUID jobId, @RequestBody Map<String, Object> body) {
        jobService.updateJob(jobId, body);
        return jobService.getJob(jobId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{jobId}")
    public ResponseEntity<Void> deleteJob(@PathVariable UUID jobId,
            @RequestParam(required = false, defaultValue = "false") boolean deleteAssets,
            @RequestParam(required = false, defaultValue = "false") boolean deleteSourceFiles) {
        jobService.deleteJob(jobId, deleteAssets, deleteSourceFiles);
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

    @GetMapping("/{jobId}")
    public ResponseEntity<PipelineJob> getJob(@PathVariable UUID jobId) {
        return jobService.getJob(jobId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/validate-graph")
    public ResponseEntity<Map<String, Object>> validateGraph(@RequestBody Map<String, Object> graphJson) {
        PipelineGraphParser.DagResult result = graphParser.parseAndValidate(graphJson);
        return ResponseEntity.ok(Map.of("status", "OK", "message", "图结构合法，无死循环",
                "nodeCount", result.nodes().size(), "topoSorted", result.sorted()));
    }

    @GetMapping("/{jobId}/tasks")
    public ResponseEntity<Map<String, Object>> getJobTasks(
            @PathVariable UUID jobId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(taskService.getTasksPaged(jobId, page, size));
    }
}
