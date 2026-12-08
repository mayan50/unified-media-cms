package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.pipeline.spi.FileContentCache;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.unifiedmedia.cms.resources.ResourceFileLedger.*;

/** 单实例临时资源与版本化文件缓存。网络加载不持有管理锁；归还/清理统一协调。 */
@Service
public class FilesystemTemporaryFileService implements TemporaryFileService, FileContentCache, FileResourceManagement {
    private final Path configuredRoot;
    private ResourceFileLedger ledger;
    private final Map<Path, Entry> entries = new HashMap<>();
    private final Map<Path, Integer> leases = new HashMap<>();
    private record Fill(Path path, CompletableFuture<Path> completed) {}
    private final Map<String, Fill> fills = new HashMap<>();
    private final Map<Path, Path> borrowedFrom = new HashMap<>();
    private final Set<UUID> restored = new HashSet<>();
    private FileCachePolicy policy;

    public FilesystemTemporaryFileService(String root) { this(root, true, FileCachePolicy.DEFAULT_MAX_BYTES, true); }
    @Autowired
    public FilesystemTemporaryFileService(
            @Value("${cms.resources.temporary-root:${cms.data-root}/resources}") String root,
            @Value("${cms.resources.file-cache.enabled:true}") boolean enabled,
            @Value("${cms.resources.file-cache.max-bytes:1073741824}") long maxBytes,
            @Value("${cms.resources.file-cache.weekly-cleanup-enabled:true}") boolean weekly) {
        if (root == null || root.isBlank()) throw new IllegalArgumentException("Temporary resource root is required");
        configuredRoot = Path.of(root).toAbsolutePath().normalize();
        if (configuredRoot.getParent() == null) throw new IllegalArgumentException("Temporary resource root cannot be filesystem root");
        policy = new FileCachePolicy(enabled, maxBytes, weekly);
    }

    private void initialize() {
        if (ledger != null) return;
        try {
            Files.createDirectories(configuredRoot);
            ResourceFileLedger candidate = new ResourceFileLedger(configuredRoot.toRealPath());
            List<Entry> loaded = candidate.load();
            for (Entry entry : loaded) {
                entries.put(entry.resolve(candidate.root()), entry); restored.add(entry.id());
            }
            ledger = candidate;
        } catch (IOException | RuntimeException e) {
            entries.clear(); restored.clear();
            throw new IllegalStateException("临时资源登记无法读取，请检查资源目录");
        }
    }

    @Override public synchronized Path createWorkspaceFile(UUID taskId, String fileName) {
        if (taskId == null) throw new IllegalArgumentException("Task identity is required");
        validateName(fileName);
        return allocate(Kind.WORKSPACE, taskId, fileName, null, fileName, State.ACTIVE);
    }

    @Override public synchronized Optional<Path> findWorkspaceFile(UUID taskId, String fileName) {
        Objects.requireNonNull(taskId);
        validateName(fileName);
        initialize();
        var latest = entries.entrySet().stream()
                .filter(item -> item.getValue().kind() == Kind.WORKSPACE
                        && taskId.equals(item.getValue().owner()) && fileName.equals(item.getValue().fileName()))
                .max(Comparator.comparingLong(item -> item.getValue().createdAt()));
        if (latest.isEmpty()) return Optional.empty();
        Path path = latest.get().getKey();
        try {
            return safeRegularFile(path) ? Optional.of(path) : Optional.empty();
        } catch (IOException unavailable) {
            return Optional.empty();
        }
    }
    @Override public synchronized Path createStagingFile() { return allocate(Kind.STAGING, null, null, null, "传输副本", State.ACTIVE); }

    private Path allocate(Kind kind, UUID owner, String name, String key, String displayName, State state) {
        initialize();
        UUID id = UUID.randomUUID(); long now = System.currentTimeMillis();
        Entry entry = new Entry(1, id, kind, owner, kind == Kind.WORKSPACE ? name : "resource-" + id + ".tmp",
                key, displayName, state, now, now, 0, null, false);
        Path path = entry.resolve(ledger.root());
        try {
            ledger.checkedDirectory(path.getParent());
            // 先登记再创建，崩溃在创建/写入之间仍可识别准确所有权。
            ledger.save(entry); entries.put(path, entry);
            Files.createFile(path); leases.put(path, 1);
            return path;
        } catch (IOException e) {
            leases.remove(path); deleteOwned(path);
            if (kind == Kind.WORKSPACE) removeEmptyWorkspaceParents(path.getParent());
            throw new IllegalStateException("无法创建临时资源文件");
        }
    }

