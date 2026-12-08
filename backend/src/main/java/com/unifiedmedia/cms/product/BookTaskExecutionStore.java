package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.OutcomeFinding;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import com.unifiedmedia.cms.service.ResumeCredential;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Fixed task lifecycle and public receipts. No node attempts, graph state or raw plugin logs. */
@Service
@Transactional
public class BookTaskExecutionStore {
    @org.springframework.beans.factory.annotation.Autowired
    private BookTaskEvents events;
    @org.springframework.beans.factory.annotation.Autowired
    private com.unifiedmedia.cms.content.BookVersionDraftService registered;
    private final PipelineRunRepository runs;
    private final PipelineTaskRepository tasks;
    private final PipelineSourceArbitrationRepository sources;
    private final PipelineMetadataDecisionRepository metadataDecisions;
    private final com.unifiedmedia.cms.service.AssetDecisionService imageDecisions;
    private final com.fasterxml.jackson.databind.ObjectMapper json;
    public BookTaskExecutionStore(PipelineRunRepository runs,PipelineTaskRepository tasks,
            PipelineSourceArbitrationRepository sources,PipelineMetadataDecisionRepository metadataDecisions,
            com.unifiedmedia.cms.service.AssetDecisionService imageDecisions,com.fasterxml.jackson.databind.ObjectMapper json) {
        this.runs=runs;this.tasks=tasks;this.sources=sources;this.metadataDecisions=metadataDecisions;
        this.imageDecisions=imageDecisions;this.json=json;
    }
    public record Lease(UUID runId,UUID taskId,UUID worker) {
        public Lease { Objects.requireNonNull(runId);Objects.requireNonNull(taskId);Objects.requireNonNull(worker); }
    }

    public boolean skipsRemainingSources(Lease lease) {
        return com.unifiedmedia.cms.service.SourceArbitrationService.MODE_SKIP_ALL.equals(lock(lease,true).getSourceArbitrationMode());
    }

    public void guard(Lease lease) {
        var task=lock(lease,true);
        if(!"RUNNING".equals(task.getStatus()))throw new IllegalStateException("当前任务已不允许继续处理");
    }

    public Optional<Lease> begin(UUID runId,UUID worker,VfsFile input) {
        var run=lockRun(runId,worker);
        requireRunning(run);
        if(!Objects.equals(run.getInputStorageNodeIdSnapshot(),input.getStorageNodeId())||input.getRemotePath()==null)
            throw new IllegalArgumentException("来源不属于本次运行");
        var task=tasks.findByRunIdAndFilePath(runId,input.getRemotePath()).orElse(null);
        if(task!=null) {
            task=tasks.lockById(task.getId()).orElseThrow();
            if(Set.of("SUCCESS","WARN","SKIPPED","CANCELLED","PENDING_ARBITRATION").contains(task.getStatus()))return Optional.empty();
            if(task.getOrganizationOutcome()==null)throw new IllegalStateException("旧任务不能作为固定流程继续执行");
            if("RUNNING".equals(task.getStatus()))throw new IllegalStateException("任务已在执行中，不能重复开始");
            int previous=task.getCurrentAttemptNo()==null?0:task.getCurrentAttemptNo();
            task.setCurrentAttemptNo(Math.addExact(previous,1));
        } else task=PipelineTask.builder().runId(runId).jobId(run.getJobId()).filePath(input.getRemotePath()).build();
        // Receipts describe this attempt only. Durable provider/content checkpoints are separate
        // and remain available for recovery; a previous failure must not look like a new result.
        var state=new LinkedHashMap<String,Object>();
        if (task.getOrganizationOutcome() != null && task.getOrganizationOutcome().containsKey("metadataRecovery"))
            state.put("metadataRecovery", task.getOrganizationOutcome().get("metadataRecovery"));
        if(task.getOrganizationOutcome()!=null&&task.getOrganizationOutcome().containsKey("purposeReview"))
            state.put("purposeReview",task.getOrganizationOutcome().get("purposeReview"));
        if(task.getOrganizationOutcome()!=null&&task.getOrganizationOutcome().containsKey("targetConflictReview"))
            state.put("targetConflictReview",task.getOrganizationOutcome().get("targetConflictReview"));
        if(task.getOrganizationOutcome()!=null
                &&task.getOrganizationOutcome().get(BookOldOriginalCleanupReview.OUTCOME_KEY) instanceof Map<?,?> reviewMap
                &&BookOldOriginalCleanupReview.DECISION_KEEP_OLD.equals(reviewMap.get("decision")))
            state.put(BookOldOriginalCleanupReview.OUTCOME_KEY,reviewMap);
        state.put("version",1);state.put("current","INFORMATION");state.put("startedAt",now());
        task.setOrganizationOutcome(state);task.setStatus("RUNNING");task.setErrorMessage(null);
        // 新的一次执行开始：上一轮等待阶段的确认不再代表任何授权。
        ResumeCredential.invalidate(task);
        tasks.saveAndFlush(task);
        events.changed(task);
        return Optional.of(new Lease(runId,task.getId(),worker));
    }

