package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.ListingSample;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.util.*;

/**
 * 预览只采样：凑够 {@link #SAMPLE_FILES} 份即停，目录规模"能免费拿到就报准数，拿不到就报下限"，绝不为凑数追加请求。
 * 确认整理时改走 {@link #enumerate} 现场全量枚举——采样预览不代表任务的真实输入清单。
 */
@Service
public class OrganizerInputPreviewService {
    /** 采样上限：预览最多列出这么多份；超过就显示前 N 份＋"还有更多"。 */
    private static final int SAMPLE_FILES = 50;
    /** 采样遍历的兜底规模：全是不支持格式时靠这个预算停住，超了如实标记 truncated，绝不报错。 */
    private static final int MAX_VISITED_ENTRIES = 10_000;
    /** 跳过原因明细最多保留这么多行，其余以一行汇总代替，避免响应被巨量跳过项撑爆。 */
    private static final int MAX_SKIPPED_ROWS = 200;
    private static final int MAX_PREVIEWS = 128;
    private static final Duration TTL = Duration.ofMinutes(30);
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final BuiltInProductCatalog catalog;
    private final Clock clock;
    private final Map<UUID, Snapshot> snapshots = new LinkedHashMap<>();

    @Autowired
    public OrganizerInputPreviewService(StorageNodeRepository nodes, StorageAdapterRegistry adapters, BuiltInProductCatalog catalog) {
        this(nodes, adapters, catalog, Clock.systemUTC());
    }

    OrganizerInputPreviewService(StorageNodeRepository nodes, StorageAdapterRegistry adapters, BuiltInProductCatalog catalog, Clock clock) {
        this.nodes = nodes;
        this.adapters = adapters;
        this.catalog = catalog;
        this.clock = clock;
    }

    public record Request(ProductJobRequest.StoragePath input, boolean recursive) {}
    public record File(String path, String name, Long size, String format) {}
    public record Skipped(String path, String reason, String name) {
        public Skipped(String path, String reason) { this(path, reason, null); }
    }
    /**
     * 采样预览。{@code truncated=true} 表示范围内还有未列出的内容；
     * 根目录规模按"免费才报"原则给出准数（exactCount）或下限（atLeast），两者皆空即无法免费得知。
     * skippedCount 是范围内真实跳过项总数（明细行另有 200 行展示上限），计数行用它，不用明细行数。
     */
    public record Preview(UUID id, ProductJobRequest.StoragePath input, boolean recursive, int directoryCount,
                          int fileCount, int skippedCount, List<File> files, List<Skipped> skipped, boolean truncated,
                          Long rootExactCount, Long rootAtLeast, Instant expiresAt) {}
    private record Snapshot(Preview preview, List<Map<String,Object>> files) {}

    public Preview preview(Request request) {
        if (request == null || request.input() == null || request.input().storageNodeId() == null)
            throw new IllegalArgumentException("请选择要预览的目录");
        var node = nodes.findById(request.input().storageNodeId()).orElseThrow(() -> new IllegalArgumentException("输入存储不存在"));
        if (Boolean.TRUE.equals(node.getIsMaintaining())) throw new IllegalArgumentException("输入存储正在维护");
        String root = canonical(node, request.input().path());
        var result = traverse(node, root, request.recursive(), SAMPLE_FILES, false);

        var preview = new Preview(UUID.randomUUID(), new ProductJobRequest.StoragePath(node.getId(), root), request.recursive(),
                result.directories(), result.files().size(), result.skippedCount(),
                result.files().stream().map(f -> new File(f.getRemotePath(), f.getFileName(), f.getSize(), f.getFormat().name())).toList(),
                List.copyOf(result.skipped()), result.truncated(), result.rootExactCount(), result.rootAtLeast(),
                clock.instant().plus(TTL));
        synchronized (snapshots) {
            snapshots.values().removeIf(s -> !s.preview().expiresAt().isAfter(clock.instant()));
            if (snapshots.size() >= MAX_PREVIEWS) throw new IllegalArgumentException("预览数量已达上限，请稍后重试");
            snapshots.put(preview.id(), new Snapshot(preview, SelectedOrganizerInputs.freeze(result.files())));
        }
        return preview;
    }

