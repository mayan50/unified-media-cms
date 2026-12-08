package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.cover.GeneratedCoverPublication;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.service.OutputPathContext;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/** Pure publication planning. A plan is not evidence that any file has been saved. */
@Service
public class BookPublicationPlanning {
    private final PublicationPathRenderer paths;

    public BookPublicationPlanning(PublicationPathRenderer paths) {
        this.paths = Objects.requireNonNull(paths);
    }

    public record Input(ResolvedAssetManifest manifest, PublicationPolicy policy, UUID assetId,
                        UUID versionId, AssetDraft asset, BookDetailDraft detail,
                        String exactMainPath, GeneratedCoverPublication generatedCover, String pathRule) {
        public Input(ResolvedAssetManifest manifest, PublicationPolicy policy, UUID assetId, UUID versionId,
                     AssetDraft asset, BookDetailDraft detail, String exactMainPath, GeneratedCoverPublication generatedCover) {
            this(manifest,policy,assetId,versionId,asset,detail,exactMainPath,generatedCover,null);
        }
        public Input {
            Objects.requireNonNull(manifest);
            Objects.requireNonNull(policy);
            Objects.requireNonNull(assetId);
        }
    }

    public record Result(PublicationPlan plan, Set<String> manualAttachmentPaths,
                         int skippedAutomaticAttachments) {
        public Result {
            Objects.requireNonNull(plan);
            manualAttachmentPaths = Set.copyOf(manualAttachmentPaths);
        }
    }

    public Result plan(Input input) {
        var manifest = input.manifest();
        var kept = manifest.entries().stream().filter(entry -> allowed(input, entry)).toList();
        var effective = new ResolvedAssetManifest(manifest.runId(), manifest.taskId(),
                manifest.taskCorrelationKey(), manifest.primaryArtifactSlot(), kept,
                manifest.pendingDecisionIds(), manifest.metadataSummary(), manifest.primarySourceDisplay());
        var assetVariables = OutputPathContext.asset(input.asset(), input.detail(), input.assetId());
        var plan = PublicationPlanner.plan(effective, input.policy(), (template, variables) -> {
            var values = new LinkedHashMap<>(variables);
            values.put("asset", assetVariables);
            values.put("material", Map.of("role", variables.get("role"), "ext", variables.get("ext"),
                    "fileName", variables.get("logicalBase") + "." + variables.get("ext")));
            return paths.render(template, values);
        });
        String exact = input.exactMainPath();
        if (exact != null && !exact.isBlank()) VfsSaveCommand.validateTargetRelativePath(exact);
        String imagePrefix = input.versionId() == null ? null
                : "versions/" + input.versionId() + "/images/" + manifest.taskId() + "/";
        var entries = plan.entries().stream().map(entry -> {
            String path = entry.targetPath();
            if (input.pathRule() != null) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
                // 封面统一使用干净的 cover.<ext>，避免在作品目录生成 80 字符的 generated-cover-<hash>.png 重复文件
                if (entry.role() != null && AssetRole.COVER.name().equalsIgnoreCase(entry.role().getName()) && !ext.isBlank()) {
                    name = "cover." + ext.toLowerCase(Locale.ROOT);
                }
                var context = new LinkedHashMap<String,Object>();
                context.put("asset", assetVariables);
                context.put("book", OutputPathContext.book(input.detail()));
                context.put("comic", Map.of("volume","","chapter","","organization","","group",""));
                context.put("material", Map.of("fileName", name, "ext", ext, "role", entry.role().getName()));
                path = paths.render(input.pathRule(), context);
            }
            if (entry.mainArtifact() && exact != null && !exact.isBlank()) path = exact;
            if (input.pathRule() == null && !entry.mainArtifact() && imagePrefix != null) path = imagePrefix + path;
            return new PublicationPlan.PlannedArtifact(entry.candidateId(), entry.slotKey(), entry.role(),
                    entry.mainArtifact(), path, entry.mediaCategory(), entry.sourceFileAction());
        }).toList();
        if (entries.stream().map(PublicationPlan.PlannedArtifact::targetPath).distinct().count() != entries.size())
            throw new IllegalArgumentException("路径规则将多个文件放到了同一位置，请在模板中保留文件名或扩展名");
        plan = new PublicationPlan(plan.schemaVersion(), plan.runId(), plan.taskId(),
                plan.taskCorrelationKey(), plan.policyName(), entries);
        var manualIds = kept.stream().filter(entry -> manual(entry.selectionReason()))
                .flatMap(entry -> entry.candidateIds().stream()).collect(Collectors.toSet());
        var manualPaths = entries.stream().filter(entry -> !entry.mainArtifact()
                        && manualIds.contains(entry.candidateId()))
                .map(PublicationPlan.PlannedArtifact::targetPath).collect(Collectors.toSet());
        return new Result(plan, manualPaths, manifest.entries().size() - kept.size());
    }

    private static boolean allowed(Input input, ResolvedAssetEntry entry) {
        if (input.asset() == null || entry.mainArtifact() || manual(entry.selectionReason())) return true;
        var generated = input.generatedCover();
        if (generated != null && generated.manualStyleChange()
                && generated.matchesOwner(input.assetId(), input.versionId())
                && entry.candidateIds().equals(List.of(generated.candidateId()))) return true;
        return !input.asset().isAutomationLocked()
                && !(entry.role().toPersistedRole().orElse(null) == AssetRole.COVER
                && input.asset().isFieldLocked("coverUrl"));
    }

    private static boolean manual(ResolvedAssetEntry.SelectionReason reason) {
        return reason == ResolvedAssetEntry.SelectionReason.MANUAL_LOCK
                || reason == ResolvedAssetEntry.SelectionReason.MANUAL_ARBITRATION;
    }
}
