package com.unifiedmedia.cms.library.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * LIBRARY-01 作业整合：库扫描/整理提交请求（挂到原任务 PipelineJob 承载）。
 * 字段与旧 LibraryScanService.ScanRequest＋scope 一致；提交时校验并冻结，
 * Run 快照不可变；internalJobId 由 PipelineJobService 在提交事务内回填，
 * 指向 library_scan_jobs 的逐项检查点存储行。
 */
public record LibraryScanRequest(UUID libraryId, UUID sourceDirectoryId, UUID targetDirectoryId,
                                 String ingestMode, String triggerKind,
                                 String scopeMode, UUID sourceLibraryId, UUID internalJobId) {

    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        put(out, "libraryId", libraryId);
        put(out, "sourceDirectoryId", sourceDirectoryId);
        put(out, "targetDirectoryId", targetDirectoryId);
        if (ingestMode != null) out.put("ingestMode", ingestMode);
        if (triggerKind != null) out.put("triggerKind", triggerKind);
        if (scopeMode != null) out.put("scopeMode", scopeMode);
        put(out, "sourceLibraryId", sourceLibraryId);
        put(out, "internalJobId", internalJobId);
        return out;
    }

    public static LibraryScanRequest fromMap(Map<String, Object> map) {
        if (map == null) throw new IllegalArgumentException("缺少库扫描请求");
        return new LibraryScanRequest(
                uuid(map.get("libraryId")),
                uuid(map.get("sourceDirectoryId")),
                uuid(map.get("targetDirectoryId")),
                text(map.get("ingestMode")),
                text(map.get("triggerKind")),
                text(map.get("scopeMode")),
                uuid(map.get("sourceLibraryId")),
                uuid(map.get("internalJobId")));
    }

    private static void put(Map<String, Object> out, String key, UUID value) {
        if (value != null) out.put(key, value.toString());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static UUID uuid(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        return UUID.fromString(value.toString());
    }
}
