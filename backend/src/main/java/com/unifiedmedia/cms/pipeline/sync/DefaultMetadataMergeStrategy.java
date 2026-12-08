package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.pipeline.core.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

    /**
     * 默认元数据合并策略 — 将 EnrichmentResult 合并到 AssetDraft / MediaDetailDraft。
     * <p>
     * 合并规则（v4 — 高 confidence 覆盖）：
     * <ol>
     *   <li>confidence 低于阈值的字段丢弃（宁缺毋滥）</li>
     *   <li>FieldValue.locked=true → 调 setXxxLock（强制写+加锁）</li>
     *   <li>FieldValue.locked=false → 调 setXxx（Smart Setter 自带锁检查+有值不覆盖+去重）</li>
     *   <li>★ D-18: 新值 confidence=HIGH 且已有值非锁写入 → 允许覆盖（用 Direct setter 强制写入）</li>
     *   <li>按 key 分发写入：通用字段 → AssetDraft，Book 字段 → BookDetailDraft</li>
     * </ol>
     */
@Slf4j
@Component
public class DefaultMetadataMergeStrategy implements MetadataMergeStrategy {

    @Override
    public void merge(AssetDraft draft, MediaDetailDraft detailDraft,
                      EnrichmentResult result, Confidence threshold) {
        if (draft == null || result == null || result.fields() == null) return;

        // ★ PLUGIN-03C 四.2：全本自动化锁 —— 开启后阻止所有自动元数据写入
        //   （含自动封面替换）。仅限制自动化：手动编辑/上传不经过本策略，不受限。
        if (draft.isAutomationLocked()) {
            log.info("[MetadataMerge] Asset automationLocked — blocked all {} auto fields from source '{}'",
                    result.fields().size(), result.source());
            return;
        }

        if (detailDraft instanceof BookDetailDraft) result = BookTaxonomy.normalize(result, new BookMetadataVocabulary(
                List.copyOf(draft.getCurrentCategories()), List.copyOf(draft.getCurrentTags())));
        int applied = 0;
        // Author facts must be checked after the author identity, independent of map/JSON field order.
        var entries=new java.util.ArrayList<>(result.fields().entrySet());
        entries.sort(java.util.Comparator.comparing(entry->"authorProfiles".equals(entry.getKey())));
        for (var entry : entries) {
            String key = entry.getKey();
            FieldValue fv = entry.getValue();

            // 置信度过滤
            if (fv.confidence().ordinal() > threshold.ordinal()) {
                log.debug("[MetadataMerge] Skipping field '{}': confidence={} < threshold={}", key, fv.confidence(), threshold);
                continue;
            }

            if (applyField(draft, detailDraft, key, fv)) {
                applied++;
            }
        }

        log.info("[MetadataMerge] Applied {}/{} fields from source '{}' (threshold={})",
                applied, result.fields().size(), result.source(), threshold);
    }