    public void awaitPurpose(Lease lease,BookDocumentPurposeReview.Review review) {
        var task=lock(lease,true);
        var state=copy(task);
        state.put("purposeReview",json.convertValue(review,Map.class));
        state.put("waiting",Map.of("kind","DOCUMENT_PURPOSE"));
        task.setInputContentHash(review.inputHash());
        task.setOrganizationOutcome(state);task.setStatus("PENDING_ARBITRATION");
        // 进入新的等待阶段：上一阶段已使用的确认失效，用户必须对这一阶段重新决定。
        ResumeCredential.invalidate(task);
        events.changed(task);
    }

    public void awaitTargetConflict(Lease lease,com.unifiedmedia.cms.pipeline.executor.TargetConflictPendingException.ConflictSnapshot snapshot) {
        var task=lock(lease,true);
        var state=copy(task);
        state.put("targetConflictReview",json.convertValue(snapshot,Map.class));
        state.put("waiting",Map.of("kind",BookTargetConflictReview.WAITING_KIND));
        task.setOrganizationOutcome(state);task.setStatus("PENDING_ARBITRATION");
        ResumeCredential.invalidate(task);
        events.changed(task);
    }

    /**
     * 运行期页级读取进度（OCR 等）：沿既有任务进度结构落库并走提交后通知，
     * 仅接受白名单阶段与合法单调页数；运行已取消/任务已离 RUNNING 时静默让位，
     * 绝不以迟到进度覆盖终态或取消态。
     */
    public void readingProgress(Lease lease,String stage,int completedPages,int totalPages) {
        if(!"OCR".equals(stage)||totalPages<=0||completedPages<0||completedPages>totalPages)return;
        var run=lockRun(lease.runId(),lease.worker());
        if(run.getStatus()!=PipelineRunStatus.RUNNING)return;
        var task=lockTask(lease);
        if(!"RUNNING".equals(task.getStatus()))return;
        var state=copy(task);
        if(!"INFORMATION".equals(state.get("current")))return;
        if(state.get("readingProgress") instanceof Map<?,?> existing
                &&stage.equals(existing.get("stage"))
                &&existing.get("totalPages") instanceof Number prevTotal
                &&prevTotal.intValue()==totalPages
                &&existing.get("completedPages") instanceof Number prevDone
                &&prevDone.intValue()>=completedPages) {
            return;
        }
        state.put("readingProgress",Map.of(
                "stage",stage,
                "completedPages",completedPages,
                "totalPages",totalPages,
                "updatedAt",now()));
        task.setOrganizationOutcome(state);
        tasks.saveAndFlush(task);
        events.changed(task);
    }

