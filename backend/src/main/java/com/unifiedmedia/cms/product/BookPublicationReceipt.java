package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import java.util.*;

/** Public file facts only. Never serialize failed command sources or raw provider errors. */
public final class BookPublicationReceipt {
    private BookPublicationReceipt() {}
    public static Map<String,Object> of(VfsSaveExecutor.ExecuteResult result) {
        var out = new LinkedHashMap<String, Object>();
        out.put("saved", result.successRoles());
        out.put("failed", result.failures().size());
        // 只带环节、步骤阶段与已脱敏原因，便于前台/诊断说明实际失败的发布步骤，不输出来源路径或原始异常。
        out.put("failures", result.failures().stream().map(item -> {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("role", item.role() == null ? "UNKNOWN" : item.role().name());
            if (item.stage() != null && !item.stage().isBlank()) entry.put("stage", item.stage());
            if (item.stageLabel() != null && !item.stageLabel().isBlank()) entry.put("stageLabel", item.stageLabel());
            entry.put("reason", item.errorMessage());
            return Map.copyOf(entry);
        }).toList());
        if (!result.failures().isEmpty()) {
            var first = result.failures().get(0);
            if (first.stage() != null && !first.stage().isBlank()) out.put("failedStage", first.stage());
            if (first.stageLabel() != null && !first.stageLabel().isBlank()) out.put("failedStageLabel", first.stageLabel());
        }
        out.put("files", result.savedFiles().stream().map(file -> Map.of("role", file.role().name(), "path", file.path())).toList());
        if (!result.skippedFiles().isEmpty()) {
            out.put("skipped", result.skippedFiles().stream().map(item -> {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("role", item.role().name());
                if (item.path() != null && !item.path().isBlank()) entry.put("path", item.path());
                if (item.reason() != null && !item.reason().isBlank()) entry.put("reason", item.reason());
                return Map.copyOf(entry);
            }).toList());
        }
        return Map.copyOf(out);
    }
}
