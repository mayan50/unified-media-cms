package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.service.WorkDirectoryLayout;
import com.unifiedmedia.cms.library.sidecar.ItemSidecar;
import com.unifiedmedia.cms.library.sidecar.SidecarCodec;
import com.unifiedmedia.cms.library.sidecar.WorkSidecar;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor.PublishedCommand;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.AssetService;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Freezes the one archived edition selected for replacement and retires it after the new archive is registered. */
@Slf4j
@Service
@RequiredArgsConstructor
public class BookArchiveCorrection {
    public static final String KEY = "product.archiveCorrection";
    private final PipelineRunRepository runs;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetFileRepository files;
    private final CollectionFileRepository links;
    private final StorageNodeRepository nodes;
    private final MediaLibraryDirectoryRepository libraryDirectories;
    private final StorageAdapterRegistry adapters;
    private final BookContentService content;
    private final AssetService assetService;
    private final TemporaryFileService temporary;
    private final SidecarCodec sidecarCodec;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Previous(UUID assetId, UUID versionId, long versionRevision, UUID archiveId,
                           UUID nodeId, String path, String hash, UUID publicationId, String previousTitle,
                           String archiveName) {}

    @Transactional(readOnly = true, noRollbackFor = IllegalStateException.class)
    public Previous identify(PipelineRun run, PipelineTask task) {
        if (!Set.of("SUCCESS", "WARN").contains(task.getStatus()) || task.getContentVersionId() == null
                || task.getOrganizationOutcome() == null
                || !(task.getOrganizationOutcome().get("archiveStages") instanceof Map<?, ?> stages)
                || !(stages.get("originalTransfer") instanceof Map<?, ?> transfer)
                || !"COMPLETED".equals(transfer.get("status"))
                || !(transfer.get("targetNodeId") instanceof String nodeText)
                || !(transfer.get("targetPath") instanceof String path)) {
            throw new IllegalStateException("这条记录没有可核对的已归档版本");
        }
        var version = versions.findById(task.getContentVersionId())
                .filter(value -> value.getAssetId().equals(task.getAssetId()))
                .orElseThrow(() -> new IllegalStateException("原成果版本已变化，请重新打开记录"));
        var nodeId = UUID.fromString(nodeText);
        var node = nodes.findById(nodeId).orElseThrow(() -> new IllegalStateException("旧归档的存储连接不可用"));
        var inputNode = java.util.Optional.ofNullable(run.getInputStorageNodeIdSnapshot()).flatMap(nodes::findById)
                .orElseThrow(() -> new IllegalStateException("无法核对旧归档与独立来源的归属"));
        boolean sourceMoved = "LOCAL".equals(inputNode.getProviderType()) && Files.notExists(StoragePaths.local(task.getFilePath()));
        if (!sourceMoved && adapters.sameResource(inputNode, task.getFilePath(), node, path)) {
            throw new IllegalStateException("旧归档与独立来源指向同一文件，无法清理该归档");
        }
        var archived = files.findAllByRemotePathAndStorageNodeId(path, nodeId).stream()
                .filter(file -> version.getAssetId().equals(file.getAssetId()) && isArchive(file))
                .findFirst().filter(file -> file.getContentHash() != null && file.getContentHash().matches("[0-9a-f]{64}"))
                .orElseThrow(() -> new IllegalStateException("旧归档缺少可核对的文件登记"));
        var memberships = links.findByAssetFileId(archived.getId());
        if (memberships.isEmpty()) {
            throw new IllegalStateException("旧归档已不在资源库中");
        }
        var publications = jdbc.queryForList("""
                SELECT id FROM trash_files WHERE source='MANAGED_ARTIFACT' AND status='RETAINED'
                  AND publication_role='ORIGINAL_SOURCE' AND publication_owner_version_id=?
                  AND storage_node_id=? AND file_path=? AND expected_content_hash=? AND publication_locator_confirmed
                """, UUID.class, version.getId(), nodeId, path, archived.getContentHash());
        if (publications.size() != 1) throw new IllegalStateException("旧归档缺少唯一的发布凭据");
        String title = jdbc.queryForList("SELECT title FROM collection_groups WHERE id=?",
                        String.class, memberships.get().getGroupId()).stream().findFirst()
                .filter(s -> s != null && !s.isBlank())
                .orElseGet(() -> assets.findById(version.getAssetId()).map(a -> a.getTitle()).orElse(null));
        return new Previous(version.getAssetId(), version.getId(), version.getRowVersion(), archived.getId(),
                nodeId, path, archived.getContentHash(), publications.get(0), title, archived.getFileName());
    }

