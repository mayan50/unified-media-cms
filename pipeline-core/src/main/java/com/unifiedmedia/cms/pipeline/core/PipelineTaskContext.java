package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.Setter;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link TaskContext} 的纯净实现 — 不含任何业务硬编码字段，不引用任何 JPA 实体。
 * <p>
 * <b>职责：</b>
 * <ul>
 *   <li>系统元数据：taskId / assetId / jobId</li>
 *   <li>草稿持有：{@link AssetDraft} / {@link MediaDetailDraft}</li>
 *   <li>指令收集：{@link PipelineCommand} 内存列表</li>
 *   <li>沙盒文件管理：基于 jobId/taskId 的临时目录</li>
 *   <li>临时数据总线：仅用于不入库的计算废料</li>
 *   <li>日志与错误收集</li>
 * </ul>
 */
public class PipelineTaskContext implements TaskContext {

    private static final String SANDBOX_ROOT = "/tmp/unified-media-cms/sandbox";

    // ── 1. 系统元数据 ──
    @Getter @Setter private UUID taskId;
    @Getter @Setter private UUID assetId;
    @Getter @Setter private UUID jobId;

    // ── 2. 目标文件（流水线一等公民）──
    @Getter @Setter private VfsFile targetFile;

    // ── 3. 业务草稿（纯 POJO，非 JPA 实体）──
    @Getter @Setter private AssetDraft assetDraft;
    @Getter @Setter private MediaDetailDraft detailDraft;

    // ── 4. 指令收集（纯内存，不入库）──
    private final List<PipelineCommand> commands = new ArrayList<>();

    // ── 5. 错误与日志 ──
    @Getter private final List<String> errors = new ArrayList<>();
    private final List<String> logs = new ArrayList<>();

    // ── 6. 临时数据总线（仅用于不入库的中间计算结果）──
    private final Map<String, Object> data = new ConcurrentHashMap<>();

    // ── 7. 扩展服务注册（主程序注入，插件消费）──
    private final Map<Class<?>, Object> serviceRegistry = new ConcurrentHashMap<>();

    // ── 构造器 ──

    public PipelineTaskContext() {}

    public PipelineTaskContext(UUID taskId, UUID assetId) {
        this.taskId = taskId;
        this.assetId = assetId;
        this.assetDraft = new AssetDraft();
    }

    public PipelineTaskContext(UUID taskId, UUID assetId, UUID jobId) {
        this.taskId = taskId;
        this.assetId = assetId;
        this.jobId = jobId;
        this.assetDraft = new AssetDraft();
    }

    // ── 指令收集 ──

    @Override
    public void addCommand(PipelineCommand cmd) {
        if (cmd != null) commands.add(cmd);
    }

    @Override
    public List<PipelineCommand> getCommands() {
        return Collections.unmodifiableList(commands);
    }

    // ── 沙盒文件管理 ──

    @Override
    public File createSandboxFile(String fileName) {
        if (taskId == null) throw new IllegalStateException("taskId is required for sandbox file creation");
        // jobId 可选，没有时用 "default" 兜底
        String jobIdStr = jobId != null ? jobId.toString() : "default";
        Path sandboxDir = Path.of(SANDBOX_ROOT, jobIdStr, taskId.toString());
        try {
            Files.createDirectories(sandboxDir);
        } catch (Exception e) {
            throw new RuntimeException("Failed to create sandbox directory: " + sandboxDir, e);
        }
        return sandboxDir.resolve(fileName).toFile();
    }

    // ── 数据总线 ──

    public PipelineTaskContext put(String key, Object value) {
        if (value != null) data.put(key, value);
        else data.remove(key);
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getPipelineData(String key, Class<T> type) {
        Object val = data.get(key);
        if (type.isInstance(val)) return (T) val;
        return null;
    }

    @Override
    public void setPipelineData(String key, Object value) {
        put(key, value);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> getPipelineList(String key, Class<T> elementType) {
        Object raw = data.get(key);
        if (!(raw instanceof Iterable<?> iterable)) return new ArrayList<>();
        List<T> result = new ArrayList<>();
        for (Object item : iterable) {
            if (elementType.isInstance(item)) result.add(elementType.cast(item));
        }
        return result;
    }

    // ── 日志 ──

    @Override
    public void addLog(String level, String message) {
        String prefix = switch (level) {
            case "ok" -> "[OK] ";
            case "warn" -> "[WARN] ";
            case "err" -> "[ERR] ";
            default -> "";
        };
        logs.add(prefix + message);
    }

    @Override
    public List<String> drainLogs() {
        List<String> copy = new ArrayList<>(logs);
        logs.clear();
        return copy;
    }

    @Override
    public void addError(String message) {
        errors.add(message);
    }

    // ── VfsFile 便捷访问（避免 getPipelineData 魔法字符串）──

    public static VfsFile getTarget(TaskContext ctx) {
        return ctx instanceof PipelineTaskContext ptc ? ptc.getTargetFile() : null;
    }

    public static String getLocalPath(TaskContext ctx) {
        VfsFile f = getTarget(ctx);
        return f != null ? f.getLocalPath() : null;
    }

    public static String getRemotePath(TaskContext ctx) {
        VfsFile f = getTarget(ctx);
        return f != null ? f.getRemotePath() : null;
    }

    public static String getFileName(TaskContext ctx) {
        VfsFile f = getTarget(ctx);
        return f != null ? f.getFileName() : null;
    }

    // ── 扩展服务注册实现 ──

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getExtensionService(Class<T> serviceType) {
        Object service = serviceRegistry.get(serviceType);
        if (service != null && serviceType.isInstance(service)) {
            return (T) service;
        }
        return null;
    }

    @Override
    public <T> void registerService(Class<T> serviceType, T service) {
        if (serviceType != null && service != null) {
            serviceRegistry.put(serviceType, service);
        }
    }
}
