package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.PipelineTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/pipeline/tasks")
@RequiredArgsConstructor
public class PipelineTaskController {

    private final PipelineTaskService taskService;
    private final PipelineJobService jobService;

    @GetMapping
    public ResponseEntity<Map<String, Object>> listAllTasks(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return ResponseEntity.ok(taskService.getAllTasksPaged(page, size, search, status));
    }

    @GetMapping("/{taskId}")
    public ResponseEntity<PipelineTask> getTask(@PathVariable UUID taskId) {
        return taskService.getTask(taskId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{taskId}/logs")
    public ResponseEntity<List<PipelineTaskNodeLog>> getTaskNodeLogs(@PathVariable UUID taskId) {
        return ResponseEntity.ok(taskService.getTaskNodeLogs(taskId));
    }

    @GetMapping("/{taskId}/detail")
    public ResponseEntity<Map<String, Object>> getTaskDetail(@PathVariable UUID taskId) {
        return ResponseEntity.ok(taskService.getTaskDetail(taskId));
    }

    @DeleteMapping("/{taskId}")
    public ResponseEntity<Void> deleteTask(@PathVariable UUID taskId,
            @RequestParam(required = false, defaultValue = "false") boolean deleteAsset,
            @RequestParam(required = false, defaultValue = "false") boolean deleteSourceFiles) {
        taskService.deleteTask(taskId, deleteAsset, deleteSourceFiles);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{taskId}/retry")
    public ResponseEntity<Map<String, Object>> retryTask(@PathVariable UUID taskId) {
        // 同步校验 Task 存在性
        PipelineTask task = taskService.getTask(taskId).orElse(null);
        if (task == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", "Task not found: " + taskId));
        }
        // 状态校验：只有 FAILED 的 Task 可以重试
        if (!"FAILED".equals(task.getStatus())) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", "Task cannot be retried in status: " + task.getStatus()));
        }
        jobService.retryTask(taskId);
        return ResponseEntity.ok(Map.of("taskId", taskId, "status", "RETRYING"));
    }
}