    private boolean applyField(AssetDraft draft, MediaDetailDraft detailDraft,
                               String key, FieldValue fv) {
        Object val = fv.value();
        if (val == null) return false;
        boolean locked = fv.locked();
        Confidence confidence = fv.confidence();

        return switch (key) {
            // ── AssetDraft 通用字段：Smart Setter 统一规则 ──
            case "title"       -> applyScalar(draft.getTitle(), v -> { if (locked) draft.setTitleLock(str(v)); else draft.setTitle(str(v)); }, val, draft, "title", confidence, locked);
            case "summary"     -> applyScalar(draft.getSummary(), v -> { if (locked) draft.setSummaryLock(str(v)); else draft.setSummary(str(v)); }, val, draft, "summary", confidence, locked);
            case "aliases" -> {
                if(!(val instanceof List<?> items)||items.size()>32||items.stream().anyMatch(item->!(item instanceof String text)||text.isBlank()||text.length()>250||text.codePoints().anyMatch(Character::isISOControl)))yield false;
                var names=items.stream().map(String.class::cast).map(String::strip).distinct().toList();
                if(locked)draft.setAliasesLock(names);else draft.setAliases(names);
                yield true;
            }
            case "originalTitle" -> applyScalar(draft.getOriginalTitle(), v -> { if(locked) draft.setOriginalTitleLock(str(v)); else draft.setOriginalTitle(str(v)); },val,draft,"originalTitle",confidence,locked);
            case "coverUrl"    -> applyScalar(draft.getCoverUrl(), v -> { if (locked) draft.setCoverUrlLock(str(v)); else draft.setCoverUrl(str(v)); }, val, draft, "coverUrl", confidence, locked);
            case "tagline"     -> applyScalar(draft.getTagline(), v -> { if (locked) draft.setTaglineLock(str(v)); else draft.setTagline(str(v)); }, val, draft, "tagline", confidence, locked);
            case "publishYear" -> applyScalar(draft.getPublishYear(), v -> { if (locked) draft.setPublishYearLock(intVal(v)); else draft.setPublishYear(intVal(v)); }, val, draft, "publishYear", confidence, locked);

            // ── AssetDraft 影子字段：Smart Setter 自带去重 ──
            case "author"      -> mergeCreator(draft, val, locked);
            case "creators" -> {
                if (!(detailDraft instanceof BookDetailDraft book) || draft.isFieldLocked("creators")) yield false;
                if (!(val instanceof List<?> items)) throw new IllegalArgumentException("创作者资料必须为列表");
                var people=new java.util.EnumMap<CreatorRole,List<String>>(CreatorRole.class);
                for (Object item:items) {
                    if (!(item instanceof Map<?,?> person) || !(person.get("name") instanceof String name) || name.isBlank()
                            || !(person.get("role") instanceof String role)) throw new IllegalArgumentException("创作者姓名或角色无效");
                    people.computeIfAbsent(CreatorRole.valueOf(role),ignored->new java.util.ArrayList<>()).add(name.strip());
                }
                boolean added=false;
                for (var person:people.entrySet()) {
                    String field=person.getKey()==CreatorRole.AUTHOR?"author":person.getKey()==CreatorRole.TRANSLATOR?"translator":"creators";
                    if (draft.isFieldLocked(field) || book.isFieldLocked(field)) continue;
                    var existing=draft.getPendingCreators().getOrDefault(person.getKey(),
                            draft.getCurrentCreators().getOrDefault(person.getKey(),List.of()));
                    if (!existing.isEmpty()) continue;
                    if (person.getKey()==CreatorRole.TRANSLATOR)
                        mergeBookExtraScalar(book,"translator",String.join("、",person.getValue()),confidence,locked);
                    person.getValue().forEach(name->draft.addCreator(person.getKey(),name));
                    added=true;
                }
                if (locked && added) draft.getLockedFields().add("creators");
                yield added;
            }
            case "categories"  -> mergeCategories(draft, val, locked);
            case "tags"        -> mergeTags(draft, val, locked);
            case "ratings"     -> mergeRatings(draft, val);

            // ── PLUGIN-03B.1 七：来源 scoped 复杂字段（类型化结构，绝不压成标量）──
            case "externalIds" -> mergeExternalIds(draft, val);
            case "characters"  -> mergeCharacters(draft, val);
            case "reviews"     -> mergeReviews(draft, val);
            case "authorProfiles" -> mergeAuthorProfiles(draft,detailDraft,val);
            case BookTaxonomy.SOURCES -> {
                if (!(detailDraft instanceof BookDetailDraft book)) yield false;
                var extras = new java.util.LinkedHashMap<String,Object>();
                if (book.getExtraData() != null) extras.putAll(book.getExtraData());
                extras.put(BookTaxonomy.SOURCES, BookTaxonomy.mergeSources(extras.get(BookTaxonomy.SOURCES), val));
                book.setExtraData(extras);
                yield true;
            }

            // ── BookDetailDraft 字段：Smart Setter 统一规则 ──
            case "subtitle"         -> applyBookScalar(detailDraft, bd -> bd.getSubtitle(), (bd, v) -> { if (locked) bd.setSubtitleLock(str(v)); else bd.setSubtitle(str(v)); }, val, "subtitle", confidence, locked);
            case "publisher"        -> applyBookScalar(detailDraft, bd -> bd.getPublisher(), (bd, v) -> { if (locked) bd.setPublisherLock(str(v)); else bd.setPublisher(str(v)); }, val, "publisher", confidence, locked);
            case "publishedDate"    -> applyBookScalar(detailDraft, bd -> bd.getPublishedDate(), (bd, v) -> { if (locked) bd.setPublishedDateLock(str(v)); else bd.setPublishedDate(str(v)); }, val, "publishedDate", confidence, locked);
            case "language"         -> applyBookScalar(detailDraft, bd -> bd.getLanguage(), (bd, v) -> { if (locked) bd.setLanguageLock(str(v)); else bd.setLanguage(str(v)); }, val, "language", confidence, locked);
            case "pages"            -> applyBookScalar(detailDraft, bd -> bd.getPages(), (bd, v) -> { if (locked) bd.setPagesLock(intVal(v)); else bd.setPages(intVal(v)); }, val, "pages", confidence, locked);
            case "wordCount"        -> applyBookScalar(detailDraft, bd -> bd.getWordCount(), (bd, v) -> { if (locked) bd.setWordCountLock(longVal(v)); else bd.setWordCount(longVal(v)); }, val, "wordCount", confidence, locked);
            case "chapterCount"     -> applyBookScalar(detailDraft, bd -> bd.getChapterCount(), (bd, v) -> { if (locked) bd.setChapterCountLock(intVal(v)); else bd.setChapterCount(intVal(v)); }, val, "chapterCount", confidence, locked);
            case "seriesName"       -> applyBookScalar(detailDraft, bd -> bd.getSeriesName(), (bd, v) -> { if (locked) bd.setSeriesNameLock(str(v)); else bd.setSeriesName(str(v)); }, val, "seriesName", confidence, locked);
            case "completionStatus" -> applyBookScalar(detailDraft, bd -> bd.getCompletionStatus(), (bd, v) -> { if (locked) bd.setCompletionStatusLock(str(v)); else bd.setCompletionStatus(str(v)); }, val, "completionStatus", confidence, locked);
            case "rating"           -> applyBookScalar(detailDraft, bd -> bd.getRating(), (bd, v) -> { if (locked) bd.setRatingLock(bigDecimalVal(v)); else bd.setRating(bigDecimalVal(v)); }, val, "rating", confidence, locked);
            case "isbn", "translator" -> detailDraft instanceof BookDetailDraft book
                    && !("translator".equals(key) && draft.isFieldLocked("creators"))
                    && mergeBookExtraScalar(book,key,val,confidence,locked);

            // 未知 key → 跳过
            default -> {
                log.debug("[MetadataMerge] Unknown field key '{}', skipping", key);
                yield false;
            }
        };
    }

