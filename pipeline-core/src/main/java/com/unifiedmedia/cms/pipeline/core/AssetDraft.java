package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import lombok.Getter;
import lombok.Setter;

import java.util.*;

/**
 * 资产草稿 — 纯内存 POJO，无任何 JPA 或数据库依赖。
 * <p>
 * 宿主将已验收的插件结果合并到草稿，并在固定流程的归属校验事务中保存。
 * 修改草稿本身不会自动持久化，也不赋予插件数据库访问能力。
 * <p>
 * <b>Smart Setter 规则（REQ-202606-L）：</b>
 * <ul>
 *   <li>标量字段 setXxx()：锁了不写 + 有值不覆盖</li>
 *   <li>标量字段 setXxxLock()：强制写 + 加锁（高可信度数据用）</li>
 *   <li>集合字段 addXxx()：锁了不写 + 去重</li>
 *   <li>集合字段 setXxxLock()：清空 pending + 写入 + 加锁</li>
 *   <li>集合字段 setXxxOverride()：清空 pending + 写入（不锁）</li>
 * </ul>
 * <p>
 * <b>字段分类：</b>
 * <ul>
 *   <li>基础字段 — 直接映射到 Asset 实体</li>
 *   <li>影子字段 (pending*) — 收集写入意图，sync 后清空</li>
 *   <li>快照字段 (current*) — 从已持久化实体中提取，供下游只读查询</li>
 * </ul>
 */
@Getter
public class AssetDraft {

    // ── 基础字段 ──
    private String title;
    /** True only for a persisted initial filename placeholder; never for inferred existing titles. */
    private boolean titleProvisional;

    public void setTitleProvisional(boolean provisional) { this.titleProvisional = provisional; }
    private String summary;
    private String originalTitle;
    private List<String> aliases;
    public void setAliasesDirect(List<String> values) { aliases=values==null?null:new ArrayList<>(values); }
    public void setAliases(List<String> values) {
        if(isFieldLocked("aliases"))return;
        // Jackson 会以 JSON null 调用 Bean setter（HTTP 采用报文允许缺省别名）；
        // null 必须按字段直设语义往返，不能在合并集合时 NPE 导致 500。
        if(values==null){aliases=null;return;}
        var merged=new LinkedHashSet<String>();
        if(aliases!=null)merged.addAll(aliases);
        merged.addAll(values);aliases=new ArrayList<>(merged);
    }
    public void setAliasesLock(List<String> values) { setAliasesDirect(values);lockedFields.add("aliases"); }

    private String coverUrl;
    /** 一句话标语/经典名句（晋江组件用"一句话简介"填充此字段） */
    private String tagline;
    private Integer publishYear;
    private String mediaType;

    // ── 影子字段：写入意图 ──
    private Set<String> pendingTagNames = new HashSet<>();
    private Set<String> pendingCategoryNames = new HashSet<>();
    /** Key = CreatorRole 枚举, Value = 名字列表 */
    private Map<CreatorRole, List<String>> pendingCreators = new EnumMap<>(CreatorRole.class);

    /** 待落库的章节/音轨/标记点 */
    private List<ChapterInfo> pendingTracks = new ArrayList<>();

    /** 待落库的评论 (Map keys: author, avatarUrl, rating, content, sourcePlatform) */
    private List<Map<String, Object>> pendingReviews = new ArrayList<>();

    /** 待落库的评分 (Map keys: sourcePlatform, ratingValue, maxValue, ratingCount) */
    private List<Map<String, Object>> pendingRatings = new ArrayList<>();

    /** 待落库的外部ID (Map keys: source, identifier, url) */
    private List<Map<String, String>> pendingExternalIds = new ArrayList<>();

    /** 待落库的角色 (Map keys: name, type, avatarUrl, description, source) */
    private List<Map<String, Object>> pendingCharacters = new ArrayList<>();

    // ── 快照字段：已持久化数据，供下游只读 ──
    private Set<String> currentTags = new HashSet<>();
    private Set<String> currentCategories = new HashSet<>();
    /** Key=CreatorRole 枚举, Value=名字列表，回写自 asset_creators */
    private Map<CreatorRole, List<String>> currentCreators = new EnumMap<>(CreatorRole.class);
    /** 回写自 media_tracks */
    private List<ChapterInfo> currentTracks = new ArrayList<>();
    /** 回写自 media_reviews */
    private List<Map<String, Object>> currentReviews = new ArrayList<>();
    /** 回写自 media_ratings */
    private List<Map<String, Object>> currentRatings = new ArrayList<>();
    /** 回写自 asset_characters */
    private List<Map<String, Object>> currentCharacters = new ArrayList<>();

    // ── 字段锁（从实体同步，节点据此判断是否允许覆盖）──
    private Set<String> lockedFields = new HashSet<>();

