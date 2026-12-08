package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * REQ-202606-L Step 1: AssetDraft Smart Setter 单元测试。
 * <p>
 * 测试范围：
 * - 标量字段：锁检查 + 有值不覆盖 + setXxxLock 强制写+加锁
 * - 集合字段：锁检查 + 去重 + setXxxLock/setXxxOverride
 * - Direct setter：绕过 Smart Setter，Mapper 用
 */
class AssetDraftSmartSetterTest {

    private AssetDraft draft;

    @BeforeEach
    void setUp() {
        draft = new AssetDraft();
    }

    // ═══════════════════════════════════════
    //  标量字段 Smart Setter
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("标量字段：有值不覆盖")
    class ScalarNoOverwrite {

        @Test
        @DisplayName("title: 空值可写入")
        void titleEmptyCanBeWritten() {
            draft.setTitle("三体");
            assertEquals("三体", draft.getTitle());
        }

        @Test
        @DisplayName("title: 有值不覆盖")
        void titleExistingNotOverwritten() {
            draft.setTitle("三体");
            draft.setTitle("流浪地球");
            assertEquals("三体", draft.getTitle());
        }

        @Test
        @DisplayName("title: blank 不算有值，可以覆盖")
        void titleBlankCanBeOverwritten() {
            draft.setTitleDirect("");
            draft.setTitle("三体");
            assertEquals("三体", draft.getTitle());
        }

        @Test
        @DisplayName("summary: 有值不覆盖")
        void summaryExistingNotOverwritten() {
            draft.setSummary("已有简介");
            draft.setSummary("新简介");
            assertEquals("已有简介", draft.getSummary());
        }

        @Test
        @DisplayName("coverUrl: 有值不覆盖")
        void coverUrlExistingNotOverwritten() {
            draft.setCoverUrl("https://old.jpg");
            draft.setCoverUrl("https://new.jpg");
            assertEquals("https://old.jpg", draft.getCoverUrl());
        }

        @Test
        @DisplayName("tagline: 有值不覆盖")
        void taglineExistingNotOverwritten() {
            draft.setTagline("已有标语");
            draft.setTagline("新标语");
            assertEquals("已有标语", draft.getTagline());
        }

        @Test
        @DisplayName("publishYear: 有值不覆盖（Integer）")
        void publishYearExistingNotOverwritten() {
            draft.setPublishYear(2020);
            draft.setPublishYear(2025);
            assertEquals(2020, draft.getPublishYear());
        }
    }

    @Nested
    @DisplayName("标量字段：锁检查")
    class ScalarLockCheck {

        @Test
        @DisplayName("title: 锁了不写")
        void titleLockedNotWritten() {
            draft.getLockedFields().add("title");
            draft.setTitle("三体");
            assertNull(draft.getTitle());
        }

        @Test
        @DisplayName("summary: 锁了不写")
        void summaryLockedNotWritten() {
            draft.getLockedFields().add("summary");
            draft.setSummary("简介");
            assertNull(draft.getSummary());
        }

        @Test
        @DisplayName("coverUrl: 锁了不写")
        void coverUrlLockedNotWritten() {
            draft.getLockedFields().add("coverUrl");
            draft.setCoverUrl("https://img.jpg");
            assertNull(draft.getCoverUrl());
        }

        @Test
        @DisplayName("tagline: 锁了不写")
        void taglineLockedNotWritten() {
            draft.getLockedFields().add("tagline");
            draft.setTagline("标语");
            assertNull(draft.getTagline());
        }

        @Test
        @DisplayName("publishYear: 锁了不写")
        void publishYearLockedNotWritten() {
            draft.getLockedFields().add("publishYear");
            draft.setPublishYear(2020);
            assertNull(draft.getPublishYear());
        }
    }

    @Nested
    @DisplayName("标量字段：setXxxLock 强制写+加锁")
    class ScalarLockSetter {

        @Test
        @DisplayName("setTitleLock: 强制写+加锁")
        void setTitleLock() {
            draft.setTitle("低可信标题");
            draft.setTitleLock("晋江标题");
            assertEquals("晋江标题", draft.getTitle());
            assertTrue(draft.isFieldLocked("title"));
        }

