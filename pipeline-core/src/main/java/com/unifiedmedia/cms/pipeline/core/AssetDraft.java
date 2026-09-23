package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import lombok.Data;

import java.util.*;

/**
 * 资产草稿 — 纯内存 POJO，无任何 JPA 或数据库依赖。
 * <p>
 * 插件开发者在 {@code execute()} 中修改此对象的字段或调用影子方法（addTag 等），
 * 并在节点上声明 {@link EntityDataOperator}，底层 Orchestrator 会自动完成持久化。
 * <p>
 * <b>字段分类：</b>
 * <ul>
 *   <li>基础字段 — 直接映射到 Asset 实体</li>
 *   <li>影子字段 (pending*) — 收集写入意图，sync 后清空</li>
 *   <li>快照字段 (current*) — 从已持久化实体中提取，供下游只读查询</li>
 * </ul>
 */
@Data
public class AssetDraft {

    // ── 基础字段 ──
    private String title;
    private String summary;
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

    // ── 影子字段操作方法 ──

    public void addTag(String name) {
        if (name != null && !name.isBlank()) this.pendingTagNames.add(name.trim());
    }

    public void addCategory(String name) {
        if (name != null && !name.isBlank()) this.pendingCategoryNames.add(name.trim());
    }

    public void addCreator(CreatorRole role, String name) {
        if (role == null || name == null || name.isBlank()) return;
        this.pendingCreators.computeIfAbsent(role, k -> new ArrayList<>()).add(name.trim());
    }

    /** 添加章节/音轨到待落库列表，trackIndex 从当前 size+1 开始 */
    public void addTrack(String title, int lineNumber) {
        if (title == null || title.isBlank()) return;
        this.pendingTracks.add(new ChapterInfo(title, lineNumber, 0, "TXT"));
    }

    // ── 字段锁查询 ──

    public boolean isFieldLocked(String fieldName) {
        return lockedFields.contains(fieldName);
    }
}