    private boolean mergeBookExtraScalar(BookDetailDraft book,String field,Object raw,Confidence confidence,boolean locked) {
        if (book.isFieldLocked(field) || !(raw instanceof String value) || value.isBlank()) return false;
        var extras=new java.util.LinkedHashMap<String,Object>(book.getExtraData()==null?Map.of():book.getExtraData());
        Object current=extras.get(field);
        if (!locked && current!=null && !isBlank(current) && confidence!=Confidence.HIGH) return false;
        extras.put(field,value);book.setExtraData(extras);
        if (locked) book.getLockedFields().add(field);
        return true;
    }

    // ═══════════════════════════════════════
    //  AssetDraft 通用字段辅助
    // ═══════════════════════════════════════

    private boolean mergeAuthorProfiles(AssetDraft draft,MediaDetailDraft detail,Object value) {
        if(!(detail instanceof BookDetailDraft book)||book.isFieldLocked("authorProfiles"))return false;
        var names=draft.getPendingCreators().getOrDefault(CreatorRole.AUTHOR,
                draft.getCurrentCreators().getOrDefault(CreatorRole.AUTHOR,List.of())).stream()
                .map(AuthorProfiles::nameKey).collect(java.util.stream.Collectors.toSet());
        var profiles=new java.util.ArrayList<Map<String,String>>();
        profiles.addAll(AuthorProfiles.read(value).stream().filter(p->names.contains(AuthorProfiles.nameKey(p.get("name")))).toList());
        if(profiles.isEmpty())return false;
        var extras=new java.util.LinkedHashMap<String,Object>(book.getExtraData()==null?Map.of():book.getExtraData());
        // Fresh evidence for this same source/profile replaces its older cached biography.
        var keys=profiles.stream().map(p->p.get("source")+"\n"+p.get("url")).collect(java.util.stream.Collectors.toSet());
        AuthorProfiles.read(extras.get("authorProfiles")).stream()
                .filter(p->!keys.contains(p.get("source")+"\n"+p.get("url"))).forEach(profiles::add);
        extras.put("authorProfiles",AuthorProfiles.read(profiles));book.setExtraData(extras);return true;
    }