    /** PLUGIN-03C 四：全本自动化锁（镜像 Asset.automationLocked；true 时所有自动元数据写入被阻止）。 */
    @Setter
    @Getter
    private boolean automationLocked;

    // ── 数据来源标记 ──
    private DataSource dataSource = DataSource.PIPELINE;

    /** Whether this draft was populated by manual search (not automated pipeline). */
    public boolean isManualOverride() {
        return dataSource == DataSource.MANUAL;
    }

    public enum DataSource {
        PIPELINE,
        MANUAL
    }

    // ═══════════════════════════════════════
    //  字段缺失判断辅助方法
    // ═══════════════════════════════════════

    /** 标题是否缺失（null 或空白） */
    public boolean isTitleMissing() {
        return title == null || title.isBlank();
    }

    /** 简介是否缺失 */
    public boolean isSummaryMissing() {
        return summary == null || summary.isBlank();
    }

    /** 作者是否缺失（pending + current 均无） */
    public boolean isAuthorMissing() {
        return (pendingCreators == null || pendingCreators.getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty())
                && (currentCreators == null || currentCreators.getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty());
    }

    /**
     * 获取作者名（pending 优先，fallback 到 current）。
     * <p>
     * ★ D-4 修复：JjwxcScraperNode 等节点需要读取作者信息进行搜索匹配，
     * 但 ChapterParserNode 通过 addCreator() 写的是 pendingCreators，
     * currentCreators 从数据库回写（新资产为空）。
     * 此方法合并两者，优先取 pending（最新写入）。
     *
     * @return 作者名，或 null（无作者时）
     */
    public String getAuthor() {
        List<String> pending = pendingCreators.getOrDefault(CreatorRole.AUTHOR, List.of());
        if (!pending.isEmpty()) return pending.get(0);
        List<String> current = currentCreators.getOrDefault(CreatorRole.AUTHOR, List.of());
        if (!current.isEmpty()) return current.get(0);
        return null;
    }

    /** 标签是否缺失（pending + current 均无） */
    public boolean isTagsMissing() {
        return (pendingTagNames == null || pendingTagNames.isEmpty())
                && (currentTags == null || currentTags.isEmpty());
    }

    /** 分类是否缺失（pending + current 均无） */
    public boolean isCategoriesMissing() {
        return (pendingCategoryNames == null || pendingCategoryNames.isEmpty())
                && (currentCategories == null || currentCategories.isEmpty());
    }

    /** 角色是否缺失（pending + current 均无） */
    public boolean isCharactersMissing() {
        return (pendingCharacters == null || pendingCharacters.isEmpty())
                && (currentCharacters == null || currentCharacters.isEmpty());
    }

    // ═══════════════════════════════════════
    //  Smart Setter — 标量字段
    // ═══════════════════════════════════════

    /** 普通赋值：锁了不写，已有值不覆盖 */
    public void setTitle(String title) {
        if (isFieldLocked("title")) return;
        if (this.title != null && !this.title.isBlank()) return;
        this.title = title;
        this.titleProvisional = false;
    }

    /** 锁赋值：强制写 + 加锁（高可信度数据用） */
    public void setTitleLock(String title) {
        this.title = title;
        this.titleProvisional = false;
        this.lockedFields.add("title");
    }

    public void setSummary(String summary) {
        if (isFieldLocked("summary")) return;
        if (this.summary != null && !this.summary.isBlank()) return;
        this.summary = summary;
    }

    public void setSummaryLock(String summary) {
        this.summary = summary;
        this.lockedFields.add("summary");
    }

    public void setCoverUrl(String coverUrl) {
        if (isFieldLocked("coverUrl")) return;
        if (this.coverUrl != null && !this.coverUrl.isBlank()) return;
        this.coverUrl = coverUrl;
    }

    public void setCoverUrlLock(String coverUrl) {
        this.coverUrl = coverUrl;
        this.lockedFields.add("coverUrl");
    }

    public void setTagline(String tagline) {
        if (isFieldLocked("tagline")) return;
        if (this.tagline != null && !this.tagline.isBlank()) return;
        this.tagline = tagline;
    }

    public void setTaglineLock(String tagline) {
        this.tagline = tagline;
        this.lockedFields.add("tagline");
    }

    public void setPublishYear(Integer publishYear) {
        if (isFieldLocked("publishYear")) return;
        if (this.publishYear != null) return;
        this.publishYear = publishYear;
    }

    public void setPublishYearLock(Integer publishYear) {
        this.publishYear = publishYear;
        this.lockedFields.add("publishYear");
    }

    /** mediaType 不参与锁机制（格式由系统推断，不涉及多节点竞争） */
    public void setMediaType(String mediaType) {
        this.mediaType = mediaType;
    }

    // ═══════════════════════════════════════
    //  Smart Setter — 集合字段（影子字段）
    // ═══════════════════════════════════════

