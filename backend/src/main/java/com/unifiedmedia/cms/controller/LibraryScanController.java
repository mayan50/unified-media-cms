package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.service.LibraryRestoreService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 扫描提交与从正式资料位置恢复（LIBRARY-01 作业整合）。
 * 扫描提交挂到原任务承载（PipelineJob.libraryScanRequest）：启动/进度/取消/重试/分项结果
 * 全部在原处理记录与任务记录（/api/pipeline/*）操作；独立的作业查询、取消、重试接口已退役。
 */
@RestController
@RequestMapping("/api/library-scans")
@RequiredArgsConstructor
public class LibraryScanController {

    private final com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution maintenance;
    private final com.unifiedmedia.cms.service.PipelineJobService jobService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;

    /**
     * LIBRARY-01 作业整合：扫描提交挂到原任务承载——校验与检查点落账复用 LibraryScanService，
     * 创建 PipelineJob（libraryScanRequest）并立即启动 Run（与原任务 start 同一并发保护与派发语义）；
     * 进度/取消/重试/分项结果在原处理记录/任务记录操作，无第二套作业接口。
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> start(@RequestBody Map<String, Object> body) {
        UUID libraryId = UUID.fromString(String.valueOf(body.get("libraryId")));
        com.unifiedmedia.cms.library.service.LibraryScanRequest request =
                new com.unifiedmedia.cms.library.service.LibraryScanRequest(
                        libraryId,
                        uuid(body.get("sourceDirectoryId")),
                        uuid(body.get("targetDirectoryId")),
                        body.get("ingestMode") == null ? null : body.get("ingestMode").toString(),
                        body.get("triggerKind") == null ? null : body.get("triggerKind").toString(),
                        body.get("scopeMode") == null ? null : body.get("scopeMode").toString(),
                        uuid(body.get("sourceLibraryId")),
                        null);
        String name = body.get("name") == null || body.get("name").toString().isBlank()
                ? null : body.get("name").toString().trim();
        var job = jobService.submitLibraryScanJob(name, request);
        // startRun 事务在返回时提交；之后才调度异步执行（与 POST /api/pipeline/jobs/{id}/start 同一提交后语义）
        com.unifiedmedia.cms.entity.PipelineRun run;
        try {
            run = jobService.startRun(job.id(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        } catch (com.unifiedmedia.cms.pipeline.run.PipelineRunService.ActiveRunExistsException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        }
        boolean submitted = runExecutor.dispatch("start", run.getId(), null,
                () -> runExecutor.executeRun(run.getId()));
        if (!submitted) {
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable", "message", "start 异步任务提交被拒绝",
                    "jobId", job.id().toString(), "runId", run.getId().toString()));
        }
        return ResponseEntity.accepted().body(Map.of(
                "jobId", job.id().toString(),
                "runId", run.getId().toString(),
                "libraryId", libraryId.toString(),
                "name", job.name()));
    }

    @PostMapping("/restore")
    public Map<String, Object> restore(@RequestBody Map<String, Object> body) {
        UUID libraryId = UUID.fromString(String.valueOf(body.get("libraryId")));
        List<LibraryRestoreService.MediaAnchor> anchors = new ArrayList<>();
        if (body.get("anchors") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    anchors.add(new LibraryRestoreService.MediaAnchor(
                            String.valueOf(m.get("storageName")), String.valueOf(m.get("rootPath"))));
                }
            }
        }
        return maintenance.submit(libraryId, "RESTORE", null, anchors);
    }

    private static UUID uuid(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        return UUID.fromString(value.toString());
    }
}
