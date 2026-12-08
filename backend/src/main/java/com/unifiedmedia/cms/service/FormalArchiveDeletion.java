package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.TrashFile;
import com.unifiedmedia.cms.library.service.WorkDirectoryLayout;
import com.unifiedmedia.cms.library.sidecar.ItemSidecar;
import com.unifiedmedia.cms.library.sidecar.SidecarCodec;
import com.unifiedmedia.cms.library.sidecar.WorkSidecar;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.TrashFileRepository;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Only the detail-page action may turn confirmed, owned archive locations into physical deletion intents. */
@Service
@RequiredArgsConstructor
public class FormalArchiveDeletion {
    private final AssetRepository assets;
    private final AssetService assetService;
    private final StorageNodeRepository nodes;
    private final MediaLibraryDirectoryRepository directories;
    private final TrashFileRepository trash;
    private final ManagedResourceCleanup cleanup;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final SidecarCodec codec;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;

    public record Entry(String storageName, String path, String kind) {}
    public record Preview(String token, List<Entry> entries, List<String> preserved) {}
    public record Selection(String token) {}
    public record Result(int deletedFiles, int pendingFiles, int retainedFiles, int pendingDirectories,
                         int retainedDirectories, List<String> problems) {}
    private record Archive(UUID fileId, UUID library, UUID node, String path, String name,
                           String hash, Long bytes, String title, UUID receipt) {}
    private record Target(StorageNode node, String path, String display, String kind, String hash, Long bytes, String revision,
                          UUID publicationReceipt, String restorePath) {
        Entry entry() { return new Entry(node.getName(), display, kind); }
        boolean directory() { return "DIRECTORY".equals(kind); }
    }
    private record Plan(Preview preview, List<Target> targets) {}
    private record WorkDirectory(StorageNode node, String path, String display, String root) {}

    @Transactional(readOnly = true)
    public Preview preview(UUID assetId) {
        if (!assets.existsById(assetId)) throw missing();
        return plan(assetId).preview();
    }