    /** 确认整理时的现场全量枚举：与预览同一套路径规整/格式口径，但不采样——这是任务的真实输入清单。目录读不动就如实失败。 */
    public List<VfsFile> enumerate(ProductJobRequest.StoragePath input) {
        if (input == null || input.storageNodeId() == null) throw new IllegalArgumentException("请选择要处理的输入位置");
        var node = nodes.findById(input.storageNodeId()).orElseThrow(() -> new IllegalArgumentException("输入存储不存在"));
        if (Boolean.TRUE.equals(node.getIsMaintaining())) throw new IllegalArgumentException("输入存储正在维护");
        var result = traverse(node, canonical(node, input.path()), true, null, true);
        if (result.files().isEmpty()) throw new IllegalArgumentException("预览范围内没有可处理的文件");
        return result.files();
    }

    public List<VfsFile> resolve(UUID id, StorageNode node, String root) {
        Snapshot snapshot;
        synchronized (snapshots) { snapshot = snapshots.get(id); }
        if (snapshot == null || !snapshot.preview().expiresAt().isAfter(clock.instant()))
            throw new IllegalArgumentException("目录预览已过期，请重新预览并确认");
        var input = snapshot.preview().input();
        if (!input.storageNodeId().equals(node.getId()) || !input.path().equals(canonical(node, root)))
            throw new IllegalArgumentException("输入位置与目录预览不一致，请重新预览");
        if (snapshot.files().isEmpty()) throw new IllegalArgumentException("预览范围内没有可处理的文件");
        return SelectedOrganizerInputs.restore(node, snapshot.files());
    }

    private record Traversal(List<VfsFile> files, List<Skipped> skipped, int directories, int skippedCount,
                             boolean truncated, Long rootExactCount, Long rootAtLeast) {}

    /** sampleFiles 为 null 表示全量枚举（不截断、目录读不动即抛出）；否则采样凑够即停。 */
    private Traversal traverse(StorageNode node, String root, boolean recursive, Integer sampleFiles, boolean failFast) {
        var adapter = adapters.getAdapter(node.getProviderType());
        boolean local = "LOCAL".equals(node.getProviderType());
        var pending = new ArrayDeque<String>();
        pending.add(root);
        var directoryNames = new HashMap<String,String>();
        var seen = new HashSet<String>();
        seen.add(root);
        var files = new ArrayList<VfsFile>();
        var skipped = new ArrayList<Skipped>();
        // skippedTotal[0] 记真实跳过总数；明细行有 200 行展示上限，但计数必须报真数，不报"展示行数"。
        var skippedTotal = new int[1];
        int directories = 0, visited = 0;
        boolean truncated = false;
        Long rootExact = null, rootAtLeast = null;
        var formats = catalog.inputFormats();
        while (!pending.isEmpty()) {
            String directory = pending.removeFirst();
            boolean rootLevel = directories == 0;
            directories++;
            long budget = sampleFiles == null ? -1 : Math.max(1, sampleFiles - files.size());
            ListingSample sample;
            try {
                sample = local ? localEntries(node, directory, skipped, budget)
                        : adapter.listFiles(node, directory, budget);
            } catch (RuntimeException failure) {
                if (failFast) throw new IllegalArgumentException("目录无法读取，请检查权限或存储连接", failure);
                addSkipped(skipped, skippedTotal, new Skipped(directory, "目录无法读取，请检查权限或存储连接", directoryNames.get(directory)));
                continue;
            }
            if (rootLevel) { rootExact = sample.exactCount(); rootAtLeast = sample.atLeast(); }
            if (sample.truncated()) truncated = true;
            visited += sample.entries().size();
            for (var child : sample.entries()) {
                String path;
                try { path = canonical(node, child.getRemotePath()); }
                catch (RuntimeException failure) { addSkipped(skipped, skippedTotal, new Skipped(child.getRemotePath(), "路径无法读取或不合法", child.getFileName())); continue; }
                if (local && !StoragePaths.local(path).startsWith(StoragePaths.local(root))) {
                    addSkipped(skipped, skippedTotal, new Skipped(path, "路径超出所选目录", child.getFileName())); continue;
                }
                if (!seen.add(path)) { addSkipped(skipped, skippedTotal, new Skipped(path, "重复路径或目录循环", child.getFileName())); continue; }
                if (!child.isDirectory() && (child.getFormat() == null || child.getFormat() == MediaFormat.UNKNOWN)) {
                    MediaFormat format = MediaFormat.fromMimeType(child.getMimeType());
                    child.setFormat(format == MediaFormat.UNKNOWN ? MediaFormat.fromExtension(child.getFileName()) : format);
                }
                if (child.isDirectory()) {
                    if (recursive) {
                        pending.addLast(path);
                        directoryNames.put(path, child.getFileName());
                    }
                    else addSkipped(skipped, skippedTotal, new Skipped(path, "未启用递归，未包含子目录", child.getFileName()));
                } else if (!formats.contains(child.getFormat())) addSkipped(skipped, skippedTotal, new Skipped(path, "当前不支持的文件格式", child.getFileName()));
                else { child.setRemotePath(path); files.add(child); }
            }
            if (sampleFiles != null) {
                // 只有确实还有没走完的内容（本目录截断或仍有待访问子目录）才如实标记"还有更多"；刚好 50 份走完不算截断。
                if (files.size() >= sampleFiles) { truncated |= sample.truncated() || !pending.isEmpty(); break; }
                if (visited >= MAX_VISITED_ENTRIES) { truncated |= sample.truncated() || !pending.isEmpty(); break; }
            }
        }
        return new Traversal(List.copyOf(files), List.copyOf(skipped), directories, skippedTotal[0], truncated, rootExact, rootAtLeast);
    }

