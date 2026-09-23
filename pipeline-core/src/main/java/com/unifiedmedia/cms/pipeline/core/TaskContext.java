package com.unifiedmedia.cms.pipeline.core;

import java.io.File;
import java.util.List;
import java.util.UUID;

/**
 * 流水线节点执行上下文 — 纯数据总线接口。
 * <p>
 * 节点通过此接口获取系统元数据、读写临时数据、操作资产草稿及收集日志。
 * 严禁在此接口中出现任何 JPA {@code @Entity} 类型。
 */
public interface TaskContext {

    // ── 系统元数据 ──

    UUID getTaskId();
    UUID getAssetId();
    UUID getJobId();

    // ── 草稿访问 ──

    AssetDraft getAssetDraft();
    void setAssetDraft(AssetDraft draft);

    MediaDetailDraft getDetailDraft();
    void setDetailDraft(MediaDetailDraft draft);

    // ── 指令收集 ──

    /**
     * 收集落盘指令。Node 执行时调用，将 VfsSaveCommand 放入内存列表。
     */
    void addCommand(PipelineCommand cmd);

    /**
     * 获取所有已收集的指令。Executor 在收尾阶段调用。
     */
    List<PipelineCommand> getCommands();

    // ── 沙盒文件管理 ──

    /**
     * 申请沙盒文件路径。路径格式：/tmp/unified-media-cms/sandbox/{jobId}/{taskId}/{fileName}
     * <p>
     * 此方法只创建目录并返回 File 对象，不创建文件本身。
     * Node 负责向该路径写入内容，完成后通过 VfsSaveCommand.fromSandbox() 交由引擎搬运。
     *
     * @param fileName 文件名（如 "output.epub"）
     * @return 沙盒中的 File 对象
     */
    File createSandboxFile(String fileName);

    // ── 临时数据总线（仅放入库的计算废料）──

    <T> T getPipelineData(String key, Class<T> type);
    void setPipelineData(String key, Object value);

    @SuppressWarnings("unchecked")
    <T> List<T> getPipelineList(String key, Class<T> elementType);

    default boolean hasPipelineData(String key) {
        return getPipelineData(key, Object.class) != null;
    }

    // ── 日志收集 ──

    void addLog(String level, String message);
    List<String> drainLogs();

    // ── 扩展服务注册（主程序注入，插件消费）──

    /**
     * 获取主程序提供的扩展服务实例。
     * <p>
     * 典型用途：插件节点通过此方法获取 LLM 调用能力、词表服务等，
     * 无需依赖 Spring 注入或静态单例，避免 PF4J 热重载时的内存泄漏。
     *
     * @param serviceType 服务接口的 Class 对象
     * @param <T>         服务接口类型
     * @return 服务实例；未注册时返回 null
     */
    <T> T getExtensionService(Class<T> serviceType);

    /**
     * 注册扩展服务（由上下文工厂调用，节点不应调用此方法）。
     */
    <T> void registerService(Class<T> serviceType, T service);

    // ── 错误收集 ──

    void addError(String message);
    List<String> getErrors();
}