    public Result execute(UUID assetId, Selection selection) {
        if (selection == null || selection.token() == null || selection.token().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先核对正式归档文件范围");
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            if (assets.lockContentOwner(assetId).isEmpty()) {
                if (receipts(assetId).isEmpty()) throw missing();
                return; // Confirmation already committed. Only resume its frozen paths.
            }
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM pipeline_tasks WHERE asset_id=?
                      AND status IN ('PENDING','QUEUED','RUNNING','PENDING_ARBITRATION'))
                    """, Boolean.class, assetId))) throw conflict("作品仍被未结束的任务使用");
            Plan plan = plan(assetId);
            if (!plan.preview().token().equals(selection.token())) throw conflict("归档位置或文件范围已变化，请重新核对");
            if (plan.targets().isEmpty()) throw conflict("没有归属可核验、可安全删除的正式归档文件");
            assetService.removeFromLibrary(assetId);
            for (Target target : plan.targets()) {
                if (target.publicationReceipt() != null) jdbc.update("""
                        UPDATE trash_files SET status='RELEASED'
                        WHERE id=? AND status='RETAINED' AND publication_owner_asset_id=?
                        """, target.publicationReceipt(), assetId);
                if ("COMPANION".equals(target.kind())) jdbc.update("""
                        UPDATE trash_files SET status='RELEASED'
                        WHERE source='MANAGED_ARTIFACT' AND status='RETAINED' AND publication_locator_confirmed
                          AND publication_owner_asset_id=? AND storage_node_id=? AND file_path=?
                          AND expected_content_hash=?
                        """, assetId, target.node().getId(), target.path(), target.hash());
                trash.save(TrashFile.builder().storageNode(target.node()).filePath(target.path())
                        .source(target.directory() ? ManagedResourceCleanup.FORMAL_DIRECTORY : ManagedResourceCleanup.FORMAL_ARCHIVE)
                        .status("PENDING").publicationOwnerAssetId(assetId).fileSize(target.bytes()).publicationRole(target.kind())
                        .cleanupSourceRevision(target.directory() ? null : target.revision())
                        .expectedContentHash(target.hash()).restorePath(target.restorePath()).build());
            }
        });
        var problems = new LinkedHashSet<String>();
        for (var receipt : receipts(assetId)) {
            if (!"PENDING".equals(receipt.getStatus())) continue;
            try {
                cleanup.reclaim(receipt.getId());
            } catch (RuntimeException unavailable) {
                String reason = SafeErrorSummaries.summarize(unavailable.getMessage());
                if (reason != null && !reason.isBlank()) problems.add(reason);
            }
        }
        var remaining = receipts(assetId);
        return new Result(count(remaining, ManagedResourceCleanup.FORMAL_ARCHIVE, "DELETED"),
                count(remaining, ManagedResourceCleanup.FORMAL_ARCHIVE, "PENDING"),
                count(remaining, ManagedResourceCleanup.FORMAL_ARCHIVE, TrashFile.STATUS_RELEASED),
                count(remaining, ManagedResourceCleanup.FORMAL_DIRECTORY, "PENDING"),
                count(remaining, ManagedResourceCleanup.FORMAL_DIRECTORY, TrashFile.STATUS_RELEASED), List.copyOf(problems));
    }

    private Plan plan(UUID assetId) {
        List<Archive> archives = jdbc.query("""
                SELECT f.id, g.library_id, f.storage_node_id, f.remote_path, f.file_name, f.content_hash,
                       f.file_size, g.title, p.id AS receipt_id
                FROM collection_groups g JOIN collection_files c ON c.group_id=g.id AND c.file_role='FORMAL_MEDIA'
                JOIN asset_files f ON c.asset_file_id=f.id AND f.asset_id=g.asset_id
                LEFT JOIN trash_files p ON p.publication_owner_asset_id=f.asset_id AND p.storage_node_id=f.storage_node_id
                  AND p.file_path=f.remote_path AND p.expected_content_hash=f.content_hash AND p.status='RETAINED'
                  AND p.publication_locator_confirmed AND p.source='MANAGED_ARTIFACT' AND p.publication_role='ORIGINAL_SOURCE'
                WHERE g.asset_id=? AND f.publication_state='VALID' AND f.media_details->>'assetRole'='ORIGINAL_SOURCE'
                  AND c.content_sha256=f.content_hash AND f.remote_path IS NOT NULL AND f.storage_node_id IS NOT NULL
                ORDER BY f.id, p.id
                """, (row, i) -> new Archive(row.getObject("id", UUID.class), row.getObject("library_id", UUID.class),
                row.getObject("storage_node_id", UUID.class), row.getString("remote_path"), row.getString("file_name"),
                row.getString("content_hash"), row.getObject("file_size", Long.class), row.getString("title"),
                row.getObject("receipt_id", UUID.class)), assetId);
        List<String> preserved = new ArrayList<>();
        List<Target> targets = new ArrayList<>();
        Map<WorkDirectory, List<Archive>> workDirectories = new LinkedHashMap<>();
        for (var candidates : archives.stream().collect(Collectors.groupingBy(Archive::fileId, LinkedHashMap::new, Collectors.toList())).values()) {
            Archive file = candidates.get(0);
            if (candidates.size() != 1 || file.receipt() == null || !sha256(file.hash()) || !safeName(file.name())) {
                preserved.add(file.name() + "：缺少唯一可核验的正式发布凭据");
                continue;
            }
            StorageNode node = nodes.findById(file.node()).orElseThrow(() -> conflict("正式归档节点暂不可用"));
            StorageAdapter adapter = adapters.getAdapter(node.getProviderType());
            if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining())
                    || !adapter.supportsSourceMutation()) {
                preserved.add(file.name() + "：存储当前不可安全删除");
                continue;
            }
            String physicalPath = file.path();
            if (adapter.isLocalZeroCopy()) {
                try {
                    physicalPath = StoragePaths.local(file.path()).toRealPath().toString();
                } catch (java.nio.file.NoSuchFileException absent) {
                    preserved.add(file.name() + "：正式归档文件已不存在");
                    continue;
                } catch (IOException unavailable) {
                    throw conflict("暂时无法核对本地归档位置");
                }
            }
            String actualPath = physicalPath;
            String root = directories.findByLibraryIdAndRole(file.library(), "MEDIA_FORMAL").stream()
                    .filter(directory -> file.node().equals(directory.getStorageNodeId()))
                    .filter(directory -> actualPath.startsWith(canonicalRoot(node, adapter, directory.getRootPath()) + "/"))
                    .map(directory -> directory.getRootPath().replaceAll("/+$", ""))
                    .max(Comparator.comparingInt(String::length)).orElse(null);
            if (root == null || cleanup.formalArchiveReferenced(node, file.path(), assetId)) {
                preserved.add(file.name() + "：正式目录归属已变化，或仍有其他引用");
                continue;
            }
            String parent = file.path().substring(0, file.path().lastIndexOf('/'));
            if (parent.isEmpty()) parent = "/";
            String display = displayDirectory(node, adapter, parent);
            String restorePath = adapter.isLocalZeroCopy() ? null : join(parent, file.name());
            Target original = target(node, adapter, file.path(), join(display, file.name()), "ARCHIVE", file.hash(),
                    file.bytes(), file.receipt(), restorePath);
            if (original == null) {
                preserved.add(file.name() + "：文件已不存在或不是可核验的普通文件");
                continue;
            }
            targets.add(original);
            workDirectories.computeIfAbsent(new WorkDirectory(node, parent, display, root), ignored -> new ArrayList<>()).add(file);
        }
        for (var directory : workDirectories.entrySet()) collectCompanions(assetId, directory.getKey(), directory.getValue(), targets);
        targets.sort(Comparator.comparing(Target::directory).thenComparing(t -> t.node().getId()).thenComparing(Target::path));
        var identity = targets.stream().map(t -> List.of(t.node().getId().toString(), t.path(), t.kind(), t.hash(), t.revision())).toList();
        String token = DigestUtil.computeBytesHash((assetId + ":" + identity).getBytes(StandardCharsets.UTF_8));
        return new Plan(new Preview(token, targets.stream().map(Target::entry).toList(), List.copyOf(preserved)), List.copyOf(targets));
    }

    private void collectCompanions(UUID assetId, WorkDirectory directory, List<Archive> archives, List<Target> targets) {
        StorageNode node = directory.node();
        var adapter = adapters.getAdapter(node.getProviderType());
        var listing = adapter.listFiles(node, directory.path(), 256);
        if (!adapter.isLocalZeroCopy()) {
            for (Archive original : archives) {
                var actual = listing.entries().stream().filter(file -> original.path().equals(file.getRemotePath())).findFirst();
                if (actual.isEmpty() && listing.truncated()) {
                    actual = adapter.listFiles(node, original.path(), 1).entries().stream()
                            .filter(file -> original.path().equals(file.getRemotePath())).findFirst();
                }
                if (actual.isEmpty() || actual.get().isDirectory() || !original.name().equals(actual.get().getFileName()))
                    throw conflict("网盘归档文件名或位置与登记不一致，请先核对文件");
            }
        }
        if (listing.truncated()) return;
        var byName = listing.entries().stream().filter(f -> !f.isDirectory() && safeName(f.getFileName()))
                .collect(Collectors.groupingBy(VfsFile::getFileName));
        boolean canOwnWorkSidecar = false;
        for (Archive archive : archives) {
            VfsFile sidecar = unique(byName, WorkDirectoryLayout.itemSidecarPath(archive.name()));
            byte[] bytes = readSidecar(node, adapter, sidecar);
            if (bytes == null) continue;
            ItemSidecar item;
            try {
                item = codec.readItem(bytes);
            } catch (IllegalStateException | IllegalArgumentException unverified) {
                continue;
            }
            if (item.file() == null || !archive.hash().equals(item.file().sha256())
                    || !addCompanion(assetId, directory, adapter, sidecar, DigestUtil.computeBytesHash(bytes), targets)) continue;
            canOwnWorkSidecar = true;
            if (item.companions() == null) continue;
            for (var companion : item.companions()) {
                if (companion != null && "OCR_TEXT".equals(companion.kind())
                        && WorkDirectoryLayout.ocrCompanionPath(archive.name()).equals(companion.file())) {
                    addCompanion(assetId, directory, adapter, unique(byName, companion.file()), companion.sha256(), targets);
                }
            }
        }
        VfsFile workFile = unique(byName, WorkDirectoryLayout.WORK_SIDECAR);
        // A directory containing another media file or subdirectory may share its work metadata.
        if (canOwnWorkSidecar && workFile != null && listing.entries().stream().allMatch(file -> !file.isDirectory()
                && (targets.stream().anyMatch(t -> t.node().getId().equals(node.getId()) && t.path().equals(file.getRemotePath()))
                    || WorkDirectoryLayout.WORK_SIDECAR.equals(file.getFileName())
                    || file.getFileName() != null && (file.getFileName().matches("(?i)cover\\.(jpg|jpeg|png|webp|gif|avif|bmp|tiff?)")
                        || file.getFileName().endsWith(".md"))))) {
            byte[] bytes = readSidecar(node, adapter, workFile);
            WorkSidecar work = null;
            if (bytes != null) try {
                work = codec.readWork(bytes);
            } catch (IllegalStateException | IllegalArgumentException unverified) {
                // An unverifiable sidecar stays in place.
            }
            if (work != null && Objects.equals(work.title(), archives.get(0).title())
                    && addCompanion(assetId, directory, adapter, workFile, DigestUtil.computeBytesHash(bytes), targets)) {
                var cover = work.artwork() == null ? null : work.artwork().cover();
                if (cover != null && cover.file() != null && cover.file().matches("cover\\.[a-zA-Z0-9]{1,8}"))
                    addCompanion(assetId, directory, adapter, unique(byName, cover.file()), cover.sha256(), targets);
            }
        }
        if (!canOwnWorkSidecar || directory.path().equals(canonicalRoot(node, adapter, directory.root()))
                || listing.entries().stream().anyMatch(file -> targets.stream().noneMatch(t ->
                        t.node().getId().equals(node.getId()) && t.path().equals(file.getRemotePath())))) return;
        try {
            String fingerprint = adapter.isLocalZeroCopy()
                    ? ManagedResourceCleanup.directoryFingerprint(Path.of(directory.path()))
                    : adapter.emptyDirectoryIdentity(node, directory.path()).orElse(null);
            if (fingerprint != null && targets.stream().noneMatch(t -> t.node().getId().equals(node.getId()) && t.path().equals(directory.path())))
                targets.add(new Target(node, directory.path(), directory.display(), "DIRECTORY", fingerprint, null, fingerprint, null, null));
        } catch (IOException unavailable) {
            throw conflict("暂时无法核对归档空目录");
        }
    }

    private boolean addCompanion(UUID assetId, WorkDirectory directory, StorageAdapter adapter,
                                 VfsFile file, String hash, List<Target> targets) {
        if (file == null || !sha256(hash) || cleanup.formalArchiveReferenced(directory.node(), file.getRemotePath(), assetId)) return false;
        Target found = target(directory.node(), adapter, file.getRemotePath(), join(directory.display(), file.getFileName()),
                "COMPANION", hash, file.getSize(), null, null);
        if (found == null) return false;
        if (targets.stream().noneMatch(t -> t.node().getId().equals(found.node().getId()) && t.path().equals(found.path()))) targets.add(found);
        return true;
    }

    private byte[] readSidecar(StorageNode node, StorageAdapter adapter, VfsFile file) {
        if (file == null || file.getSize() != null && file.getSize() > 2L * 1024 * 1024) return null;
        if (adapter.isLocalZeroCopy() && !Files.isRegularFile(Path.of(file.getRemotePath()), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
        Path leased = adapter.downloadToSandbox(node, file, "formal-archive-preview");
        try (var input = Files.newInputStream(leased)) {
            byte[] bytes = input.readNBytes(2 * 1024 * 1024 + 1);
            return bytes.length > 2 * 1024 * 1024 ? null : bytes;
        } catch (IOException unavailable) {
            throw conflict("暂时无法读取归档伴生资料");
        } finally {
            if (!adapter.isLocalZeroCopy()) temporary.releaseFile(leased);
        }
    }

    private Target target(StorageNode node, StorageAdapter adapter, String path, String display, String kind, String hash,
                          Long bytes, UUID receipt, String restorePath) {
        if (adapter.isLocalZeroCopy()) {
            Path local = StoragePaths.local(path);
            if (!Files.isRegularFile(local, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
        }
        try {
            return new Target(node, path, display, kind, hash, bytes, adapter.sourceRevision(node, path).identity(), receipt,
                    restorePath);
        } catch (StorageProviderException unavailable) {
            if (unavailable.code() == StorageProviderException.Code.NOT_FOUND) return null;
            throw unavailable;
        }
    }

    private static String canonicalRoot(StorageNode node, StorageAdapter adapter, String root) {
        if (adapter.isLocalZeroCopy()) {
            try {
                return StoragePaths.local(root).toRealPath().toString().replaceAll("/+$", "");
            } catch (IOException unavailable) {
                throw conflict("正式归档目录暂不可用");
            }
        }
        return adapter.canonicalPath(node, root).replaceAll("/+$", "");
    }

    private static String displayDirectory(StorageNode node, StorageAdapter adapter, String path) {
        var breadcrumbs = adapter.directoryBreadcrumbs(node, path);
        if (breadcrumbs.isEmpty()) return path;
        return breadcrumbs.stream().map(StorageAdapter.DirectoryBreadcrumb::name).filter(name -> !name.equals("/"))
                .collect(Collectors.joining("/", "/", ""));
    }

    private List<TrashFile> receipts(UUID owner) {
        var files = trash.findByPublicationOwnerAssetIdAndSourceIn(owner,
                List.of(ManagedResourceCleanup.FORMAL_ARCHIVE, ManagedResourceCleanup.FORMAL_DIRECTORY));
        return files.stream().sorted(Comparator.comparingInt(file -> "ARCHIVE".equals(file.getPublicationRole()) ? 0
                : file.getSource().equals(ManagedResourceCleanup.FORMAL_DIRECTORY) ? 2 : 1)).toList();
    }

    private static int count(List<TrashFile> files, String source, String status) {
        return (int) files.stream().filter(file -> source.equals(file.getSource()) && status.equals(file.getStatus())).count();
    }

    private static VfsFile unique(Map<String, List<VfsFile>> files, String name) {
        List<VfsFile> matches = files.getOrDefault(name, List.of());
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static boolean safeName(String name) {
        return name != null && !name.isBlank() && !name.equals(".") && !name.equals("..")
                && !name.contains("/") && !name.contains("\\") && name.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean sha256(String hash) { return hash != null && hash.matches("[0-9a-f]{64}"); }
    private static String join(String directory, String name) { return directory.replaceAll("/+$", "") + "/" + name; }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "作品不存在"); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
}
