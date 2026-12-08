package com.unifiedmedia.cms.library.sidecar;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.service.WorkDirectoryLayout;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 三层伴生元数据读取器（work.json + 可选 group.json + <文件名>.json）：
 * 按正交的 {@code edition}（横向多版本）与 {@code (group.index, part.index)}（纵向分季/分卷）
 * 还原为库恢复所需的 {@link CollectionManifest} 列表（每个独立版本组 1 份），
 * 不依赖旧库 ID、旧父目录名或旧机器路径。
 */
@Component
@RequiredArgsConstructor
public class WorkSidecarReader {

    private final SidecarCodec codec;

    public List<CollectionManifest> readWorkPackage(
            MetadataLocationStore store, String workSidecarPath, MediaLibrary library) {
        byte[] workBytes = store.read(workSidecarPath);
        WorkSidecar work = codec.readWork(workBytes);
        String workDir = WorkDirectoryLayout.workDirOf(workSidecarPath);
        String mediaType = SidecarModels.cleanText(work.mediaType()) != null ? work.mediaType() : "BOOK";
        String title = SidecarModels.cleanText(work.title()) != null ? work.title() : "未命名作品";

        List<String> allInDir = store.list(workDir);
        Map<String, GroupSidecar> groupSidecarsByDir = new LinkedHashMap<>();
        Map<String, ItemSidecar> itemSidecars = new LinkedHashMap<>();
        List<String> mediaFiles = new ArrayList<>();
        for (String rel : allInDir) {
            String normalized = rel.replace('\\', '/').replaceAll("^/+", "");
            String fileName = WorkDirectoryLayout.fileNameOf(normalized);
            if (WorkDirectoryLayout.WORK_SIDECAR.equals(fileName)) {
                continue;
            }
            if (WorkDirectoryLayout.GROUP_SIDECAR.equals(fileName)) {
                try {
                    groupSidecarsByDir.put(WorkDirectoryLayout.workDirOf(normalized), codec.readGroup(store.read(normalized)));
                } catch (RuntimeException ignored) {
                    // 非 umc-group 的普通 group.json 忽略
                }
                continue;
            }
            if (normalized.endsWith(".json") && !normalized.endsWith(".manifest.json")) {
                try {
                    itemSidecars.put(normalized, codec.readItem(store.read(normalized)));
                } catch (RuntimeException ignored) {
                    // 非 umc-item 的普通 json 文件忽略
                }
            } else if (!WorkDirectoryLayout.isWorkSidecar(normalized)) {
                mediaFiles.add(normalized);
            }
        }
        mediaFiles.sort(String::compareTo);

        // 按横向 edition 分组（单版本时键为 ""），每个 edition 组内按 (group.index, part.index, path) 排序；
        // 若所在子目录存在 group.json，则继承其 edition 与 group 坐标作为默认值。
        // 同目录下若存在多个无 edition 且无 part/group 坐标的独立单卷文件（如 三体.txt 与 三体-精装注释版.txt），
        // 彼此作为独立版本组还原，不错误合并为一个多卷组。
        record ResolvedMedia(String path, ItemSidecar sidecar, GroupSidecar inheritedGroup, String editionLabel) {}
        Map<String, List<ResolvedMedia>> byBucket = new LinkedHashMap<>();
        for (String mediaPath : mediaFiles) {
            ItemSidecar item = itemSidecars.get(WorkDirectoryLayout.itemSidecarPath(mediaPath));
            GroupSidecar inheritedGroup = groupSidecarsByDir.get(WorkDirectoryLayout.workDirOf(mediaPath));
            String edition = item != null && SidecarModels.cleanText(item.edition()) != null
                    ? item.edition().trim()
                    : (inheritedGroup != null && SidecarModels.cleanText(inheritedGroup.edition()) != null
                            ? inheritedGroup.edition().trim() : "");
            boolean hasPartOrGroup = (item != null && (item.part() != null || item.group() != null)) || inheritedGroup != null;
            String bucketKey = (!edition.isBlank() || hasPartOrGroup) ? "ed:" + edition : "single:" + mediaPath;
            byBucket.computeIfAbsent(bucketKey, k -> new ArrayList<>())
                    .add(new ResolvedMedia(mediaPath, item, inheritedGroup, edition));
        }
        if (byBucket.isEmpty()) {
            return List.of();
        }

        Map<String, Object> baseAdopted = toAdoptedMetadata(work, workDir);
        List<String> authors = extractAuthors(work);
        String workKey = DigestUtil.computeBytesHash((title + "\n" + String.join("\n", authors)).getBytes(StandardCharsets.UTF_8));
        CollectionManifest.CoverPortable cover = resolveCover(work, workDir);

        List<CollectionManifest> manifests = new ArrayList<>();
        for (var bucketEntry : byBucket.entrySet()) {
            List<ResolvedMedia> items = new ArrayList<>(bucketEntry.getValue());
            String edition = items.get(0).editionLabel();
            items.sort(Comparator
                    .comparingInt((ResolvedMedia m) -> effectiveGroupIndex(m.sidecar(), m.inheritedGroup()))
                    .thenComparingInt(m -> m.sidecar() != null && m.sidecar().part() != null && m.sidecar().part().index() != null
                            ? m.sidecar().part().index() : 0)
                    .thenComparing(ResolvedMedia::path));

            boolean multiPart = items.size() > 1
                    || items.stream().anyMatch(m -> (m.sidecar() != null && (m.sidecar().part() != null || m.sidecar().group() != null))
                            || m.inheritedGroup() != null);
            String firstFormat = items.stream()
                    .map(m -> m.sidecar() != null && m.sidecar().file() != null ? m.sidecar().file().format() : extOf(m.path()))
                    .filter(Objects::nonNull).findFirst().orElse("UNKNOWN");
            String fingerprintSeed = items.stream()
                    .map(m -> m.sidecar() != null && m.sidecar().file() != null && m.sidecar().file().sha256() != null
                            ? m.sidecar().file().sha256() : m.path())
                    .reduce((a, b) -> a + "|" + b).orElse(workKey);
            String groupKey = (multiPart ? "parts-" : "body-")
                    + DigestUtil.computeBytesHash((workKey + "|" + edition + "|" + fingerprintSeed).getBytes(StandardCharsets.UTF_8)).substring(0, 32)
                    + "-" + firstFormat;

            List<CollectionManifest.EntryPortable> entries = new ArrayList<>();
            int pos = 0;
            for (ResolvedMedia media : items) {
                ItemSidecar item = media.sidecar();
                GroupSidecar inheritedGroup = media.inheritedGroup();
                String fileName = WorkDirectoryLayout.fileNameOf(media.path());
                String format = item != null && item.file() != null && item.file().format() != null
                        ? item.file().format() : extOf(media.path());
                long size = item != null && item.file() != null && item.file().size() != null ? item.file().size() : 0L;
                String sha = item != null && item.file() != null ? item.file().sha256() : null;

                SidecarModels.Coordinate effGroup = item != null && item.group() != null ? item.group()
                        : (inheritedGroup != null ? new SidecarModels.Coordinate(inheritedGroup.kind(), inheritedGroup.index(), inheritedGroup.title()) : null);
                String groupPrefix = effGroup != null && effGroup.index() != null
                        ? (effGroup.kind() != null ? effGroup.kind() : "GROUP") + "-" + effGroup.index() + "-"
                        : "";
                String sourceKey = multiPart
                        ? "part-" + groupPrefix + (item != null && item.part() != null && item.part().kind() != null ? item.part().kind() : "VOLUME")
                                + "-" + (item != null && item.part() != null && item.part().index() != null ? item.part().index() : (pos + 1))
                        : "document";
                int position = item != null && item.part() != null && item.part().index() != null ? item.part().index() : pos;
                String displayName = item != null && item.part() != null && SidecarModels.cleanText(item.part().title()) != null
                        ? item.part().title()
                        : (item != null && SidecarModels.cleanText(item.title()) != null ? item.title() : title);

                Map<String, Object> coverage = new LinkedHashMap<>();
                if (effGroup != null) {
                    if (effGroup.kind() != null) coverage.put("groupKind", effGroup.kind());
                    if (effGroup.index() != null) coverage.put("groupIndex", effGroup.index());
                    if (effGroup.title() != null) coverage.put("groupTitle", effGroup.title());
                }
                if (item != null && item.part() != null) {
                    if (item.part().kind() != null) coverage.put("kind", item.part().kind());
                    if (item.part().index() != null) coverage.put("ordinal", item.part().index());
                }
                Map<String, Object> traits = new LinkedHashMap<>();
                if (!edition.isBlank()) traits.put("edition", edition);
                if (item != null && item.companions() != null && !item.companions().isEmpty()) {
                    traits.put("companions", item.companions());
                }

                CollectionManifest.FilePortable fp = new CollectionManifest.FilePortable(
                        null, media.path(), fileName, sha, size, format, mimeOf(format), "FORMAL_MEDIA", pos, null);
                entries.add(new CollectionManifest.EntryPortable(
                        sourceKey, displayName, position, coverage, traits, baseAdopted,
                        work.lockedFields() == null ? List.of() : work.lockedFields(), List.of(fp)));
                pos++;
            }

            Map<String, Object> versionTraits = new LinkedHashMap<>();
            versionTraits.put("sourceFormat", firstFormat);
            if (!edition.isBlank()) versionTraits.put("edition", edition);

            String orgMode = !multiPart ? "SINGLE"
                    : items.stream().anyMatch(m -> m.sidecar() != null && m.sidecar().part() != null
                            && "CHAPTER".equalsIgnoreCase(m.sidecar().part().kind())) ? "CHAPTERS" : "VOLUMES";

            var groupPortable = new CollectionManifest.GroupPortable(
                    workKey, groupKey, edition.isBlank() ? title : title + "（" + edition + "）",
                    mediaType, orgMode, "ACTIVE", versionTraits,
                    Map.of("mediaType", mediaType, "origin", "sidecar"),
                    baseAdopted,
                    work.lockedFields() == null ? List.of() : work.lockedFields(),
                    false, 1, cover);
            manifests.add(new CollectionManifest(
                    CollectionManifest.KIND, CollectionManifest.CURRENT_VERSION,
                    work.updatedAt() != null ? work.updatedAt() : SidecarModels.nowTimestamp(),
                    new CollectionManifest.LibraryPortable(library.getName(), library.getAllowedMediaTypes()),
                    groupPortable, entries, List.of()));
        }
        return manifests;
    }