    /**
     * 标量字段应用 — Smart Setter 自带锁检查+有值不覆盖。
     * ★ D-18: 当新值 confidence=HIGH 且已有值非锁写入时，使用 Direct setter 强制覆盖。
     */
    private boolean applyScalar(Object currentValue, java.util.function.Consumer<Object> setter,
                                 Object val, AssetDraft draft, String fieldName,
                                 Confidence newConfidence, boolean locked) {
        // 锁了就不写（已有锁保护）
        if (draft.isFieldLocked(fieldName)) return false;

        // locked=true 的字段走 setXxxLock（强制写+加锁），不走 Direct override
        if (locked) {
            setter.accept(val);
            return true;
        }

        // A filename placeholder is not a previously accepted metadata value. Any accepted
        // title candidate may replace it; the field/global lock checks above still take precedence.
        if ("title".equals(fieldName) && draft.isTitleProvisional()) {
            draft.setTitleDirect(str(val));
            return true;
        }

        // ★ D-18: 高 confidence 值可以覆盖低 confidence 值
        if (currentValue != null && !isBlank(currentValue) && newConfidence == Confidence.HIGH) {
            applyDirectOverride(draft, fieldName, val);
            return true;
        }

        setter.accept(val);
        return true;
    }

    // ═══════════════════════════════════════
    //  BookDetailDraft 字段辅助
    // ═══════════════════════════════════════

    @FunctionalInterface
    private interface BookFieldGetter<T> {
        T get(BookDetailDraft bd);
    }

    @FunctionalInterface
    private interface BookFieldApplier {
        void apply(BookDetailDraft bd, Object val);
    }

    private boolean applyBookScalar(MediaDetailDraft detailDraft,
                                     BookFieldGetter<?> getter,
                                     BookFieldApplier applier,
                                     Object val, String fieldName,
                                     Confidence newConfidence, boolean locked) {
        if (!(detailDraft instanceof BookDetailDraft bd)) return false;
        if (bd.isFieldLocked(fieldName)) return false;

        // locked=true 的字段走 setXxxLock（强制写+加锁），不走 Direct override
        if (locked) {
            applier.apply(bd, val);
            return true;
        }

        // ★ D-18: 高 confidence 值可以覆盖低 confidence 值
        Object currentValue = getter.get(bd);
        if (currentValue != null && !isBlank(currentValue) && newConfidence == Confidence.HIGH) {
            applyBookDirectOverride(bd, fieldName, val);
            return true;
        }

        applier.apply(bd, val);
        return true;
    }

    // ═══════════════════════════════════════
    //  ★ D-18: 高 confidence 覆盖辅助
    // ═══════════════════════════════════════

    /**
     * AssetDraft 字段 Direct Override — 绕过 Smart Setter 的"有值不覆盖"规则。
     * 仅在 confidence=HIGH 时使用，确保高质量数据能覆盖低质量数据。
     */
    private void applyDirectOverride(AssetDraft draft, String fieldName, Object val) {
        String strVal = str(val);
        switch (fieldName) {
            case "title"       -> draft.setTitleDirect(strVal);
            case "summary"     -> draft.setSummaryDirect(strVal);
            case "coverUrl"    -> draft.setCoverUrlDirect(strVal);
            case "tagline"     -> draft.setTaglineDirect(strVal);
            case "publishYear" -> draft.setPublishYearDirect(intVal(val));
            default            -> log.debug("[MetadataMerge] No Direct setter for field '{}'", fieldName);
        }
        log.debug("[MetadataMerge] HIGH confidence override: field='{}'", fieldName);
    }