    public void information(Lease lease,BookTaskInformationStage.Result result) {
        var task=lock(lease,false);
        if(!task.getId().equals(result.drafts().taskId())||!Objects.equals(task.getInputContentHash(),result.drafts().inputHash()))
            throw new IllegalStateException("提取结果不属于本次文件");
        var state=copy(task);var info=result.information();
        state.remove("readingProgress");
        state.put("information",Map.of("format",info.file().document().sourceFormat().name(),
                "bytes",info.file().sourceBytes(),"chapters",info.chapters().chapters().size(),
                "fields",safeFields(info.identity().fields().keySet()),
                "assistance",info.identity().assistance(),
                "assistanceFailed","FAILED".equals(info.identity().assistance()),
                "identityReview",info.identity().review(),
                "readWarnings",info.file().warnings(),
                "finishedAt",now()));
        state.put("current","METADATA");task.setOrganizationOutcome(state);
        events.changed(task);
    }

    public void reused(Lease lease,VfsFile input) {
        var task=lock(lease,true);
        if(task.getContentVersionId()==null || task.getContentVersionSnapshot()==null
                ||!Boolean.TRUE.equals(task.getContentVersionSnapshot().get("reused"))
                ||!Objects.equals(task.getInputContentHash(),input.getContentHash()))
            throw new IllegalStateException("尚未核实可复用的整理结果");
        var values=registered.readRegistered(task.getAssetId(),task.getContentVersionId());
        TaskResultSummary.captureCommitted(task,input,values.asset(),values.detail());
        var result=copy(task);result.put("reused",true);result.put("current","COMPLETE");
        task.setOrganizationOutcome(result);events.changed(task);
    }

    public void metadata(Lease lease,BookTaskContentWorkflow.Observations observations) {
        var task=lock(lease,false);var state=copy(task);var receipt=new LinkedHashMap<String,Object>();
        if(observations.sources()!=null)receipt.put("sources",observations.sources().sources().stream().map(source->{
                var entry=new LinkedHashMap<String,Object>();
                entry.put("source",source.sourceId());
                entry.put("name",source.displayName());
                entry.put("status",source.result().status().name());
                entry.put("fields",safeFields(source.result().fields().keySet()));
                entry.put("partial",source.partialFailure());
                if(source.result().status()==com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND) {
                    var cand=BookMetadataStage.candidateFromFound(source);
                    if(cand!=null) {
                        entry.put("matchedTitle",cand.title());
                        if(!cand.authors().isEmpty())entry.put("matchedAuthor",String.join("、",cand.authors()));
                        if(cand.isAdoptable())entry.put("candidates",List.of(serializeCandidate(cand)));
                    }
                } else if(source.result().selection()!=null) {
                    var sel=source.result().selection();
                    entry.put("candidateCount",sel.candidateCount());
                    entry.put("recommendations",sel.recommendations());
                    if(sel.matchReason()!=null) {
                        entry.put("matchReason",sel.matchReason().name());
                        entry.put("matchReasonText",sel.matchReason().description());
                    }
                    entry.put("summary",SafeErrorSummaries.summarize(sel.safeSummary()));
                    // 只序列化具备完整外部条目 ID 的结构化候选；仅题名摘要保留在 recommendations 作为查询历史，不伪造可采用候选
                    var cands=sel.candidates().stream()
                            .filter(com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary::isAdoptable)
                            .map(BookTaskExecutionStore::serializeCandidate)
                            .toList();
                    if(!cands.isEmpty())entry.put("candidates",cands);
                } else {
                    String summary = source.publicFailureSummary();
                    if (summary != null) entry.put("summary", summary);
                }
                return (Map<String,Object>)entry;
            }).toList());
        if(observations.sources()!=null && !observations.sources().conflictCandidates().isEmpty()) {
            receipt.put("conflictCandidates",observations.sources().conflictCandidates().stream()
                    .filter(com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary::isAdoptable)
                    .map(BookTaskExecutionStore::serializeCandidate)
                    .toList());
        }
        if(observations.sources()!=null && observations.sources().arbitrationReason()!=null && !observations.sources().arbitrationReason().isBlank()) {
            receipt.put("arbitrationReason",observations.sources().arbitrationReason());
        }
        receipt.put("selected",observations.selected()!=null);
        if(observations.internet()!=null) {
            receipt.put("internet",observations.internet().status().name());
            if(observations.internet().failureCode()!=null)receipt.put("internetFailure",observations.internet().failureCode().name());
            receipt.put("partialSearchFailure",observations.internet().partialSearchFailure());
            receipt.put("internetFields",observations.internet().patch()==null?List.of():safeFields(observations.internet().patch().fields().keySet()));
            var evidence=observations.internet().evidence();
            if(evidence!=null) {
                receipt.put("searches",evidence.attempts().stream().map(attempt->Map.of("provider",attempt.providerId(),"status",attempt.status(),"count",attempt.results())).toList());
                if(evidence.details()!=null)receipt.put("details",Map.of("attempted",evidence.details().attempted(),"failed",evidence.details().failed(),"covers",evidence.details().covers().size(),"unavailable",evidence.details().unavailable()));
            }
        }
        receipt.put("supplements",observations.supplements().stream().map(extension->Map.of(
                "extension",extension.extensionId(),"name",extension.displayName(),"status",extension.failure()!=null?"FAILED":extension.result().status().name(),
                "fields",extension.failure()!=null?List.of():safeFields(extension.result().adoptedFields()))).toList());
        if(observations.metadata()!=null) {
            receipt.put("missing",observations.metadata().missing().stream().map(field->field.field()).toList());
            receipt.put("finishedAt",now());
        }
        state.put("metadata",receipt);
        state.put("current",observations.metadata()==null?"METADATA":"SAVE");
        task.setOrganizationOutcome(state);
        events.changed(task);
    }

