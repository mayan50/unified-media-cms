package com.unifiedmedia.cms.dto;

import java.util.List;

/**
 * 基础路径变更的探针校验结果。
 */
public record PathProbeResult(
        boolean valid,              // 是否通过校验
        String newBasePath,         // 新路径
        List<String> missingFiles,  // 找不到的文件列表（空=全部存在）
        String errorMessage         // 人类可读的错误提示
) {
    public static PathProbeResult ok(String newBasePath) {
        return new PathProbeResult(true, newBasePath, List.of(), null);
    }

    public static PathProbeResult fail(String newBasePath, List<String> missing) {
        String sample = missing.isEmpty() ? "" : missing.get(0);
        return new PathProbeResult(false, newBasePath, missing,
                "校验失败：在新目录中未找到现有文件 (如: " + sample + ")。请先通过操作系统将数据完整迁移至新路径后，再修改此配置。");
    }

    public static PathProbeResult fail(String newBasePath, String error) {
        return new PathProbeResult(false, newBasePath, List.of(), error);
    }
}