    /**
     * BookDetailDraft 字段 Direct Override — 绕过 Smart Setter 的"有值不覆盖"规则。
     */
    private void applyBookDirectOverride(BookDetailDraft bd, String fieldName, Object val) {
        String strVal = str(val);
        switch (fieldName) {
            case "subtitle"         -> bd.setSubtitleDirect(strVal);
            case "publisher"        -> bd.setPublisherDirect(strVal);
            case "publishedDate"    -> bd.setPublishedDateDirect(strVal);
            case "language"         -> bd.setLanguageDirect(strVal);
            case "pages"            -> bd.setPagesDirect(intVal(val));
            case "wordCount"        -> bd.setWordCountDirect(longVal(val));
            case "chapterCount"     -> bd.setChapterCountDirect(intVal(val));
            case "seriesName"       -> bd.setSeriesNameDirect(strVal);
            case "completionStatus" -> bd.setCompletionStatusDirect(strVal);
            case "rating"           -> bd.setRatingDirect(bigDecimalVal(val));
            default                 -> log.debug("[MetadataMerge] No Direct setter for book field '{}'", fieldName);
        }
        log.debug("[MetadataMerge] HIGH confidence override: book field='{}'", fieldName);
    }

    /** 判断值是否为"空白"（字符串空/blank，数字/Boolean 不算空白） */
    private boolean isBlank(Object val) {
        if (val == null) return true;
        if (val instanceof String s) return s.isBlank();
        if (val instanceof Number) return false;
        if (val instanceof Boolean) return false;
        return val.toString().isBlank();
    }

    // ═══════════════════════════════════════
    //  AssetDraft 影子字段
    // ═══════════════════════════════════════

    private boolean mergeCreator(AssetDraft draft, Object val, boolean locked) {
        // 锁了不写
        if (draft.isFieldLocked("creators") || draft.isFieldLocked("author")) return false;
        // 已有 AUTHOR 则不覆盖
        List<String> existing = draft.getCurrentCreators().getOrDefault(CreatorRole.AUTHOR, List.of());
        if (existing.isEmpty()) {
            existing = draft.getPendingCreators().getOrDefault(CreatorRole.AUTHOR, List.of());
        }
        if (!existing.isEmpty()) return false;

        String name = str(val);
        if (name == null || name.isBlank()) return false;
        draft.addCreator(CreatorRole.AUTHOR, name);
        // 如果 locked，给 creators 加锁
        if (locked) draft.getLockedFields().add("creators");
        return true;
    }

    /**
     * 合并 categories — Smart Setter addCategory 自带去重。
     */
    @SuppressWarnings("unchecked")
    private boolean mergeCategories(AssetDraft draft, Object val, boolean locked) {
        // 锁了不写
        if (draft.isFieldLocked("categories")) return false;
        if (!(val instanceof List<?> list)) return false;
        // 人工清空并锁定：显式空结果，清空待写入名称并加锁，阻止文件提取值重新补入。
        if (list.isEmpty()) {
            if (locked) { draft.setCategoriesLock(java.util.Set.of()); return true; }
            return false;
        }

        boolean added = false;
        for (Object item : list) {
            String name = item.toString().trim();
            if (!name.isBlank()) {
                draft.addCategory(name);  // Smart Setter 自带去重
                added = true;
            }
        }
        if (locked && added) draft.getLockedFields().add("categories");
        return added;
    }

    /**
     * 合并 tags — Smart Setter addTag 自带去重。
     */
    @SuppressWarnings("unchecked")
    private boolean mergeTags(AssetDraft draft, Object val, boolean locked) {
        // 锁了不写
        if (draft.isFieldLocked("tags")) return false;
        if (!(val instanceof List<?> list)) return false;
        // 人工清空并锁定：显式空结果，清空待写入名称并加锁，阻止文件提取值重新补入。
        if (list.isEmpty()) {
            if (locked) { draft.setTagsLock(java.util.Set.of()); return true; }
            return false;
        }

        boolean added = false;
        for (Object item : list) {
            String name = item.toString().trim();
            if (!name.isBlank()) {
                draft.addTag(name);  // Smart Setter 自带去重
                added = true;
            }
        }
        if (locked && added) draft.getLockedFields().add("tags");
        return added;
    }

