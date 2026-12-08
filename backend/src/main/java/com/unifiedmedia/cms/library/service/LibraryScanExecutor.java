package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredGroup;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredMember;
import com.unifiedmedia.cms.library.service.EmbeddedIdentityExtractor.ContentIdentity;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 扫描作业内部处理能力（LIBRARY-01 作业整合）：发现/计划、组级资料写回、终态收敛。
 * 独立调度已退役——本组件不再派发线程，由原任务体系（PipelineJobService.executeRunInternal →
 * LibraryScanRunExecution）在 Run 执行中调用：discover 可重入检查点、逐项独立事务由
 * {@link LibraryScanItemProcessor} 承担，取消以原任务 Run 的 DB 权威状态为准。
 */
@Slf4j
@Component
public class LibraryScanExecutor {

    private final LibraryScanJobRepository jobs;
    private final LibraryScanItemRepository items;
    private final MediaLibraryRepository libraries;
    private final StorageNodeRepository storageNodes;
    private final CollectionFileRepository collectionFiles;
    private final CollectionGroupRepository groupRepository;
    private final StorageAdapterRegistry adapterRegistry;
    private final CollectionGroupingHeuristic heuristic;
    private final EmbeddedIdentityExtractor identityExtractor;
    private final LibraryScanItemProcessor processor;
    private final CollectionMetadataService metadataService;
    private final TransactionTemplate transactionTemplate;