    private void addSkipped(List<Skipped> skipped, int[] total, Skipped row) {
        total[0]++;
        if (skipped.size() >= MAX_SKIPPED_ROWS) {
            if (skipped.size() == MAX_SKIPPED_ROWS) skipped.add(new Skipped("", "其余未列出的跳过项已省略", null));
            return;
        }
        skipped.add(row);
    }

    private String canonical(StorageNode node, String path) {
        String address = StoragePaths.directory(node, path);
        if (!"LOCAL".equals(node.getProviderType())) return adapters.getAdapter(node.getProviderType()).canonicalPath(node, address);
        try { return StoragePaths.local(address).toRealPath().toString(); }
        catch (IOException failure) { throw new IllegalArgumentException("本地路径不存在或不可读取", failure); }
    }

    /**
     * 本地目录列举：同一次 readdir 顺带拿到准确总数（免费），采样只截断构建的条目数，不追加任何遍历。
     */
    private ListingSample localEntries(StorageNode node, String directory, List<Skipped> skipped, long budget) {
        var result = new ArrayList<VfsFile>();
        long total = 0;
        boolean truncated = false;
        try (var children = Files.newDirectoryStream(StoragePaths.local(directory))) {
            for (Path path : children) {
                total++;
                if (budget >= 0 && total > budget) { truncated = true; continue; } // 只计数不构建，拿到准确总数
                try {
                    if (Files.isSymbolicLink(path)) { skipped.add(new Skipped(path.toString(), "符号链接不纳入目录整理", path.getFileName().toString())); continue; }
                    var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!Files.isReadable(path)) { skipped.add(new Skipped(path.toString(), "文件或目录不可读取", path.getFileName().toString())); continue; }
                    if (!attrs.isDirectory() && !attrs.isRegularFile()) { skipped.add(new Skipped(path.toString(), "不是普通文件或目录", path.getFileName().toString())); continue; }
                    result.add(VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(path.toString())
                            .fileName(path.getFileName().toString()).isDirectory(attrs.isDirectory()).size(attrs.size())
                            .lastModifiedTime(attrs.lastModifiedTime().toMillis()).format(MediaFormat.fromExtension(path.getFileName().toString())).build());
                } catch (IOException failure) { skipped.add(new Skipped(path.toString(), "文件信息无法读取", path.getFileName().toString())); }
            }
        } catch (IOException failure) { throw new IllegalArgumentException("目录无法读取", failure); }
        return new ListingSample(List.copyOf(result), total, null, truncated);
    }
}