    private static int effectiveGroupIndex(ItemSidecar item, GroupSidecar inheritedGroup) {
        if (item != null && item.group() != null && item.group().index() != null) return item.group().index();
        if (inheritedGroup != null && inheritedGroup.index() != null) return inheritedGroup.index();
        return 0;
    }

    private static Map<String, Object> toAdoptedMetadata(WorkSidecar work, String workDir) {
        var map = new LinkedHashMap<String, Object>();
        if (work.title() != null) map.put("title", work.title());
        List<String> authors = extractAuthors(work);
        if (!authors.isEmpty()) {
            map.put("authors", authors);
            map.put("author", String.join("、", authors));
        }
        if (work.subtitle() != null) map.put("subtitle", work.subtitle());
        if (work.originalTitle() != null) map.put("originalTitle", work.originalTitle());
        if (work.aliases() != null && !work.aliases().isEmpty()) map.put("aliases", work.aliases());
        if (work.summary() != null) map.put("summary", work.summary());
        if (work.originalSummary() != null) map.put("originalSummary", work.originalSummary());
        if (work.tagline() != null) map.put("tagline", work.tagline());
        if (work.releaseDate() != null) map.put("publishedDate", work.releaseDate());
        if (work.publishers() != null && !work.publishers().isEmpty()) {
            map.put("publishers", work.publishers());
            map.put("publisher", String.join(" / ", work.publishers()));
        }
        if (work.countries() != null && !work.countries().isEmpty()) map.put("countries", work.countries());
        if (work.language() != null) map.put("language", work.language());
        if (work.ageRating() != null) map.put("ageRating", work.ageRating());
        if (work.rating() != null) map.put("rating", work.rating());
        if (work.categories() != null && !work.categories().isEmpty()) map.put("categories", work.categories());
        if (work.tags() != null && !work.tags().isEmpty()) map.put("tags", work.tags());
        if (work.characters() != null && !work.characters().isEmpty()) map.put("characters", work.characters());
        if (work.series() != null) {
            if (work.series().name() != null) map.put("series", work.series().name());
            if (work.series().index() != null) map.put("seriesNumber", work.series().index());
            if (work.series().total() != null) map.put("totalBooks", work.series().total());
        }
        if (work.externalIds() != null && !work.externalIds().isEmpty()) {
            map.put("externalIds", work.externalIds());
            if (work.externalIds().containsKey("isbn")) map.put("isbn", work.externalIds().get("isbn"));
        }
        if (work.book() != null) {
            if (work.book().wordCount() != null) map.put("wordCount", work.book().wordCount());
            if (work.book().chapterCount() != null) map.put("chapterCount", work.book().chapterCount());
            if (work.book().pages() != null) map.put("pages", work.book().pages());
            if (work.book().completionStatus() != null) map.put("completionStatus", work.book().completionStatus());
        }
        var cover = resolveCover(work, workDir);
        if (cover != null) {
            map.put("coverRelativePath", cover.relativePath());
            if (cover.sha256() != null) map.put("coverSha256", cover.sha256());
        }
        return map;
    }