    public LibraryScanExecutor(LibraryScanJobRepository jobs, LibraryScanItemRepository items,
                               MediaLibraryRepository libraries, StorageNodeRepository storageNodes,
                               CollectionFileRepository collectionFiles,
                               CollectionGroupRepository groupRepository,
                               StorageAdapterRegistry adapterRegistry, CollectionGroupingHeuristic heuristic,
                               EmbeddedIdentityExtractor identityExtractor, LibraryScanItemProcessor processor,
                               CollectionMetadataService metadataService,
                               TransactionTemplate transactionTemplate) {
        this.jobs = jobs;
        this.items = items;
        this.libraries = libraries;
        this.storageNodes = storageNodes;
        this.collectionFiles = collectionFiles;
        this.groupRepository = groupRepository;
        this.adapterRegistry = adapterRegistry;
        this.heuristic = heuristic;
        this.identityExtractor = identityExtractor;
        this.processor = processor;
        this.metadataService = metadataService;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * A6 崩溃窗口恢复：内存 touchedGroups 在进程退出后消失，因此清单写回集合以持久分项为准重建——
     * 本作业所有 PROCESSED 分项 outcome 内的 groupKey 都能回查到组 ID，再并入本轮内存集合。
     * “分项已提交、组清单未同步”的中断作业由此补齐写回，不依赖任何进程内状态。
     */
    private Set<UUID> recoverCommittedGroupIds(UUID jobId, Set<UUID> touchedGroups) {
        Set<UUID> groupIds = new HashSet<>(touchedGroups);
        LibraryScanJob job = jobs.findById(jobId).orElse(null);
        if (job == null) return groupIds;
        for (LibraryScanItem item : items.findByJobIdOrderByRelativePathAsc(jobId)) {
            if (!LibraryEnums.ScanItemState.PROCESSED.equals(item.getState()) || item.getOutcome() == null) {
                continue;
            }
            Object groupKey = item.getOutcome().get("groupKey");
            if (groupKey == null) continue;
            groupRepository.findByLibraryIdAndGroupKey(job.getLibraryId(), groupKey.toString())
                    .ifPresent(group -> groupIds.add(group.getId()));
        }
        return groupIds;
    }

    public void syncTouchedGroups(UUID jobId, Set<UUID> touchedGroups) {
        for (UUID groupId : recoverCommittedGroupIds(jobId, touchedGroups)) {
            try {
                metadataService.syncManifest(groupId);
            } catch (Exception e) {
                // 资料写回失败已在服务内收敛为 PENDING_SYNC，不阻断后续分项与作业收敛。
                log.warn("[LibraryScan] 组清单写回未完成 group={} reason={}", groupId, e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------ 发现与计划

    /**
     * 发现＋计划（二轮返工 A6：两个持久恢复点，可重入）。
     * 恢复点 1＝指纹（DISCOVERED）：仅对缺指纹的分项重新读取计算，读失败落 FAILED 且不阻塞兄弟分项；
     * 恢复点 2＝分组计划（PLANNED）：仅对缺计划的已发现分项重新分组落账；
     * PROCESSED/SKIPPED_UNCHANGED/CANCELLED 是持久检查点，任何重试/重启都不重放。
     */
    /** LIBRARY-01：发现/计划对原任务承载的执行组件开放（库内可重入恢复点逻辑不变）。 */
    public void discover(UUID jobId) {
        discover(jobId, null);
    }

    /** 单任务重试只重新发现该文件，不吸收兄弟项或目录新增文件。 */
    public void discover(UUID jobId, String onlyRelativePath) {
        LibraryScanJob job = jobs.findById(jobId).orElseThrow();
        MediaLibrary library = libraries.findById(job.getLibraryId()).orElseThrow();
        StorageNode sourceNode = storageNodes.findById(job.getSourceNodeId()).orElseThrow();
        StorageAdapter sourceAdapter = adapterRegistry.getAdapter(sourceNode.getProviderType());

        List<VfsFile> listed = listRecursively(sourceAdapter, sourceNode, job.getSourceRoot());
        List<DiscoveredFile> planInputs = new ArrayList<>();
        Map<String, ContentIdentity> identities = new HashMap<>();
        int total = 0, skipped = 0, failed = 0, recovered = 0;

        for (VfsFile vfs : listed) {
            if (vfs.isDirectory() || !heuristic.isSupported(vfs.getFileName())) continue;
            total++;
            String relative = relativePath(job.getSourceRoot(), vfs.getRemotePath());
            if (onlyRelativePath != null && !onlyRelativePath.equals(relative)) continue;
            LibraryScanItem item = items.findByJobIdAndRelativePath(jobId, relative)
                    .orElseGet(() -> items.save(LibraryScanItem.builder()
                            .jobId(jobId).relativePath(relative).state(LibraryEnums.ScanItemState.PENDING).build()));

            // 已完成分项即检查点：发现重入时原样保留，绝不重新读取/重新规划。
            if (LibraryEnums.ScanItemState.PROCESSED.equals(item.getState())
                    || LibraryEnums.ScanItemState.CANCELLED.equals(item.getState())) {
                continue;
            }
            if (LibraryEnums.ScanItemState.SKIPPED_UNCHANGED.equals(item.getState())) {
                skipped++;
                continue;
            }

            // 恢复点 1：发现指纹。仅缺指纹的 PENDING/FAILED 分项重算；失败保持 FAILED 并写明原因。
            if (item.getContentSha256() == null || item.getContentSha256().isBlank()) {
                try {
                    item.setAttempts(item.getAttempts() + 1);
                    String sha = hashOf(sourceAdapter, sourceNode, vfs);
                    item.setContentSha256(sha);
                    item.setError(null);
                    markStage(item, "DISCOVERED");
                    // A5：位置级库内幂等。同位置同版本重扫才跳过；同字节新位置继续入库登记。
                    if (collectionFiles.existsRegisteredLocationInLibrary(
                            library.getId(), sourceNode.getId(), vfs.getRemotePath(), sha)) {
                        item.setState(LibraryEnums.ScanItemState.SKIPPED_UNCHANGED);
                        item.setOutcome(new HashMap<>(Map.of(
                                "reason", "unchanged-location-already-registered", "stage", "DISCOVERED")));
                        items.save(item);
                        skipped++;
                        continue;
                    }
                    if (LibraryEnums.ScanItemState.FAILED.equals(item.getState())) {
                        item.setState(LibraryEnums.ScanItemState.PENDING);
                        recovered++;
                    }
                    items.save(item);
                } catch (Exception failure) {
                    item.setState(LibraryEnums.ScanItemState.FAILED);
                    item.setError(truncate(failure.getMessage()));
                    items.save(item);
                    failed++;
                    continue;
                }
            }

            // 恢复点 2：执行计划。已有计划的分项直接保留（含执行阶段失败待重试的分项）。
            if (hasExecutionPlan(item)) continue;
            if ("LOCAL".equalsIgnoreCase(sourceNode.getProviderType())) {
                var identity = identityExtractor.extract(Path.of(vfs.getRemotePath()), vfs.getFileName());
                if (identity.filter(ContentIdentity::requiresTitleConfirmation).isPresent()) {
                    item.setState(LibraryEnums.ScanItemState.FAILED);
                    item.setError("文件内题名疑似混入文案，请用整理入口确认题名后入库");
                    items.save(item);
                    failed++;
                    continue;
                }
                identity.ifPresent(id -> identities.put(relative, id));
            }
            planInputs.add(new DiscoveredFile(relative, vfs.getRemotePath(), vfs.getFileName(),
                    vfs.getSize() == null ? 0L : vfs.getSize(), item.getContentSha256(), sourceNode.getName()));
        }

        List<DiscoveredGroup> discovered = heuristic.group(planInputs, identities);
        Set<String> plannedRelatives = new HashSet<>();
        for (DiscoveredGroup dg : discovered) {
            for (DiscoveredMember member : dg.members()) {
                String relative = member.file().relativePath();
                plannedRelatives.add(relative);
                LibraryScanItem item = items.findByJobIdAndRelativePath(jobId, relative).orElseThrow();
                if (hasExecutionPlan(item)) continue;
                try {
                    Map<String, Object> plan = new HashMap<>();
                    plan.put(LibraryScanItemProcessor.PLAN_WORK_KEY, dg.workKey());
                    plan.put(LibraryScanItemProcessor.PLAN_GROUP_KEY, dg.groupKey());
                    plan.put(LibraryScanItemProcessor.PLAN_WORK_NAME, dg.workDisplayName());
                    plan.put(LibraryScanItemProcessor.PLAN_GROUP_NAME, dg.groupDisplayName());
                    plan.put(LibraryScanItemProcessor.PLAN_MEDIA_TYPE, dg.mediaType());
                    plan.put(LibraryScanItemProcessor.PLAN_ORG_MODE, dg.organizationMode());
                    plan.put(LibraryScanItemProcessor.PLAN_IDENTITY_BASIS, dg.identityBasis());
                    plan.put(LibraryScanItemProcessor.PLAN_CARRIER, heuristic.carrierFamily(member.file().fileName()));
                    plan.put(LibraryScanItemProcessor.PLAN_ENTRY_KEY, member.entrySourceKey());
                    plan.put(LibraryScanItemProcessor.PLAN_ENTRY_NAME, member.displayName());
                    plan.put(LibraryScanItemProcessor.PLAN_POSITION, member.position());
                    plan.put(LibraryScanItemProcessor.PLAN_COVERAGE, member.coverage() == null ? Map.of() : member.coverage());
                    plan.put(LibraryScanItemProcessor.PLAN_TRAITS, member.traits() == null ? Map.of() : member.traits());
                    plan.put(LibraryScanItemProcessor.PLAN_ABSOLUTE, member.file().absolutePath());
                    plan.put(LibraryScanItemProcessor.PLAN_FILE_NAME, member.file().fileName());
                    plan.put(LibraryScanItemProcessor.PLAN_SIZE, member.file().size());
                    plan.put(LibraryScanItemProcessor.PLAN_NODE_NAME, member.file().storageNodeName());
                    plan.put("stage", "PLANNED");
                    item.setOutcome(plan);
                    if (LibraryEnums.ScanItemState.FAILED.equals(item.getState())) {
                        item.setState(LibraryEnums.ScanItemState.PENDING);
                        recovered++;
                    }
                    item.setError(null);
                    items.save(item);
                } catch (Exception planFailure) {
                    item.setState(LibraryEnums.ScanItemState.FAILED);
                    item.setError(truncate("分组计划失败: " + planFailure.getMessage()));
                    items.save(item);
                    failed++;
                }
            }
        }
        // 无分组认领的计划输入显式失败，杜绝 PENDING 分项悬挂到作业终态。
        for (DiscoveredFile unplanned : planInputs) {
            if (plannedRelatives.contains(unplanned.relativePath())) continue;
            LibraryScanItem item = items.findByJobIdAndRelativePath(jobId, unplanned.relativePath()).orElseThrow();
            item.setState(LibraryEnums.ScanItemState.FAILED);
            item.setError(truncate("分组计划未生成，请重试以重新发现"));
            items.save(item);
            failed++;
        }
        log.info("[LibraryScan] 发现/计划完成 job={} total={} planned={} skipped={} recovered={} failed={}",
                jobId, total, planInputs.size(), skipped, recovered, failed);
    }

    private static boolean hasExecutionPlan(LibraryScanItem item) {
        Map<String, Object> outcome = item.getOutcome();
        if (outcome == null) return false;
        Object groupKey = outcome.get(LibraryScanItemProcessor.PLAN_GROUP_KEY);
        return groupKey != null && !groupKey.toString().isBlank();
    }

    private static void markStage(LibraryScanItem item, String stage) {
        Map<String, Object> outcome = item.getOutcome() == null
                ? new HashMap<>() : new HashMap<>(item.getOutcome());
        outcome.put("stage", stage);
        item.setOutcome(outcome);
    }

    // ------------------------------------------------------------------ 终态收敛

    public void finalizeJob(UUID jobId) {
        transactionTemplate.executeWithoutResult(s -> {
            LibraryScanJob job = jobs.findById(jobId).orElseThrow();
            List<LibraryScanItem> all = items.findByJobIdOrderByRelativePathAsc(jobId);
            int processed = 0, skipped = 0, failed = 0, cancelled = 0, sourceCleanupSkipped = 0;
            Set<String> createdGroups = new HashSet<>();
            Set<String> touchedGroups = new HashSet<>();
            for (LibraryScanItem i : all) {
                switch (i.getState()) {
                    case LibraryEnums.ScanItemState.PROCESSED -> {
                        processed++;
                        // A3：归档成功但来源因变化/不可确认而保留的分项单独计数，作业汇总不再“静默成功”。
                        if (LibraryScanItemProcessor.CLEANUP_SKIPPED_CHANGED
                                .equals(i.getOutcome().get(LibraryScanItemProcessor.OUTCOME_SOURCE_CLEANUP))) {
                            sourceCleanupSkipped++;
                        }
                        Object gk = i.getOutcome().get("groupKey");
                        if (gk != null) {
                            touchedGroups.add(gk.toString());
                            if (Boolean.TRUE.equals(i.getOutcome().get("groupCreated"))) createdGroups.add(gk.toString());
                        }
                    }
                    case LibraryEnums.ScanItemState.SKIPPED_UNCHANGED -> skipped++;
                    case LibraryEnums.ScanItemState.FAILED -> failed++;
                    case LibraryEnums.ScanItemState.CANCELLED -> cancelled++;
                    default -> { }
                }
            }
            Map<String, Object> summary = new LinkedHashMap<>(job.getSummary());
            summary.put("totalItems", all.size());
            summary.put("processed", processed);
            summary.put("skippedUnchanged", skipped);
            summary.put("failed", failed);
            summary.put("cancelled", cancelled);
            summary.put("sourceCleanupSkipped", sourceCleanupSkipped);
            summary.put("groupsCreated", createdGroups.size());
            summary.put("groupsUpdated", touchedGroups.size() - createdGroups.size());
            summary.put("ingestMode", job.getIngestMode());
            summary.put("trigger", job.getTriggerKind());
            summary.put("scopeMode", job.getScopeMode());
            job.setSummary(summary);
            job.setFinishedAt(LocalDateTime.now());
            if (cancelled > 0 && processed == 0 && failed == 0) {
                job.setStatus(LibraryEnums.ScanStatus.CANCELLED);
            } else if (failed > 0 && processed == 0) {
                job.setStatus(LibraryEnums.ScanStatus.FAILED);
            } else if (failed > 0 || cancelled > 0) {
                job.setStatus(LibraryEnums.ScanStatus.PARTIAL);
            } else {
                job.setStatus(LibraryEnums.ScanStatus.SUCCESS);
            }
            jobs.save(job);
        });
    }

    public void convergeCancellation(UUID jobId) {
        transactionTemplate.executeWithoutResult(s -> {
            LibraryScanJob job = jobs.findById(jobId).orElseThrow();
            int remaining = 0;
            for (LibraryScanItem item : items.findByJobIdAndStateInOrderByRelativePathAsc(jobId,
                    List.of(LibraryEnums.ScanItemState.PENDING))) {
                item.setState(LibraryEnums.ScanItemState.CANCELLED);
                item.setError("作业取消，分项未执行");
                items.save(item);
                remaining++;
            }
            job.setStatus(LibraryEnums.ScanStatus.CANCELLED);
            if (job.getCancelRequestedAt() == null) job.setCancelRequestedAt(LocalDateTime.now());
            job.setFinishedAt(LocalDateTime.now());
            Map<String, Object> summary = new LinkedHashMap<>(job.getSummary());
            summary.put("cancelledItems", remaining);
            job.setSummary(summary);
            jobs.save(job);
            log.info("[LibraryScan] 作业已取消 job={} 未执行分项={}", jobId, remaining);
        });
    }

    public void convergeFailure(UUID jobId, Exception e) {
        transactionTemplate.executeWithoutResult(s -> jobs.findById(jobId).ifPresent(job -> {
            if (isTerminal(job.getStatus())) return;
            job.setStatus(LibraryEnums.ScanStatus.FAILED);
            job.setFinishedAt(LocalDateTime.now());
            Map<String, Object> summary = new LinkedHashMap<>(job.getSummary());
            summary.put("error", truncate(e.getMessage()));
            job.setSummary(summary);
            jobs.save(job);
        }));
    }

    // ------------------------------------------------------------------ 基础设施

    private List<VfsFile> listRecursively(StorageAdapter adapter, StorageNode node, String root) {
        List<VfsFile> files = new ArrayList<>();
        Deque<String> directories = new ArrayDeque<>(List.of(root));
        Set<String> visited = new HashSet<>();
        while (!directories.isEmpty()) {
            String dir = directories.poll();
            if (!visited.add(dir)) continue;
            for (VfsFile vfs : adapter.listFiles(node, dir)) {
                if (vfs.isDirectory()) directories.add(vfs.getRemotePath());
                else files.add(vfs);
            }
        }
        return files;
    }

    private String hashOf(StorageAdapter adapter, StorageNode node, VfsFile vfs) {
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            String hash = DigestUtil.computeContentHash(Path.of(vfs.getRemotePath()));
            if (hash == null) throw new IllegalStateException("无法计算文件指纹: " + vfs.getRemotePath());
            return hash;
        }
        Path sandbox = adapter.downloadToSandbox(node, vfs, "library-hash-" + UUID.randomUUID());
        String hash = DigestUtil.computeContentHash(sandbox);
        if (hash == null) throw new IllegalStateException("无法计算文件指纹: " + vfs.getFileName());
        return hash;
    }

    private static boolean isTerminal(String status) {
        return LibraryEnums.ScanStatus.SUCCESS.equals(status)
                || LibraryEnums.ScanStatus.FAILED.equals(status)
                || LibraryEnums.ScanStatus.CANCELLED.equals(status);
    }

    /** LIBRARY-01：相对路径换算对原任务承载组件开放（绝对路径 → 扫描根内相对路径）。 */
    public static String relativePath(String root, String absolute) {
        String canonicalRoot = root;
        try {
            Path rootPath = Path.of(root);
            if (java.nio.file.Files.isDirectory(rootPath)) canonicalRoot = rootPath.toRealPath().toString();
        } catch (Exception ignored) {
            // 远端节点或不可解析根按登记原值比较
        }
        String normalizedRoot = canonicalRoot.endsWith("/") ? canonicalRoot : canonicalRoot + "/";
        if (absolute.startsWith(normalizedRoot)) return absolute.substring(normalizedRoot.length());
        if (absolute.equals(canonicalRoot)) return "";
        throw new IllegalArgumentException("发现文件不在扫描根内: " + absolute);
    }

    private static String truncate(String message) {
        if (message == null) return null;
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