    private static Map<String,Object> serializeCandidate(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary c) {
        var m=new LinkedHashMap<String,Object>();
        m.put("source",c.source());
        m.put("externalId",c.externalId());
        m.put("title",c.title());
        if(!c.authors().isEmpty())m.put("authors",c.authors());
        if(c.summary()!=null&&!c.summary().isBlank())m.put("summary",SafeErrorSummaries.summarize(c.summary()));
        if(c.edition()!=null&&!c.edition().isBlank())m.put("edition",c.edition());
        if(c.isbn()!=null&&!c.isbn().isBlank())m.put("isbn",c.isbn());
        if(c.publisher()!=null&&!c.publisher().isBlank())m.put("publisher",c.publisher());
        if(c.publishedDate()!=null&&!c.publishedDate().isBlank())m.put("publishedDate",c.publishedDate());
        if(c.language()!=null&&!c.language().isBlank())m.put("language",c.language());
        if(c.pages()!=null)m.put("pages",c.pages());
        if(c.completionStatus()!=null&&!c.completionStatus().isBlank())m.put("completionStatus",c.completionStatus());
        if(!c.categories().isEmpty())m.put("categories",c.categories());
        if(!c.tags().isEmpty())m.put("tags",c.tags());
        return m;
    }

    public void covers(Lease lease,BookCoverPreparationStage.Result result) {
        var task=lock(lease,false);var state=copy(task);
        var receipt = new LinkedHashMap<String, Object>();
        receipt.put("unreadable", result.unreadable());
        receipt.put("available", result.candidates().size());
        receipt.put("rejectedQuality", result.rejectedQuality());
        if (!result.failures().isEmpty()) receipt.put("failures", result.failures());
        state.put("covers", receipt);
        task.setOrganizationOutcome(state);events.changed(task);
    }

    public void content(Lease lease,BookContentSaveStage.Result result) {
        var task=lock(lease,false);
        if(!Objects.equals(task.getContentVersionId(),result.versionId())||!Objects.equals(task.getAssetId(),result.assetId()))
            throw new IllegalStateException("正文保存回执与任务归属不一致");
        TaskResultSummary.captureCommitted(task,null,result.registered().asset(),result.registered().detail());
        var state=copy(task);
        state.put("content",Map.of("versionId",result.versionId().toString(),"chapters",result.chapters().chapters().size()));
        state.put("current","PUBLICATION");task.setOrganizationOutcome(state);
        events.changed(task);
    }

