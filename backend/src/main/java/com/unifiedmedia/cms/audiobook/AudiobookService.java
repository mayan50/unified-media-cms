package com.unifiedmedia.cms.audiobook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetCreator;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.CollectionEntry;
import com.unifiedmedia.cms.entity.CollectionFile;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.spi.MediaProbe;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.AssetCreatorRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CollectionEntryRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** One local input set represents one recording. Collection links are its ordered listening tracks. */
@Service
@RequiredArgsConstructor
public class AudiobookService {
    private static final int MAX_TRACKS = 1000;
    private static final Set<String> AUDIO_TYPES = Set.of("AUDIO", "AUDIOBOOK");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");

    private final MediaProbe probe;
    private final StorageNodeRepository nodes;
    private final MediaLibraryRepository libraries;
    private final MediaLibraryDirectoryRepository directories;
    private final AssetRepository assets;
    private final AssetFileRepository files;
    private final AssetCreatorRepository creators;
    private final CollectionGroupRepository groups;
    private final CollectionFileRepository links;
    private final CollectionEntryRepository entries;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PublicationTargetLock targetLock;
    private final CollectionMetadataService collectionMetadata;
    private final ObjectMapper mapper;

    public enum CollectionMode { ORDERED, INDEPENDENT }

    public record Selection(UUID sourceNodeId, List<String> paths, boolean directory, CollectionMode collectionMode) {}
    public record ImportRequest(UUID sourceNodeId, List<String> paths, boolean directory, UUID targetLibraryId,
                                String title, String author, String narrator, String description,
                                String source, String externalId, String sourceUrl, LocalDate publishedDate,
                                CollectionMode collectionMode) {}
    public record SourceFile(String path, long bytes, long modifiedMillis) {}
    public record Plan(UUID sourceNodeId, UUID targetLibraryId, UUID targetDirectoryId, UUID targetNodeId,
                       String targetRoot, List<SourceFile> files, String title, String author,
                       String narrator, String description, String source, String externalId, String sourceUrl,
                       LocalDate publishedDate, CollectionMode collectionMode) {}
    public record Preview(String title, String author, String narrator, List<PreviewTrack> tracks) {}
    public record PreviewTrack(String sourcePath, String name, Long durationMillis, List<MediaProbe.Chapter> chapters,
                               MediaProbe.Metadata metadata) {}
    public record Track(UUID fileId, String name, Long durationMillis, String url, List<MediaProbe.Chapter> chapters,
                        MediaProbe.Metadata metadata) {}
    public record Progress(UUID fileId, long positionMillis) {}
    public record Detail(String title, String author, String narrator, CollectionMode collectionMode,
                         List<Track> tracks, Progress progress) {}
    private record Scanned(Path path, MediaProbe.Result audio) {}
    private record Published(Path path, Scanned track, String hash, long bytes) {}

    public Preview preview(Selection selection) {
        var paths = select(selection);
        var scans = inspect(paths, selection.collectionMode());
        String album = commonTag(scans.stream().map(file -> file.audio().metadata().album()).toList());
        var first = scans.get(0);
        Path directory = selection.directory() ? StoragePaths.local(selection.paths().get(0)) : first.path().getParent();
        String proposed = scans.size() == 1 && first.audio().title() != null ? first.audio().title()
                : Objects.toString(directory.getFileName(), name(first));
        String title = selection.collectionMode() == CollectionMode.INDEPENDENT ? proposed
                : Objects.requireNonNullElse(album, proposed);
        var tracks = scans.stream().map(file -> new PreviewTrack(file.path().toString(), name(file),
                file.audio().durationMillis(), file.audio().chapters(), file.audio().metadata())).toList();
        return new Preview(title, commonTag(scans.stream().map(file -> file.audio().metadata().author()).toList()),
                commonTag(scans.stream().map(file -> file.audio().metadata().narrator()).toList()), tracks);
    }