    @Override public Path acquire(ContentIdentity identity, ContentLoader loader) {
        Objects.requireNonNull(identity); Objects.requireNonNull(loader);
        Fill waiting; Path allocated = null;
        synchronized (this) {
            initialize();
            if (policy.enabled()) {
                for (var item : new ArrayList<>(entries.entrySet())) {
                    Entry entry = item.getValue(); Path path = item.getKey();
                    if (entry.kind() == Kind.CACHE && entry.state() == State.READY && !entry.invalidated()
                            && identity.opaqueKey().equals(entry.cacheKey())) {
                        if (!validContent(path, entry)) {
                            invalidate(path); if (leases.getOrDefault(path, 0) == 0) deleteOwned(path);
                            continue;
                        }
                        Entry used = entry.changed(State.READY, System.currentTimeMillis(), entry.byteSize(), entry.contentHash(), false);
                        persist(path, used); leases.merge(path, 1, Integer::sum);
                        return borrow(path);
                    }
                }
            }
            waiting = fills.get(identity.opaqueKey());
            if (waiting == null) {
                allocated = allocate(Kind.CACHE, null, null, identity.opaqueKey(), identity.displayName(), State.FILLING);
                waiting = new Fill(allocated, new CompletableFuture<>()); fills.put(identity.opaqueKey(), waiting);
            } else {
                // 等待者先预约引用，加载完成后首个消费者归还也不能删掉等待者的底本。
                leases.merge(waiting.path(), 1, Integer::sum);
            }
        }
        if (allocated == null) {
            boolean referenceConsumed = false;
            try {
                Path shared = waiting.completed().get(5, TimeUnit.MINUTES);
                synchronized (this) {
                    Entry entry = entries.get(shared);
                    if (entry == null || !validContent(shared, entry)) throw new IOException("Shared file unavailable");
                    referenceConsumed = true;
                    return borrow(shared);
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                if (!referenceConsumed) synchronized (this) { releaseCacheReference(waiting.path()); }
                // 清理后的迟到请求不再次发起填充，也不恢复已清理缓存。
                if (e.getCause() instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException known) throw known;
                throw new IllegalStateException("文件副本取得失败");
            }
        }
        try {
            loader.writeTo(allocated);
            synchronized (this) {
                Entry entry = entries.get(allocated);
                if (!safeRegularFile(allocated)) throw new IOException("Invalid loaded file");
                persist(allocated, entry.changed(State.READY, System.currentTimeMillis(), Files.size(allocated),
                        hash(allocated), entry.invalidated() || !policy.enabled()));
                Path borrowed = borrow(allocated);
                enforceCapacity();
                waiting.completed().complete(allocated); fills.remove(identity.opaqueKey());
                return borrowed;
            }
        } catch (Exception e) {
            RuntimeException failure = e instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException known
                    ? known : new IllegalStateException("文件副本取得失败");
            synchronized (this) {
                leases.remove(allocated); deleteOwned(allocated);
                fills.remove(identity.opaqueKey()); waiting.completed().completeExceptionally(failure);
            }
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw failure;
        }
    }

    @Override public synchronized boolean isRegistered(Path path) {
        initialize();
        if (path == null) return false;
        return entries.containsKey(path.toAbsolutePath().normalize());
    }

    @Override public synchronized CleanupResult releaseFile(Path path) {
        initialize();
        if (path == null) return new CleanupResult(0, 0, 1);
        Path normalized = path.toAbsolutePath().normalize();
        Entry entry = entries.get(normalized);
        if (entry == null) return new CleanupResult(0, 0, 1);
        Path source = borrowedFrom.get(normalized);
        if (source != null) {
            // 消费者已归还，即使物理删除失败也可进入后续重试；底本引用等删除成功才释放。
            leases.remove(normalized);
            CleanupResult result = deleteOwned(normalized);
            if (result.complete()) {
                borrowedFrom.remove(normalized);
                CleanupResult cached = releaseCacheReference(source);
                return new CleanupResult(result.deleted() + cached.deleted(), result.failed() + cached.failed(),
                        result.ignored() + cached.ignored());
            }
            return result;
        }
        if (entry.kind() == Kind.CACHE) return releaseCacheReference(normalized);
        leases.remove(normalized);
        return deleteOwned(normalized);
    }

    private CleanupResult releaseCacheReference(Path path) {
        Entry entry = entries.get(path);
        if (entry == null) return new CleanupResult(0, 0, 1);
        int current = leases.getOrDefault(path, 0);
        if (current > 1) {
            leases.put(path, current - 1); return new CleanupResult(0, 0, 1);
        }
        leases.remove(path);
        if (entry.state() == State.READY && !entry.invalidated() && policy.enabled())
            return enforceCapacity();
        return deleteOwned(path);
    }

    /** 每位消费者独占副本，使 Path 归还幂等，不靠调用方避免重复 close 来保护别人。 */
    private Path borrow(Path source) {
        Path borrowed = null;
        try {
            borrowed = createStagingFile();
            Files.copy(source, borrowed, StandardCopyOption.REPLACE_EXISTING);
            borrowedFrom.put(borrowed, source);
            return borrowed;
        } catch (IOException | RuntimeException e) {
            if (borrowed != null) deleteOwned(borrowed);
            releaseCacheReference(source);
            throw new IllegalStateException("文件副本取得失败");
        }
    }

    @Override public synchronized CleanupResult releaseWorkspace(UUID taskId) {
        initialize();
        if (taskId == null) return new CleanupResult(0, 0, 1);
        int deleted = 0, failed = 0, ignored = 0;
        for (Path path : entries.entrySet().stream().filter(e -> taskId.equals(e.getValue().owner()))
                .map(Map.Entry::getKey).toList()) {
            CleanupResult result = releaseFile(path);
            deleted += result.deleted(); failed += result.failed(); ignored += result.ignored();
        }
        return new CleanupResult(deleted, failed, ignored);
    }

    /** 只回收本进程加载的旧登记；失败/待裁决或无法确认状态的工作空间留待恢复。 */
    public synchronized CleanupResult recover(Predicate<UUID> workspaceMayRelease) {
        initialize(); int deleted = 0, failed = 0, ignored = 0;
        for (var item : new ArrayList<>(entries.entrySet())) {
            Entry entry = item.getValue();
            if (!restored.contains(entry.id())) continue;
            Path path = item.getKey();
            if (leases.getOrDefault(path, 0) > 0) { ignored++; continue; }
            if (entry.kind() == Kind.WORKSPACE && !mayReleaseWorkspace(workspaceMayRelease, entry.owner())) { ignored++; continue; }
            if (entry.kind() == Kind.CACHE && entry.state() == State.READY && !entry.invalidated() && policy.enabled()
                    && validContent(path, entry)) { ignored++; continue; }
            CleanupResult result = deleteOwned(path);
            deleted += result.deleted(); failed += result.failed(); ignored += result.ignored();
        }
        restored.clear();
        CleanupResult capacity = enforceCapacity();
        return new CleanupResult(deleted + capacity.deleted(), failed + capacity.failed(), ignored + capacity.ignored());
    }

    /** 单条/批量/全部共用入口。加载中项标记作废，迟到加载不能重新留为缓存。 */
    public synchronized CleanupResult clearCache(Set<UUID> selected) {
        initialize(); int deleted = 0, failed = 0, skipped = 0;
        for (var item : new ArrayList<>(entries.entrySet())) {
            Entry entry = item.getValue(); Path path = item.getKey();
            if (entry.kind() != Kind.CACHE || (selected != null && !selected.contains(entry.id()))) continue;
            invalidate(path);
            if (leases.getOrDefault(path, 0) > 0) { skipped++; continue; }
            CleanupResult result = deleteOwned(path);
            deleted += result.deleted(); failed += result.failed(); skipped += result.ignored();
        }
        return new CleanupResult(deleted, failed, skipped);
    }
    /** 重试已归还但删除失败的副本；工作空间还需重新确认 Task 不再依赖。 */
    public synchronized CleanupResult retryCleanup(Predicate<UUID> workspaceMayRelease) {
        initialize(); int deleted = 0, failed = 0, skipped = 0;
        for (var item : new ArrayList<>(entries.entrySet())) {
            Entry entry = item.getValue();
            if (entry.kind() == Kind.CACHE || leases.getOrDefault(item.getKey(), 0) > 0) continue;
            if (entry.kind() == Kind.WORKSPACE && !mayReleaseWorkspace(workspaceMayRelease, entry.owner())) { skipped++; continue; }
            CleanupResult result = releaseFile(item.getKey());
            deleted += result.deleted(); failed += result.failed(); skipped += result.ignored();
        }
        return new CleanupResult(deleted, failed, skipped);
    }
    public synchronized FileCachePolicy policy() { return policy; }
    @Override public synchronized boolean isEnabled() { return policy.enabled(); }
    public synchronized CleanupResult configure(FileCachePolicy policy) {
        this.policy = Objects.requireNonNull(policy);
        return policy.enabled() ? enforceCapacity() : clearCache(null);
    }

    /** 安全管理摘要不暴露物理路径、来源版本键、URL 或正文。 */
    public synchronized List<CacheRecord> cacheRecords() {
        initialize();
        return entries.entrySet().stream().filter(e -> e.getValue().kind() == Kind.CACHE)
                .map(e -> new CacheRecord(e.getValue().id(), e.getValue().displayName(), e.getValue().byteSize(), e.getValue().lastUsedAt(),
                        leases.getOrDefault(e.getKey(), 0) > 0, e.getValue().invalidated()))
                .sorted(Comparator.comparing(CacheRecord::lastUsedAt).thenComparing(CacheRecord::id)).toList();
    }
    private CleanupResult enforceCapacity() {
        initialize();
        long used = entries.values().stream().filter(e -> e.kind() == Kind.CACHE).mapToLong(Entry::byteSize).sum();
        int deleted = 0, failed = 0;
        var candidates = entries.entrySet().stream().filter(e -> e.getValue().kind() == Kind.CACHE
                        && leases.getOrDefault(e.getKey(), 0) == 0)
                .sorted(Comparator.<Map.Entry<Path, Entry>>comparingLong(e -> e.getValue().lastUsedAt())
                        .thenComparing(e -> e.getValue().id())).toList();
        for (var item : candidates) {
            if (used <= policy.maxBytes() && !item.getValue().invalidated()) continue;
            CleanupResult result = deleteOwned(item.getKey());
            deleted += result.deleted(); failed += result.failed();
            if (result.complete()) used -= item.getValue().byteSize();
        }
        return new CleanupResult(deleted, failed, 0);
    }
    private void invalidate(Path path) {
        Entry entry = entries.get(path);
        persist(path, entry.changed(entry.state(), entry.lastUsedAt(), entry.byteSize(), entry.contentHash(), true));
    }
    private static boolean mayReleaseWorkspace(Predicate<UUID> predicate, UUID owner) {
        try { return predicate.test(owner); }
        catch (RuntimeException e) { return false; }
    }
    private void persist(Path path, Entry entry) {
        try { ledger.save(entry); entries.put(path, entry); }
        catch (IOException e) { throw new IllegalStateException("临时资源登记保存失败"); }
    }
    private boolean safeRegularFile(Path path) throws IOException {
        return path.getParent().toRealPath().startsWith(ledger.root()) && !Files.isSymbolicLink(path)
                && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }
    private boolean validContent(Path path, Entry entry) {
        try { return safeRegularFile(path) && Files.size(path) == entry.byteSize() && hash(path).equals(entry.contentHash()); }
        catch (IOException e) { return false; }
    }
    private static String hash(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192]; int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("Required digest unavailable"); }
    }
    private CleanupResult deleteOwned(Path path) {
        Entry entry = entries.get(path);
        if (entry == null) return new CleanupResult(0, 0, 1);
        try {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                ledger.remove(entry); entries.remove(path); leases.remove(path); restored.remove(entry.id());
                return new CleanupResult(0, 0, 1);
            }
            if (!safeRegularFile(path)) return new CleanupResult(0, 1, 0);
            boolean deleted = Files.deleteIfExists(path);
            ledger.remove(entry); entries.remove(path); leases.remove(path); restored.remove(entry.id());
            if (entry.kind() == Kind.WORKSPACE) removeEmptyWorkspaceParents(path.getParent());
            return new CleanupResult(deleted ? 1 : 0, 0, deleted ? 0 : 1);
        } catch (IOException e) { return new CleanupResult(0, 1, 0); }
    }
    private void removeEmptyWorkspaceParents(Path attempt) {
        try {
            // 创建失败时祖先可能是恶意符号链接；空目录清理也不能越出管理根目录。
            if (ledger == null || Files.isSymbolicLink(attempt) || !Files.exists(attempt, LinkOption.NOFOLLOW_LINKS)
                    || !attempt.toRealPath().startsWith(ledger.root())
                    || !attempt.getParent().toRealPath().startsWith(ledger.root())) return;
            Files.deleteIfExists(attempt);
            try { Files.deleteIfExists(attempt.getParent()); } catch (IOException ignored) { /* 其他轮次仍在用 */ }
        } catch (IOException ignored) { /* 非空或边界不可靠时保留 */ }
    }
}