    public void publication(Lease lease,BookPublicationStage.Executed result) {
        var task=lock(lease,false);var state=copy(task);
        // Only actual saves count. Plans, URL candidates and source addresses are not public receipts.
        state.put("publication",BookPublicationReceipt.of(result.execution()));
        task.setOrganizationOutcome(state);
        events.changed(task);
    }

    public void analysis(Lease lease,Map<String,Object> result) {
        var task=lock(lease,false);var outcome=copy(task);
        outcome.put("textAnalysis",result);task.setOrganizationOutcome(outcome);events.changed(task);
    }

    /** 记录归档三阶段（原件传输/本地索引登记/作品资料写入/来源清理）的可恢复状态与目标信息。 */
    public void archiveStage(Lease lease,String stageKey,String status,UUID targetNodeId,String targetPath,String error) {
        archiveStage(lease,stageKey,status,targetNodeId,targetPath,error,null,null);
    }

    public void archiveStage(Lease lease,String stageKey,String status,UUID targetNodeId,String targetPath,String error,
                             String errorStage,String errorStageLabel) {
        var task=lock(lease,false);var outcome=copy(task);
        var stages=new LinkedHashMap<String,Object>();
        if(outcome.get("archiveStages") instanceof Map<?,?> previous)
            previous.forEach((k,v)->stages.put(k.toString(),v));
        var entry=new LinkedHashMap<String,Object>();
        entry.put("status",status);
        if(targetNodeId!=null)entry.put("targetNodeId",targetNodeId.toString());
        if(targetPath!=null&&!targetPath.isBlank())entry.put("targetPath",targetPath);
        if(error!=null&&!error.isBlank())entry.put("error",SafeErrorSummaries.summarize(error));
        if(errorStage!=null&&!errorStage.isBlank())entry.put("errorStage",errorStage);
        if(errorStageLabel!=null&&!errorStageLabel.isBlank())entry.put("errorStageLabel",errorStageLabel);
        entry.put("updatedAt",now());
        stages.put(stageKey,entry);
        outcome.put("archiveStages",stages);
        task.setOrganizationOutcome(outcome);
        tasks.saveAndFlush(task);
        events.changed(task);
    }

    /** 记录本任务旧原件清理复核信息（旧件路径、原因与是否开放「保留旧件并完成」）。 */
    public void recordOldOriginalCleanupReview(Lease lease, BookOldOriginalCleanupReview.Review review) {
        if (review == null) return;
        var task = lock(lease, false);
        var outcome = copy(task);
        outcome.put(BookOldOriginalCleanupReview.OUTCOME_KEY, json.convertValue(review, Map.class));
        task.setOrganizationOutcome(outcome);
        tasks.saveAndFlush(task);
        events.changed(task);
    }

    public void image(Lease lease,BookTaskPublicationWorkflow.ImageReceipt receipt) {
        var task=lock(lease,false);var outcome=copy(task);
        var entries=new LinkedHashMap<String,Object>();
        if(outcome.get("images") instanceof Map<?,?> previous)
            previous.forEach((key,value)->entries.put(key.toString(),value));
        entries.put(receipt.producer(),receipt.status());
        outcome.put("images",entries);task.setOrganizationOutcome(outcome);events.changed(task);
    }

    public void awaitSource(Lease lease,com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest request) {
        awaitSource(lease, request, null);
    }

