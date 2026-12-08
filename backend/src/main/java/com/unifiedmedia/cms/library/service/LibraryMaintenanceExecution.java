package com.unifiedmedia.cms.library.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.audiobook.AudiobookService;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.product.BookTaskEvents;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.*;

/** 库维护复用原 Run/Task；每份清单一个任务，没有独立作业或状态机。 */
@Service
public class LibraryMaintenanceExecution {
    private final PipelineJobRepository jobs;
    private final MediaLibraryRepository libraries;
    private final CollectionGroupRepository groups;
    private final PipelineTaskRepository tasks;
    private final PipelineJobService jobService;
    private final PipelineRunExecutor runExecutor;
    private final CollectionMetadataService metadata;
    private final LibraryRestoreService restore;
    private final PipelineCancellationGuard cancellation;
    private final TransactionTemplate transactions;
    private final BookTaskEvents events;
    private final LibraryDirectoryScanner scanner;
    @org.springframework.beans.factory.annotation.Autowired
    private com.unifiedmedia.cms.library.text.TextVariantService textVariants;

    public LibraryMaintenanceExecution(PipelineJobRepository jobs, MediaLibraryRepository libraries,
            CollectionGroupRepository groups, PipelineTaskRepository tasks, @Lazy PipelineJobService jobService,
            @Lazy PipelineRunExecutor runExecutor, CollectionMetadataService metadata, LibraryRestoreService restore,
            PipelineCancellationGuard cancellation, TransactionTemplate transactions, BookTaskEvents events, LibraryDirectoryScanner scanner) {
        this.scanner=scanner;
        this.jobs=jobs; this.libraries=libraries; this.groups=groups; this.tasks=tasks; this.jobService=jobService;
        this.runExecutor=runExecutor; this.metadata=metadata; this.restore=restore;
        this.cancellation=cancellation; this.transactions=transactions; this.events=events;
    }

    @org.springframework.beans.factory.annotation.Autowired @Lazy
    private com.unifiedmedia.cms.library.text.TextAssemblyService textAssembly;

    @org.springframework.beans.factory.annotation.Autowired
    private AudiobookService audiobooks;
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectMapper mapper;

    public Map<String,Object> submitAudiobook(AudiobookService.Plan plan) {
        return submit(plan.targetLibraryId(), "AUDIO_IMPORT", null, List.of(), mapper.convertValue(plan, new TypeReference<>() {}));
    }

    public Map<String,Object> submitText(UUID groupId, String operation, Map<String,Object> textRequest) {
        var group=groups.findById(groupId).orElseThrow();
        return submit(group.getLibraryId(),operation,groupId,List.of(),textRequest);
    }