    @Transactional(readOnly = true)
    public Previous forRun(UUID runId) {
        var configs = runs.findById(runId).orElseThrow().getJobConfigsSnapshot();
        return configs == null || !configs.containsKey(KEY) ? null : json.convertValue(configs.get(KEY), Previous.class);
    }

    @Transactional
    public void retire(Previous previous, UUID newAssetId, UUID newVersionId, PublishedCommand published) {
        if (previous.versionId().equals(newVersionId)) {
            throw new IllegalStateException("新旧成果仍使用同一版本，旧成果已保留");
        }
        // If retirement already committed, the durable cleanup row is sufficient to resume reclaim.
        if (!versions.existsById(previous.versionId()) && !files.existsById(previous.archiveId())) {
            var status = jdbc.queryForList("SELECT status FROM trash_files WHERE id=?", String.class, previous.publicationId());
            if (status.equals(List.of("PENDING")) || status.equals(List.of("DELETED"))) return;
        }
        var oldNode = nodes.findById(previous.nodeId()).orElseThrow();
        var newNode = nodes.findById(published.storageNodeId()).orElseThrow();
        if (adapters.sameResource(oldNode, previous.path(), newNode, published.path())) {
            throw new IllegalStateException("新旧归档指向同一文件，旧成果已保留");
        }
        var replacement = files.findAllByRemotePathAndStorageNodeId(published.path(), published.storageNodeId()).stream()
                .filter(file -> newAssetId.equals(file.getAssetId()) && isArchive(file) && previous.hash().equals(file.getContentHash()))
                .findFirst().orElseThrow(() -> new IllegalStateException("未找到这次纠正的新归档登记，旧成果已保留"));
        if (links.findByAssetFileId(replacement.getId()).isEmpty()) {
            throw new IllegalStateException("新归档还未登记到资源库，旧成果已保留");
        }

        assets.lockContentOwner(previous.assetId()).orElseThrow(() -> new IllegalStateException("旧成果归属已变化"));
        var version = versions.findById(previous.versionId())
                .filter(value -> previous.assetId().equals(value.getAssetId()) && previous.versionRevision() == value.getRowVersion())
                .orElseThrow(() -> new IllegalStateException("旧版本或资料在纠正期间已变化，旧成果已保留"));
        var old = files.findById(previous.archiveId()).filter(file -> isArchive(file)
                && previous.assetId().equals(file.getAssetId()) && previous.nodeId().equals(file.getStorageNodeId())
                && previous.path().equals(file.getRemotePath()) && previous.hash().equals(file.getContentHash()))
                .orElseThrow(() -> new IllegalStateException("旧归档登记在纠正期间已变化，旧成果已保留"));
        var otherOwners = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM trash_files WHERE storage_node_id=? AND file_path=?
                    AND publication_role='ORIGINAL_SOURCE' AND status IN ('STAGED','RETAINED') AND id<>?)
                """, Boolean.class, old.getStorageNodeId(), old.getRemotePath(), previous.publicationId());
        if (Boolean.TRUE.equals(otherOwners)) throw new IllegalStateException("旧归档仍被其他版本使用，旧成果已保留");

        // The new edition was read from the old archive. Its new archive is now verified and registered.
        jdbc.update("DELETE FROM asset_source_bindings WHERE content_version_id=? AND storage_node_id=? AND resource_address=?",
                newVersionId, previous.nodeId(), previous.path());

        if (versions.findByAssetIdOrderByCreatedAtAsc(previous.assetId()).size() > 1) {
            content.removeVersion(previous.assetId(), previous.versionId());
        } else {
            if (files.findByAssetId(previous.assetId()).stream().anyMatch(file -> !old.getId().equals(file.getId())
                    && !version.getDocumentFileId().equals(file.getId()) && !previous.versionId().equals(file.getContentVersionId()))) {
                throw new IllegalStateException("旧作品仍有独立文件，旧成果已保留");
            }
            assetService.deleteAsset(previous.assetId());
        }
        files.flush();
        if (files.existsById(previous.archiveId())) throw new IllegalStateException("旧文件仍被其他成果引用，旧成果已保留");
        int queued = jdbc.update("""
                UPDATE trash_files SET status='PENDING', move_target_node_id=?, move_target_path=?
                WHERE id=? AND status='RELEASED'
                  AND publication_owner_version_id=? AND storage_node_id=? AND file_path=? AND expected_content_hash=?
                """, published.storageNodeId(), published.path(), previous.publicationId(), previous.versionId(), previous.nodeId(),
                previous.path(), previous.hash());
        if (queued != 1) throw new IllegalStateException("旧归档的清理凭据已变化，旧成果已保留");
    }

    /**
     * 旧归档正文文件物理回收完成后，清理旧目录里能明确证明归属且无其他引用的伴生文件：
     * <ol>
     *   <li>{@code <旧文件名>.json}：解析并核对 {@code file.sha256 == previous.hash()}，以及其 {@code companions}（如 OCR 文本）的 SHA-256；</li>
     *   <li>若旧作品已无剩余版本且旧目录内无其他登记文件或非伴生文件，再核对 {@code work.json}（题名匹配）及其声明的 {@code cover.<ext>}（SHA-256 匹配）；</li>
     *   <li>本地存储下若旧作品子目录已完全为空（且严格位于库根之内），移除该空目录；任何未核验或无关文件一律保留。</li>
     * </ol>
     */
    private void reclaimProvenCompanions(Previous previous) {
        if (previous == null || previous.nodeId() == null || previous.path() == null || previous.path().isBlank()) return;
        StorageNode node = nodes.findById(previous.nodeId()).orElse(null);
        if (node == null) throw new IllegalStateException("旧归档的存储节点暂不可用");
        StorageAdapter adapter = adapters.getAdapter(node.getProviderType());
        String dir = parentPath(previous.path());
        if (dir == null || dir.isBlank()) return;

        // 1. 核验并清理同名条目伴生 <oldFileName>.json 及其声明的附属件（如 .ocr.txt）
        String archiveName = previous.archiveName();
        if (archiveName == null && adapter.isLocalZeroCopy()) archiveName = Path.of(previous.path()).getFileName().toString();
        if (!isSafeBareFileName(archiveName)) return;
        String itemSidecarPath = joinDir(dir, WorkDirectoryLayout.itemSidecarPath(archiveName));
        var itemRevision = unreferencedRevision(adapter, node, itemSidecarPath);
        if (itemRevision != null) {
            byte[] itemBytes = readSmallBytes(adapter, node, itemSidecarPath, 2 * 1024 * 1024);
            if (itemBytes != null) {
                ItemSidecar item = null;
                try {
                    item = sidecarCodec.readItem(itemBytes);
                } catch (RuntimeException unverified) {
                    log.debug("[BookArchiveCorrection] 跳过无法验证归属的条目伴生 {}: {}", itemSidecarPath, unverified.getMessage());
                }
                if (item != null && item.file() != null && previous.hash().equals(item.file().sha256())) {
                    if (item.companions() != null) {
                        for (var comp : item.companions()) {
                            if (comp == null || !"OCR_TEXT".equals(comp.kind())
                                    || !WorkDirectoryLayout.ocrCompanionPath(archiveName).equals(comp.file())
                                    || comp.sha256() == null || !comp.sha256().matches("[0-9a-f]{64}")) continue;
                            String compPath = joinDir(dir, comp.file());
                            deleteIfHashMatches(adapter, node, compPath, comp.sha256());
                        }
                    }
                    deleteVerified(adapter, node, itemSidecarPath, itemRevision);
                }
            }
        }

        // 2. 仅当旧作品已整体退役（无剩余版本）且旧目录内已无其他库登记引用时，才评估 work.json 与 cover.<ext>
        if (assets.existsById(previous.assetId()) || versions.existsByAssetId(previous.assetId())) return;
        if (hasDirectoryReferences(node, dir)) return;
        if ("LOCAL".equalsIgnoreCase(node.getProviderType()) && localDirectoryHasOtherActiveFiles(dir)) return;
        if (!adapter.isLocalZeroCopy()) {
            // A second, unregistered media file can still share work.json in a remote directory.
            var listing = adapter.listFiles(node, dir, 4);
            if (listing.truncated() || listing.entries().stream().anyMatch(file -> file.isDirectory()
                    || file.getFileName() == null || !(WorkDirectoryLayout.WORK_SIDECAR.equals(file.getFileName())
                    || file.getFileName().matches("cover\\.[a-zA-Z0-9]{1,8}")))) return;
        }

        String workSidecarPath = joinDir(dir, WorkDirectoryLayout.WORK_SIDECAR);
        var workRevision = unreferencedRevision(adapter, node, workSidecarPath);
        if (workRevision != null) {
            byte[] workBytes = readSmallBytes(adapter, node, workSidecarPath, 2 * 1024 * 1024);
            if (workBytes != null) {
                WorkSidecar work = null;
                try {
                    work = sidecarCodec.readWork(workBytes);
                } catch (RuntimeException unverified) {
                    log.debug("[BookArchiveCorrection] 跳过无法验证归属的作品伴生 {}: {}", workSidecarPath, unverified.getMessage());
                }
                if (work != null && previous.previousTitle() != null && !previous.previousTitle().isBlank()
                        && previous.previousTitle().equals(work.title())) {
                    var cover = work.artwork() == null ? null : work.artwork().cover();
                    if (cover != null && cover.file() != null && cover.file().matches("cover\\.[a-zA-Z0-9]{1,8}")
                            && cover.sha256() != null && cover.sha256().matches("[0-9a-f]{64}")) {
                        String coverPath = joinDir(dir, cover.file());
                        deleteIfHashMatches(adapter, node, coverPath, cover.sha256());
                    }
                    deleteVerified(adapter, node, workSidecarPath, workRevision);
                }
            }
        }

        // 3. 本地存储下若该作品子目录已空且严格位于库根之下，清理空目录；有无关文件则保留
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            tryRemoveEmptyLocalWorkDir(node.getId(), dir);
        }
    }

    /**
     * 由回收事务同步调用。伴生清理失败时保留原回收记录，重试时跳过已经删除的正文和伴生文件。
     */
    @EventListener
    public void onCorrectedArchiveBodyReclaimed(ManagedResourceCleanup.CorrectedArchiveBodyReclaimedEvent event) {
        if (event == null || event.trashId() == null) return;
        var matchedRuns = jdbc.queryForList("""
                SELECT id, job_configs_snapshot->'product.archiveCorrection' AS previous_json
                FROM pipeline_runs
                WHERE job_configs_snapshot->'product.archiveCorrection'->>'publicationId' = ?
                ORDER BY created_at DESC LIMIT 5
                """, event.trashId().toString());
        for (var row : matchedRuns) {
            UUID runId = (UUID) row.get("id");
            Object prevRaw = row.get("previous_json");
            if (prevRaw == null) continue;
            try {
                Previous previous = json.readValue(prevRaw.toString(), Previous.class);
                reclaimProvenCompanions(previous);
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("无法读取旧归档的伴生清理凭据", invalid);
            }
            jdbc.update("""
                    UPDATE pipeline_tasks
                    SET organization_outcome = jsonb_set(
                            organization_outcome #- '{archiveStages,archiveCorrection,detail}'
                                                 #- '{archiveStages,archiveCorrection,error}',
                            '{archiveStages,archiveCorrection,status}',
                            '"COMPLETED"'::jsonb,
                            false)
                    WHERE run_id = ?
                      AND organization_outcome->'archiveStages'->'archiveCorrection'->>'status' = 'PENDING'
                    """, runId);
        }
    }

    private boolean isUnreferenced(StorageNode node, String address) {
        boolean local = "LOCAL".equalsIgnoreCase(node.getProviderType());
        Long refs = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM asset_files f JOIN storage_nodes n ON n.id=f.storage_node_id
                          WHERE f.remote_path=? AND (f.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                       (SELECT count(*) FROM asset_attachments a JOIN storage_nodes n ON n.id=a.storage_node_id
                          WHERE a.relative_path=? AND (a.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                       (SELECT count(*) FROM cover_background_resources b JOIN storage_nodes n ON n.id=b.storage_node_id
                          WHERE b.resource_address=? AND (b.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                       (SELECT count(*) FROM trash_files t JOIN storage_nodes n ON n.id=t.storage_node_id
                          WHERE t.file_path=? AND t.status IN ('STAGED','RETAINED')
                            AND (t.storage_node_id=? OR (? AND n.provider_type='LOCAL')))
                """, Long.class,
                address, node.getId(), local,
                address, node.getId(), local,
                address, node.getId(), local,
                address, node.getId(), local);
        return refs != null && refs == 0;
    }

    private boolean hasDirectoryReferences(StorageNode node, String dir) {
        String prefix = dir.replaceAll("/+$", "") + "/%";
        boolean local = "LOCAL".equalsIgnoreCase(node.getProviderType());
        Long refs = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM asset_files f JOIN storage_nodes n ON n.id=f.storage_node_id
                          WHERE f.remote_path LIKE ? AND (f.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                       (SELECT count(*) FROM asset_attachments a JOIN storage_nodes n ON n.id=a.storage_node_id
                          WHERE a.relative_path LIKE ? AND (a.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                       (SELECT count(*) FROM trash_files t JOIN storage_nodes n ON n.id=t.storage_node_id
                          WHERE t.file_path LIKE ? AND t.status IN ('STAGED','RETAINED')
                            AND (t.storage_node_id=? OR (? AND n.provider_type='LOCAL')))
                """, Long.class,
                prefix, node.getId(), local,
                prefix, node.getId(), local,
                prefix, node.getId(), local);
        return refs == null || refs > 0;
    }

    /** 本地目录若仍含其他条目伴生（*.json，排除 work.json/group.json）或其他媒体文件，则 work.json 仍可能服务他人。 */
    private boolean localDirectoryHasOtherActiveFiles(String dir) {
        Path p = StoragePaths.local(dir);
        if (!Files.isDirectory(p)) return true;
        try (var stream = Files.list(p)) {
            return stream.anyMatch(entry -> {
                String name = entry.getFileName().toString();
                if (WorkDirectoryLayout.WORK_SIDECAR.equals(name) || WorkDirectoryLayout.GROUP_SIDECAR.equals(name)) {
                    return false;
                }
                if (name.toLowerCase(java.util.Locale.ROOT).matches("^cover(?:\\.[0-9a-f]{8})?\\.[a-z0-9]{1,8}$")) {
                    return false;
                }
                // 其他条目 json 或其他子目录/媒体文件说明该目录并非只属于本次已删的单个归档
                return Files.isDirectory(entry) || name.endsWith(".json")
                        || name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(txt|epub|pdf|mobi|azw3|cbz|cbr)$");
            });
        } catch (IOException unavailable) {
            throw new IllegalStateException("暂时无法读取旧归档目录", unavailable);
        }
    }

    private void tryRemoveEmptyLocalWorkDir(UUID nodeId, String dir) {
        Path target = StoragePaths.local(dir).normalize();
        if (!Files.isDirectory(target)) return;
        String normalizedDir = dir.replaceAll("/+$", "");
        boolean strictlyInsideFormalRoot = libraryDirectories.findByStorageNodeId(nodeId).stream()
                .filter(d -> "MEDIA_FORMAL".equals(d.getRole()))
                .map(d -> d.getRootPath().replaceAll("/+$", ""))
                .anyMatch(root -> normalizedDir.startsWith(root + "/") && normalizedDir.length() > root.length() + 1);
        if (!strictlyInsideFormalRoot) return;
        try (var entries = Files.list(target)) {
            if (entries.findAny().isEmpty()) {
                Files.deleteIfExists(target);
            }
        } catch (DirectoryNotEmptyException changed) {
            // Another file now occupies the directory. It must be retained.
        } catch (IOException unavailable) {
            throw new IllegalStateException("暂时无法清理旧归档的空目录", unavailable);
        }
    }

    private StorageAdapter.SourceRevision unreferencedRevision(StorageAdapter adapter, StorageNode node, String path) {
        if (!adapter.supportsSourceMutation() || !isUnreferenced(node, path)) return null;
        if (adapter.isLocalZeroCopy()) {
            Path local = StoragePaths.local(path);
            if (Files.notExists(local, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(local)
                    || Files.isDirectory(local, LinkOption.NOFOLLOW_LINKS)) return null;
        }
        try {
            return adapter.sourceRevision(node, path);
        } catch (StorageProviderException unavailable) {
            if (unavailable.code() == StorageProviderException.Code.NOT_FOUND) return null;
            throw unavailable;
        }
    }

    private byte[] readSmallBytes(StorageAdapter adapter, StorageNode node, String path, long maxBytes) {
        Path borrowed = null;
        try {
            borrowed = adapter.downloadToSandbox(node, VfsFile.builder().storageNodeId(node.getId())
                    .providerType(node.getProviderType()).remotePath(path).build(),
                    "correction-companion-check");
            if (Files.size(borrowed) > maxBytes) return null;
            return Files.readAllBytes(borrowed);
        } catch (IOException unavailable) {
            throw new IllegalStateException("暂时无法读取旧归档的伴生资料", unavailable);
        } finally {
            if (borrowed != null && !adapter.isLocalZeroCopy()) temporary.releaseFile(borrowed);
        }
    }

    private void deleteIfHashMatches(StorageAdapter adapter, StorageNode node, String path, String expectedSha256) {
        var revision = unreferencedRevision(adapter, node, path);
        if (revision == null) return;
        Path borrowed = null;
        try {
            borrowed = adapter.downloadToSandbox(node, VfsFile.builder().storageNodeId(node.getId())
                    .providerType(node.getProviderType()).remotePath(path).build(),
                    "correction-companion-hash");
            if (expectedSha256.equals(DigestUtil.computeContentHash(borrowed))) deleteVerified(adapter, node, path, revision);
        } finally {
            if (borrowed != null && !adapter.isLocalZeroCopy()) temporary.releaseFile(borrowed);
        }
    }

    private void deleteVerified(StorageAdapter adapter, StorageNode node, String path, StorageAdapter.SourceRevision revision) {
        if (isUnreferenced(node, path)) adapter.deleteSource(node, path, revision);
    }

    private static boolean isSafeBareFileName(String name) {
        return name != null && !name.isBlank() && !name.contains("/") && !name.contains("\\") && !name.contains("..");
    }

    private static String parentPath(String fullPath) {
        String normalized = fullPath.replace('\\', '/').replaceAll("/+$", "");
        int idx = normalized.lastIndexOf('/');
        return idx <= 0 ? null : normalized.substring(0, idx);
    }

    private static String joinDir(String dir, String fileName) {
        return dir.replaceAll("/+$", "") + "/" + fileName;
    }

    private static boolean isArchive(AssetFile file) {
        return "VALID".equals(file.getPublicationState()) && file.getMediaDetails() != null
                && Objects.equals("ORIGINAL_SOURCE", file.getMediaDetails().get("assetRole"));
    }
}