    public Plan freeze(ImportRequest request) {
        var paths = select(new Selection(request.sourceNodeId(), request.paths(), request.directory(), request.collectionMode()));
        var root = contentDirectory(request.targetLibraryId());
        String title = optionalText(request.title(), 255, "书名");
        if (title == null) throw new IllegalArgumentException("请填写有声书书名");
        var source = optionalText(request.source(), 50, "来源");
        var id = optionalText(request.externalId(), 100, "来源编号");
        if ((source == null) != (id == null) || (source != null && (!"apple-books".equals(source) || !id.matches("[0-9]+"))))
            throw new IllegalArgumentException("在线来源或编号不合法");
        String url = source == null ? null : AudiobookMetadataSources.storeUrl(request.sourceUrl());
        return new Plan(request.sourceNodeId(), request.targetLibraryId(), root.getId(), root.getStorageNodeId(),
                root.getRootPath(), paths.stream().map(AudiobookService::snapshot).toList(), title,
                optionalText(request.author(), 100, "作者"), optionalText(request.narrator(), 250, "演播者"),
                optionalText(request.description(), 4000, "简介"), source, id, url,
                source == null ? null : request.publishedDate(), request.collectionMode());
    }

    public Map<String, Object> execute(Plan plan, Runnable checkpoint) {
        localNode(plan.sourceNodeId(), false);
        var root = contentDirectory(plan.targetLibraryId());
        if (!root.getId().equals(plan.targetDirectoryId()) || !root.getStorageNodeId().equals(plan.targetNodeId())
                || !root.getRootPath().equals(plan.targetRoot())) throw new IllegalStateException("目标库目录已变化，请重新提交整理");
        var target = localNode(plan.targetNodeId(), true);
        var paths = plan.files().stream().map(file -> {
            Path path = StoragePaths.local(file.path());
            if (!file.equals(snapshot(path))) throw new IllegalStateException("源音频已变化，请重新预览后提交整理");
            return path;
        }).toList();
        checkpoint.run();
        var scanned = inspect(paths, plan.collectionMode());
        var hashes = scanned.stream().map(file -> {
            checkpoint.run();
            return DigestUtil.computeContentHash(file.path());
        }).toList();
        if (hashes.stream().anyMatch(Objects::isNull)) throw new IllegalStateException("无法核验源音频");
        String contentIdentity = String.join("\n", hashes);
        if (plan.collectionMode() == CollectionMode.INDEPENDENT) contentIdentity = "INDEPENDENT\n" + contentIdentity;
        String key = "audio-" + DigestUtil.computeBytesHash(contentIdentity.getBytes(StandardCharsets.UTF_8));
        String safeTitle = plan.title().replaceAll("[\\\\/:*?\"<>|]", "_").strip();
        safeTitle = safeTitle.codePoints().limit(45).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        Path folder = StoragePaths.local(plan.targetRoot()).resolve(safeTitle + " [" + key.substring(6, 18) + "]");
        var registered = new AtomicReference<CollectionGroup>();
        targetLock.run(target, folder.resolveSibling("." + key).toString(), () -> registered.set(groups.findByLibraryIdAndGroupKey(plan.targetLibraryId(), key)
                .orElseGet(() -> {
                    var published = publish(folder, scanned, hashes, checkpoint);
                    checkpoint.run();
                    return transactions.execute(status -> register(plan, key, published));
                })));
        var group = registered.get();
        var result = new LinkedHashMap<String, Object>();
        result.put("assetId", group.getAssetId());
        result.put("groupId", group.getId());
        result.put("trackCount", scanned.size());
        if (!"SYNCED".equals(group.getSyncState())) result.putAll(collectionMetadata.syncManifest(group.getId()));
        return result;
    }