        @Test
        @DisplayName("setTitleLock: 即使字段已锁也强制覆盖")
        void setTitleLockOverridesLock() {
            draft.getLockedFields().add("title");
            draft.setTitleLock("新锁标题");
            assertEquals("新锁标题", draft.getTitle());
            assertTrue(draft.isFieldLocked("title"));
        }

        @Test
        @DisplayName("setSummaryLock: 强制写+加锁")
        void setSummaryLock() {
            draft.setSummaryLock("晋江简介");
            assertEquals("晋江简介", draft.getSummary());
            assertTrue(draft.isFieldLocked("summary"));
        }

        @Test
        @DisplayName("setCoverUrlLock: 强制写+加锁")
        void setCoverUrlLock() {
            draft.setCoverUrlLock("https://jjwxc.jpg");
            assertEquals("https://jjwxc.jpg", draft.getCoverUrl());
            assertTrue(draft.isFieldLocked("coverUrl"));
        }

        @Test
        @DisplayName("setTaglineLock: 强制写+加锁")
        void setTaglineLock() {
            draft.setTaglineLock("晋江标语");
            assertEquals("晋江标语", draft.getTagline());
            assertTrue(draft.isFieldLocked("tagline"));
        }

        @Test
        @DisplayName("setPublishYearLock: 强制写+加锁")
        void setPublishYearLock() {
            draft.setPublishYear(2020);
            draft.setPublishYearLock(2025);
            assertEquals(2025, draft.getPublishYear());
            assertTrue(draft.isFieldLocked("publishYear"));
        }

        @Test
        @DisplayName("锁后普通 setter 无法写入")
        void lockPreventsNormalSetter() {
            draft.setTitleLock("晋江标题");
            draft.setTitle("低可信来源标题");
            assertEquals("晋江标题", draft.getTitle());
        }
    }

    @Nested
    @DisplayName("标量字段：setXxxDirect 绕过 Smart Setter")
    class DirectSetter {

        @Test
        @DisplayName("setTitleDirect: 绕过锁和有值不覆盖")
        void setTitleDirect() {
            draft.setTitleLock("锁标题");
            draft.setTitleDirect("直接标题");
            assertEquals("直接标题", draft.getTitle());
            // 锁仍然保留（Direct 不改变锁状态）
            assertTrue(draft.isFieldLocked("title"));
        }

        @Test
        @DisplayName("setSummaryDirect: 绕过有值不覆盖")
        void setSummaryDirect() {
            draft.setSummary("旧简介");
            draft.setSummaryDirect("新简介");
            assertEquals("新简介", draft.getSummary());
        }
    }

    // ═══════════════════════════════════════
    //  集合字段 Smart Setter
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("集合字段：addTag/addCategory 去重")
    class CollectionDedup {

        @Test
        @DisplayName("addTag: 去重 — 重复不添加")
        void addTagDedup() {
            draft.addTag("科幻");
            draft.addTag("科幻");
            assertEquals(1, draft.getPendingTagNames().size());
            assertTrue(draft.getPendingTagNames().contains("科幻"));
        }

        @Test
        @DisplayName("addTag: 与 currentTags 去重")
        void addTagDedupWithCurrent() {
            draft.getCurrentTags().add("科幻");
            draft.addTag("科幻");
            assertFalse(draft.getPendingTagNames().contains("科幻"));
        }

        @Test
        @DisplayName("addTag: 新值可添加")
        void addTagNewValue() {
            draft.getCurrentTags().add("科幻");
            draft.addTag("玄幻");
            assertTrue(draft.getPendingTagNames().contains("玄幻"));
            assertFalse(draft.getPendingTagNames().contains("科幻"));
        }

        @Test
        @DisplayName("addCategory: 去重")
        void addCategoryDedup() {
            draft.addCategory("都市");
            draft.addCategory("都市");
            assertEquals(1, draft.getPendingCategoryNames().size());
        }

