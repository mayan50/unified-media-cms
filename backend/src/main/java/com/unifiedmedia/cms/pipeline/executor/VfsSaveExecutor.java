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
 * VFS 落盘执行器 — 掌控 I/O 策略的幕后黑手。
 * <p>
 * 核心流程：排序 Command → 路由算目标 → 策略搬运 → DbHandler 落库
 * <p>
 * Orchestrator 只管喊口号，落盘细节全部甩锅给本执行器。
 * Spring 自动收集所有 {@link VfsTransferStrategy} 和 {@link VfsDbHandler} 实现类。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VfsSaveExecutor {

    private final List<VfsTransferStrategy> transferStrategies;
    private final List<VfsDbHandler> dbHandlers;
    private final StorageRoutingService routingService;

    /**
     * 执行所有落盘指令。
     * <p>
     * 串行执行，主文件优先落盘（先拿数据库 ID），附件其次。
     *
     * @param context 任务上下文（包含 Command 列表和 AssetDraft）
     */
    public void executeAll(PipelineTaskContext context) {
        List<PipelineCommand> commands = context.getCommands();
        if (commands == null || commands.isEmpty()) return;

        // 1. 过滤 VfsSaveCommand 并排序
        List<VfsSaveCommand> sortedCmds = sortCommandsPriority(commands);

        log.info("[VfsSaveExecutor] Starting to execute {} commands for task {}",
                sortedCmds.size(), context.getTaskId());

        for (VfsSaveCommand cmd : sortedCmds) {
            executeOne(cmd, context);
        }

        log.info("[VfsSaveExecutor] All commands executed for task {}", context.getTaskId());
    }

    /**
     * 执行单条落盘指令。
     */
    private void executeOne(VfsSaveCommand cmd, PipelineTaskContext context) {
        log.info("[VfsSaveExecutor] Executing: role={}, source={}, targetEntity={}",
                cmd.targetRole(), cmd.source(), cmd.targetEntity());

        try {
            // 2. 路由引擎算目标（StorageNode + relativePath）
            RoutingResult rr = resolveTarget(cmd, context);

            // 3. 找搬运策略
            VfsTransferStrategy strategy = findTransferStrategy(cmd);

            // 4. 物理落地
            VfsFile result = strategy.transfer(cmd, rr.storageNode(), rr.relativePath());

            // 5. 写数据库（NO_DB_REQUIRED 跳过）
            if (cmd.targetEntity() != TargetEntityType.NO_DB_REQUIRED) {
                VfsDbHandler handler = findDbHandler(cmd.targetEntity());
                handler.saveRecord(cmd, result, context);
            }

            log.info("[VfsSaveExecutor] Command executed: role={}, path={}",
                    cmd.targetRole(), rr.relativePath());

        } catch (Exception e) {
            log.error("[VfsSaveExecutor] Failed to execute command: role={}, source={}",
                    cmd.targetRole(), cmd.source(), e);
            throw new RuntimeException(
                    "落盘失败: role=" + cmd.targetRole() + ", source=" + cmd.source(), e);
        }
    }

    // ═══════════════════════════════════════
    //  排序策略
    // ═══════════════════════════════════════

    /**
     * 排序指令：主文件优先 → 附件其次 → NO_DB_REQUIRED 最后。
     * 同优先级内保持原始顺序（FIFO）。
     */
    private List<VfsSaveCommand> sortCommandsPriority(List<PipelineCommand> commands) {
        return commands.stream()
                .filter(cmd -> cmd instanceof VfsSaveCommand)
                .map(cmd -> (VfsSaveCommand) cmd)
                .sorted(Comparator.comparingInt(this::commandPriority))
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
    private RoutingResult resolveTarget(VfsSaveCommand cmd, PipelineTaskContext context) {
        AssetDraft draft = context.getAssetDraft();

        // 构建 Pebble 模板上下文
        Map<String, Object> contextVars = buildTemplateContext(cmd, draft);

        // 调用路由引擎（含容量探针与溢出降级）
        return routingService.resolveWithOverflow(
                cmd.mediaCategory().name(),
                cmd.targetRole().name(),
                contextVars,
                0L  // fileSize 暂传 0，后续可从 VfsFile 获取
        );
    }

    /**
     * 构建 Pebble 模板渲染所需的上下文变量。
     * 兼容现有路由规则的模板语法，无需修改任何 Pebble 模板。
     */
    private Map<String, Object> buildTemplateContext(VfsSaveCommand cmd, AssetDraft draft) {
        Map<String, Object> vars = new HashMap<>();

        // asset 上下文
        Map<String, Object> asset = new HashMap<>();
        asset.put("title", draft.getTitle());
        asset.put("mediaType", draft.getMediaType());
        vars.put("asset", asset);

        // material 上下文
        Map<String, Object> material = new HashMap<>();
        material.put("role", cmd.targetRole().name());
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
                        "无支持的搬运策略: scheme=" + scheme + ", source=" + cmd.source()));
    }

    private VfsDbHandler findDbHandler(TargetEntityType targetEntity) {
        return dbHandlers.stream()
                .filter(h -> h.supports(targetEntity))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "无支持的 DB 处理器: " + targetEntity));
    }
}
