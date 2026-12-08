package com.unifiedmedia.cms.pipeline.core;

import java.io.File;

/**
 * 落盘指令 — 将来源文件搬运至 VFS 目标节点并写数据库。
 * <p>
 * source 字段承载三种协议，由 {@link #scheme} 标识类型：
 * <ul>
 *   <li>{@link SourceScheme#VFS} — VFS URI（如 local://nodeId/path），零拷贝或网络传输</li>
 *   <li>{@link SourceScheme#HTTP} — HTTP/HTTPS URL，边下边存</li>
 *   <li>{@link SourceScheme#SANDBOX} — 沙盒绝对路径，搬运至目标节点</li>
 * </ul>
 * <p>
 * {@link #sourceFileAction} 仅对 ORIGINAL_SOURCE 角色的源文件生效，控制同节点传输策略。
 * 其他角色的命令此字段始终为 null。
 * <p>
 * {@link #executionIndex} 记录来源节点在拓扑排序中的位置，供 VfsSaveExecutor 碰撞排序使用。
 */
public record VfsSaveCommand(
        String source,
        SourceScheme scheme,
        MediaCategory mediaCategory,
        AssetRole targetRole,
        TargetEntityType targetEntity,
        String originalFileName,
        /** 源文件处理方式 — 仅对 ORIGINAL_SOURCE 角色的源文件生效，其他角色为 null */
        SourceFileAction sourceFileAction,
        /** 来源节点在拓扑排序中的位置（0-based），用于碰撞策略排序。默认 -1 表示未指定 */
        int executionIndex,
        /** 产出该文件的节点名（如 "TxtToEpubNode"），用于重产出时定位节点。null 表示未记录 */
        String producerNode,
        /**
         * Planner 已确定的、位于目标 StorageNode 根目录内的相对路径。null 表示
         * 旧命令，执行器兼容回退到 StorageRouting 的 pathTemplate。
         */
        String targetRelativePath
) implements PipelineCommand {

    public VfsSaveCommand {
        if (targetRelativePath != null) {
            targetRelativePath = validateTargetRelativePath(targetRelativePath);
        }
    }

    /**
     * 工厂方法：处理 URI（零拷贝/边下边存优先）。
     * 自动推断 scheme。executionIndex 默认 -1，producerNode 默认 null。
     */
    public static VfsSaveCommand fromUri(String uri, MediaCategory category,
                                          AssetRole role, TargetEntityType entity,
                                          String fileName) {
        return new VfsSaveCommand(uri, SourceScheme.from(uri), category, role, entity, fileName, null, -1, null, null);
    }

    /**
     * 工厂方法：处理 URI + 源文件处理方式。
     * sourceFileAction 仅在 role == ORIGINAL_SOURCE 时传入，其他角色传 null。
     */
    public static VfsSaveCommand fromUri(String uri, MediaCategory category,
                                          AssetRole role, TargetEntityType entity,
                                          String fileName, SourceFileAction sourceFileAction) {
        return new VfsSaveCommand(uri, SourceScheme.from(uri), category, role, entity, fileName, sourceFileAction, -1, null, null);
    }

    /**
     * 工厂方法：处理 URI + 源文件处理方式 + 执行序号。
     */
    public static VfsSaveCommand fromUri(String uri, MediaCategory category,
                                          AssetRole role, TargetEntityType entity,
                                          String fileName, SourceFileAction sourceFileAction,
                                          int executionIndex) {
        return new VfsSaveCommand(uri, SourceScheme.from(uri), category, role, entity, fileName, sourceFileAction, executionIndex, null, null);
    }

    /**
     * 工厂方法：处理沙盒文件。
     * source 为文件绝对路径，scheme 固定为 SANDBOX。
     */
    public static VfsSaveCommand fromSandbox(File sandboxFile, MediaCategory category,
                                              AssetRole role, TargetEntityType entity,
                                              String fileName) {
        return new VfsSaveCommand(sandboxFile.getAbsolutePath(), SourceScheme.SANDBOX,
                category, role, entity, fileName, null, -1, null, null);
    }

    /**
     * 工厂方法：处理沙盒文件 + 执行序号。
     */
    public static VfsSaveCommand fromSandbox(File sandboxFile, MediaCategory category,
                                              AssetRole role, TargetEntityType entity,
                                              String fileName, int executionIndex) {
        return new VfsSaveCommand(sandboxFile.getAbsolutePath(), SourceScheme.SANDBOX,
                category, role, entity, fileName, null, executionIndex, null, null);
    }

    /**
     * 设置产出节点名（链式调用）。
     * 供显式发布链路和 ReprocessService 使用，在构建 Command 后补上 producerNode。
     */
    public VfsSaveCommand withProducerNode(String nodeName) {
        return new VfsSaveCommand(source, scheme, mediaCategory, targetRole, targetEntity,
                originalFileName, sourceFileAction, executionIndex, nodeName, targetRelativePath);
    }

    /** 将显式发布计划的完整路径附到命令；路径非法即 fail closed。 */
    public VfsSaveCommand withTargetRelativePath(String relativePath) {
        return new VfsSaveCommand(source, scheme, mediaCategory, targetRole, targetEntity,
                originalFileName, sourceFileAction, executionIndex, producerNode, relativePath);
    }

    /** 统一的日志/API 安全来源描述，绝不回显 URL query 或本机绝对路径。 */
    public String safeSourceDescription() {
        return switch (scheme) {
            case HTTP -> {
                try { yield MediaSourceReference.parse(source).toDisplayString(); }
                catch (RuntimeException ignored) { yield "http(s)://…"; }
            }
            case SANDBOX -> "sandbox://" + (originalFileName == null ? "…" : originalFileName);
            case VFS -> {
                int schemeEnd = source.indexOf("://");
                int slash = schemeEnd < 0 ? -1 : source.indexOf('/', schemeEnd + 3);
                yield slash < 0 ? "vfs://…" : source.substring(0, slash) + "/…";
            }
        };
    }

    /** 发布计划与执行命令共用，不借伪造来源来验证路径。 */
    public static String validateTargetRelativePath(String path) {
        if (path.isBlank() || path.startsWith("/") || path.indexOf('\\') >= 0
                || path.chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                || path.toLowerCase(java.util.Locale.ROOT).contains("%2e")) {
            throw new IllegalArgumentException("targetRelativePath 非法");
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("targetRelativePath 含非法路径段");
            }
        }
        return path;
    }

    @Override
    public String getCommandType() {
        return "VFS_SAVE_FILE";
    }
}
