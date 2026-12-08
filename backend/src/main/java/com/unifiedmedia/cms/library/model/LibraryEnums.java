package com.unifiedmedia.cms.library.model;

/**
 * 多存储资源库首包 A 使用的受限字符串取值集中处。
 * 实体沿用项目既有风格以 String 落库（与 AssetFile.publicationState 等一致），
 * 这里给出口径唯一的常量，避免魔法字符串扩散。
 */
public final class LibraryEnums {

    private LibraryEnums() {}

    /** media_library_directories.role：扫描来源 / 整理正式目标 / 资料正式位置。 */
    public static final class DirectoryRole {
        public static final String SOURCE = "SOURCE";
        public static final String TARGET = "TARGET";
        public static final String MEDIA_FORMAL = "MEDIA_FORMAL";
        private DirectoryRole() {}
    }

    /** 资料保存策略：长期保存 / 仅缓存（正式位置必须另行配置且可写）。 */
    public static final class Retention {
        public static final String LONG_TERM = "LONG_TERM";
        public static final String CACHE_ONLY = "CACHE_ONLY";
        private Retention() {}
    }

    /** 收藏版本组的组织方式。 */
    public static final class Organization {
        public static final String CHAPTERS = "CHAPTERS";
        public static final String PARTS = "PARTS";
        public static final String VOLUMES = "VOLUMES";
        public static final String OMNIBUS = "OMNIBUS";
        public static final String SINGLE = "SINGLE";
        private Organization() {}
    }

    public static final class SyncState {
        public static final String SYNCED = "SYNCED";
        public static final String PENDING_SYNC = "PENDING_SYNC";
        public static final String SYNC_FAILED = "SYNC_FAILED";
        public static final String CONFLICT = "CONFLICT";
        private SyncState() {}
    }

    public static final class GroupStatus {
        public static final String ACTIVE = "ACTIVE";
        public static final String PARTIAL = "PARTIAL";
        private GroupStatus() {}
    }

    public static final class CollectionFileRole {
        public static final String FORMAL_MEDIA = "FORMAL_MEDIA";
        public static final String DERIVED = "DERIVED";
        public static final String CACHE_COPY = "CACHE_COPY";
        private CollectionFileRole() {}
    }

    public static final class ScanTrigger {
        public static final String MANUAL = "MANUAL";
        public static final String RESCAN = "RESCAN";
        public static final String RESTORE = "RESTORE";
        private ScanTrigger() {}
    }

    public static final class IngestMode {
        public static final String IN_PLACE = "IN_PLACE";
        public static final String COPY = "COPY";
        public static final String MOVE = "MOVE";
        public static final String RESTORE = "RESTORE";
        private IngestMode() {}
    }

    public static final class ScanStatus {
        public static final String PENDING = "PENDING";
        public static final String RUNNING = "RUNNING";
        public static final String SUCCESS = "SUCCESS";
        public static final String PARTIAL = "PARTIAL";
        public static final String FAILED = "FAILED";
        public static final String CANCELLED = "CANCELLED";
        private ScanStatus() {}
    }

    public static final class ScanItemState {
        public static final String PENDING = "PENDING";
        public static final String PROCESSED = "PROCESSED";
        public static final String SKIPPED_UNCHANGED = "SKIPPED_UNCHANGED";
        public static final String FAILED = "FAILED";
        public static final String CANCELLED = "CANCELLED";
        private ScanItemState() {}
    }

    /** 扫描作业的库范围口径。 */
    public static final class ScanScope {
        public static final String LIBRARY = "LIBRARY";
        public static final String CROSS_LIBRARY = "CROSS_LIBRARY";
        private ScanScope() {}
    }

    /** 库设置 settings jsonb 的键，默认值集中在此（配置继承的库级落点）。 */
    public static final class SettingsKeys {
        public static final String DEFAULT_INGEST_MODE = "defaultIngestMode";
        public static final String COLLISION_AVOIDANCE = "collisionAvoidance";
        public static final String SCAN_RECURSIVE = "scanRecursive";
        public static final String CACHE_MAX_BYTES = "cacheMaxBytes";
        private SettingsKeys() {}
    }
}