    private CollectionGroup register(Plan plan, String key, List<Published> tracks) {
        var asset = assets.save(Asset.builder().title(plan.title()).mediaType("AUDIO").summary(plan.description())
                .publishYear(plan.publishedDate() == null ? null : plan.publishedDate().getYear()).build());
        if (plan.author() != null) {
            jdbc.update("INSERT INTO creators(id,name) VALUES (gen_random_uuid(),?) ON CONFLICT (name) DO NOTHING", plan.author());
            UUID creator = jdbc.queryForObject("SELECT id FROM creators WHERE name=?", UUID.class, plan.author());
            creators.save(AssetCreator.builder().assetId(asset.getId()).creatorId(creator).role(CreatorRole.AUTHOR).build());
        }
        var adopted = new LinkedHashMap<String, Object>();
        adopted.put("title", plan.title());
        if (plan.author() != null) {
            adopted.put("author", plan.author());
            adopted.put("authors", List.of(plan.author()));
        }
        if (plan.narrator() != null) adopted.put("narrator", plan.narrator());
        if (plan.description() != null) adopted.put("summary", plan.description());
        if (plan.publishedDate() != null) adopted.put("publishedDate", plan.publishedDate().toString());
        if (plan.source() != null) {
            adopted.put("source", plan.source());
            adopted.put("externalId", plan.externalId());
            if (plan.sourceUrl() != null) adopted.put("sourceUrl", plan.sourceUrl());
        }
        if (tracks.stream().allMatch(file -> file.track().audio().durationMillis() != null))
            adopted.put("durationMillis", tracks.stream().mapToLong(file -> file.track().audio().durationMillis()).sum());
        var mode = Objects.requireNonNullElse(plan.collectionMode(), CollectionMode.ORDERED);
        String organization = tracks.size() == 1 ? "SINGLE" : mode == CollectionMode.INDEPENDENT ? "PARTS" : "CHAPTERS";
        var group = groups.save(CollectionGroup.builder().libraryId(plan.targetLibraryId()).assetId(asset.getId())
                .title(plan.title()).workKey(key).groupKey(key).organizationMode(organization)
                .sourceSnapshot(Map.of("mediaType", "AUDIO", "origin", "audiobook-import"))
                .versionTraits(Map.of("audiobook", true, "collectionMode", mode.name()))
                .adoptedMetadata(adopted).syncState("PENDING_SYNC").build());
        for (int i = 0; i < tracks.size(); i++) {
            var track = tracks.get(i);
            var audio = track.track().audio();
            var detail = new LinkedHashMap<String, Object>();
            detail.put("trackTitle", name(track.track()));
            if (audio.durationMillis() != null) detail.put("durationMillis", audio.durationMillis());
            detail.put("chapters", audio.chapters());
            var traits = new LinkedHashMap<>(detail);
            traits.put("metadata", audio.metadata());
            detail.put("assetRole", "ORIGINAL_SOURCE");
            detail.put("audiobook", true);
            MediaFormat format = format(track.path());
            var file = files.save(AssetFile.builder().assetId(asset.getId()).storageNodeId(plan.targetNodeId())
                    .remotePath(track.path().toString()).fileName(track.path().getFileName().toString()).fileSize(track.bytes())
                    .contentHash(track.hash()).mimeType(format == MediaFormat.M4B ? "audio/mp4" : "audio/mpeg")
                    .mediaFormat(format.name()).mediaCategory("AUDIO").mediaDetails(detail)
                    .publicationPurpose("ORIGINAL_SOURCE").resourceRoot(plan.targetRoot()).build());
            var entry = entries.save(CollectionEntry.builder().groupId(group.getId()).sourceKey("track-" + (i + 1))
                    .displayName(name(track.track())).position(i).traits(traits).publicationMetadata(Map.of()).build());
            links.save(CollectionFile.builder().groupId(group.getId()).entryId(entry.getId()).assetFileId(file.getId())
                    .fileRole("FORMAL_MEDIA").position(i).contentSha256(track.hash()).build());
        }
        return group;
    }

