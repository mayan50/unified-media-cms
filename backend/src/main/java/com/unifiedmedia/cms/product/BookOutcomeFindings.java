package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.MetadataCompletenessChecker;
import com.unifiedmedia.cms.pipeline.core.OutcomeFinding;
import com.unifiedmedia.cms.pipeline.core.OutcomeFinding.Category;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 将图书整理各阶段观察结果翻译为通用 {@link OutcomeFinding} 列表。
 *
 * <p>核心原则：
 * <ul>
 *   <li>作品本身的问题（无外部资料入库、核心元数据不完整、正文编码损坏/OCR 低置信度、封面生成失败、归档待跟进）→ {@code WARN}；</li>
 *   <li>渠道或可选辅助问题（单个书源风控/403/超时、AI 辅助暂不可用、可选扩展补充失败、外部封面候选不可读但已回退）→ {@code INFO}，绝不导致正常入库的作品误报警告。</li>
 * </ul>
 */
public final class BookOutcomeFindings {
    private BookOutcomeFindings() {}

    public record Input(
            BookTaskContentWorkflow.Observations observations,
            BookCoverPreparationStage.Result covers,
            boolean imageFailure,
            String correctionPending,
            boolean keptOldOriginalWarning,
            boolean librarySyncWarning,
            boolean textComparisonWarning,
            boolean resourceRepair
    ) {}