    public Map<String,Object> submit(UUID libraryId, String operation, UUID groupId,
                                     List<LibraryRestoreService.MediaAnchor> anchors) {
        return submit(libraryId,operation,groupId,anchors,Map.of());
    }
    private Map<String,Object> submit(UUID libraryId,String operation,UUID groupId,
            List<LibraryRestoreService.MediaAnchor> anchors,Map<String,Object> textRequest) {
        if (!Set.of("SYNC", "RESTORE", "EVICT", "SCAN_LIBRARY", "TXT_ASSEMBLE", "TXT_UNDO", "TXT_SELECT", "AUDIO_IMPORT").contains(operation))
            throw new IllegalArgumentException("未知库维护操作");
        var library=libraries.findById(libraryId).orElseThrow(() -> new IllegalArgumentException("资源库不存在"));
        if (groupId!=null && !groups.findById(groupId).orElseThrow().getLibraryId().equals(libraryId))
            throw new IllegalArgumentException("版本组不属于该库");
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("libraryId",libraryId.toString()); payload.put("operation",operation);
        if(operation.startsWith("TXT_"))payload.put("textRequest",textRequest);
        if ("AUDIO_IMPORT".equals(operation)) payload.put("audioRequest", textRequest);
        // 提交时冻结清单范围：单任务重试及整次继续不吸收后来新增的资料。
        List<String> paths=switch(operation) {
            case "RESTORE" -> restore.manifestPaths(libraryId);
            case "SYNC" -> groupId==null ? groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId).stream()
                    .map(g -> g.getId().toString()).toList() : List.of(groupId.toString());
            case "SCAN_LIBRARY" -> List.of("library-directory");
            case "TXT_ASSEMBLE", "TXT_UNDO", "TXT_SELECT" -> List.of(Objects.requireNonNull(groupId).toString());
            case "AUDIO_IMPORT" -> List.of(((List<?>) textRequest.get("files")).stream().findFirst()
                    .filter(Map.class::isInstance).map(Map.class::cast).map(file -> (String) file.get("path")).orElseThrow());
            default -> List.of("cache");
        };
        if("SCAN_LIBRARY".equals(operation))payload.put("directoryId",scanner.contentDirectory(libraryId).toString());
        payload.put("paths",paths);
        payload.put("anchors",anchors==null ? List.of() : anchors.stream()
                .map(a -> Map.of("storageName",a.storageName(),"rootPath",a.rootPath())).toList());
        Path stagedDir = "AUDIO_IMPORT".equals(operation) && !paths.isEmpty() ? detectStagedUploadDir(paths.get(0)) : null;
        String inputPathText = stagedDir != null ? stagedDir.toString() : library.getLocalMetadataRoot();
        PipelineJob job=transactions.execute(s -> jobs.saveAndFlush(PipelineJob.builder()
                .name(library.getName()+" · "+switch(operation){case "SCAN_LIBRARY" -> "规范库扫描";case "SYNC" -> "资料同步";case "RESTORE" -> "资料重建";case "TXT_ASSEMBLE" -> "TXT合并净化";case "TXT_UNDO" -> "撤销TXT选用";case "TXT_SELECT" -> "正文阅读选用";case "AUDIO_IMPORT" -> "有声书整理";default -> "缓存释放";}+" · "+UUID.randomUUID().toString().substring(0,8))
                .status("PENDING").triggerMode("MANUAL").sourceFileAction("NONE")
                .inputPathText(inputPathText).jobConfigs(Map.of()).libraryScanRequest(payload).build()));
        var run=jobService.startRun(job.getId());
        boolean accepted = runExecutor.dispatch("start",run.getId(),null,() -> runExecutor.executeRun(run.getId()));
        if ("AUDIO_IMPORT".equals(operation)) {
            if (!accepted) return Map.of("jobId", job.getId(), "runId", run.getId(),
                    "message", "有声书运行已创建，请到整理记录继续");
            return Map.of("jobId", job.getId(), "runId", run.getId(), "status", run.getStatus().name());
        }
        if (!accepted)
            throw new IllegalStateException("维护任务暂未派发，请在处理记录中继续");
        return Map.of("jobId",job.getId(),"runId",run.getId(),"libraryId",libraryId);
    }

    @SuppressWarnings("unchecked")
    public void execute(PipelineRun run, UUID onlyTaskId) {
        var request=run.getLibraryScanRequestSnapshot();
        UUID libraryId=UUID.fromString((String)request.get("libraryId"));
        String operation=(String)request.get("operation");
        List<String> paths=(List<String>)request.get("paths");
        List<LibraryRestoreService.MediaAnchor> anchors=((List<Map<String,String>>)request.get("anchors")).stream()
                .map(a -> new LibraryRestoreService.MediaAnchor(a.get("storageName"),a.get("rootPath"))).toList();
        if (onlyTaskId!=null) {
            var task=tasks.findById(onlyTaskId).orElseThrow();
            if (!run.getId().equals(task.getRunId()) || !run.getJobId().equals(task.getJobId()))
                throw new IllegalArgumentException("待重试任务不属于本次运行");
            if (!paths.contains(task.getFilePath())) throw new IllegalArgumentException("任务不在本次维护范围");
            paths=List.of(task.getFilePath());
        }
        for (String path:paths) {
            cancellation.throwIfCancellationRequested(run.getId());
            PipelineTask task=transactions.execute(s -> {
                var t=tasks.findByRunIdAndFilePath(run.getId(),path).orElseGet(() -> PipelineTask.builder()
                        .jobId(run.getJobId()).runId(run.getId()).filePath(path).build());
                if (Set.of("SUCCESS","WARN","SKIPPED","CANCELLED").contains(t.getStatus())) return t;
                t.setStatus("RUNNING");t.setErrorMessage(null);
                return tasks.saveAndFlush(t);
            });
            if (!"RUNNING".equals(task.getStatus())) continue;
            events.changed(task);
            Map<String,Object> result; String error=null;
            try {
                result=switch(operation) {
                    case "SYNC" -> metadata.syncManifest(UUID.fromString(path));
                    case "AUDIO_IMPORT" -> audiobooks.execute(mapper.convertValue(request.get("audioRequest"), AudiobookService.Plan.class),
                            () -> cancellation.throwIfCancellationRequested(run.getId()));
                    case "TXT_ASSEMBLE" -> {
                        var text=(Map<String,Object>)request.get("textRequest");
                        var ids=((List<String>)text.get("fileIds")).stream().map(UUID::fromString).toList();
                        var exact=(List<String>)text.getOrDefault("exactLines",List.of());
                        yield textAssembly.create(UUID.fromString(path),new com.unifiedmedia.cms.library.text.TextAssemblyService.Request(ids,
                                Boolean.TRUE.equals(text.get("removeAds")),exact,Boolean.TRUE.equals(text.get("removeOverlap")),(String)text.get("previewHash")));
                    }
                    case "TXT_UNDO" -> textAssembly.undo(UUID.fromString(path),UUID.fromString((String)((Map<String,Object>)request.get("textRequest")).get("fileId")));
                    case "TXT_SELECT" -> {
                        var text=(Map<String,Object>)request.get("textRequest");
                        yield textVariants.select(UUID.fromString(path),new com.unifiedmedia.cms.library.text.TextVariantService.Selection(
                                UUID.fromString((String)text.get("leftId")),UUID.fromString((String)text.get("rightId")),
                                UUID.fromString((String)text.get("selectedId")),(String)text.get("token")));
                    }
                    case "RESTORE" -> restore.restoreManifest(libraryId,anchors,path);
                    case "EVICT" -> metadata.evictCache(libraryId);
                    case "SCAN_LIBRARY" -> scanner.scan(libraryId,UUID.fromString((String)request.get("directoryId")),
                            ()->cancellation.throwIfCancellationRequested(run.getId()),snapshot->{
                        transactions.executeWithoutResult(s->{
                            var fresh=tasks.findById(task.getId()).orElseThrow();
                            if("RUNNING".equals(fresh.getStatus())){fresh.setOrganizationOutcome(Map.of("version",1,"current","LIBRARY_SCAN_LIBRARY","result",snapshot));tasks.saveAndFlush(fresh);}
                        });
                        events.changed(tasks.findById(task.getId()).orElseThrow());
                    });
                    default -> throw new IllegalArgumentException("未知库维护操作");
                };
            } catch (com.unifiedmedia.cms.pipeline.run.PipelineCancellationException cancelled) {throw cancelled;
            } catch (Exception failure) {
                result=Map.of();error=failure.getMessage()==null?failure.getClass().getSimpleName():failure.getMessage();
            }
            Map<String,Object> outcome=Map.of("version",1,"current","LIBRARY_"+operation,"result",result);
            final boolean failed=error!=null;
            final String message=error==null?Objects.toString(result.get("error"),null):error;
            final UUID importedAsset = result.get("assetId") instanceof UUID assetId ? assetId : null;
            final boolean missing = (result.get("missing") instanceof Number n && n.intValue() > 0)
                    ||(result.get("failed") instanceof Number failedCount && failedCount.intValue()>0)
                    ||"PENDING_SYNC".equals(result.get("syncState"));
            transactions.executeWithoutResult(s -> {
                var fresh=tasks.findById(task.getId()).orElseThrow();
                // 取消请求由原取消服务收敛；不把已取消任务重新改成成功/失败。
                if (!"RUNNING".equals(fresh.getStatus())) return;
                fresh.setStatus(failed?"FAILED":missing?"WARN":"SUCCESS");fresh.setErrorMessage(message);
                if (importedAsset != null) fresh.setAssetId(importedAsset);
                fresh.setOrganizationOutcome(outcome);tasks.save(fresh);
            });
            events.changed(tasks.findById(task.getId()).orElseThrow());
        }
        cancellation.throwIfCancellationRequested(run.getId());
    }

    /** 识别拖入上传的 staged-uploads/drop-* 暂存根目录，写入 inputPathText 供暂存引用保护与完结回收对齐。 */
    private static Path detectStagedUploadDir(String filePath) {
        if (filePath == null || filePath.isBlank()) return null;
        try {
            Path cur = Path.of(filePath).toAbsolutePath().normalize().getParent();
            while (cur != null && cur.getParent() != null) {
                Path name = cur.getFileName();
                Path parentName = cur.getParent().getFileName();
                if (name != null && name.toString().startsWith("drop-")
                        && parentName != null && "staged-uploads".equals(parentName.toString())) {
                    return cur;
                }
                cur = cur.getParent();
            }
        } catch (RuntimeException ignored) {
            // 非法路径保持原样
        }
        return null;
    }
}