    private static List<String> extractAuthors(WorkSidecar work) {
        if (work.credits() == null) return List.of();
        return work.credits().stream()
                .filter(c -> c != null && "AUTHOR".equalsIgnoreCase(c.role()) && SidecarModels.cleanText(c.name()) != null)
                .map(c -> c.name().trim())
                .distinct().toList();
    }

    private static CollectionManifest.CoverPortable resolveCover(WorkSidecar work, String workDir) {
        if (work.artwork() == null || work.artwork().cover() == null
                || SidecarModels.cleanText(work.artwork().cover().file()) == null) {
            return null;
        }
        String file = work.artwork().cover().file().trim().replaceAll("^/+", "");
        String relative = (workDir == null || workDir.isBlank()) ? file : workDir + "/" + file;
        return new CollectionManifest.CoverPortable(relative, work.artwork().cover().sha256());
    }

    private static String extOf(String path) {
        int dot = path.lastIndexOf('.');
        return dot >= 0 && dot + 1 < path.length() ? path.substring(dot + 1).toUpperCase(Locale.ROOT) : "UNKNOWN";
    }

    private static String mimeOf(String format) {
        return switch (format == null ? "" : format.toUpperCase(Locale.ROOT)) {
            case "TXT" -> "text/plain";
            case "EPUB" -> "application/epub+zip";
            case "PDF" -> "application/pdf";
            case "CBZ" -> "application/vnd.comicbook+zip";
            default -> "application/octet-stream";
        };
    }
}
