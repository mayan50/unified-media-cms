package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 全局统一资产角色枚举 — 取缔所有魔法字符串。
 * <p>
 * 主体文件角色：ORIGINAL_SOURCE, EPUB_CONVERTED<br>
 * 附件角色：COVER, BACKDROP, THUMBNAIL, LOGO, BANNER, TRAILER, SUBTITLE, LYRIC,
 *           AUDIO_TRACK, THEME_SONG, NFO_META, BOOKLET, ATTACHMENT
 * <p>
 * 每个角色绑定碰撞策略({@link CollisionPolicy})，消灭 VfsSaveExecutor 中的硬编码判断。
 */
@Getter
@RequiredArgsConstructor
public enum AssetRole {

    // ── 主体文件 ──
    ORIGINAL_SOURCE("原始文件", true, null, null, CollisionPolicy.OVERWRITE),
    /** PLUGIN-01B：规范化的转换后文档（如 TXT→EPUB；与 EPUB_CONVERTED 同义，保留旧值兼容历史数据） */
    CONVERTED_DOCUMENT("转换文档", true, null, null, CollisionPolicy.DEMOTE),
    EPUB_CONVERTED("EPUB 转换", true, null, null, CollisionPolicy.DEMOTE),

    // ── 附件：视觉与美术 ──
    COVER("封面", false, "artwork", "mdi-image", CollisionPolicy.OVERWRITE),
    /** PLUGIN-01B：插图（EPUB 内嵌图、正文插画等多值槽位） */
    ILLUSTRATION("插图", false, "artwork", "mdi-image-multiple-outline", CollisionPolicy.DEMOTE),
    BACKDROP("背景图", false, "artwork", "mdi-image-filter-hdr", CollisionPolicy.OVERWRITE),
    THUMBNAIL("缩略图", false, "artwork", "mdi-image-multiple", CollisionPolicy.OVERWRITE),
    LOGO("徽标", false, "artwork", "mdi-shape", CollisionPolicy.OVERWRITE),
    BANNER("横幅", false, "artwork", "mdi-panorama-wide-angle", CollisionPolicy.OVERWRITE),

    // ── 附件：视频 ──
    TRAILER("预告片", false, "artwork", "mdi-filmstrip", CollisionPolicy.OVERWRITE),

    // ── 附件：字幕与音轨 ──
    SUBTITLE("字幕", false, "subtitle_audio", "mdi-subtitles", CollisionPolicy.DEMOTE),
    LYRIC("歌词", false, "subtitle_audio", "mdi-music-note", CollisionPolicy.DEMOTE),
    AUDIO_TRACK("外挂音轨", false, "subtitle_audio", "mdi-headphones", CollisionPolicy.DEMOTE),
    THEME_SONG("主题曲", false, "subtitle_audio", "mdi-music-circle", CollisionPolicy.DEMOTE),

    // ── 附件：文档与元数据 ──
    NFO_META("NFO 元数据", false, "docs_meta", "mdi-xml", CollisionPolicy.OVERWRITE),
    BOOKLET("电子小册", false, "docs_meta", "mdi-book-open-variant", CollisionPolicy.DEMOTE),

    // ── 附件：兜底 ──
    ATTACHMENT("通用附件", false, "other", "mdi-paperclip", CollisionPolicy.DEMOTE);

    private final String label;
    /** 是否为主体文件（影响落盘优先级：主体优先） */
    private final boolean mainFile;
    /** 附件在 Inspector 中的 Tab 分组（主体文件为 null） */
    private final String tab;
    /** Vuetify mdi 图标名（主体文件为 null） */
    private final String icon;
    /** 碰撞策略：同角色多文件时的冲突处理方式 */
    private final CollisionPolicy collisionPolicy;
}
