package com.unifiedmedia.cms.pipeline.core;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 发布计划（PLUGIN-01C.1 修正）— PublicationPlanner 的确定性输出。
 * <p>
 * <b>来源模型修正：</b>每个计划条目<b>精确携带 candidateId</b> —— 发布时按
 * candidateId 解析真实来源（同槽位多候选不再共享一个来源；candidate 消失判断精确）。
 * 规划器<b>不伪造来源引用</b>：条目只携带规划所需信息，真实来源由重放后的
 * 受控运行时映射（candidateId → 沙盒文件/VfsFile）提供。
 *
 * @param schemaVersion 计划结构版本
 * @param runId         关联 Run
 * @param taskId        关联 Task
 * @param taskCorrelationKey 稳定关联键
 * @param policyName    发布策略名（审计用）
 * @param entries       计划条目（路径已解析、已查重）
 */
public record PublicationPlan(
        int schemaVersion,
        UUID runId,
        UUID taskId,
        String taskCorrelationKey,
        String policyName,
        List<PlannedArtifact> entries
) {

    public static final int CURRENT_SCHEMA_VERSION = 2;

    public PublicationPlan {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("不支持的发布计划 schema 版本: " + schemaVersion);
        }
        Objects.requireNonNull(runId, "runId 不能为 null");
        Objects.requireNonNull(taskId, "taskId 不能为 null");
        Objects.requireNonNull(taskCorrelationKey, "taskCorrelationKey 不能为 null");
        if (taskCorrelationKey.isBlank()) {
            throw new IllegalArgumentException("taskCorrelationKey 不能为空白");
        }
        Objects.requireNonNull(policyName, "policyName 不能为 null");
        entries = entries == null ? List.of() : List.copyOf(entries);
        for (PlannedArtifact e : entries) {
            Objects.requireNonNull(e, "entries 条目不能为 null");
        }
        // 路径冲突：同计划内目标路径必须唯一
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (PlannedArtifact e : entries) {
            if (!seen.add(e.targetPath())) {
                throw new IllegalArgumentException("发布计划目标路径冲突: " + e.targetPath());
            }
        }
    }

    /**
     * 单个计划条目 — 一个候选的目标位置。
     *
     * @param candidateId    候选 ID（发布时按此解析真实来源 —— 精确、不共享）
     * @param slotKey        来源槽位（与 manifest 条目对应）
     * @param role           资产角色引用
     * @param mainArtifact   是否主文件
     * @param targetPath     规范化目标相对路径（策略计算，规划期已查重）
     * @param mediaCategory  媒体分类
     * @param sourceFileAction 主文件源文件处理动作（附件恒 NONE）
     */
    public record PlannedArtifact(
            String candidateId,
            String slotKey,
            AssetRoleRef role,
            boolean mainArtifact,
            String targetPath,
            MediaCategory mediaCategory,
            SourceFileAction sourceFileAction
    ) {
        public PlannedArtifact {
            Objects.requireNonNull(candidateId, "candidateId 不能为 null（发布按 candidateId 解析来源）");
            Objects.requireNonNull(slotKey, "slotKey 不能为 null");
            Objects.requireNonNull(role, "role 不能为 null");
            Objects.requireNonNull(targetPath, "targetPath 不能为 null");
            Objects.requireNonNull(mediaCategory, "mediaCategory 不能为 null");
            Objects.requireNonNull(sourceFileAction, "sourceFileAction 不能为 null");
            if (candidateId.isBlank() || slotKey.isBlank() || targetPath.isBlank()) {
                throw new IllegalArgumentException("candidateId/slotKey/targetPath 不能为空白");
            }
            // 目标路径必须是相对路径（防绝对路径注入）
            if (targetPath.startsWith("/") || targetPath.contains("\\")
                    || targetPath.toLowerCase(java.util.Locale.ROOT).contains("%2e")
                    || targetPath.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                throw new IllegalArgumentException("targetPath 必须是相对路径且不含 .. 或反斜杠（规划失败）");
            }
            for (String segment : targetPath.split("/", -1)) {
                if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                    throw new IllegalArgumentException("targetPath 含非法路径段（规划失败）");
                }
            }
            if (!mainArtifact && sourceFileAction != SourceFileAction.NONE) {
                throw new IllegalArgumentException("附件槽位 " + slotKey + " 不允许源文件动作");
            }
        }
    }

    /** 安全 toString。 */
    @Override
    public String toString() {
        return "PublicationPlan{run=" + runId + ", task=" + taskId
                + ", policy=" + policyName + ", entries=" + entries.size() + "}";
    }
}