    /** 合并追加：锁了不写，去重 */
    public void addTag(String name) {
        if (name == null || name.isBlank()) return;
        if (isFieldLocked("tags")) return;
        name = name.trim();
        Set<String> existing = new HashSet<>();
        if (currentTags != null) existing.addAll(currentTags);
        if (pendingTagNames != null) existing.addAll(pendingTagNames);
        if (!existing.contains(name)) {
            this.pendingTagNames.add(name);
        }
    }

    /** 合并追加：锁了不写，去重 */
    public void addCategory(String name) {
        if (name == null || name.isBlank()) return;
        if (isFieldLocked("categories")) return;
        name = name.trim();
        Set<String> existing = new HashSet<>();
        if (currentCategories != null) existing.addAll(currentCategories);
        if (pendingCategoryNames != null) existing.addAll(pendingCategoryNames);
        if (!existing.contains(name)) {
            this.pendingCategoryNames.add(name);
        }
    }

    /** 合并追加：锁了不写，去重 */
    public void addCreator(CreatorRole role, String name) {
        if (role == null || name == null || name.isBlank()) return;
        if (isFieldLocked("creators")) return;
        name = name.trim();
        List<String> existing = currentCreators.getOrDefault(role, List.of());
        List<String> pending = pendingCreators.getOrDefault(role, List.of());
        Set<String> all = new HashSet<>();
        all.addAll(existing);
        all.addAll(pending);
        if (!all.contains(name)) {
            this.pendingCreators.computeIfAbsent(role, k -> new ArrayList<>()).add(name);
        }
    }

    /** 覆盖 + 锁：清空 pending + 写入新值 + 加锁 */
    public void setTagsLock(Set<String> tags) {
        this.pendingTagNames.clear();
        if (tags != null) {
            for (String t : tags) {
                if (t != null && !t.isBlank()) this.pendingTagNames.add(t.trim());
            }
        }
        this.lockedFields.add("tags");
    }

    /** 覆盖（不锁）：清空 pending + 写入新值 */
    public void setTagsOverride(Set<String> tags) {
        this.pendingTagNames.clear();
        if (tags != null) {
            for (String t : tags) {
                if (t != null && !t.isBlank()) this.pendingTagNames.add(t.trim());
            }
        }
    }

    /** 覆盖 + 锁：清空 pending + 写入新值 + 加锁 */
    public void setCategoriesLock(Set<String> categories) {
        this.pendingCategoryNames.clear();
        if (categories != null) {
            for (String c : categories) {
                if (c != null && !c.isBlank()) this.pendingCategoryNames.add(c.trim());
            }
        }
        this.lockedFields.add("categories");
    }

    /** 覆盖（不锁）：清空 pending + 写入新值 */
    public void setCategoriesOverride(Set<String> categories) {
        this.pendingCategoryNames.clear();
        if (categories != null) {
            for (String c : categories) {
                if (c != null && !c.isBlank()) this.pendingCategoryNames.add(c.trim());
            }
        }
    }

    // ═══════════════════════════════════════
    //  其他影子字段操作方法（不参与锁）
    // ═══════════════════════════════════════

    public void addReview(String author, String avatarUrl, Integer rating,
                          String content, String sourcePlatform) {
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("author", author);
        review.put("avatarUrl", avatarUrl);
        review.put("rating", rating);
        review.put("content", content);
        review.put("sourcePlatform", sourcePlatform);
        pendingReviews.add(review);
    }

    /**
     * 添加评分到待落库列表。
     * @param sourcePlatform 来源平台（如 "jjwxc"）
     * @param ratingValue 评分值（如 9.6）
     * @param maxValue 满分值（如 10.0）
     * @param ratingCount 评分人数
     */
    public void addRating(String sourcePlatform, Double ratingValue, Double maxValue, Long ratingCount) {
        Map<String, Object> rating = new LinkedHashMap<>();
        rating.put("sourcePlatform", sourcePlatform);
        rating.put("ratingValue", ratingValue);
        rating.put("maxValue", maxValue);
        rating.put("ratingCount", ratingCount);
        pendingRatings.add(rating);
    }

    /**
     * 添加外部ID到待落库列表。
     * @param source 来源平台（如 "jjwxc"）
     * @param identifier 平台内唯一标识（如 "3676002"）
     * @param url 源站URL（如 "https://www.jjwxc.net/onebook.php?novelid=3676002"）
     */
    public void addExternalId(String source, String identifier, String url) {
        Map<String, String> extId = new LinkedHashMap<>();
        extId.put("source", source);
        extId.put("identifier", identifier);
        extId.put("url", url);
        pendingExternalIds.add(extId);
    }

