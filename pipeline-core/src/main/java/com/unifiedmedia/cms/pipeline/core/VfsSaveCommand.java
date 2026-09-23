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
 */
public record VfsSaveCommand(
        String source,
        SourceScheme scheme,
        MediaCategory mediaCategory,
        AssetRole targetRole,
        TargetEntityType targetEntity,
        String originalFileName,
        /** 源文件处理方式 — 仅对 ORIGINAL_SOURCE 角色生效，其他角色为 null */
        SourceFileAction sourceFileAction
) implements PipelineCommand {

    /**
     * 工厂方法：处理 URI（零拷贝/边下边存优先）。
     * 自动推断 scheme。
     */
    public static VfsSaveCommand fromUri(String uri, MediaCategory category,
                                          AssetRole role, TargetEntityType entity,
                                          String fileName) {
        return new VfsSaveCommand(uri, SourceScheme.from(uri), category, role, entity, fileName, null);
    }

    /**
     * 工厂方法：处理 URI + 源文件处理方式。
     * sourceFileAction 仅在 role == ORIGINAL_SOURCE 时传入，其他角色传 null。
     */
    public static VfsSaveCommand fromUri(String uri, MediaCategory category,
                                          AssetRole role, TargetEntityType entity,
                                          String fileName, SourceFileAction sourceFileAction) {
        return new VfsSaveCommand(uri, SourceScheme.from(uri), category, role, entity, fileName, sourceFileAction);
    }

    /**
     * 工厂方法：处理沙盒文件。
     * source 为文件绝对路径，scheme 固定为 SANDBOX。
     */
    public static VfsSaveCommand fromSandbox(File sandboxFile, MediaCategory category,
                                              AssetRole role, TargetEntityType entity,
                                              String fileName) {
        return new VfsSaveCommand(sandboxFile.getAbsolutePath(), SourceScheme.SANDBOX,
                category, role, entity, fileName, null);
    }

    @Override
    public String getCommandType() {
        return "VFS_SAVE_FILE";
    }
}
