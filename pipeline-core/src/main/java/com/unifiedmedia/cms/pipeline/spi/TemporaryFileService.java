package com.unifiedmedia.cms.pipeline.spi;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/**
 * 临时文件的唯一创建/释放契约。插件只消费此接口，不选择缓存根目录或自行清理。
 * 正式文件与借用的本地原文件不属于本服务；释放未知路径必须不修改文件。
 */
public interface TemporaryFileService {
    /** 创建某 Task 拥有的工作文件，返回路径已存在；文件名只允许单个路径段。 */
    Path createWorkspaceFile(UUID taskId, String fileName);

    /** 查找同一任务最近登记的对应工作文件，由使用方核对成果内容。 */
    default Optional<Path> findWorkspaceFile(UUID taskId, String fileName) { return Optional.empty(); }

    /** 创建独占的下载/传输暂存文件，不从来源 URL 或远端文件名拼接物理路径。 */
    Path createStagingFile();

    /** 幂等释放本服务登记的文件；未知路径不删除。失败保留登记以便再试。 */
    CleanupResult releaseFile(Path path);

    /** 仅释放指定 Task 的登记文件；调用者须确认 Task 已不依赖这些文件。 */
    CleanupResult releaseWorkspace(UUID taskId);

    /**
     * FIX-01 复核三轮 4b：询问路径是否为本服务登记在册的受管文件
     * （暂存副本、借出副本为 true；零拷贝解析出的来源本体为 false）。
     * 调用方凭此判断适配器返回的路径能否直接充当任务独占的固化字节——
     * 把未登记的路径（如本地来源本体）当副本固化会向插件出借可变原件。
     * 默认 false：未知实现按「不属本服务」处理，固化前必须另建受控副本。
     */
    default boolean isRegistered(Path path) { return false; }

    record CleanupResult(int deleted, int failed, int ignored) {
        public CleanupResult {
            if (deleted < 0 || failed < 0 || ignored < 0) throw new IllegalArgumentException("Invalid cleanup counts");
        }
        public boolean complete() { return failed == 0; }
    }
}
