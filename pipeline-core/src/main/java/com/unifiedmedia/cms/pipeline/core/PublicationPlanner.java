package com.unifiedmedia.cms.pipeline.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 发布规划器（PLUGIN-01C）— 把 {@link ResolvedAssetManifest} 映射为确定性
 * {@link PublicationPlan}。纯函数：无外部 I/O、不读来源插件配置、不把输入
 * 文件源与输出文件源绑定（目标路径只由 {@link PublicationPolicy} 决定）。
 * <p>
 * 优先级：主文件条目先行（与 VfsSaveExecutor 的 mainFile 优先语义一致），
 * 附件按 slotKey 字典序 —— 输出顺序确定。
 */
public final class PublicationPlanner {

    private PublicationPlanner() {
    }

    /**
     * 规划发布计划。
     *
     * @param manifest 已定案的组装清单（必须无待裁决项 —— 发布屏障在调用方强制）
     * @param policy   发布策略（输出路径唯一决定者）
     * @return 规划好的发布计划（路径已查重；冲突即失败）
     */
    public static PublicationPlan plan(ResolvedAssetManifest manifest, PublicationPolicy policy, PublicationPathRenderer renderer) {
        Objects.requireNonNull(manifest, "manifest 不能为 null");
        Objects.requireNonNull(policy, "policy 不能为 null");
        Objects.requireNonNull(renderer, "路径渲染器不能为 null");
        if (manifest.hasPendingArbitration()) {
            // 发布屏障：有未决裁决时不得规划（更不得发布）
            throw new IllegalStateException("发布屏障：仍有 " + manifest.pendingDecisionIds().size()
                    + " 个未解决裁决，不得进入发布规划");
        }

        // 主文件条目在前，附件按 slotKey 字典序（确定性）
        List<ResolvedAssetEntry> ordered = new ArrayList<>();
        manifest.primaryEntry().ifPresent(ordered::add);
        manifest.entries().stream()
                .filter(e -> manifest.primaryArtifactSlot() == null
                        || !e.slotKey().equals(manifest.primaryArtifactSlot()))
                .sorted(Comparator.comparing(ResolvedAssetEntry::slotKey))
                .forEach(ordered::add);

        List<PublicationPlan.PlannedArtifact> planned = new ArrayList<>();
        String primaryBase = resolvePrimaryBase(manifest);
        // 附件任务级去重后缀：无主产物的清单（如仅封面的仲裁链路）中，多个 Task 的
        // logicalName 相同会让附件发布到同一路径互相覆盖 —— 附加短 taskId 保证唯一。
        String taskDisambiguator = shortId(manifest.taskId());
        for (ResolvedAssetEntry entry : ordered) {
            boolean document = entry.role().equals(AssetRoleRef.standard(AssetRole.ORIGINAL_SOURCE))
                    || entry.role().equals(AssetRoleRef.standard(AssetRole.CONVERTED_DOCUMENT));
            // 附件条目基名：优先自身 logicalName（可读）；无逻辑名回退共享基名；
            // 均追加任务级去重后缀。
            String base;
            if (entry.mainArtifact()) {
                base = primaryBase != null ? primaryBase : sanitizeBase(manifest.taskCorrelationKey());
            } else if (entry.logicalName() != null && !entry.logicalName().isBlank()) {
                base = sanitizeSegment(PublicationPlanner.baseName(entry.logicalName())) + (document ? "" : "-" + taskDisambiguator);
            } else {
                base = (primaryBase != null ? primaryBase : sanitizeBase(manifest.taskCorrelationKey()))
                        + "-" + taskDisambiguator;
            }
            String template = entry.mainArtifact() || document ? policy.mainTemplate() : policy.attachmentTemplate();
            String dir = renderer.render(template, Map.of("logicalBase",base,"slot",entry.slotKey(),
                    "role",entry.role().getName(),"ext",extensionOf(entry.logicalName())));
            for (String candidateId : entry.candidateIds()) {
                String ext = extensionOf(entry.logicalName());
                // 目标路径按槽位区分：多槽位共用逻辑基名时（original-source 与
                // converted-book 都无独立 logicalName）主产物走主目录，附件走附件目录，
                // 单值槽位用槽位名做文件名后缀避免同目录路径冲突。
                String fileName;
                if (entry.candidateIds().size() == 1) {
                    fileName = entry.mainArtifact() || document ? base + "." + ext
                            : base + "-" + sanitizeSegment(entry.slotKey()) + "." + ext;
                } else {
                    fileName = base + "-" + sanitizeSegment(entry.slotKey()) + "-"
                            + sanitizeSegment(candidateId) + "." + ext;
                }
                // Bound the entire filename, not its separately concatenated parts.
                // Retain the extension for consumers while fingerprinting a long basename.
                fileName = OutputPathSegment.fileName(fileName.substring(0, fileName.length() - ext.length() - 1), ext);
                String targetPath = (dir.isEmpty() ? "" : dir + "/") + fileName;
                // 附件源文件动作恒 NONE；主文件 NONE（源文件动作由任务级配置决定，此处保守 NONE）
                // PLUGIN-01C.1：条目精确携带 candidateId；不伪造来源引用 ——
                // 真实来源由发布时受控运行时映射（candidateId → 文件）提供
                planned.add(new PublicationPlan.PlannedArtifact(
                        candidateId, entry.slotKey(), entry.role(), entry.mainArtifact(),
                        targetPath, mediaCategoryOf(entry), SourceFileAction.NONE));
            }
        }

        return new PublicationPlan(PublicationPlan.CURRENT_SCHEMA_VERSION,
                manifest.runId(), manifest.taskId(), manifest.taskCorrelationKey(),
                policy.policyName(), planned);
    }

