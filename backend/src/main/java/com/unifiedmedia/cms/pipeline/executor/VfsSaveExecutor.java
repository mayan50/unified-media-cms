package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.service.StorageRoutingService;
import com.unifiedmedia.cms.service.StorageRoutingService.RoutingResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * VFS 落盘执行器：执行明确保存命令，核对物理文件后提交关联。
 * <p>
 * 核心流程：排序 Command → 路由算目标 → 策略搬运 → DbHandler 落库（命令只来自显式发布路径）
 * <p>
 * D-1.4 扩展：
 * <ul>
 *   <li>碰撞策略：AssetFile 永远新增；AssetAttachment 按 AssetRole.collisionPolicy 区分 OVERWRITE/DEMOTE</li>
 *   <li>同优先级命令按明确发布计划的顺序执行</li>
 * </ul>
 * <p>
 * 固定阶段直接提供发布身份及路由输入。
 * Spring 收集搬运策略，调用方显式提供所属业务的记录写入器。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VfsSaveExecutor {

    private final List<VfsTransferStrategy> transferStrategies;
    private final StorageRoutingService routingService;
    private final SourceMovePublication sourceMovePublication;
    private final VerifiedFilePublication verifiedFilePublication;

    /**
     * 落盘执行结果 — 记录成功和失败的命令。
     */
    public record PublishedCommand(AssetRole role, UUID storageNodeId, String path) {
        public PublishedCommand { Objects.requireNonNull(role); Objects.requireNonNull(storageNodeId); Objects.requireNonNull(path); }
    }
    public record SkippedCommand(AssetRole role, String path, String reason) {
        public SkippedCommand { Objects.requireNonNull(role); }
    }
    public record ExecuteResult(List<PublishedCommand> savedFiles, List<FailedCommand> failures, List<SkippedCommand> skippedFiles) {
        public ExecuteResult(List<PublishedCommand> savedFiles, List<FailedCommand> failures) {
            this(savedFiles, failures, List.of());
        }
        public ExecuteResult {
            savedFiles = List.copyOf(savedFiles);
            failures = List.copyOf(failures);
            skippedFiles = skippedFiles == null ? List.of() : List.copyOf(skippedFiles);
        }
        public List<String> successRoles() { return savedFiles.stream().map(file->file.role().name()).toList(); }
        public boolean hasFailures() { return !failures.isEmpty(); }
        public boolean hasSkipped(AssetRole role) { return skippedFiles.stream().anyMatch(s -> s.role() == role); }
        public String failureSummary() {
            // 面向用户任务错误：明确失败环节与已脱敏原因，不用只有数量的“附件保存失败”。
            return failures.stream().map(FailedCommand::userMessage).collect(Collectors.joining("；"));
        }
    }

    public record FailedCommand(AssetRole role, String source, String errorMessage, String stage, String stageLabel) {
        public FailedCommand(AssetRole role, String source, String errorMessage) {
            this(role, source, errorMessage, null, null);
        }
        public String userMessage() {
            return "「" + roleLabel() + "」发布落盘失败：" + errorMessage;
        }
        private String roleLabel() {
            return role == null ? "文件" : role.getLabel();
        }
        @Override public String toString() {
            return "role=" + role + ", stage=" + stage + ", source=" + source + ", 原因=" + errorMessage;
        }
    }

    public record DeferredExecuteResult(ExecuteResult result, List<UUID> pendingSourceMoves) {
        public DeferredExecuteResult {
            Objects.requireNonNull(result);
            pendingSourceMoves = pendingSourceMoves == null ? List.of() : List.copyOf(pendingSourceMoves);
        }
    }

    public ExecuteResult execute(List<VfsSaveCommand> commands, PublicationBatch context,
            java.util.function.Function<TargetEntityType, PublicationRecordWriter> writers) {
        return executeInternal(commands, context, writers, false).result();
    }

    /** 延迟 MOVE 来源清理的执行入口：目标核验与文件登记完成后返回待清理意图，供调用方在入库后逐件结算。 */
    public DeferredExecuteResult executeDeferred(List<VfsSaveCommand> commands, PublicationBatch context,
            java.util.function.Function<TargetEntityType, PublicationRecordWriter> writers) {
        return executeInternal(commands, context, writers, true);
    }

    public void completeSourceCleanup(List<UUID> pendingSourceMoves) {
        if (pendingSourceMoves == null) return;
        for (UUID intentId : pendingSourceMoves) {
            sourceMovePublication.completeSourceCleanup(intentId);
        }
    }

    private DeferredExecuteResult executeInternal(List<VfsSaveCommand> commands, PublicationBatch context,
            java.util.function.Function<TargetEntityType, PublicationRecordWriter> writers,
            boolean deferSourceCleanup) {
        if (commands == null || commands.isEmpty()) {
            return new DeferredExecuteResult(new ExecuteResult(List.of(), List.of()), List.of());
        }

        // 主文件优先，同类保持发布计划的稳定顺序。
        List<VfsSaveCommand> sortedCmds = sortCommandsPriority(commands);

        log.info("[VfsSaveExecutor] Starting to execute {} commands for task {}",
                sortedCmds.size(), context.taskId());

        List<PublishedCommand> savedFiles = new ArrayList<>();
        List<FailedCommand> failures = new ArrayList<>();
        List<SkippedCommand> skippedFiles = new ArrayList<>();
        List<UUID> pendingSourceMoves = new ArrayList<>();

        for (VfsSaveCommand cmd : sortedCmds) {
            context.cancellationCheckpoint().run();
            try {
                savedFiles.add(executeOne(cmd, context, writers, deferSourceCleanup, pendingSourceMoves));
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (TargetConflictPendingException pendingConflict) {
                throw pendingConflict;
            } catch (TargetConflictSkippedException skippedConflict) {
                skippedFiles.add(new SkippedCommand(cmd.targetRole(), skippedConflict.destination(), skippedConflict.getMessage()));
                context.messages().accept("info", skippedConflict.getMessage());
            } catch(com.unifiedmedia.cms.content.BookVersionAttachmentService.AutomaticImageLockedException locked) {
                context.messages().accept("info",locked.getMessage());
            } catch (Exception e) {
                // 原始 exception/cause 可能嵌入签名 URL 或沙盒绝对路径；错误载荷、Task 日志
                // 和 logger 都只使用稳定的安全摘要，绝不输出栈或 cause message。
                String errorMsg = e instanceof com.unifiedmedia.cms.exception.InsufficientStorageException storage
                        ? String.format(java.util.Locale.ROOT,"所选存储剩余容量不足或低于配置阈值（可用 %.2f GiB），未写入文件",storage.getAvailableBytes()/1073741824.0)
                        : e instanceof SourceMovePublication.SourceCleanupPendingException
                        || e instanceof VerifiedFilePublication.ExistingTargetProtectedException
                        ? e.getMessage()
                        // 2026-11-23 修复轮：阶段化失败（源读取/查目录/建目录/上传原件/发布封面/核验目标/写回资料）携带脱敏原因与下一步。
                        : e instanceof PublicationStageException stageFailure ? stageFailure.getMessage()
                        : safeFailureMessage(cmd);
                String stageCode = e instanceof PublicationStageException stageFailure ? stageFailure.stageCode()
                        : e instanceof VerifiedFilePublication.ExistingTargetProtectedException ? "VERIFY_TARGET"
                        : cmd.targetRole() == AssetRole.COVER ? "PUBLISH_COVER"
                        : cmd.targetRole() == AssetRole.ORIGINAL_SOURCE ? "UPLOAD_ORIGINAL"
                        : "TARGET_UPLOAD";
                String stageLabel = e instanceof PublicationStageException stageFailure ? stageFailure.stageLabel()
                        : e instanceof VerifiedFilePublication.ExistingTargetProtectedException ? "核验目标"
                        : cmd.targetRole() == AssetRole.COVER ? "发布封面"
                        : cmd.targetRole() == AssetRole.ORIGINAL_SOURCE ? "上传原件"
                        : "目标上传";
                failures.add(new FailedCommand(cmd.targetRole(), cmd.safeSourceDescription(), errorMsg, stageCode, stageLabel));
                log.error("[VfsSaveExecutor] Command failed (collected): role={}, source={}",
                        cmd.targetRole(), cmd.safeSourceDescription());
                // 如果主文件(ORIGINAL_SOURCE)落盘失败，后续命令可能依赖主文件的 DB 记录，
                // 继续执行可能导致不一致。但仍然继续，让调用方统一处理回滚。
            }
        }

        if (failures.isEmpty()) {
            log.info("[VfsSaveExecutor] All {} commands executed successfully for task {}", sortedCmds.size(), context.taskId());
        } else {
            log.error("[VfsSaveExecutor] {}/{} commands FAILED for task {}: {}",
                    failures.size(), sortedCmds.size(), context.taskId(), failures);
        }

        return new DeferredExecuteResult(new ExecuteResult(savedFiles, failures, skippedFiles), pendingSourceMoves);
    }

    /**
     * 执行单条落盘指令。
     */
    private PublishedCommand executeOne(VfsSaveCommand cmd, PublicationBatch context,
            java.util.function.Function<TargetEntityType, PublicationRecordWriter> writers,
            boolean deferSourceCleanup, List<UUID> pendingSourceMoves) {
        log.info("[VfsSaveExecutor] Executing: role={}, source={}, targetEntity={}",
                cmd.targetRole(), cmd.safeSourceDescription(), cmd.targetEntity());

        try {
            // 2. 路由引擎算目标（StorageNode + relativePath）
            RoutingResult rr = resolveTarget(cmd, context);

            if (SourceMovePublication.handles(cmd)) {
                String savedPath;
                if (deferSourceCleanup) {
                    var moved = sourceMovePublication.publishFileDeferredResult(
                            cmd, rr.storageNode(), rr.relativePath(), context.owner(), writers.apply(cmd.targetEntity()));
                    if (moved.pendingCleanupIntent() != null) pendingSourceMoves.add(moved.pendingCleanupIntent());
                    savedPath = moved.destination();
                } else {
                    savedPath = sourceMovePublication.publishFileAndReturnPath(
                            cmd, rr.storageNode(), rr.relativePath(), context.owner(), writers.apply(cmd.targetEntity()));
                }
                return new PublishedCommand(cmd.targetRole(), rr.storageNode().getId(), savedPath);
            }
            if (VerifiedFilePublication.handles(cmd)) {
                var saved=verifiedFilePublication.publishFile(cmd,rr.storageNode(),rr.relativePath(),context.owner(),writers.apply(cmd.targetEntity()));
                return new PublishedCommand(cmd.targetRole(),saved.getStorageNodeId(),saved.getRemotePath());
            }

            // 3. 找搬运策略
            VfsTransferStrategy strategy = findTransferStrategy(cmd);

            // 4. 物理落地
            VfsFile result = strategy.transfer(cmd, rr.storageNode(), rr.relativePath());

            // 5. 写数据库（NO_DB_REQUIRED 跳过）
            if (cmd.targetEntity() != TargetEntityType.NO_DB_REQUIRED) {
                PublicationRecordWriter handler = writers.apply(cmd.targetEntity());
                handler.savePublication(cmd, result, context.owner());
            }

            log.info("[VfsSaveExecutor] Command executed: role={}, path={}",
                    cmd.targetRole(), rr.relativePath());
            return new PublishedCommand(cmd.targetRole(),rr.storageNode().getId(),rr.relativePath());

        } catch (TargetConflictPendingException pendingConflict) {
            throw pendingConflict;
        } catch (TargetConflictSkippedException skippedConflict) {
            throw skippedConflict;
        } catch (com.unifiedmedia.cms.exception.InsufficientStorageException insufficient) {
            throw insufficient;
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw new java.util.concurrent.CancellationException("文件保存已取消");
        } catch (com.unifiedmedia.cms.content.BookVersionAttachmentService.AutomaticImageLockedException e) {
            throw e;
        } catch (VerifiedFilePublication.ExistingTargetProtectedException e) {
            context.messages().accept("error", e.getMessage());
            throw e;
        } catch (SourceMovePublication.SourceCleanupPendingException e) {
            context.messages().accept("error", e.getMessage());
            throw e;
        } catch (PublicationStageException stage) {
            // 阶段消息在 PublicationStageException 内已脱敏（无 cause、静态短语，无 URL/Cookie/
            // 原始报文/沙盒路径）；按原样上抛，批次汇总才能按类型带上阶段信息。
            String msg = stage.getMessage();
            log.error("[VfsSaveExecutor] {}", msg);
            context.messages().accept("error", "❌ " + msg);
            throw stage;
        } catch (IllegalStateException e) {
            // 路由规则缺失等配置问题 — 记录详细日志帮助用户排查
            String msg = safeFailureMessage(cmd);
            log.error("[VfsSaveExecutor] {}", msg);
            context.messages().accept("error", "❌ " + msg);
            // 提示用户可能的解决方案
            if (e.getMessage() != null && e.getMessage().contains("No storage routing found")) {
                context.messages().accept("warn", "💡 提示：请在 设置→路由 页面创建对应的存储路由规则 (category="
                        + cmd.mediaCategory() + ", role=" + cmd.targetRole() + ")");
            }
            // 上游异常的 cause 可能包含签名 URL 或本机沙盒路径；不得把它传播到
            // Task/Run 的统一错误处理（后者会记录异常消息/堆栈）。
            throw new RuntimeException(msg);
        } catch (Exception e) {
            String msg = safeFailureMessage(cmd);
            String site=java.util.Arrays.stream(e.getStackTrace()).filter(frame->frame.getClassName().startsWith("com.unifiedmedia."))
                    .findFirst().map(frame->frame.getClassName()+"#"+frame.getMethodName()+":"+frame.getLineNumber()).orElse("external");
            log.error("[VfsSaveExecutor] Failed to execute command: role={}, source={}, type={}, site={}",
                    cmd.targetRole(), cmd.safeSourceDescription(),e.getClass().getSimpleName(),site);
            context.messages().accept("error", "❌ " + msg);
            throw new RuntimeException(
                    msg);
        }
    }

    // ═══════════════════════════════════════
    //  排序策略（D-1.4 增强：含 executionIndex）
    // ═══════════════════════════════════════

    /**
     * 排序指令：主文件优先 → 附件其次 → NO_DB_REQUIRED 最后。
     * 同优先级内按 executionIndex 排序（拓扑序），executionIndex 相同时保持 FIFO。
     */
    private List<VfsSaveCommand> sortCommandsPriority(List<VfsSaveCommand> commands) {
        return commands.stream()
                .sorted(Comparator
                        .comparingInt(this::commandPriority)
                        .thenComparingInt(VfsSaveCommand::executionIndex))
                .collect(Collectors.toList());
    }

    private int commandPriority(VfsSaveCommand cmd) {
        if (cmd.targetEntity() == TargetEntityType.NO_DB_REQUIRED) return 200;
        return cmd.targetRole().isMainFile() ? 0 : 100;
    }

    // ═══════════════════════════════════════
    //  路由解析
    // ═══════════════════════════════════════

    /**
     * 调用路由引擎，根据 mediaCategory + targetRole + assetDraft 算出目标节点和路径。
     */
    private RoutingResult resolveTarget(VfsSaveCommand cmd, PublicationBatch context) {
        // 构建 Pebble 模板上下文
        Map<String, Object> contextVars = buildTemplateContext(cmd, context);

        String preferredOutput = context.outputStorageNode();
        RoutingResult routed;
        if (preferredOutput != null && !preferredOutput.isBlank()) {
            if (cmd.targetRelativePath() == null || cmd.targetRelativePath().isBlank()) {
                throw new IllegalStateException("显式输出存储要求发布计划提供目标相对路径");
            }
            UUID preferredNodeId;
            try {
                preferredNodeId = UUID.fromString(preferredOutput);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("显式输出存储标识无效");
            }
            routed = routingService.resolvePreferredNode(preferredNodeId,
                    context.outputDirectory(), 0L);
        } else {
            routed = routingService.resolveWithOverflow(
                    cmd.mediaCategory().name(),
                    cmd.targetRole().name(),
                    contextVars,
                    0L
            );
        }
        // 显式发布中路径的唯一权威是 Planner；Routing 只负责选择目标存储节点。
        if (cmd.targetRelativePath() == null) return routed;
        String directory = preferredOutput != null && !preferredOutput.isBlank()
                ? context.outputDirectory() : routed.outputDirectory();
        if (directory == null || directory.isBlank()) throw new IllegalStateException("发布缺少明确输出目录");
        return new RoutingResult(routed.storageNode(),
                com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(routed.storageNode(), directory, cmd.targetRelativePath()), directory);
    }

    /**
     * 构建 Pebble 模板渲染所需的上下文变量。
     * 兼容现有路由规则的模板语法，无需修改任何 Pebble 模板。
     * <p>
     * ★ Bug #16 修复：同时提供顶层变量和嵌套变量，
     * material.role 已退出用户路径规则，material 只提供 fileName/ext；顶层 role 仅保留给历史自定义规则。
     * 封面／正文／附属资源的内部用途由 cmd.targetRole() 判定，不依赖路径模板变量。
     */
    private Map<String, Object> buildTemplateContext(VfsSaveCommand cmd, PublicationBatch context) {
        Map<String, Object> vars = new HashMap<>();

        // ★ 顶层变量（Bug #16：模板 {category}/{role} 直接引用顶层变量）
        vars.put("category", cmd.mediaCategory().name());
        vars.put("role", cmd.targetRole().name());

        // asset 上下文
        Map<String, Object> asset = com.unifiedmedia.cms.service.OutputPathContext.asset(context.asset(),
                context.detail(), context.owner().assetId());
        vars.put("asset", asset);

        // material 上下文
        Map<String, Object> material = new HashMap<>();
        material.put("fileName", cmd.originalFileName());
        if (cmd.originalFileName() != null && cmd.originalFileName().contains(".")) {
            material.put("ext", cmd.originalFileName()
                    .substring(cmd.originalFileName().lastIndexOf('.') + 1));
        }
        vars.put("material", material);

        return vars;
    }

    // ═══════════════════════════════════════
    //  策略路由
    // ═══════════════════════════════════════

    private VfsTransferStrategy findTransferStrategy(VfsSaveCommand cmd) {
        SourceScheme scheme = cmd.scheme();
        return transferStrategies.stream()
                .filter(s -> s.supports(cmd.source()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "无支持的搬运策略: scheme=" + scheme + ", source=" + cmd.safeSourceDescription()));
    }


    private static String safeFailureMessage(VfsSaveCommand cmd) {
        return "落盘失败: role=" + cmd.targetRole() + ", source=" + cmd.safeSourceDescription()
                + "，请检查来源可访问性和目标存储配置";
    }
}