        @Test
        @DisplayName("addCategory: 与 currentCategories 去重")
        void addCategoryDedupWithCurrent() {
            draft.getCurrentCategories().add("都市");
            draft.addCategory("都市");
            assertFalse(draft.getPendingCategoryNames().contains("都市"));
        }

        @Test
        @DisplayName("addCreator: 去重")
        void addCreatorDedup() {
            draft.addCreator(CreatorRole.AUTHOR, "刘慈欣");
            draft.addCreator(CreatorRole.AUTHOR, "刘慈欣");
            assertEquals(1, draft.getPendingCreators().get(CreatorRole.AUTHOR).size());
        }

        @Test
        @DisplayName("addCreator: 与 currentCreators 去重")
        void addCreatorDedupWithCurrent() {
            draft.getCurrentCreators().put(CreatorRole.AUTHOR, List.of("刘慈欣"));
            draft.addCreator(CreatorRole.AUTHOR, "刘慈欣");
            assertFalse(draft.getPendingCreators().containsKey(CreatorRole.AUTHOR));
        }
    }

    @Nested
    @DisplayName("集合字段：锁检查")
    class CollectionLockCheck {

        @Test
        @DisplayName("addTag: tags 锁了不写")
        void addTagLocked() {
            draft.getLockedFields().add("tags");
            draft.addTag("科幻");
            assertTrue(draft.getPendingTagNames().isEmpty());
        }

        @Test
        @DisplayName("addCategory: categories 锁了不写")
        void addCategoryLocked() {
            draft.getLockedFields().add("categories");
            draft.addCategory("都市");
            assertTrue(draft.getPendingCategoryNames().isEmpty());
        }

        @Test
        @DisplayName("addCreator: creators 锁了不写")
        void addCreatorLocked() {
            draft.getLockedFields().add("creators");
            draft.addCreator(CreatorRole.AUTHOR, "刘慈欣");
            assertFalse(draft.getPendingCreators().containsKey(CreatorRole.AUTHOR));
        }
    }

    @Nested
    @DisplayName("集合字段：setXxxLock / setXxxOverride")
    class CollectionLockAndOverride {

        @Test
        @DisplayName("setCategoriesLock: 清空 pending + 写入 + 加锁")
        void setCategoriesLock() {
            draft.addCategory("旧分类");
            Set<String> newCats = Set.of("百合", "都市");
            draft.setCategoriesLock(newCats);
            assertTrue(draft.getPendingCategoryNames().contains("百合"));
            assertTrue(draft.getPendingCategoryNames().contains("都市"));
            assertFalse(draft.getPendingCategoryNames().contains("旧分类"));
            assertTrue(draft.isFieldLocked("categories"));
        }

        @Test
        @DisplayName("setCategoriesOverride: 清空 pending + 写入（不锁）")
        void setCategoriesOverride() {
            draft.addCategory("旧分类");
            Set<String> newCats = Set.of("百合", "都市");
            draft.setCategoriesOverride(newCats);
            assertTrue(draft.getPendingCategoryNames().contains("百合"));
            assertTrue(draft.getPendingCategoryNames().contains("都市"));
            assertFalse(draft.isFieldLocked("categories"));
        }

        @Test
        @DisplayName("setTagsLock: 清空 pending + 写入 + 加锁")
        void setTagsLock() {
            draft.addTag("旧标签");
            Set<String> newTags = Set.of("穿越", "修仙");
            draft.setTagsLock(newTags);
            assertTrue(draft.getPendingTagNames().contains("穿越"));
            assertTrue(draft.getPendingTagNames().contains("修仙"));
            assertFalse(draft.getPendingTagNames().contains("旧标签"));
            assertTrue(draft.isFieldLocked("tags"));
        }

        @Test
        @DisplayName("setTagsOverride: 清空 pending + 写入（不锁）")
        void setTagsOverride() {
            draft.addTag("旧标签");
            Set<String> newTags = Set.of("穿越", "修仙");
            draft.setTagsOverride(newTags);
            assertTrue(draft.getPendingTagNames().contains("穿越"));
            assertTrue(draft.getPendingTagNames().contains("修仙"));
            assertFalse(draft.isFieldLocked("tags"));
        }