    public static List<OutcomeFinding> evaluate(Input input) {
        var findings = new ArrayList<OutcomeFinding>();
        var observations = input.observations();

        // 1. 正文读取与完整性（READ）
        List<String> readWarnings = observations != null
                && observations.information() != null
                && observations.information().file() != null
                && observations.information().file().warnings() != null
                && observations.information().file().warnings().size() > 0
                ? observations.information().file().warnings()
                : List.of();
        List<String> integrityIssues = readWarnings.stream()
                .filter(note -> note != null && !note.isBlank()
                        && !note.startsWith("OCR文字已归一化：")
                        && !note.startsWith("OCR空白页："))
                .toList();
        if (!integrityIssues.isEmpty()) {
            findings.add(OutcomeFinding.warn(
                    Category.CONTENT,
                    "CONTENT_INTEGRITY",
                    "READ",
                    summarizeContentIssues(integrityIssues)));
        }

        // 2. 元数据匹配与来源状态（LOOKUP）
        boolean hasSelected = observations != null && observations.selected() != null;
        var sourceList = observations != null && observations.sources() != null
                ? observations.sources().sources()
                : List.<BookMetadataStage.SourceResult>of();
        boolean anySourceFound = sourceList.stream()
                .anyMatch(s -> s.result().status() == BookMetadataPlugin.Status.FOUND);
        var internet = observations == null ? null : observations.internet();
        boolean internetAdopted = internet != null && internet.patch() != null && !internet.patch().fields().isEmpty();
        boolean metadataMatched = hasSelected || anySourceFound || internetAdopted;
        boolean internetQueried = internet != null && internet.evidence() != null && internet.evidence().attempts().stream()
                .anyMatch(attempt -> Set.of("FOUND", "EMPTY").contains(attempt.status()));
        boolean lookupAttempted = !sourceList.isEmpty() || internetQueried;

        // 渠道接口异常只记 INFO（如豆瓣风控/403/超时），绝不污染作品终态
        for (var source : sourceList) {
            if (source.result().status() != BookMetadataPlugin.Status.ERROR) continue;
            String name = source.displayName() != null && !source.displayName().isBlank()
                    ? source.displayName() : source.sourceId();
            String reason = Objects.requireNonNullElse(source.publicFailureSummary(), "接口访问受限或异常，已跳过");
            findings.add(OutcomeFinding.info(
                    Category.SOURCE,
                    "SOURCE_UNAVAILABLE:" + source.sourceId(),
                    "LOOKUP",
                    name + " · " + reason));
        }

        List<MetadataCompletenessChecker.MissingMetadataField> missing = observations != null
                && observations.metadata() != null && observations.metadata().missing() != null
                ? observations.metadata().missing() : List.of();
        boolean emittedNoMatchWarn = false;
        if (!metadataMatched && lookupAttempted) {
            if (missing.isEmpty()) {
                findings.add(OutcomeFinding.info(
                        Category.METADATA,
                        "NO_METADATA_MATCH",
                        "LOOKUP",
                        "未取得补充书目资料，已按本地资料入库"));
            } else {
                emittedNoMatchWarn = true;
                findings.add(OutcomeFinding.warn(
                        Category.METADATA,
                        "NO_METADATA_MATCH",
                        "LOOKUP",
                        "未查到外部资料，已按本地信息入库"));
            }
        }

        // 已命中或无外部查询时，若仍缺少必填核心字段 → WARN
        if (!emittedNoMatchWarn && !missing.isEmpty()) {
            String labels = missing.stream()
                    .filter(f -> f != null)
                    .map(f -> f.label() != null && !f.label().isBlank() ? f.label() : f.field())
                    .filter(label -> label != null && !label.isBlank())
                    .distinct()
                    .limit(3)
                    .collect(Collectors.joining("、"));
            if (!labels.isBlank()) {
                findings.add(OutcomeFinding.warn(
                        Category.METADATA,
                        "METADATA_INCOMPLETE",
                        "LOOKUP",
                        "书目资料不完整（缺少" + labels + "）"));
            }
        }

        // 3. AI 身份辅助（READ）
        String assistance = observations != null
                && observations.information() != null
                && observations.information().identity() != null
                ? observations.information().identity().assistance()
                : null;
        if ("CONFLICT".equals(assistance)) {
            if (!metadataMatched) {
                findings.add(OutcomeFinding.warn(
                        Category.METADATA,
                        "IDENTITY_CONFLICT",
                        "READ",
                        "身份识别结果存在冲突，建议核对"));
            } else {
                findings.add(OutcomeFinding.info(
                        Category.METADATA,
                        "IDENTITY_CONFLICT_RESOLVED",
                        "READ",
                        "AI 身份辅助存在分歧，已采用书源匹配结果"));
            }
        } else if ("FAILED".equals(assistance)) {
            // AI 模型不可用或超时属辅助回退，不单独令作品报警告
            findings.add(OutcomeFinding.info(
                    Category.METADATA,
                    "ASSISTANT_FALLBACK",
                    "READ",
                    "AI 身份辅助暂不可用，已按本地提取继续"));
        }

        // 4. 可选扩展补充（LOOKUP）— 失败仅记 INFO
        if (observations != null && observations.supplements() != null && observations.supplements().size() > 0) {
            for (var supplement : observations.supplements()) {
                if (supplement != null && supplement.failure() != null) {
                    findings.add(OutcomeFinding.info(
                            Category.METADATA,
                            "SUPPLEMENT_FAILED:" + supplement.extensionId(),
                            "LOOKUP",
                            "扩展资料补充未完成（" + supplement.displayName() + "）"));
                }
            }
        }

        // 5. 封面（LOOKUP）
        if (input.imageFailure()) {
            findings.add(OutcomeFinding.warn(
                    Category.COVER,
                    "COVER_FAILED",
                    "LOOKUP",
                    "封面生成或处理失败"));
        } else if (input.covers() != null && input.covers().unreadable() > 0) {
            findings.add(OutcomeFinding.info(
                    Category.COVER,
                    "COVER_CANDIDATE_UNREADABLE",
                    "LOOKUP",
                    "有 " + input.covers().unreadable() + " 张外部封面候选不可读，已自动回退"));
        }

        // 6. 归档、同步与后续处理（ARCHIVE）
        if (input.correctionPending() != null && !input.correctionPending().isBlank()) {
            findings.add(OutcomeFinding.warn(
                    Category.ARCHIVE,
                    "ARCHIVE_CORRECTION_PENDING",
                    "ARCHIVE",
                    input.correctionPending()));
        }
        if (input.keptOldOriginalWarning()) {
            findings.add(OutcomeFinding.warn(
                    Category.ARCHIVE,
                    "OLD_ORIGINAL_KEPT",
                    "ARCHIVE",
                    "已按本次确认保留旧原件与原有登记"));
        }
        if (input.textComparisonWarning()) {
            findings.add(OutcomeFinding.warn(
                    Category.ARCHIVE,
                    "TEXT_COMPARISON_REVIEW",
                    "ARCHIVE",
                    "正文比较待复核"));
        }
        if (input.librarySyncWarning()) {
            findings.add(OutcomeFinding.warn(
                    Category.ARCHIVE,
                    "LIBRARY_SYNC_PENDING",
                    "ARCHIVE",
                    "作品库资料同步待补充"));
        }
        if (input.resourceRepair()) {
            findings.add(OutcomeFinding.warn(
                    Category.ARCHIVE,
                    "RESOURCE_REPAIR_NEEDED",
                    "ARCHIVE",
                    "部分关联资源待补救，请查看文件检查"));
        }

        return List.copyOf(findings);
    }

    private static String summarizeContentIssues(List<String> issues) {
        boolean hasEncoding = issues.stream().anyMatch(s -> s.contains("编码损坏") || s.contains("乱码"));
        boolean hasOcr = issues.stream().anyMatch(s -> s.contains("置信度") || s.contains("未提取到文字") || s.contains("OCR"));
        if (hasOcr && !hasEncoding) {
            return "OCR 有 " + issues.size() + " 条页级提醒";
        }
        if (hasEncoding && !hasOcr) {
            return "正文存在编码损坏，建议核对";
        }
        return issues.size() == 1 ? issues.get(0) : "正文读取有 " + issues.size() + " 条完整性提醒";
    }
}
