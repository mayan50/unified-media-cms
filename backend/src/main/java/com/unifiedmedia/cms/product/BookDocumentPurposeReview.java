package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.core.BookDocumentPurpose;
import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.ResumeCredential;
import com.unifiedmedia.cms.service.TaskResumePreparation;
import com.unifiedmedia.cms.service.TaskResumePreparations;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Purpose decisions belong to one task and one exact input, before any work is created. */
@Service
@Order(20)
public class BookDocumentPurposeReview implements TaskResumePreparation {
    public static final String WAITING_KIND = "DOCUMENT_PURPOSE";

    @Override
    public boolean supports(com.unifiedmedia.cms.entity.PipelineTask task, String previousStatus, String waitingKind) {
        return WAITING_KIND.equals(waitingKind);
    }

    @Override
    public void prepare(com.unifiedmedia.cms.entity.PipelineTask task, String waitingKind) {
        TaskResumePreparations.clearWaitingOutcome(task);
    }
    private final PipelineTaskRepository tasks;
    private final PipelineRunRepository runs;
    private final BookTaskEvents events;
    private final ObjectMapper json;

    @Autowired
    public BookDocumentPurposeReview(PipelineTaskRepository tasks, PipelineRunRepository runs,
                                     BookTaskEvents events, ObjectMapper json) {
        this.tasks = tasks;
        this.runs = runs;
        this.events = events;
        this.json = json;
    }

    BookDocumentPurposeReview(PipelineTaskRepository tasks, ObjectMapper json) {
        this(tasks, null, null, json);
    }

    public record Review(String inputHash,String kind,List<String> reasons,String decision) {}
    public record DecisionSaved(UUID taskId, UUID runId, String credentialId, String decision) {}
    public static final class Awaiting extends RuntimeException {
        private final Review review;
        public Awaiting(Review review){super("请确认是否入库");this.review=review;}
        public Review review(){return review;}
    }
    public static final class Skipped extends RuntimeException {}
    public void requireChoice(UUID taskId,BookReaderPlugin.Result read) {
        var assessment=BookDocumentPurpose.assess(read.document());
        if(assessment.isEmpty())return;
        var task=tasks.findById(taskId).orElseThrow(()->new IllegalStateException("任务不存在"));
        Object stored=task.getOrganizationOutcome()==null?null:task.getOrganizationOutcome().get("purposeReview");
        Review previous=stored==null?null:json.convertValue(stored,Review.class);
        if(previous!=null&&read.sourceHash().equals(previous.inputHash())) {
            if("INCLUDE".equals(previous.decision()))return;
            if("SKIP".equals(previous.decision()))throw new Skipped();
        }
        throw new Awaiting(new Review(read.sourceHash(),assessment.get().kind(),assessment.get().reasons(),"PENDING"));
    }

    /**
     * 独立事务保存用途确认决策并授予续跑凭据（锁序 Job→Run→Task；取消优先；禁止重复提交）。
     * 与运行激活解耦：同 Run 另有文件执行时决策照常落库，待 Run 释放执行权后由
     * {@link com.unifiedmedia.cms.service.RunResumeHandover} 凭凭据自动接手续跑。
     */
    @Transactional
    public DecisionSaved decide(UUID taskId, String inputHash, boolean include) {
        if (inputHash == null || !inputHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("文件确认信息无效");
        }
        var locator = tasks.findRunJobLocatorById(taskId)
                .orElseThrow(() -> new IllegalStateException("任务不存在"));
        if (locator.getJobId() == null || locator.getRunId() == null) {
            throw new IllegalStateException("旧任务不支持用途确认");
        }
        runs.lockJobForUpdate(locator.getJobId())
                .orElseThrow(() -> new IllegalStateException("作业不存在"));
        var run = runs.lockById(locator.getRunId())
                .orElseThrow(() -> new IllegalStateException("运行不存在"));
        var task = tasks.lockById(taskId)
                .orElseThrow(() -> new IllegalStateException("任务不存在"));
        if (!locator.getJobId().equals(task.getJobId())
                || !locator.getRunId().equals(task.getRunId())
                || !run.getJobId().equals(task.getJobId())
                || !run.getId().equals(task.getRunId())) {
            throw new IllegalStateException("任务归属已变化，拒绝操作");
        }
        if (run.getStatus() == PipelineRunStatus.CANCELLING || run.getStatus() == PipelineRunStatus.CANCELLED) {
            throw new IllegalStateException("运行正在取消或已取消，不能提交用途确认");
        }
        if (!"PENDING_ARBITRATION".equals(task.getStatus()) || task.getOrganizationOutcome() == null) {
            throw new IllegalStateException("当前任务已不需要用途确认");
        }
        if (!"DOCUMENT_PURPOSE".equals(ResumeCredential.waitingKind(task))) {
            throw new IllegalStateException("当前任务不在用途确认阶段");
        }
        var outcome = new LinkedHashMap<>(task.getOrganizationOutcome());
        var previous = json.convertValue(outcome.get("purposeReview"), Review.class);
        if (previous == null || !inputHash.equals(previous.inputHash())) {
            throw new IllegalStateException("文件已变化，请刷新任务");
        }
        if (!"PENDING".equals(previous.decision())) {
            throw new IllegalStateException("用途确认已保存，请勿重复提交");
        }
        var choice = new Review(previous.inputHash(), previous.kind(), previous.reasons(), include ? "INCLUDE" : "SKIP");
        outcome.put("purposeReview", json.convertValue(choice, Map.class));
        // 保留 waiting.kind=DOCUMENT_PURPOSE 直到接管激活，以便 ResumeCredential 校验阶段一致。
        task.setOrganizationOutcome(outcome);
        ResumeCredential.grant(task);
        String credentialId = ResumeCredential.idOf(task);
        tasks.saveAndFlush(task);
        if (events != null) events.changed(task);
        return new DecisionSaved(taskId, run.getId(), credentialId, choice.decision());
    }
}