        @Test
        @DisplayName("锁后 addCategory 不写")
        void addCategoryAfterLock() {
            draft.setCategoriesLock(Set.of("都市"));
            draft.addCategory("仙侠");
            assertFalse(draft.getPendingCategoryNames().contains("仙侠"));
        }
    }

    // ═══════════════════════════════════════
    //  dataSource（dataTier 已随 PLUGIN-02A 删除 —— 无生产写入者）
    // ═══════════════════════════════════════

    @Test
    @DisplayName("dataSource 默认 PIPELINE")
    void dataSourceDefault() {
        assertEquals(AssetDraft.DataSource.PIPELINE, draft.getDataSource());
    }

    @Test
    @DisplayName("dataSource 设置 MANUAL → isManualOverride=true")
    void dataSourceManual() {
        draft.setDataSource(AssetDraft.DataSource.MANUAL);
        assertTrue(draft.isManualOverride());
    }

    // ═══════════════════════════════════════
    //  isXxxMissing() 辅助方法
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("isXxxMissing() 辅助方法")
    class MissingCheckHelpers {

        @Test
        @DisplayName("isTitleMissing: null → true")
        void titleNull() {
            assertTrue(draft.isTitleMissing());
        }

        @Test
        @DisplayName("isTitleMissing: blank → true")
        void titleBlank() {
            draft.setTitleDirect("");
            assertTrue(draft.isTitleMissing());
        }

        @Test
        @DisplayName("isTitleMissing: 有值 → false")
        void titlePresent() {
            draft.setTitle("三体");
            assertFalse(draft.isTitleMissing());
        }

        @Test
        @DisplayName("isSummaryMissing: null → true, 有值 → false")
        void summaryMissing() {
            assertTrue(draft.isSummaryMissing());
            draft.setSummary("简介");
            assertFalse(draft.isSummaryMissing());
        }

        @Test
        @DisplayName("isAuthorMissing: 无作者 → true, pending有 → false, current有 → false")
        void authorMissing() {
            assertTrue(draft.isAuthorMissing());
            draft.addCreator(CreatorRole.AUTHOR, "刘慈欣");
            assertFalse(draft.isAuthorMissing());
        }

        @Test
        @DisplayName("isAuthorMissing: currentCreators 有作者 → false")
        void authorInCurrent() {
            draft.getCurrentCreators().put(CreatorRole.AUTHOR, List.of("刘慈欣"));
            assertFalse(draft.isAuthorMissing());
        }

        @Test
        @DisplayName("isTagsMissing: 无标签 → true, pending有 → false, current有 → false")
        void tagsMissing() {
            assertTrue(draft.isTagsMissing());
            draft.addTag("科幻");
            assertFalse(draft.isTagsMissing());
        }

        @Test
        @DisplayName("isTagsMissing: currentTags 有标签 → false")
        void tagsInCurrent() {
            draft.getCurrentTags().add("科幻");
            assertFalse(draft.isTagsMissing());
        }

        @Test
        @DisplayName("isCategoriesMissing: 无分类 → true, pending有 → false")
        void categoriesMissing() {
            assertTrue(draft.isCategoriesMissing());
            draft.addCategory("都市");
            assertFalse(draft.isCategoriesMissing());
        }

        @Test
        @DisplayName("isCategoriesMissing: currentCategories 有分类 → false")
        void categoriesInCurrent() {
            draft.getCurrentCategories().add("都市");
            assertFalse(draft.isCategoriesMissing());
        }

        @Test
        @DisplayName("isCharactersMissing: 无角色 → true, pending有 → false")
        void charactersMissing() {
            assertTrue(draft.isCharactersMissing());
            draft.addCharacter("叶文洁", "PROTAGONIST", "test");
            assertFalse(draft.isCharactersMissing());
        }

        @Test
        @DisplayName("isCharactersMissing: currentCharacters 有角色 → false")
        void charactersInCurrent() {
            draft.getCurrentCharacters().add(Map.of("name", "叶文洁"));
            assertFalse(draft.isCharactersMissing());
        }
    }

    // ═══════════════════════════════════════
    //  综合场景
    // ═══════════════════════════════════════

