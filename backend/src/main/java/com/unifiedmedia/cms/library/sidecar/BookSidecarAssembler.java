package com.unifiedmedia.cms.library.sidecar;

import com.unifiedmedia.cms.entity.*;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;

/**
 * 图书（BOOK）媒体类型的三层伴生元数据装配器：
 * 完整导出 {@link BookWorkMetadata} + {@link BookDetail} + {@link Asset} 中的所有有效字段，
 * 自动省略空值与与中文简介完全相同的 {@code originalSummary}。
 */
@Component
public class BookSidecarAssembler implements WorkSidecarAssembler {

    @Override
    public boolean supports(String mediaType) {
        return "BOOK".equalsIgnoreCase(mediaType);
    }

    @Override
    public WorkSidecar assembleWork(WorkContext ctx) {
        Asset asset = ctx.asset();
        AssetContentVersion version = ctx.version();
        BookDetail detail = ctx.detail();
        Map<String, Object> adopted = ctx.adoptedMetadata() == null ? Map.of() : ctx.adoptedMetadata();

        String title = firstNonBlank(
                str(adopted.get("title")),
                version != null ? version.getTitleOverride() : null,
                asset != null ? asset.getTitle() : null);
        String subtitle = firstNonBlank(
                str(adopted.get("subtitle")),
                version != null ? version.getSubtitle() : null,
                detail != null ? detail.getSubtitle() : null);
        String originalTitle = firstNonBlank(
                str(adopted.get("originalTitle")),
                version != null ? version.getOriginalTitle() : null,
                asset != null ? asset.getOriginalTitle() : null);
        List<String> aliases = SidecarModels.cleanList(firstNonEmptyList(
                strList(adopted.get("aliases")),
                version != null ? version.getAliases() : null,
                asset != null ? asset.getAliases() : null));

        String summary = firstNonBlank(
                str(adopted.get("summary")),
                version != null ? version.getSummaryOverride() : null,
                asset != null ? asset.getSummary() : null);
        String rawOriginalSummary = firstNonBlank(
                str(adopted.get("originalSummary")),
                version != null ? version.getOriginalSummary() : null);
        // 原始简介仅在与当前展示简介确实不同时才输出，避免像 NFO 一样 plot/outline 复制两遍
        String originalSummary = (rawOriginalSummary != null && !rawOriginalSummary.equals(summary))
                ? rawOriginalSummary : null;
        String tagline = firstNonBlank(
                str(adopted.get("tagline")),
                version != null ? version.getTagline() : null,
                asset != null ? asset.getTagline() : null);

        String releaseDate = resolveReleaseDate(version, detail, asset, adopted);
        List<String> publishers = resolvePublishers(version, detail, adopted);
        List<String> countries = SidecarModels.cleanList(firstNonEmptyList(
                strList(adopted.get("countries")),
                version != null ? version.getCountries() : null));
        String language = firstNonBlank(
                str(adopted.get("language")),
                version != null ? version.getLanguage() : null,
                detail != null ? detail.getLanguage() : null);
        String ageRating = firstNonBlank(
                str(adopted.get("ageRating")),
                version != null ? version.getAgeRating() : null);
        BigDecimal rating = version != null && version.getRating() != null ? version.getRating()
                : detail != null && detail.getRating() != null ? detail.getRating()
                : decimal(adopted.get("rating"));

        List<String> categories = SidecarModels.cleanList(firstNonEmptyList(
                version != null && !version.getCategories().isEmpty()
                        ? version.getCategories().stream().map(Category::getName).sorted().toList() : null,
                strList(adopted.get("categories"))));
        List<String> tags = SidecarModels.cleanList(firstNonEmptyList(
                version != null && !version.getTags().isEmpty()
                        ? version.getTags().stream().map(Tag::getName).sorted().toList() : null,
                strList(adopted.get("tags"))));

        Map<String, Object> extra = version != null && version.getExtraData() != null && !version.getExtraData().isEmpty()
                ? version.getExtraData()
                : detail != null && detail.getExtraData() != null ? detail.getExtraData() : Map.of();
        List<String> characters = SidecarModels.cleanList(firstNonEmptyList(
                strList(extra.get("characters")),
                strList(adopted.get("characters"))));

        List<SidecarModels.Credit> credits = resolveCredits(version, adopted);

        String seriesName = firstNonBlank(
                version != null ? version.getSeriesName() : null,
                detail != null ? detail.getSeriesName() : null,
                str(adopted.get("series")));
        BigDecimal seriesNumber = version != null && version.getSeriesNumber() != null ? version.getSeriesNumber()
                : detail != null && detail.getSeriesNumber() != null ? detail.getSeriesNumber()
                : decimal(adopted.get("seriesNumber"));
        Integer totalBooks = version != null && version.getTotalBooks() != null ? version.getTotalBooks()
                : detail != null ? detail.getTotalBooks() : integer(adopted.get("totalBooks"));
        SidecarModels.SeriesRef series = seriesName != null
                ? new SidecarModels.SeriesRef(seriesName, seriesNumber, totalBooks) : null;

        Map<String, String> externalIds = new LinkedHashMap<>();
        Map<String, String> sourceUrls = new LinkedHashMap<>();
        String isbn = firstNonBlank(version != null ? version.getIsbn() : null, str(adopted.get("isbn")));
        if (isbn != null) externalIds.put("isbn", isbn);
        if (version != null && version.getExternalIdentifiers() != null) {
            for (var id : version.getExternalIdentifiers()) {
                if (id == null) continue;
                String src = SidecarModels.cleanText(id.source());
                String val = SidecarModels.cleanText(id.identifier());
                if (src != null && val != null) externalIds.putIfAbsent(src.toLowerCase(Locale.ROOT), val);
                String url = SidecarModels.cleanText(id.url());
                if (src != null && url != null) sourceUrls.putIfAbsent(src.toLowerCase(Locale.ROOT), url);
            }
        }

        List<String> lockedFields = SidecarModels.cleanList(firstNonEmptyList(
                strList(adopted.get("lockedFields")),
                version != null && version.getLockedFields() != null
                        ? version.getLockedFields().stream().sorted().toList() : null));

        SidecarModels.ArtworkSet artwork = SidecarModels.ArtworkSet.ofCover(ctx.coverFileName(), ctx.coverSha256());

        Long wordCount = detail != null && detail.getWordCount() != null ? detail.getWordCount()
                : longVal(extra.get("wordCount"));
        Integer chapterCount = detail != null && detail.getChapterCount() != null ? detail.getChapterCount()
                : version != null && version.getChapterCatalog() != null && version.getChapterCatalog().chapters() != null
                        && !version.getChapterCatalog().chapters().isEmpty()
                        ? Integer.valueOf(version.getChapterCatalog().chapters().size())
                        : integer(extra.get("chapterCount"));
        Integer pages = version != null && version.getPages() != null ? version.getPages()
                : detail != null ? detail.getPages() : integer(adopted.get("pages"));
        String completionStatus = firstNonBlank(
                version != null ? version.getCompletionStatus() : null,
                detail != null ? detail.getCompletionStatus() : null,
                str(adopted.get("completionStatus")));
        var bookDetails = new SidecarModels.BookDetails(wordCount, chapterCount, pages, completionStatus);

        return new WorkSidecar(
                WorkSidecar.SCHEMA,
                WorkSidecar.CURRENT_VERSION,
                "BOOK",
                SidecarModels.nowTimestamp(),
                title,
                subtitle,
                originalTitle,
                aliases,
                summary,
                originalSummary,
                tagline,
                releaseDate,
                publishers,
                countries,
                language,
                ageRating,
                rating,
                categories,
                tags,
                characters,
                credits.isEmpty() ? null : credits,
                series,
                externalIds.isEmpty() ? null : externalIds,
                sourceUrls.isEmpty() ? null : sourceUrls,
                lockedFields,
                artwork,
                bookDetails.isEmpty() ? null : bookDetails,
                null,
                null);
    }