    public void awaitSource(Lease lease,com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest request,String explicitReason) {
        var task=lock(lease,true);
        if(!request.sourceId().matches("[A-Za-z0-9_.-]{1,64}"))throw new IllegalArgumentException("资料来源标识无效");
        var row=sources.findByTaskIdAndSourceId(task.getId(),request.sourceId()).orElseGet(()->
                PipelineSourceArbitration.builder().taskId(task.getId()).runId(lease.runId())
                        .sourceId(request.sourceId()).status("PENDING").build());
        if(!"PENDING".equals(row.getStatus()))throw new IllegalStateException("来源选择已完成，不能再次挂起");
        String rawSummary = explicitReason != null && !explicitReason.isBlank()
                ? request.safeSummary() + "；原因：" + explicitReason
                : request.safeSummary();
        String safe=SafeErrorSummaries.summarize(rawSummary);
        row.setSafeSummary(safe==null?null:safe.substring(0,Math.min(500,safe.length())));sources.save(row);
        var waiting=new LinkedHashMap<String,Object>();
        waiting.put("kind","SOURCE");waiting.put("source",request.sourceId());waiting.put("candidates",request.candidateCount());
        if(request.matchReason()!=null)waiting.put("reason",request.matchReason().name());
        var state=copy(task);state.put("waiting",waiting);
        task.setOrganizationOutcome(state);task.setStatus("PENDING_ARBITRATION");task.setScrapeStatus("MULTI_RESULT");
        // 新阶段等待用户决定：上一阶段的续跑凭据随之失效，未被确认的来源不会被自动续跑。
        ResumeCredential.invalidate(task);
        events.changed(task);
    }

    /** Required fields still need an explicit decision; completion must not silently waive them. */
    public boolean awaitMissing(Lease lease,List<com.unifiedmedia.cms.pipeline.core.MetadataCompletenessChecker.MissingMetadataField> missing) {
        if(missing.isEmpty())return false;
        var task=lock(lease,true);
        var row=metadataDecisions.findByTaskId(task.getId()).orElse(null);
        if(row!=null&&!"PENDING".equals(row.getStatus()))return false;
        if(row==null)row=PipelineMetadataDecision.builder().taskId(task.getId()).runId(lease.runId()).status("PENDING").build();
        try { row.setMissingFieldsJson(json.writeValueAsString(missing.stream().map(field->Map.of(
                "field",field.field(),"label",field.label(),"coverSlot","coverUrl".equals(field.field()))).toList())); }
        catch(com.fasterxml.jackson.core.JsonProcessingException failure) { throw new IllegalStateException("缺失资料无法记录"); }
        metadataDecisions.save(row);
        var state=copy(task);state.put("waiting",Map.of("kind","METADATA","fields",missing.stream().map(field->field.field()).toList()));
        task.setOrganizationOutcome(state);task.setStatus("PENDING_ARBITRATION");
        // 必填资料是新的等待阶段：上一阶段的"已确认"不能当作本次确认，
        // 否则未经用户同意的任务会被自动反复执行。凭据必须在这里失效。
        task.setScrapeStatus("MULTI_RESULT");ResumeCredential.invalidate(task);
        events.changed(task);return true;
    }

    public void awaitCover(Lease lease,com.unifiedmedia.cms.pipeline.core.AssetAssemblyOutcome.AssetArbitrationBatch batch) {
        var task=lock(lease,true);
        var payloads=batch.requests().stream().map(request->new com.unifiedmedia.cms.service.AssetDecisionService.ManualDecisionPayload(
                request.decisionId(),request.slotKey(),request.role().getName(),
                PipelineAssetDecision.RoleKind.valueOf(request.role().getKind().name()),
                PipelineAssetDecision.SlotCardinality.valueOf(request.slotCardinality().name()),!request.allowNone(),request.recommendedCandidateId(),
                request.candidateSummaries().stream().map(candidate->new PipelineAssetDecision.CandidateSummaryDto(
                        candidate.candidateId(),candidate.source(),candidate.role(),candidate.slot(),candidate.mediaFormat().getExtension(),
                        Objects.toString(candidate.logicalName(),""),candidate.baseScore(),candidate.adjustedScore(),
                        Objects.toString(candidate.sourceReferenceDisplay(),""))).toList())).toList();
        imageDecisions.recordPending(lease.runId(),task,payloads);
        var state=copy(task);state.put("waiting",Map.of("kind","COVER"));
        task.setOrganizationOutcome(state);task.setStatus("PENDING_ARBITRATION");
        // 封面待选同样是新的等待阶段：未确认前不得自动续跑。
        task.setScrapeStatus("MULTI_RESULT");ResumeCredential.invalidate(task);
        events.changed(task);
    }