    @Test
    @DisplayName("高可信来源 → 锁 → 低可信来源无法覆盖")
    void trustedSourceLockBlocksLowerConfidenceSource() {
        // 晋江刮削成功
        draft.setTitleLock("偷偷藏不俗");
        draft.setSummaryLock("晋江简介");
        draft.setCoverUrlLock("https://jjwxc-cover.jpg");

        // 另一个低可信来源尝试覆盖
        draft.setTitle("低可信来源标题");
        draft.setSummary("低可信来源简介");
        draft.setCoverUrl("https://catalog.example/cover.jpg");

        assertEquals("偷偷藏不俗", draft.getTitle());
        assertEquals("晋江简介", draft.getSummary());
        assertEquals("https://jjwxc-cover.jpg", draft.getCoverUrl());
    }

    // ═══════════════════════════════════════
    //  getAllTracks()
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("getAllTracks(): 合并 currentTracks + pendingTracks")
    class GetAllTracksTest {

        @Test
        @DisplayName("两者都为空 → 返回空列表")
        void bothEmpty() {
            assertTrue(draft.getAllTracks().isEmpty());
        }

        @Test
        @DisplayName("只有 pendingTracks → 返回 pendingTracks")
        void onlyPending() {
            draft.addTrack("第一章", 10);
            draft.addTrack("第二章", 50);
            List<ChapterInfo> tracks = draft.getAllTracks();
            assertEquals(2, tracks.size());
            assertEquals("第一章", tracks.get(0).title());
            assertEquals("第二章", tracks.get(1).title());
        }

        @Test
        @DisplayName("只有 currentTracks → 返回 currentTracks")
        void onlyCurrent() {
            draft.setCurrentTracks(List.of(
                    new ChapterInfo("第一章", 10, 0, "TXT"),
                    new ChapterInfo("第二章", 50, 0, "TXT")
            ));
            List<ChapterInfo> tracks = draft.getAllTracks();
            assertEquals(2, tracks.size());
            assertEquals("第一章", tracks.get(0).title());
        }

        @Test
        @DisplayName("两者都有 → 合并列表")
        void bothPresent() {
            draft.setCurrentTracks(List.of(
                    new ChapterInfo("第一章", 10, 0, "TXT")
            ));
            draft.addTrack("第二章", 50);
            draft.addTrack("第三章", 100);
            List<ChapterInfo> tracks = draft.getAllTracks();
            assertEquals(3, tracks.size());
            assertEquals("第一章", tracks.get(0).title());
            assertEquals("第二章", tracks.get(1).title());
            assertEquals("第三章", tracks.get(2).title());
        }

        @Test
        @DisplayName("返回的列表不可修改")
        void immutableResult() {
            draft.addTrack("第一章", 10);
            List<ChapterInfo> tracks = draft.getAllTracks();
            assertThrows(UnsupportedOperationException.class, () -> tracks.add(new ChapterInfo("test", 1, 0, "TXT")));
        }
    }

    // ═══════════════════════════════════════
    //  getAuthor()
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("getAuthor(): 合并 pending + current")
    class GetAuthorTest {

        @Test
        @DisplayName("两者都为空 → null")
        void bothEmpty() {
            assertNull(draft.getAuthor());
        }

        @Test
        @DisplayName("只有 pending → 返回 pending 作者")
        void onlyPending() {
            draft.addCreator(CreatorRole.AUTHOR, "蓝汐");
            assertEquals("蓝汐", draft.getAuthor());
        }

        @Test
        @DisplayName("只有 current → 返回 current 作者")
        void onlyCurrent() {
            draft.getCurrentCreators().put(CreatorRole.AUTHOR, List.of("刘慈欣"));
            assertEquals("刘慈欣", draft.getAuthor());
        }

        @Test
        @DisplayName("两者都有 → pending 优先")
        void bothPresent() {
            draft.getCurrentCreators().put(CreatorRole.AUTHOR, List.of("旧作者"));
            draft.addCreator(CreatorRole.AUTHOR, "新作者");
            assertEquals("新作者", draft.getAuthor());
        }
    }
}