    @Override
    public ItemSidecar assembleItem(ItemContext ctx) {
        AssetFile af = ctx.mediaFile();
        String edition = SidecarModels.cleanText(ctx.edition());
        if (edition == null && ctx.version() != null) {
            edition = SidecarModels.cleanText(ctx.version().getEdition());
        }
        SidecarModels.FileRef fileRef = af == null ? null : new SidecarModels.FileRef(
                SidecarModels.cleanText(af.getMediaFormat()),
                af.getFileSize(),
                SidecarModels.cleanText(af.getContentHash()));
        List<SidecarModels.CompanionRef> companions = (ctx.companions() == null || ctx.companions().isEmpty())
                ? null : List.copyOf(ctx.companions());
        return new ItemSidecar(
                ItemSidecar.SCHEMA,
                ItemSidecar.CURRENT_VERSION,
                SidecarModels.nowTimestamp(),
                edition,
                ctx.group(),
                ctx.part(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                fileRef,
                companions);
    }

    private static String resolveReleaseDate(AssetContentVersion version, BookDetail detail,
                                             Asset asset, Map<String, Object> adopted) {
        String date = firstNonBlank(
                version != null ? version.getPublishedDate() : null,
                detail != null && detail.getPublishedDate() != null ? detail.getPublishedDate().toString() : null,
                str(adopted.get("publishedDate")),
                str(adopted.get("releaseDate")));
        if (date != null) return date;
        Integer year = version != null && version.getPublishYear() != null ? version.getPublishYear()
                : asset != null && asset.getPublishYear() != null ? asset.getPublishYear()
                : integer(adopted.get("year"));
        return year != null ? String.valueOf(year) : null;
    }

    private static List<String> resolvePublishers(AssetContentVersion version, BookDetail detail,
                                                  Map<String, Object> adopted) {
        if (version != null && version.getPublishers() != null && !version.getPublishers().isEmpty()) {
            return SidecarModels.cleanList(version.getPublishers());
        }
        List<String> fromAdopted = strList(adopted.get("publishers"));
        if (fromAdopted != null && !fromAdopted.isEmpty()) return SidecarModels.cleanList(fromAdopted);
        String single = firstNonBlank(
                version != null ? version.getPublisher() : null,
                detail != null ? detail.getPublisher() : null,
                str(adopted.get("publisher")));
        if (single == null) return null;
        return SidecarModels.cleanList(Arrays.asList(single.split("[/、,;；]+")));
    }

    private static List<SidecarModels.Credit> resolveCredits(AssetContentVersion version, Map<String, Object> adopted) {
        var result = new ArrayList<SidecarModels.Credit>();
        var seen = new HashSet<String>();
        List<String> authors = firstNonEmptyList(
                version != null ? version.getAuthors() : null,
                strList(adopted.get("authors")));
        if (authors != null) {
            for (String author : authors) {
                String clean = SidecarModels.cleanText(author);
                if (clean != null && seen.add("AUTHOR|" + clean)) {
                    result.add(new SidecarModels.Credit(clean, "AUTHOR"));
                }
            }
        }
        String translator = firstNonBlank(
                version != null ? version.getTranslator() : null,
                str(adopted.get("translator")));
        if (translator != null) {
            for (String part : translator.split("[/、,;；]+")) {
                String clean = SidecarModels.cleanText(part);
                if (clean != null && seen.add("TRANSLATOR|" + clean)) {
                    result.add(new SidecarModels.Credit(clean, "TRANSLATOR"));
                }
            }
        }
        if (version != null && version.getContributors() != null) {
            for (var c : version.getContributors()) {
                if (c == null) continue;
                String name = SidecarModels.cleanText(c.name());
                String role = SidecarModels.cleanText(c.role());
                if (name == null) continue;
                String normRole = role == null ? "CONTRIBUTOR" : role.toUpperCase(Locale.ROOT);
                if (seen.add(normRole + "|" + name)) {
                    result.add(new SidecarModels.Credit(name, normRole, SidecarModels.cleanText(c.character()),
                            c.externalIds(), SidecarModels.cleanText(c.avatar()), SidecarModels.cleanText(c.profileUrl())));
                }
            }
        }
        return result;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            String clean = SidecarModels.cleanText(v);
            if (clean != null) return clean;
        }
        return null;
    }

    private static List<String> firstNonEmptyList(List<String>... lists) {
        for (List<String> list : lists) {
            if (list != null && !list.isEmpty()) return list;
        }
        return null;
    }

    private static String str(Object value) {
        return value instanceof String s ? SidecarModels.cleanText(s) : null;
    }

    private static List<String> strList(Object value) {
        if (value instanceof Collection<?> col) {
            return col.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        }
        return null;
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal b) return b;
        if (value instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        if (value instanceof String s && !s.isBlank()) {
            try { return new BigDecimal(s.trim()); } catch (NumberFormatException ignored) { return null; }
        }
        return null;
    }

    private static Integer integer(Object value) {
        if (value instanceof Number n) return n.intValue();
        if (value instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) { return null; }
        }
        return null;
    }

    private static Long longVal(Object value) {
        if (value instanceof Number n) return n.longValue();
        if (value instanceof String s && !s.isBlank()) {
            try { return Long.parseLong(s.trim()); } catch (NumberFormatException ignored) { return null; }
        }
        return null;
    }
}
