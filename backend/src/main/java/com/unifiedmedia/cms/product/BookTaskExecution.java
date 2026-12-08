package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationException;
import com.unifiedmedia.cms.pipeline.schedule.WorkRequest;
import com.unifiedmedia.cms.pipeline.schedule.WorkScheduler;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.service.AssetDecisionService;
import org.springframework.stereotype.Service;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The fixed single-file lifecycle: domain stages and committed receipts, never an executable graph.
 *
 * <p>FIX-01 二段：单文件生命周期按 读取→处理→写入 三段提交共用三队列调度器。
 * 业务仍由本类决定每一步做什么（阶段体、成果引用、登记与收口），调度器只管
 * 类别、额度与时机——同批文件的读取不互相等整波，慢书的写入不占别人读取的
 * 空位，远程目标（115 等）写锁占用期间后续件留在队列不占槽。
 * 同步 {@link #execute} 保留原契约（顺序模式与单文件恢复仍逐件推进）。
 */
@Service
@lombok.extern.slf4j.Slf4j
public final class BookTaskExecution {
    private final BookTaskExecutionStore state;
    private final BookSourceSnapshot inputs;
    private final BookTaskContentWorkflow content;
    private final TemporaryFileService temporary;
    private final PipelineCancellationGuard cancellation;
    private final PipelineSourceArbitrationRepository sources;
    private final BookExecutionCancellation interrupted;
    private final com.unifiedmedia.cms.content.BookInputReuseService reuse;
    private final WorkScheduler scheduler;
    private final BookTaskWriteStage writeStage;
    private final BookStagingCleanupTracker cleanupTracker;
    private volatile com.unifiedmedia.cms.pipeline.schedule.RateLimitCooldownResumeService cooldownResumes;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCooldownResumes(com.unifiedmedia.cms.pipeline.schedule.RateLimitCooldownResumeService cooldownResumes) {
        this.cooldownResumes = cooldownResumes;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public BookTaskExecution(
            BookTaskExecutionStore state,
            BookSourceSnapshot inputs,
            BookTaskContentWorkflow content,
            TemporaryFileService temporary,
            PipelineCancellationGuard cancellation,
            PipelineSourceArbitrationRepository sources,
            BookExecutionCancellation interrupted,
            com.unifiedmedia.cms.content.BookInputReuseService reuse,
            WorkScheduler scheduler,
            BookTaskWriteStage writeStage,
            BookStagingCleanupTracker cleanupTracker) {
        this.state = state;
        this.inputs = inputs;
        this.content = content;
        this.temporary = temporary;
        this.cancellation = cancellation;
        this.sources = sources;
        this.interrupted = interrupted;
        this.reuse = reuse;
        this.scheduler = scheduler;
        this.writeStage = writeStage;
        this.cleanupTracker = cleanupTracker;
    }

    /** 兼容既有单测直调的 15 参构造器，内部组装写入段与暂存清理追踪器。 */
    public BookTaskExecution(BookTaskExecutionStore state,BookSourceSnapshot inputs,BookTaskContentWorkflow content,
            BookTaskPublicationWorkflow publication,TemporaryFileService temporary,PipelineCancellationGuard cancellation,
            PipelineSourceArbitrationRepository sources,PipelineMetadataDecisionRepository metadata,AssetDecisionService images,
            BookExecutionCancellation interrupted,com.unifiedmedia.cms.content.BookInputReuseService reuse,
            com.unifiedmedia.cms.library.service.LibraryPublicationIndexer libraryIndex, BookOriginalPublication originals, com.unifiedmedia.cms.library.service.PortableOutputService portable,
            WorkScheduler scheduler) {
        this(state, inputs, content, temporary, cancellation, sources, interrupted, reuse, scheduler,
                new BookTaskWriteStage(state, publication, originals, portable, libraryIndex, temporary, metadata, images, reuse, null),
                new BookStagingCleanupTracker(temporary, scheduler));
    }
    public record Result(UUID taskId,String status) {}

    /**
     * 单文件生命周期：三段链式提交共用三队列。READ=领取执行权＋固化输入
     * （暂存字节计入预算，占满即暂停预读）；PROCESS=复用捷径或正文工作流；
     * WRITE=封面／发布／原件与登记（远程目标额度键在此声明）。
     * 链条任意处收口后统一释放输入副本与工作文件（保留规则与原边界一致）。
     */
    public CompletableFuture<Result> executeAsync(UUID runId,UUID worker,BookRunConfiguration.Plan plan,VfsFile source) {
        var staged=new StagedFile(runId,plan,source);
        // 单件大小超过暂存总预算：等不到任何空位，不排队——建行后给出明确任务
        // 结果，其余可执行文件继续（复核一轮反例：101 字节件在 100 字节预算下
        // 曾永远挂在队列里，任务行与终态皆无）。
        // 复核五轮组2（取消交接）：本快路径与 submitStage 同受「提交前直查＋
        // 提交后复验」约束——修前提交前后零取消检查：批次最后一次检查通过后、
        // 本件入队前取消落地并完成扫队时，该件在扫队之后才入队且此后本 Run 无
        // 任何新提交、无手动准入，再没有一次 cancelPending 能扫到它；READ 位被
        // 其他批次占满时该 work 永久排队，awaitBookFiles 挂死、原 Run 无法收敛。
        if(staged.stagedBytes>0&&scheduler.exceedsStagingBudget(staged.stagedBytes)) {
            try {
                cancellation.throwIfCancellationRequested(staged.runId);
            } catch(PipelineCancellationException cancelled) {
                return CompletableFuture.failedFuture(cancelled);
            }
            var outcome=scheduler.submit(new WorkRequest<>(runId,runId,WorkScheduler.Category.READ,Set.of(),0L,
                            ()->overBudgetResult(staged,worker)))
                    .thenApply(end->((ChainEnd)end).result())
                    .whenComplete((result,failure)->releaseStaged(staged));
            try {
                cancellation.throwIfCancellationRequested(staged.runId);
            } catch(PipelineCancellationException cancelled) {
                // 已入队（或已被并发扫除）：按组扫除幂等，未来以排队取消异常完成。
                scheduler.cancelPending(staged.runId);
            }
            return outcome;
        }
        // 提交读取段时任务行尚未建立：以 runId 作队列身份，处理/写入段用真实任务行；
        // 组身份恒为 runId——按组取消能移除本文件任何尚未开工的排队段。
        return submitStage(staged,WorkScheduler.Category.READ,readResources(staged),staged.stagedBytes,
                        ()->runRead(staged,worker))
                .thenCompose(opened->opened instanceof ChainEnd end
                        ?CompletableFuture.<Object>completedFuture(end)
                        // 读完即交接：读取空位即刻归还；暂存额度按文件持有，
                        // 由文件收口时统一归还，处理段不重复计入。
                        :submitStage(staged,WorkScheduler.Category.PROCESS,Set.of(),0L,
                                ()->runProcess(staged)))
                .thenCompose(processed->processed instanceof ChainEnd end
                        ?CompletableFuture.<Object>completedFuture(end)
                        // 做完即可发布：正文成果直接进写入队列，不回头等整批。
                        :submitWrite(staged))
                .thenApply(finished->((ChainEnd)finished).result())
                .whenComplete((result,failure)->{
                    // FIX-01 复核六轮组3：先沿既有生命周期确定终态（含 PROCESS→WRITE 交接前取消），
                    // 再统一释放输入副本、工作文件与暂存额度——修前先调 releaseStaged 时 terminal 仍为 null
                    // 跳过工作文件清理，后写 CANCELLED 导致工作文件遗留。
                    try {
                        if(failure!=null)convergeChainFailure(staged,failure);
                    } finally {
                        releaseStaged(staged);
                    }
                });
    }

    private CompletableFuture<Object> submitWrite(StagedFile staged) {
        long queuedAt = System.nanoTime();
        return submitStage(staged, WorkScheduler.Category.WRITE, writeResources(staged.plan), 0L, () -> {
            long startedAt = System.nanoTime();
            try {
                return runWrite(staged);
            } finally {
                log.debug("Book archive timing: task={} writeQueueMs={} writeStageMs={}", staged.lease.taskId(),
                        (startedAt - queuedAt) / 1_000_000L, (System.nanoTime() - startedAt) / 1_000_000L);
            }
        });
    }

    /**
     * 阶段交接的取消竞态闭合（FIX-01 复核二轮）：取消事务可能落在「上一段刚
     * 收口、下一段尚未入队」或「入队解析被闸门卡住」的窗口——提交前直查取消
     * 省一次无谓排队；提交后复验一次，若已进入取消即按组扫除本文件尚未开工的
     * 排队段，未来以排队取消异常完成并走链收口。修前该窗口内的取消只能等
     * 他人归还额度、闭包开工后靠检查点发现——卡在写闸门解析的件在取消后
     * 仍悬挂到额度放行才收敛（反例见 RemoteIdentityIsolation 集成）。
     */
    private CompletableFuture<Object> submitStage(StagedFile staged,WorkScheduler.Category category,
            Set<String> resources,long stagedBytes,java.util.concurrent.Callable<Object> execution) {
        try {
            cancellation.throwIfCancellationRequested(staged.runId);
        } catch(PipelineCancellationException cancelled) {
            return CompletableFuture.failedFuture(cancelled);
        }
        var outcome=scheduler.submit(new WorkRequest<>(staged.runId,
                staged.lease==null?staged.runId:staged.lease.taskId(),category,resources,stagedBytes,execution));
        try {
            cancellation.throwIfCancellationRequested(staged.runId);
        } catch(PipelineCancellationException cancelled) {
            // 提交与取消的竞态：本段已入队（或已被并发扫除）——按组扫除幂等，
            // 已开工段由闭包内检查点收敛，不影响已收口段。
            scheduler.cancelPending(staged.runId);
        }
        return outcome;
    }

    /** 单件超预算收口：建行＋FAILED＋可操作提示；零字节提交，不占兄弟件的额度。 */
    private Object overBudgetResult(StagedFile staged,UUID worker) throws Exception {
        try {
            cancellation.throwIfCancellationRequested(staged.runId);
            var acquired=state.begin(staged.runId,worker,staged.source);
            if(acquired.isEmpty())return new ChainEnd(new Result(null,"UNCHANGED"));
            staged.lease=acquired.get();
            staged.terminal="FAILED";
            state.finish(staged.lease,staged.terminal,"文件大小 "+staged.stagedBytes
                    +" 字节超过整理暂存预算上限（配置 cms.schedule.staging-budget-bytes），"
                    +"该文件已跳过，其余文件继续；上调预算后可重试本文件");
            return new ChainEnd(new Result(staged.lease.taskId(),staged.terminal));
        } catch(Exception failure) {
            if(staged.lease==null)throw failure;
            return converge(staged,failure);
        }
    }

    /** 同步包装：保留顺序模式与单文件恢复的逐件契约（含取消直接上抛）。 */
    public Result execute(UUID runId,UUID worker,BookRunConfiguration.Plan plan,VfsFile source) throws Exception {
        try {
            return executeAsync(runId,worker,plan,source).join();
        } catch(CompletionException wrapped) {
            var cancelled=PipelineCancellationException.unwrap(wrapped);
            if(cancelled!=null)throw cancelled;
            var cause=wrapped.getCause()!=null?wrapped.getCause():wrapped;
            if(cause instanceof Exception failure)throw failure;
            if(cause instanceof Error error)throw error;
            throw wrapped;
        }
    }

    /** 读取段：领取执行权并固化输入字节（暂存额度在副本落盘前按真实字节核验）；
     *  begin 之前的异常沿用旧边界上抛（无任务行可收口）。 */
    private Object runRead(StagedFile staged,UUID worker) throws Exception {
        try {
            // 准入已按已知大小计入预算：本件在文件收口前持续占用，accountedBytes
            // 同步登记，保证任何收口路径归还的额度与计入的严格一致。
            staged.accountedBytes=staged.stagedBytes;
            cancellation.throwIfCancellationRequested(staged.runId);
            var acquired=state.begin(staged.runId,worker,staged.source);
            if(acquired.isEmpty())return new ChainEnd(new Result(null,"UNCHANGED"));
            staged.lease=acquired.get();
            staged.guard=()->{
                cancellation.throwIfCancellationRequested(staged.runId);
                state.guard(staged.lease);
            };
            // 副本落盘前按真实字节核验预算（FIX-01 复核二轮）：准入已计入的额度内
            // 直行；超出部分原子补计，补计失败即拒绝——副本不落盘、本件 FAILED、
            // 兄弟件额度不受影响（修前只对未知大小件在副本写完后核验，扫描后
            // 增长的已知件从未复验为红）。accountedBytes 与核验同步登记，
            // 任何收口路径归还的额度与计入严格一致。
            // 复核五轮组4：远端输入走受限整件下载（写入前按总预算权威预检、恰一份
            // 登记暂存文件落盘、失败即清理＋欠账上报）——「缓存底本＋借出副本」
            // 两份重叠（60 字节件峰值 120 超 100 预算）随之消除。
            staged.captured=inputs.capture(staged.source,staged.guard,
                    actualBytes->reserveCopyBytes(staged,actualBytes),
                    leftOver->holdCaptureCleanupDebt(staged,leftOver),
                    scheduler.stagingBudgetBytes());
            return staged;
        } catch(Exception failure) {
            if(staged.lease==null)throw failure;
            return converge(staged,failure);
        } catch(LinkageError incompatible) {
            if(staged.lease==null)throw incompatible;
            return convergeLinkage(staged,incompatible);
        }
    }

    /** 写入暂存副本前的真实字节核验：已在准入计入的额度内不重复计；超出部分
     *  原子补计，补计失败即拒绝（副本未落盘）。核验与 accountedBytes 登记同拍，
     *  后续任何收口（失败／取消／清理异常）归还的额度都与计入严格一致。 */
    private boolean reserveCopyBytes(StagedFile staged,long actual) {
        if(actual<=staged.accountedBytes)return true;
        long delta=actual-staged.accountedBytes;
        if(!scheduler.tryAccountStaging(delta))return false;
        staged.accountedBytes=actual;
        return true;
    }

    /** 处理段：复用捷径或正文工作流；待裁决在此保存进度并停链（工作文件保留，续跑复用）。 */
    private Object runProcess(StagedFile staged) throws Exception {
        try {
            staged.guard.run();
            var plan=staged.plan;
            staged.fragment=plan.analysis().fragmentFor(staged.source.getRemotePath());
            var reused=staged.fragment==null?reuse.reuse(staged.lease.taskId(),staged.runId,staged.captured.file()):Optional.<UUID>empty();
            if(reused.isPresent()) {
                staged.guard.run();
                var outcome = writeStage.finishReused(staged.lease, staged.captured.file(), reused.get(), plan);
                staged.terminal = outcome.status();
                return new ChainEnd(new Result(staged.lease.taskId(), staged.terminal));
            }
            staged.filePlan=plan.forFormat(staged.source.getFormat());
            staged.artifacts=new ArtifactSourceRegistry();
            UUID taskId = staged.lease.taskId();
            var workspace = new BookReaderPlugin.Workspace() {
                @Override public Path allocate(String name) { return temporary.createWorkspaceFile(taskId, name); }
                @Override public Optional<Path> find(String name) { return temporary.findWorkspaceFile(taskId, name); }
            };
            boolean skipInternet=state.skipsRemainingSources(staged.lease)||sources.findByTaskIdAndSourceId(staged.lease.taskId(),OrganizerInternetService.REVIEW_SOURCE)
                    .map(row->"SKIPPED".equals(row.getStatus())).orElse(false);
            var lastProgressPersistedNanos=new java.util.concurrent.atomic.AtomicLong(0L);
            var observer=new BookTaskContentWorkflow.Observer() {
                        public void readingProgress(String stage,int completed,int total) {
                            long now=System.nanoTime();
                            long previous=lastProgressPersistedNanos.get();
                            if(completed==0||completed==1||completed==total||total<=25||previous==0L||now-previous>=500_000_000L) {
                                lastProgressPersistedNanos.set(now);
                                state.readingProgress(staged.lease,stage,completed,total);
                            }
                        }
                        public void informationReady(BookTaskInformationStage.Result result) { state.information(staged.lease,result); }
                        public boolean awaitTitleConfirmation() {
                            return state.awaitMissing(staged.lease,List.of(new com.unifiedmedia.cms.pipeline.core.MetadataCompletenessChecker.MissingMetadataField(
                                    "title","书名（文件内题名疑似混入文案）")));
                        }
                        public void metadataReady(BookTaskContentWorkflow.Observations result) { state.metadata(staged.lease,result); }
                        public void coversPrepared(BookCoverPreparationStage.Result result) { state.covers(staged.lease,result); }
                        public void contentSaved(BookContentSaveStage.Result result) { state.content(staged.lease,result); }
                    };
            var result=staged.fragment==null
                    ?content.execute(staged.runId,staged.lease.taskId(),staged.filePlan,staged.captured.file(),workspace,staged.artifacts,skipInternet,staged.guard,observer,plan.continueOnFailure())
                    :content.execute(staged.runId,staged.lease.taskId(),staged.filePlan,staged.captured.file(),workspace,staged.artifacts,skipInternet,staged.guard,observer,plan.continueOnFailure(),staged.fragment);
            if(result instanceof BookTaskContentWorkflow.AwaitingTitle)return new ChainEnd(new Result(staged.lease.taskId(),"PENDING_ARBITRATION"));
            if(result instanceof BookTaskContentWorkflow.AwaitingSource pending) {
                var conflicts = pending.observations().sources().conflictCandidates();
                var conflictSources = conflicts.stream()
                        .map(com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary::source)
                        .collect(java.util.stream.Collectors.toSet());
                var primarySelection = pending.observations().sources().sources().stream()
                        .filter(item -> item.result().selection()!=null && (conflictSources.isEmpty() || conflictSources.contains(item.sourceId())))
                        .map(item -> item.result().selection())
                        .findFirst().orElse(null);
                String primarySource = primarySelection != null
                        ? primarySelection.sourceId()
                        : (conflicts.isEmpty()
                            ? pending.observations().sources().sources().get(0).sourceId()
                            : conflicts.get(0).source());
                // 任务列表与待裁决提示统一按最终可信候选计数，不沿用插件原始搜索条数
                var recs = conflicts.stream()
                        .map(c -> c.title() + (c.authors().isEmpty() ? "" : " / " + String.join("、", c.authors())))
                        .limit(5).toList();
                var matchReason = primarySelection != null && primarySelection.matchReason() != null
                        ? primarySelection.matchReason()
                        : com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.MatchReason.MULTIPLE_MATCHES;
                var request = new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest(
                        primarySource,
                        primarySelection != null ? primarySelection.safeQueryTitle() : null,
                        primarySelection != null ? primarySelection.safeQueryAuthor() : null,
                        conflicts.size(),
                        recs,
                        matchReason,
                        conflicts);
                state.awaitSource(staged.lease, request, pending.observations().sources().arbitrationReason());
                return new ChainEnd(new Result(staged.lease.taskId(),"PENDING_ARBITRATION"));
            }
            if(result instanceof BookTaskContentWorkflow.AwaitingInternet pending) {
                state.awaitSource(staged.lease,pending.observations().internet().selection());
                return new ChainEnd(new Result(staged.lease.taskId(),"PENDING_ARBITRATION"));
            }
            staged.saved=(BookTaskContentWorkflow.Saved)result;
            return staged;
        } catch(BookDocumentPurposeReview.Awaiting pending) {
            staged.guard.run();
            state.awaitPurpose(staged.lease,pending.review());
            return new ChainEnd(new Result(staged.lease.taskId(),"PENDING_ARBITRATION"));
        } catch(BookDocumentPurposeReview.Skipped skipped) {
            staged.terminal="SKIPPED";
            state.finish(staged.lease,staged.terminal,null);
            return new ChainEnd(new Result(staged.lease.taskId(),staged.terminal));
        } catch(Exception failure) {
            return converge(staged,failure);
        } catch(LinkageError incompatible) {
            return convergeLinkage(staged,incompatible);
        }
    }

    /** 写入段：封面与发布、原件处置、库登记与收口；委托 {@link BookTaskWriteStage}。 */
    private Object runWrite(StagedFile staged) throws Exception {
        try {
            var outcome = writeStage.execute(new BookTaskWriteStage.Context(
                    staged.lease, staged.plan, staged.filePlan, staged.saved,
                    staged.captured.file(), staged.fragment, staged.artifacts, staged.guard));
            if (outcome.terminal()) {
                staged.terminal = outcome.status();
            }
            return new ChainEnd(new Result(staged.lease.taskId(), outcome.status()));
        } catch(BookDocumentPurposeReview.Awaiting pending) {
            staged.guard.run();
            state.awaitPurpose(staged.lease,pending.review());
            return new ChainEnd(new Result(staged.lease.taskId(),"PENDING_ARBITRATION"));
        } catch(BookDocumentPurposeReview.Skipped skipped) {
            staged.terminal="SKIPPED";
            state.finish(staged.lease,staged.terminal,null);
            return new ChainEnd(new Result(staged.lease.taskId(),staged.terminal));
        } catch(Exception failure) {
            return converge(staged,failure);
        } catch(LinkageError incompatible) {
            return convergeLinkage(staged,incompatible);
        }
    }

    /**
     * 13:34 事故收口：组件二进制不兼容（NoSuchMethodError 等）是 Error，
     * 不落上方 catch(Exception)——修复前穿透文件执行边界，任务行停在
     * RUNNING、无错误信息，Run 被 executor fallback 以原始 JVM 报文标
     * FAILED。此处把任务收口为 FAILED＋分类文案，完整 JVM 报文只留服务
     * 日志；兄弟文件按既有规则继续自身生命周期；已保存正文与发布证据
     * 保留（收口不释放工作文件，重试复用既有成果）。
     * 刻意只捕 LinkageError：VirtualMachineError/StackOverflowError 等
     * JVM 级故障必须继续上抛，不用一层 Throwable 掩盖。
     */
    private Object convergeLinkage(StagedFile staged,LinkageError incompatible) {
        log.error("[BookTaskExecution] 任务 {} 服务组件版本不兼容（run {}，文件 {}）",
                staged.lease.taskId(),staged.runId,staged.source.getRemotePath(),incompatible);
        staged.terminal="FAILED";
        state.finish(staged.lease,staged.terminal,"服务组件版本不兼容，处理未完成；已保存成果保留，请重启服务后重试");
        return new ChainEnd(new Result(staged.lease.taskId(),staged.terminal));
    }

    /** 既有失败收口：取消走 CANCELLED 并以控制流异常上抛；明确限流持久化冷却时点与已完成阶段并释放线程；其余收口 FAILED＋安全原因。 */
    private Object converge(StagedFile staged,Exception failure) {
        var cancelled=interrupted.resolve(staged.runId,failure);
        staged.terminal=cancelled!=null?"CANCELLED":"FAILED";
        String message=failure instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException storageFailure
                ?com.unifiedmedia.cms.pipeline.storage.StorageFailureMessages.message(storageFailure):failure.getMessage();
        var cooldowns=cooldownResumes;
        if(cancelled!=null && cooldowns!=null) {
            try { cooldowns.clearForTask(staged.lease.taskId()); } catch(RuntimeException ignored) {}
        } else if(cancelled==null && cooldowns!=null) {
            var rateLimit=com.unifiedmedia.cms.pipeline.schedule.RateLimitCooldownResumeService.findExplicitRateLimit(failure);
            if(rateLimit.isPresent()) {
                var resumeAfter=cooldowns.computeResumeAfter(rateLimit.get());
                UUID affectedNode=staged.plan!=null && staged.plan.publication()!=null && staged.plan.publication().outputStorageNode()!=null
                        ?staged.plan.publication().outputStorageNode()
                        :staged.source!=null?staged.source.getStorageNodeId():null;
                String accountScope=cooldowns.resolveAccountScope(affectedNode);
                String completedStage=staged.saved!=null?"CONTENT_SAVED"
                        :staged.captured!=null?"SOURCE_READ":"QUEUED";
                try {
                    cooldowns.recordCooldown(staged.lease.taskId(),staged.runId,accountScope,resumeAfter,completedStage,message);
                } catch(RuntimeException persistFailure) {
                    log.warn("[BookTaskExecution] 持久化限流冷却记录失败: taskId={}, err={}", staged.lease.taskId(), persistFailure.getMessage());
                }
            }
        }
        state.finish(staged.lease,staged.terminal,cancelled==null?message:null);
        if(cancelled!=null)throw cancelled;
        return new ChainEnd(new Result(staged.lease.taskId(),staged.terminal));
    }

    private void holdCaptureCleanupDebt(StagedFile staged,java.nio.file.Path leftOver) {
        if(cleanupTracker.holdCaptureCleanupDebt(leftOver,staged.accountedBytes)) {
            staged.cleanupDebtHeld=true;
        }
    }

    private void releaseStaged(StagedFile staged) {
        cleanupTracker.release(staged.captured, staged.lease == null ? null : staged.lease.taskId(),
                staged.terminal, staged.accountedBytes, staged.cleanupDebtHeld);
    }

    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString="${cms.schedule.staging-cleanup-retry-millis:30000}",
            initialDelayString="${cms.schedule.staging-cleanup-retry-millis:30000}")
    public int retryStagingCleanupDebt() {
        return cleanupTracker.retryStagingCleanupDebt();
    }

    /**
     * 阶段交接失败收口（FIX-01 复核一轮）：提交被拒/调度器关闭/按组取消排队件
     * 等逃出三段闭包的失败，若已领取任务行则给出明确终态——不留 RUNNING 孤儿。
     * 排队件按组取消不等远端写额度放行即收口 CANCELLED；其余失败收口 FAILED，
     * 已保存正文与发布证据保留（工作文件不释放，重试复用）。
     */
    private void convergeChainFailure(StagedFile staged,Throwable failure) {
        if(staged.lease==null||staged.terminal!=null)return;
        var cause=failure instanceof CompletionException&&failure.getCause()!=null?failure.getCause():failure;
        if(cause instanceof com.unifiedmedia.cms.pipeline.schedule.ScheduledWorkAbortedException
                ||cause instanceof PipelineCancellationException) {
            state.finish(staged.lease,"CANCELLED",null);
            staged.terminal="CANCELLED";
            return;
        }
        log.error("[BookTaskExecution] 任务 {} 阶段交接失败（run {}，文件 {}）",
                staged.lease.taskId(),staged.runId,staged.source.getRemotePath(),cause);
        String message=cause instanceof com.unifiedmedia.cms.pipeline.schedule.StagingBudgetExceededException over
                ?over.getMessage()
                :cause instanceof com.unifiedmedia.cms.pipeline.schedule.SchedulerClosedException
                ?"任务调度中断（服务关闭或提交被拒），处理未完成；已保存成果保留，请重试任务"
                :cause instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException storageFailure
                ?com.unifiedmedia.cms.pipeline.storage.StorageFailureMessages.message(storageFailure)
                :cause.getMessage();
        state.finish(staged.lease,"FAILED",message);
        staged.terminal="FAILED";
    }

    /**
     * 来源读取额度键（FIX-01 三段）：读取件声明来源节点，闸门经适配器归并到
     * 稳定来源身份——受阻的远端下载把同账号后续读取留在队列不占读取线程，
     * 本地/其他账号读取照常；本地来源由闸门判 LOCAL 不受限。
     */
    private static Set<String> readResources(StagedFile staged) {
        var source=staged.source.getStorageNodeId();
        return source==null?Set.of():Set.of("storage-read:"+source);
    }

    /** 远程目标写入额度键：本地目标由闸门判 LOCAL 不受限，115/网盘类按目标节点串行。 */
    private static Set<String> writeResources(BookRunConfiguration.Plan plan) {
        var output=plan.publication().outputStorageNode();
        return output==null?Set.of():Set.of("storage-write:"+output);
    }

    /** 阶段链共享上下文：一次文件生命周期跨三段提交的受管引用与成果。 */
    private static final class StagedFile {
        final UUID runId;
        final BookRunConfiguration.Plan plan;
        final VfsFile source;
        /** 固化输入的暂存字节：读取件准入时计入，文件收口时一次归还。 */
        final long stagedBytes;
        /** 已计入调度器的暂存字节（known=大小；未知输入按实际读取量核验后登记）。 */
        long accountedBytes;
        /** capture 失败副本清理未成、欠账已在册（复核四轮 2a）：收口不归还额度。 */
        boolean cleanupDebtHeld;
        BookTaskExecutionStore.Lease lease;
        Runnable guard;
        BookSourceSnapshot.Captured captured;
        ConfirmedFragments.Part fragment;
        BookTaskContentWorkflow.Plan filePlan;
        ArtifactSourceRegistry artifacts;
        BookTaskContentWorkflow.Saved saved;
        String terminal;
        StagedFile(UUID runId,BookRunConfiguration.Plan plan,VfsFile source) {
            this.runId=runId;this.plan=plan;this.source=source;
            this.stagedBytes=source.getSize()==null?0L:source.getSize();
        }
    }

    /** 链条终点：终态或待裁决结果（链条是否继续由调用方区分 StagedFile 与本类型）。 */
    private record ChainEnd(Result result) {}
}