    // ═══════════════════════════════════════
    //  PLUGIN-03B.1 七：来源 scoped 复杂字段合并
    //  （键名约定：externalIds/characters/reviews/ratings；值 = List<Map<String,Object>>，
    //   元素结构固定且来源显式；不满足结构 → 跳过该字段，绝不静默变形）
    // ═══════════════════════════════════════

    /** externalIds: [{source, identifier, url}] → draft.addExternalId（source 必填）。 */
    private boolean mergeExternalIds(AssetDraft draft, Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty()) return false;
        boolean added = false;
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Object source = m.get("source");
                Object identifier = m.get("identifier");
                if (source == null || identifier == null) continue;
                Object url = m.get("url");
                draft.addExternalId(String.valueOf(source), String.valueOf(identifier),
                        url != null ? String.valueOf(url) : null);
                added = true;
            }
        }
        return added;
    }

    /** characters: [{name, role?, avatarUrl?, source}] → draft.addCharacter（name 必填）。 */
    private boolean mergeCharacters(AssetDraft draft, Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty()) return false;
        boolean added = false;
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Object name = m.get("name");
                if (name == null || String.valueOf(name).isBlank()) continue;
                Object role = m.get("role");
                Object avatarUrl = m.get("avatarUrl");
                Object source = m.get("source");
                draft.addCharacter(String.valueOf(name),
                        role != null ? String.valueOf(role) : "SUPPORTING",
                        avatarUrl != null ? String.valueOf(avatarUrl) : null,
                        null,
                        source != null ? String.valueOf(source) : "metadata-resolver");
                added = true;
            }
        }
        return added;
    }

    /** reviews: [{author, avatarUrl?, rating10, comment?, source}] → draft.addReview。 */
    private boolean mergeReviews(AssetDraft draft, Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty()) return false;
        boolean added = false;
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Object author = m.get("author");
                Object rating10 = m.get("rating10");
                if (author == null || rating10!=null && !(rating10 instanceof Number)) continue;
                Object avatarUrl = m.get("avatarUrl");
                Object comment = m.get("comment");
                Object source = m.get("source");
                draft.addReview(String.valueOf(author),
                        avatarUrl != null ? String.valueOf(avatarUrl) : null,
                        rating10 instanceof Number n?n.intValue():null,
                        comment != null ? String.valueOf(comment) : null,
                        source != null ? String.valueOf(source) : "metadata-resolver");
                added = true;
            }
        }
        return added;
    }

    /** ratings: [{sourcePlatform, value, maxValue, count?}] → draft.addRating。 */
    private boolean mergeRatings(AssetDraft draft, Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty()) return false;
        boolean added = false;
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Object sourcePlatform = m.get("sourcePlatform");
                Object value = m.get("value");
                Object maxValue = m.get("maxValue");
                if (sourcePlatform == null || !(value instanceof Number v)) continue;
                Object count = m.get("count");
                draft.addRating(String.valueOf(sourcePlatform), v.doubleValue(),
                        maxValue instanceof Number mx ? mx.doubleValue() : 10.0,
                        count instanceof Number c ? c.longValue() : 0L);
                added = true;
            }
        }
        return added;
    }

    // ═══════════════════════════════════════
    //  类型转换
    // ═══════════════════════════════════════

    private String str(Object val) {
        return val != null ? val.toString() : null;
    }

    private Integer intVal(Object val) {
        if (val instanceof Number n) return n.intValue();
        if (val instanceof String s) {
            try { return Integer.parseInt(s.trim()); } catch (Exception ignored) {}
        }
        return null;
    }

    private Long longVal(Object val) {
        if (val instanceof Number n) return n.longValue();
        if (val instanceof String s) {
            try { return Long.parseLong(s.trim()); } catch (Exception ignored) {}
        }
        return null;
    }

    private BigDecimal bigDecimalVal(Object val) {
        if (val instanceof BigDecimal bd) return bd;
        if (val instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        if (val instanceof String s) {
            try { return new BigDecimal(s.trim()); } catch (Exception ignored) {}
        }
        return null;
    }
}
