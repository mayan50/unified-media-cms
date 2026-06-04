package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.SysOpsJobDTO;
import com.unifiedmedia.cms.entity.SysOpsJob;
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
 * - 存储节点间文件搬移
 * - Legacy Cover 迁移
 * - Job 执行状态查询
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
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Job not found: " + id));
        return toJobDTO(job);
    }

    // ─── Job 创建 ───

    /**
     * 创建存储迁移 Job。
     */
    @PostMapping("/jobs/migrate-storage")
    public SysOpsJobDTO createStorageMigrationJob(@RequestBody Map<String, String> body) {
        UUID sourceNodeId = UUID.fromString(body.get("sourceNodeId"));
        UUID targetNodeId = UUID.fromString(body.get("targetNodeId"));
        SysOpsJob job = sysOpsService.createStorageMigrationJob(sourceNodeId, targetNodeId);
        return toJobDTO(job);
    }

    /**
     * 创建 Legacy Cover 迁移 Job。
     */
    @PostMapping("/jobs/migrate-legacy-covers")
    public SysOpsJobDTO createLegacyCoverMigrationJob() {
        SysOpsJob job = sysOpsService.createLegacyCoverMigrationJob();
        return toJobDTO(job);
    }

    // ─── Job 执行 ───

    /**
     * 执行一个 Job（同步，逐个处理子任务）。
     */
    @PostMapping("/jobs/{id}/execute")
    public SysOpsJobDTO executeJob(@PathVariable UUID id) {
        sysOpsService.executeJob(id);
        SysOpsJob job = jobRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Job not found: " + id));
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
        return Map.of("id", id, "status", "PENDING");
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
