package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.RunExecutionReleasedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * D01 拖入文件暂存落盘与生命周期管理：
 * 1. 与 {@code spring.servlet.multipart.max-file-size / max-request-size} 统一单文件与整批字节上限；
 * 2. 每个批次落盘到独立 {@code staged-uploads/drop-<id>} 目录，保证并行批次互不干扰；
 * 3. 生命周期回收：
 *    - 上传后放弃（无任何运行引用且超过宽限期，或显式放弃）→ 自动清理；
 *    - 成功 COPY（所有关联运行与任务均已终态且无 FAILED/PENDING_ARBITRATION 待续跑任务）→ 运行释放后自动清理；
 *    - 任务失败或待裁决续跑 → 保留暂存文件直到续跑完成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrganizerStagedUploadService {

    public static final int DEFAULT_MAX_FILES_PER_BATCH = 50;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            ".txt", ".epub", ".pdf", ".azw3", ".mobi", ".mp3", ".m4b");

    private final StorageNodeRepository storageNodes;
    private final JdbcTemplate jdbc;

    @Value("${cms.content.root:data/content}")
    private String contentRoot;

    @Value("${spring.servlet.multipart.max-file-size:200MB}")
    private DataSize maxSingleFileSize = DataSize.ofMegabytes(200);

    @Value("${spring.servlet.multipart.max-request-size:500MB}")
    private DataSize maxBatchTotalSize = DataSize.ofMegabytes(500);

    @Value("${cms.organizer.staged-upload.max-files:50}")
    private int maxFilesPerBatch = DEFAULT_MAX_FILES_PER_BATCH;

    @Value("${cms.organizer.staged-upload.abandoned-ttl-minutes:120}")
    private long abandonedTtlMinutes = 120;

    public record StagedFile(String fileName, String path, long size) {}

    public record StagedUploadResult(UUID storageNodeId, String directoryPath, List<StagedFile> files) {}

    public record CleanupReport(int scanned, int deletedAbandoned, int deletedCompleted, int keptActiveOrResumable) {}

    public StagedUploadResult stage(MultipartFile[] uploads) {
        if (uploads == null || uploads.length == 0) {
            throw new IllegalArgumentException("请至少拖入或选择一个支持的图书或有声书文件");
        }
        int maxFiles = Math.max(1, maxFilesPerBatch);
        if (uploads.length > maxFiles) {
            throw new IllegalArgumentException("单次最多拖入 " + maxFiles + " 个文件");
        }
        long singleLimit = maxSingleFileSize != null && maxSingleFileSize.toBytes() > 0
                ? maxSingleFileSize.toBytes() : DataSize.ofMegabytes(200).toBytes();
        long batchLimit = maxBatchTotalSize != null && maxBatchTotalSize.toBytes() > 0
                ? maxBatchTotalSize.toBytes() : DataSize.ofMegabytes(500).toBytes();

        StorageNode localNode = storageNodes.findAll().stream()
                .filter(n -> "LOCAL".equalsIgnoreCase(n.getProviderType())
                        && !Boolean.TRUE.equals(n.getIsReadonly())
                        && !Boolean.TRUE.equals(n.getIsMaintaining()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("未找到可用的本地存储节点，无法暂存拖入的文件"));

        Path baseDir;
        try {
            Path root = stagedRoot();
            Files.createDirectories(root);
            String batchId = "drop-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            baseDir = Files.createDirectories(root.resolve(batchId)).toRealPath();
        } catch (IOException failure) {
            throw new IllegalStateException("无法创建拖入文件暂存目录，请检查本地磁盘权限", failure);
        }

        List<StagedFile> staged = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        long batchBytes = 0L;
        try {
            for (MultipartFile upload : uploads) {
                if (upload == null || upload.isEmpty()) {
                    throw new IllegalArgumentException("拖入的文件为空，请检查后重试");
                }
                if (upload.getSize() > singleLimit) {
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                            "单个文件超过 " + formatSize(singleLimit) + " 限制，请直接从存储目录选择");
                }
                String safeName = sanitizeFileName(upload.getOriginalFilename());
                String ext = extensionOf(safeName);
                if (!ALLOWED_EXTENSIONS.contains(ext)) {
                    throw new IllegalArgumentException("暂不支持拖入此格式文件：" + safeName);
                }
                String uniqueName = deduplicate(safeName, usedNames);
                Path target = baseDir.resolve(uniqueName).normalize();
                if (!target.startsWith(baseDir)) {
                    throw new IllegalArgumentException("文件名包含非法路径字符");
                }
                long copied = copyWithLimits(upload, target, singleLimit, batchLimit - batchBytes, batchLimit);
                batchBytes += copied;
                staged.add(new StagedFile(uniqueName, target.toString(), copied));
            }
        } catch (RuntimeException | IOException failure) {
            cleanupDirectory(baseDir);
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("保存拖入文件失败：" + failure.getMessage(), failure);
        }

        return new StagedUploadResult(localNode.getId(), baseDir.toString(), List.copyOf(staged));
    }

    /**
     * 显式放弃尚未提交的暂存批次目录；若已有运行引用则拒绝清理，避免误删在途或失败待续跑输入。
     */
    public boolean abandon(String directoryPath) {
        if (directoryPath == null || directoryPath.isBlank()) {
            return false;
        }
        Path root = stagedRootSafe();
        if (root == null) {
            return false;
        }
        Path target;
        try {
            target = Path.of(directoryPath).toRealPath();
        } catch (IOException missing) {
            return false;
        }
        if (!target.startsWith(root) || target.equals(root)
                || !target.getFileName().toString().startsWith("drop-")) {
            return false;
        }
        if (countReferencingRuns(target.toString()) > 0) {
            return false;
        }
        cleanupDirectory(target);
        return !Files.exists(target);
    }

    /**
     * 运行释放执行权后立即尝试回收对应的暂存批次（成功 COPY 即刻回收；失败/待裁决继续保留以支持续跑）。
     */
    @EventListener
    public void onRunExecutionReleased(RunExecutionReleasedEvent event) {
        if (event == null || event.runId() == null) {
            return;
        }
        try {
            List<String> inputs = jdbc.queryForList(
                    "SELECT input_path_snapshot FROM pipeline_runs WHERE id = ?",
                    String.class, event.runId());
            if (inputs.isEmpty() || inputs.get(0) == null || inputs.get(0).isBlank()) {
                return;
            }
            Path root = stagedRootSafe();
            if (root == null) {
                return;
            }
            Path dir = Path.of(inputs.get(0)).toAbsolutePath().normalize();
            if (!Files.isDirectory(dir)) {
                return;
            }
            Path realDir = dir.toRealPath();
            if (!realDir.startsWith(root) || realDir.equals(root)
                    || !realDir.getFileName().toString().startsWith("drop-")) {
                return;
            }
            if (isReleasableAfterRuns(realDir.toString())) {
                cleanupDirectory(realDir);
            }
        } catch (Exception ex) {
            log.debug("Staged upload post-run cleanup skipped for run {}: {}", event.runId(), ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${cms.organizer.staged-upload.cleanup-interval-ms:1800000}")
    public void scheduledCleanup() {
        cleanupStagedUploads(Instant.now());
    }

    public CleanupReport cleanupStagedUploads(Instant now) {
        Path root = stagedRootSafe();
        if (root == null || !Files.isDirectory(root)) {
            return new CleanupReport(0, 0, 0, 0);
        }
        Duration ttl = Duration.ofMinutes(Math.max(1, abandonedTtlMinutes));
        int scanned = 0;
        int deletedAbandoned = 0;
        int deletedCompleted = 0;
        int kept = 0;
        try (var stream = Files.list(root)) {
            for (Path entry : stream.toList()) {
                if (!Files.isDirectory(entry) || !entry.getFileName().toString().startsWith("drop-")) {
                    continue;
                }
                scanned++;
                Path realDir;
                try {
                    realDir = entry.toRealPath();
                } catch (IOException ignored) {
                    continue;
                }
                String dirStr = realDir.toString();
                int refRuns = countReferencingRuns(dirStr);
                if (refRuns == 0) {
                    FileTime mtime = Files.getLastModifiedTime(realDir);
                    if (!mtime.toInstant().plus(ttl).isAfter(now)) {
                        cleanupDirectory(realDir);
                        if (!Files.exists(realDir)) {
                            deletedAbandoned++;
                        }
                    } else {
                        kept++;
                    }
                } else if (isReleasableAfterRuns(dirStr)) {
                    cleanupDirectory(realDir);
                    if (!Files.exists(realDir)) {
                        deletedCompleted++;
                    }
                } else {
                    kept++;
                }
            }
        } catch (IOException ex) {
            log.warn("Failed to scan staged-uploads directory: {}", ex.getMessage());
        }
        return new CleanupReport(scanned, deletedAbandoned, deletedCompleted, kept);
    }

    private int countReferencingRuns(String dirPath) {
        String prefix = dirPath.endsWith("/") ? dirPath + "%" : dirPath + "/%";
        String snapshotLike = "%" + dirPath + "%";
        Integer count = jdbc.queryForObject(
                "SELECT count(DISTINCT r.id) FROM pipeline_runs r "
                        + "LEFT JOIN pipeline_tasks t ON t.run_id = r.id "
                        + "WHERE r.input_path_snapshot = ? OR t.file_path LIKE ? "
                        + "OR CAST(r.library_scan_request_snapshot AS TEXT) LIKE ?",
                Integer.class, dirPath, prefix, snapshotLike);
        return count == null ? 0 : count;
    }

    /**
     * 仅当所有引用该暂存目录的运行均已结束，且不存在待执行/待裁决/失败可续跑任务时，才允许回收暂存目录。
     */
    private boolean isReleasableAfterRuns(String dirPath) {
        String prefix = dirPath.endsWith("/") ? dirPath + "%" : dirPath + "/%";
        String snapshotLike = "%" + dirPath + "%";
        Integer activeRuns = jdbc.queryForObject(
                "SELECT count(DISTINCT r.id) FROM pipeline_runs r "
                        + "LEFT JOIN pipeline_tasks t ON t.run_id = r.id "
                        + "WHERE (r.input_path_snapshot = ? OR t.file_path LIKE ? "
                        + "OR CAST(r.library_scan_request_snapshot AS TEXT) LIKE ?) "
                        + "AND r.status IN ('QUEUED','RUNNING','CANCELLING','PENDING_ARBITRATION')",
                Integer.class, dirPath, prefix, snapshotLike);
        if (activeRuns != null && activeRuns > 0) {
            return false;
        }
        Integer resumableTasks = jdbc.queryForObject(
                "SELECT count(*) FROM pipeline_tasks t "
                        + "JOIN pipeline_runs r ON r.id = t.run_id "
                        + "WHERE (r.input_path_snapshot = ? OR t.file_path LIKE ? "
                        + "OR CAST(r.library_scan_request_snapshot AS TEXT) LIKE ?) "
                        + "AND t.status IN ('PENDING','QUEUED','RUNNING','PENDING_ARBITRATION','FAILED')",
                Integer.class, dirPath, prefix, snapshotLike);
        if (resumableTasks != null && resumableTasks > 0) {
            return false;
        }
        Integer failedWithoutTasks = jdbc.queryForObject(
                "SELECT count(*) FROM pipeline_runs r "
                        + "WHERE (r.input_path_snapshot = ? OR CAST(r.library_scan_request_snapshot AS TEXT) LIKE ?) "
                        + "AND r.status = 'FAILED' "
                        + "AND NOT EXISTS (SELECT 1 FROM pipeline_tasks t WHERE t.run_id = r.id)",
                Integer.class, dirPath, snapshotLike);
        return failedWithoutTasks == null || failedWithoutTasks == 0;
    }

    private long copyWithLimits(MultipartFile upload, Path target, long singleLimit, long remainingBatch, long batchLimit)
            throws IOException {
        long copied = 0L;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = upload.getInputStream(); OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                copied += read;
                if (copied > singleLimit) {
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                            "单个文件超过 " + formatSize(singleLimit) + " 限制，请直接从存储目录选择");
                }
                if (copied > remainingBatch) {
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                            "本批文件总大小超过 " + formatSize(batchLimit) + " 限制，请分批拖入或从存储目录选择");
                }
                out.write(buffer, 0, read);
            }
        }
        return copied;
    }

    private Path stagedRoot() {
        return Path.of(contentRoot).toAbsolutePath().normalize().resolve("staged-uploads");
    }

    private Path stagedRootSafe() {
        try {
            Path root = stagedRoot();
            return Files.exists(root) ? root.toRealPath() : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            long mb = bytes / (1024L * 1024L);
            return mb + "MB";
        }
        if (bytes >= 1024L) {
            return (bytes / 1024L) + "KB";
        }
        return bytes + "B";
    }

    private static String sanitizeFileName(String original) {
        if (original == null || original.isBlank()) {
            throw new IllegalArgumentException("缺少有效的文件名");
        }
        String leaf = original.replace('\\', '/');
        int slash = leaf.lastIndexOf('/');
        if (slash >= 0) leaf = leaf.substring(slash + 1);
        leaf = leaf.replaceAll("[\\p{Cntrl}:*?\"<>|]", "_").trim();
        if (leaf.isEmpty() || ".".equals(leaf) || "..".equals(leaf)) {
            throw new IllegalArgumentException("文件名无效");
        }
        return leaf.length() > 180 ? leaf.substring(0, 170) + extensionOf(leaf) : leaf;
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
    }

    private static String deduplicate(String name, Set<String> used) {
        if (used.add(name.toLowerCase(Locale.ROOT))) return name;
        String ext = extensionOf(name);
        String stem = ext.isEmpty() ? name : name.substring(0, name.length() - ext.length());
        for (int i = 2; i < 1000; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (used.add(candidate.toLowerCase(Locale.ROOT))) return candidate;
        }
        throw new IllegalArgumentException("存在过多同名文件：" + name);
    }

    private static void cleanupDirectory(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}