    /**
     * 添加角色到待落库列表。
     * @param name 角色名（如 "桑稚"）
     * @param type 角色类型（如 "PROTAGONIST"、"SUPPORTING"）
     * @param source 来源平台（如 "jjwxc"）
     */
    public void addCharacter(String name, String type, String source) {
        addCharacter(name, type, null, null, source);
    }

    /**
     * 添加角色到待落库列表（完整版）。
     */
    public void addCharacter(String name, String type, String avatarUrl,
                             String description, String source) {
        if (name == null || name.isBlank() || type == null) return;
        Map<String, Object> character = new LinkedHashMap<>();
        character.put("name", name.trim());
        character.put("type", type);
        character.put("avatarUrl", avatarUrl);
        character.put("description", description);
        character.put("source", source);
        pendingCharacters.add(character);
    }

    /** 添加章节/音轨到待落库列表，trackIndex 从当前 size+1 开始 */
    public void addTrack(String title, int lineNumber) {
        if (title == null || title.isBlank()) return;
        this.pendingTracks.add(new ChapterInfo(title, lineNumber, 0, "TXT"));
    }

    /**
     * 获取所有章节/音轨（已持久化 + 待落库的合并列表）。
     * <p>
     * 供下游节点（如 TxtToEpubNode）读取完整的章节列表。
     * currentTracks 从数据库回写，pendingTracks 由上游节点（如 ChapterParserNode）写入。
     * 两者合并才是完整的章节列表。
     *
     * @return 不可修改的合并列表；如果两者都为空则返回空列表
     */
    public List<ChapterInfo> getAllTracks() {
        if (pendingTracks.isEmpty()) return currentTracks.isEmpty()
                ? List.of()
                : List.copyOf(currentTracks);
        if (currentTracks.isEmpty()) return List.copyOf(pendingTracks);
        List<ChapterInfo> merged = new ArrayList<>(currentTracks.size() + pendingTracks.size());
        merged.addAll(currentTracks);
        merged.addAll(pendingTracks);
        return merged;
    }

    // ═══════════════════════════════════════
    //  字段锁查询
    // ═══════════════════════════════════════

    public boolean isFieldLocked(String fieldName) {
        return lockedFields != null && lockedFields.contains(fieldName);
    }

    // ═══════════════════════════════════════
    //  Lombok 不生成的 setter（需要直接设值，绕过 Smart Setter）
    //  — 仅供 Mapper / Synchronizer 等框架代码使用
    // ═══════════════════════════════════════

    /** 直接设值，绕过锁检查和有值不覆盖。仅供 Mapper 使用。 */
    public void setLockedFields(Set<String> lockedFields) {
        this.lockedFields = lockedFields;
    }

    /** 直接设值。仅供 Mapper / Orchestrator 使用。 */
    public void setDataSource(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** 直接设值。仅供 Mapper 使用（重建 Draft 时需要强制写入已有值）。 */
    public void setTitleDirect(String title) {
        this.title = title;
        this.titleProvisional = false;
    }

    /** 直接设值。仅供 Mapper 使用。 */
    public void setSummaryDirect(String summary) {
        this.summary = summary;
    }
    public void setOriginalTitleDirect(String value) { originalTitle=value; }
    public void setOriginalTitle(String value) {
        if(isFieldLocked("originalTitle") || originalTitle!=null&&!originalTitle.isBlank()) return;
        originalTitle=value;
    }
    public void setOriginalTitleLock(String value) { originalTitle=value;lockedFields.add("originalTitle"); }

    /** 直接设值。仅供 Mapper 使用。 */
    public void setCoverUrlDirect(String coverUrl) {
        this.coverUrl = coverUrl;
    }

    /** 直接设值。仅供 Mapper 使用。 */
    public void setTaglineDirect(String tagline) {
        this.tagline = tagline;
    }

    /** 直接设值。仅供 Mapper 使用。 */
    public void setPublishYearDirect(Integer publishYear) {
        this.publishYear = publishYear;
    }

    // ═══════════════════════════════════════
    //  快照字段 setter — 仅供 Mapper 使用（重建 Draft 时从 Entity 回写）
    // ═══════════════════════════════════════

    public void setCurrentTags(Set<String> currentTags) { this.currentTags = currentTags; }
    public void setCurrentCategories(Set<String> currentCategories) { this.currentCategories = currentCategories; }
    public void setCurrentCreators(Map<CreatorRole, List<String>> currentCreators) { this.currentCreators = currentCreators; }
    public void setCurrentTracks(List<ChapterInfo> currentTracks) { this.currentTracks = currentTracks; }
    public void setCurrentReviews(List<Map<String, Object>> currentReviews) { this.currentReviews = currentReviews; }
    public void setCurrentRatings(List<Map<String, Object>> currentRatings) { this.currentRatings = currentRatings; }
    public void setCurrentCharacters(List<Map<String, Object>> currentCharacters) { this.currentCharacters = currentCharacters; }
}
