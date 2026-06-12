package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.SysOpsJobDTO;
import com.unifiedmedia.cms.entity.SysOpsJob;
import com.unifiedmedia.cms.pipeline.core.OpsJobStatus;
import com.unifiedmedia.cms.entity.SysOpsTask;
import com.unifiedmedia.cms.repository.SysOpsJobRepository;
import com.unifiedmedia.cms.repository.SysOpsTaskRepository;
import com.unifiedmedia.cms.service.SysOpsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 系统运维 API。
 *
 * 提供后台运维操作入口：
 * - 存储节点间文件搬移（支持范围选项）
 * - Legacy Cover 迁移
 * - Job 暂停/恢复/取消
 * - Task 重试
 */
@Slf4j
@RestController
@RequestMapping("/api/ops")
@RequiredArgsConstructor
public class SysOpsController {

    private final SysOpsService sysOpsService;
    private final SysOpsJobRepository jobRepository;
    private final SysOpsTaskRepository taskRepository;

    // ─── Job 查询 ───

    @GetMapping("/jobs")
    public List<SysOpsJobDTO> listJobs() {
        return jobRepository.findAll().stream().map(this::toJobDTO).toList();
    }

    @GetMapping("/jobs/{id}")
    public SysOpsJobDTO getJob(@PathVariable UUID id) {
        SysOpsJob job = jobRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + id));
        return toJobDTO(job);
    }

    // ─── Job 创建 ───

    /**
     * 创建存储迁移 Job（支持范围选项）。
     * Body: { "sourceNodeId": "...", "targetNodeId": "...", "scope": "ALL" }
     * scope 可选值：ALL / FILES_ONLY / ATTACHMENTS_ONLY / CATEGORY:BOOK 等
     */
    @PostMapping("/jobs/migrate-storage")
    public SysOpsJobDTO createStorageMigrationJob(@RequestBody Map<String, String> body) {
        UUID sourceNodeId = UUID.fromString(body.get("sourceNodeId"));
        UUID targetNodeId = UUID.fromString(body.get("targetNodeId"));
        String scope = body.getOrDefault("scope", "ALL");
        SysOpsJob job = sysOpsService.createStorageMigrationJob(sourceNodeId, targetNodeId, scope);
        // 即时触发异步执行
        sysOpsService.executeJobAsync(job.getId());
        return toJobDTO(job);
    }

    /**
     * 创建 Legacy Cover 迁移 Job。
     */
    @PostMapping("/jobs/migrate-legacy-covers")
    public SysOpsJobDTO createLegacyCoverMigrationJob() {
        SysOpsJob job = sysOpsService.createLegacyCoverMigrationJob();
        sysOpsService.executeJobAsync(job.getId());
        return toJobDTO(job);
    }

    // ─── Job 控制 ───

    @PostMapping("/jobs/{id}/pause")
    public Map<String, Object> pauseJob(@PathVariable UUID id) {
        sysOpsService.pauseJob(id);
        return Map.of("id", id, "status", OpsJobStatus.PAUSED.name());
    }

    @PostMapping("/jobs/{id}/resume")
    public Map<String, Object> resumeJob(@PathVariable UUID id) {
        sysOpsService.resumeJob(id);
        return Map.of("id", id, "status", OpsJobStatus.RUNNING.name());
    }

    @PostMapping("/jobs/{id}/cancel")
    public Map<String, Object> cancelJob(@PathVariable UUID id) {
        sysOpsService.cancelJob(id);
        return Map.of("id", id, "status", OpsJobStatus.CANCELLED.name());
    }

    /**
     * 手动执行 Job（兼容旧接口）。
     */
    @PostMapping("/jobs/{id}/execute")
    public SysOpsJobDTO executeJob(@PathVariable UUID id) {
        sysOpsService.executeJobAsync(id);
        SysOpsJob job = jobRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + id));
        return toJobDTO(job);
    }

    // ─── Task 查询 ───

    @GetMapping("/jobs/{jobId}/tasks")
    public List<SysOpsTask> listTasks(@PathVariable UUID jobId) {
        return taskRepository.findByJobId(jobId);
    }

    /**
     * 重试一个失败的任务。
     */
    @PostMapping("/tasks/{id}/retry")
    public Map<String, Object> retryTask(@PathVariable UUID id) {
        sysOpsService.retryTask(id);
        return Map.of("id", id, "status", OpsJobStatus.PENDING.name());
    }

    // ─── DTO 转换 ───

    private SysOpsJobDTO toJobDTO(SysOpsJob entity) {
        return SysOpsJobDTO.builder()
                .id(entity.getId())
                .jobType(entity.getJobType())
                .status(entity.getStatus())
                .totalCount(entity.getTotalCount())
                .successCount(entity.getSuccessCount())
                .failedCount(entity.getFailedCount())
                .payload(entity.getPayload())
                .createdAt(entity.getCreatedAt())
                .finishedAt(entity.getFinishedAt())
                .build();
    }
}