    private static List<Published> publish(Path folder, List<Scanned> tracks, List<String> hashes, Runnable checkpoint) {
        try {
            Files.createDirectories(folder);
            if (Files.isSymbolicLink(folder)) throw new IllegalStateException("有声书目标目录不能是符号链接");
            var published = new ArrayList<Published>();
            for (int i = 0; i < tracks.size(); i++) {
                checkpoint.run();
                var track = tracks.get(i);
                String ext = format(track.path()).name().toLowerCase(Locale.ROOT);
                Path target = folder.resolve("%04d.%s".formatted(i + 1, ext));
                String hash = hashes.get(i);
                if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    Path temp = Files.createTempFile(folder, ".audio-", ".tmp");
                    try {
                        Files.copy(track.path(), temp, StandardCopyOption.REPLACE_EXISTING);
                        if (!hash.equals(DigestUtil.computeContentHash(temp))) throw new IllegalStateException("复制时源音频发生变化");
                        Files.move(temp, target);
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                } else if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) ||
                        !hash.equals(DigestUtil.computeContentHash(target))) {
                    throw new IllegalStateException("目标已有不同音频，已保留现有文件");
                }
                published.add(new Published(target, track, hash, Files.size(target)));
            }
            return published;
        } catch (IOException failure) {
            throw new IllegalStateException("音频复制未完成，请检查目标目录与磁盘空间");
        }
    }

    @Transactional(readOnly = true)
    public Detail detail(UUID assetId) {
        var asset = assets.findById(assetId).filter(item -> AUDIO_TYPES.contains(item.getMediaType()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "有声书不存在"));
        var group = groups.findByAssetId(assetId).stream()
                .filter(item -> Boolean.TRUE.equals(item.getVersionTraits().get("audiobook"))).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "有声书目录不存在"));
        var byId = files.findByAssetId(assetId).stream().filter(file -> "VALID".equals(file.getPublicationState()))
                .collect(Collectors.toMap(AssetFile::getId, file -> file));
        var entryById = entries.findByGroupIdOrderByPositionAsc(group.getId()).stream()
                .collect(Collectors.toMap(CollectionEntry::getId, entry -> entry));
        var tracks = links.findByGroupIdOrderByPositionAsc(group.getId()).stream()
                .filter(link -> byId.containsKey(link.getAssetFileId())).map(link -> {
                    var file = byId.get(link.getAssetFileId());
                    var entry = entryById.get(link.getEntryId());
                    var metadata = entry == null ? null
                            : mapper.convertValue(entry.getTraits().get("metadata"), MediaProbe.Metadata.class);
                    var details = file.getMediaDetails();
                    var rawChapters = details.getOrDefault("chapters", List.of());
                    var chapters = mapper.convertValue(rawChapters, new com.fasterxml.jackson.core.type.TypeReference<List<MediaProbe.Chapter>>() {});
                    String url = "/api/assets/" + assetId + "/reader-source/" + file.getId() + "/" +
                            UriUtils.encodePathSegment(file.getFileName(), StandardCharsets.UTF_8);
                    return new Track(file.getId(), Objects.toString(details.get("trackTitle"), file.getFileName()),
                            details.get("durationMillis") instanceof Number duration ? duration.longValue() : null, url, chapters, metadata);
                }).toList();
        var progress = jdbc.query("SELECT file_id,position_ms FROM audiobook_listening_progress WHERE asset_id=?",
                (rs, row) -> new Progress(rs.getObject("file_id", UUID.class), rs.getLong("position_ms")), assetId)
                .stream().filter(position -> tracks.stream().anyMatch(track -> track.fileId().equals(position.fileId()))).findFirst().orElse(null);
        var metadata = group.getAdoptedMetadata();
        var mode = CollectionMode.INDEPENDENT.name().equals(group.getVersionTraits().get("collectionMode"))
                ? CollectionMode.INDEPENDENT : CollectionMode.ORDERED;
        return new Detail(asset.getTitle(), (String) metadata.get("author"), (String) metadata.get("narrator"),
                mode, tracks, progress);
    }

    @Transactional
    public void saveProgress(UUID assetId, Progress progress) {
        var file = files.findById(progress.fileId()).filter(item -> assetId.equals(item.getAssetId())
                && "VALID".equals(item.getPublicationState()) && Boolean.TRUE.equals(item.getMediaDetails().get("audiobook")))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "音轨不存在或不属于此有声书"));
        if (progress.positionMillis() < 0) throw new IllegalArgumentException("播放进度不能为负数");
        long millis = file.getMediaDetails().get("durationMillis") instanceof Number duration
                ? Math.min(progress.positionMillis(), duration.longValue()) : progress.positionMillis();
        jdbc.update("""
                INSERT INTO audiobook_listening_progress(asset_id,file_id,position_ms) VALUES (?,?,?)
                ON CONFLICT (asset_id) DO UPDATE SET file_id=EXCLUDED.file_id, position_ms=EXCLUDED.position_ms
                """, assetId, file.getId(), millis);
    }

    private MediaLibraryDirectory contentDirectory(UUID libraryId) {
        var library = libraries.findById(libraryId).orElseThrow(() -> new IllegalArgumentException("目标库不存在"));
        if (!library.getAllowedMediaTypes().isEmpty() && library.getAllowedMediaTypes().stream().noneMatch(AUDIO_TYPES::contains))
            throw new IllegalArgumentException("请选择音频资源库");
        var roots = directories.findByLibraryIdAndRole(libraryId, "MEDIA_FORMAL");
        if (roots.size() != 1) throw new IllegalArgumentException("请选择配置了一个内容目录的音频库");
        var root = roots.get(0);
        localNode(root.getStorageNodeId(), true);
        return root;
    }

    private StorageNode localNode(UUID nodeId, boolean writable) {
        if (nodeId == null) throw new IllegalArgumentException("请选择本地存储节点");
        return nodes.findById(nodeId).filter(node -> "LOCAL".equals(node.getProviderType())
                && !Boolean.TRUE.equals(node.getIsMaintaining()) && (!writable || !Boolean.TRUE.equals(node.getIsReadonly())))
                .orElseThrow(() -> new IllegalArgumentException(writable ? "目标须为可写本地存储" : "来源须为可用本地存储"));
    }

    private List<Path> select(Selection selection) {
        localNode(selection.sourceNodeId(), false);
        if (selection.paths() == null || selection.paths().isEmpty() || selection.paths().size() > MAX_TRACKS ||
                selection.directory() && selection.paths().size() != 1) throw new IllegalArgumentException("请选择一个目录或一组音频文件");
        var paths = selection.paths().stream().map(StoragePaths::local).distinct().toList();
        if (selection.directory()) {
            try (var children = Files.list(paths.get(0))) {
                paths = children.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                        .filter(path -> format(path) != null).limit(MAX_TRACKS + 1L).toList();
            } catch (IOException failure) {
                throw new IllegalArgumentException("来源目录不可读取");
            }
        }
        if (paths.isEmpty() || paths.size() > MAX_TRACKS) throw new IllegalArgumentException("本次整理需包含 1 至 1000 个音频文件");
        if (paths.stream().anyMatch(path -> format(path) == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)))
            throw new IllegalArgumentException("请选择可读取的 MP3 或 M4B 原件");
        if (paths.size() > 1 && paths.stream().anyMatch(path -> format(path) == MediaFormat.M4B))
            throw new IllegalArgumentException("请单独整理每个 M4B；多集录音请选择一组 MP3");
        return paths;
    }

    private List<Scanned> inspect(List<Path> paths, CollectionMode mode) {
        var scanned = paths.stream().map(path -> new Scanned(path, probe.inspect(path, path.getFileName().toString()))).toList();
        var natural = Comparator.comparing((Scanned file) -> naturalKey(file.path().getFileName().toString()))
                .thenComparing(file -> file.path().toString());
        if (mode == CollectionMode.INDEPENDENT) {
            return scanned.stream().sorted(Comparator.comparing((Scanned file) -> naturalKey(name(file)))
                    .thenComparing(natural)).toList();
        }
        boolean mixedAlbums = scanned.stream().map(file -> file.audio().metadata().album())
                .filter(Objects::nonNull).distinct().limit(2).count() > 1;
        if (!mixedAlbums && scanned.stream().allMatch(file -> file.audio().trackNumber() != null)) {
            return scanned.stream().sorted(Comparator.comparingInt((Scanned file) ->
                    Objects.requireNonNullElse(file.audio().discNumber(), 1))
                    .thenComparingInt(file -> file.audio().trackNumber()).thenComparing(natural)).toList();
        }
        return scanned.stream().sorted(natural).toList();
    }

    private static String naturalKey(String name) {
        return DIGITS.matcher(name.toLowerCase(Locale.ROOT)).replaceAll(match -> {
            String number = match.group().replaceFirst("^0+(?!$)", "");
            return "%010d%s".formatted(number.length(), number);
        });
    }

    private static SourceFile snapshot(Path path) {
        try {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) throw new IllegalArgumentException("原件须为普通文件");
            return new SourceFile(path.toString(), attrs.size(), attrs.lastModifiedTime().toMillis());
        } catch (IOException failure) {
            throw new IllegalArgumentException("源音频不可读取");
        }
    }

    private static MediaFormat format(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".mp3")) return MediaFormat.MP3;
        return name.endsWith(".m4b") ? MediaFormat.M4B : null;
    }

    private static String name(Scanned file) {
        return Objects.requireNonNullElse(file.audio().title(), file.path().getFileName().toString());
    }

    private static String commonTag(List<String> values) {
        var distinct = values.stream().filter(Objects::nonNull).distinct().toList();
        return distinct.size() == 1 ? distinct.get(0) : null;
    }

    private static String optionalText(String text, int max, String label) {
        if (text == null || text.isBlank()) return null;
        String trimmed = text.strip();
        if (trimmed.length() > max) throw new IllegalArgumentException(label + "过长");
        return trimmed;
    }
}