    /** 主文件逻辑基名：主条目 logicalName 去扩展名；无逻辑名 → 槽位名（稳定、可读，非随机键）。 */
    private static String resolvePrimaryBase(ResolvedAssetManifest manifest) {
        return manifest.primaryEntry()
                .map(ResolvedAssetEntry::logicalName)
                .filter(n -> n != null && !n.isBlank())
                .map(PublicationPlanner::baseName)
                .map(PublicationPlanner::sanitizeSegment)
                .orElseGet(() -> manifest.primaryArtifactSlot() != null
                        ? sanitizeSegment(manifest.primaryArtifactSlot())
                        : sanitizeBase(manifest.taskCorrelationKey()));
    }

    private static MediaCategory mediaCategoryOf(ResolvedAssetEntry entry) {
        // 附件 → IMAGE（封面/插图）；主文件 → BOOK（当前主产物域）；未知角色兜底 UNKNOWN
        return entry.mainArtifact() || entry.role().equals(AssetRoleRef.standard(AssetRole.ORIGINAL_SOURCE))
                || entry.role().equals(AssetRoleRef.standard(AssetRole.CONVERTED_DOCUMENT)) ? MediaCategory.BOOK : MediaCategory.IMAGE;
    }

    private static String baseName(String logicalName) {
        int dot = logicalName.lastIndexOf('.');
        return dot > 0 ? logicalName.substring(0, dot) : logicalName;
    }

    private static String extensionOf(String logicalName) {
        if (logicalName == null || logicalName.isBlank()) return "bin";
        int dot = logicalName.lastIndexOf('.');
        if (dot <= 0 || dot == logicalName.length() - 1) return "bin";
        String ext = logicalName.substring(dot + 1).toLowerCase();
        // 只允许安全扩展名字符
        if (!ext.matches("[a-z0-9]{1,12}")) return "bin";
        return ext;
    }


    private static String sanitizeBase(String raw) {
        return OutputPathSegment.sanitize(raw,"asset");
    }

    /** taskId 的短十六进制形式（附件任务级去重用；null → "task"）。 */
    private static String shortId(java.util.UUID taskId) {
        return taskId == null ? "task" : taskId.toString().replace("-", "").substring(0, 8);
    }

    private static String sanitizeSegment(String raw) {
        return OutputPathSegment.sanitize(raw,"asset");
    }
}