    public void findings(Lease lease, List<OutcomeFinding> findings) {
        if (findings == null || findings.isEmpty()) return;
        var task = lock(lease, false);
        var state = copy(task);
        state.put("findings", findings.stream().map(finding -> {
            var publicFinding = finding.toMap();
            publicFinding.put("summary", SafeErrorSummaries.summarize(finding.summary()));
            return publicFinding;
        }).toList());
        task.setOrganizationOutcome(state);
        events.changed(task);
    }

    public void finish(Lease lease,String status,String message) {
        if(!Set.of("SUCCESS","WARN","FAILED","CANCELLED","SKIPPED","PENDING_ARBITRATION").contains(status))
            throw new IllegalArgumentException("无效整理结果状态");
        var run=lockRun(lease.runId(),lease.worker());
        var task=lockTask(lease);
        if(run.getStatus()==PipelineRunStatus.CANCELLING||run.getStatus()==PipelineRunStatus.CANCELLED)status="CANCELLED";
        else if(run.getStatus()!=PipelineRunStatus.RUNNING&&run.getStatus()!=PipelineRunStatus.PENDING_ARBITRATION)
            throw new IllegalStateException("运行已结束，不能改写任务结果");
        if(Set.of("SUCCESS","WARN").contains(status)&&(task.getOrganizationOutcome()==null
                ||!Boolean.TRUE.equals(task.getOrganizationOutcome().get("reused"))
                &&(!task.getOrganizationOutcome().containsKey("content")||!task.getOrganizationOutcome().containsKey("publication"))))
            throw new IllegalStateException("尚未保存完整整理结果，不能标记成功");
        String safe=SafeErrorSummaries.summarize(message);
        task.setStatus(status);task.setErrorMessage(safe==null?null:safe.substring(0,Math.min(255,safe.length())));
        // 结束路径不再需要任何续跑授权。
        ResumeCredential.invalidate(task);
        var state=copy(task);
        if(Set.of("SUCCESS","WARN","SKIPPED","CANCELLED").contains(status))state.remove("readingProgress");
        state.put("status",status);state.put("finishedAt",now());task.setOrganizationOutcome(state);
        events.changed(task);
    }
    private PipelineRun lockRun(UUID id,UUID worker) {
        var run=runs.lockById(id).orElseThrow(()->new IllegalStateException("运行不存在"));
        if(!Objects.equals(run.getExecutionOwner(),worker))throw new IllegalStateException("本次工作器已失去运行执行权");
        return run;
    }
    private PipelineTask lock(Lease lease,boolean starting) {
        var run=lockRun(lease.runId(),lease.worker());
        if(starting)requireRunning(run);
        return lockTask(lease);
    }
    private PipelineTask lockTask(Lease lease) {
        var task=tasks.lockById(lease.taskId()).orElseThrow(()->new IllegalStateException("任务不存在"));
        if(!lease.runId().equals(task.getRunId()))throw new IllegalStateException("任务归属已变化");
        return task;
    }
    private static void requireRunning(PipelineRun run) {
        if(run.getStatus()!=PipelineRunStatus.RUNNING)throw new IllegalStateException("当前运行不能开始整理文件");
    }
    private static LinkedHashMap<String,Object> copy(PipelineTask task) {
        return task.getOrganizationOutcome()==null?new LinkedHashMap<>():new LinkedHashMap<>(task.getOrganizationOutcome());
    }
    private static String now(){return java.time.Instant.now().toString();}
    private static List<String> safeFields(Collection<String> fields) {
        return fields.stream().filter(Set.of("title","author","aliases","tagline","summary","publisher","publishedDate","publishYear","language",
                "tags","categories","characters","isbn","pages","wordCount","chapterCount","seriesName","completionStatus","rating")::contains)
                .sorted().toList();
    }
}
