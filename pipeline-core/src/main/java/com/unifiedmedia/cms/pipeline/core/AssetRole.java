package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 全局统一资产角色枚举 — 取缔所有魔法字符串。
 * <p>
 * 主体文件角色：ORIGINAL_SOURCE, EPUB_CONVERTED<br>
 * 附件角色：COVER, BACKDROP, THUMBNAIL, LOGO, BANNER, TRAILER, SUBTITLE, LYRIC,
 *           AUDIO_TRACK, THEME_SONG, NFO_META, BOOKLET, ATTACHMENT
 */
@Getter
@RequiredArgsConstructor
public enum AssetRole {

    // ── 主体文件 ──
    ORIGINAL_SOURCE("原始文件", true, null, null),
    EPUB_CONVERTED("EPUB 转换", true, null, null),

    // ── 附件：视觉与美术 ──
    COVER("封面", false, "artwork", "mdi-image"),
    BACKDROP("背景图", false, "artwork", "mdi-image-filter-hdr"),
    THUMBNAIL("缩略图", false, "artwork", "mdi-image-multiple"),
    LOGO("徽标", false, "artwork", "mdi-shape"),
    BANNER("横幅", false, "artwork", "mdi-panorama-wide-angle"),

    // ── 附件：视频 ──
    TRAILER("预告片", false, "artwork", "mdi-filmstrip"),

    // ── 附件：字幕与音轨 ──
    SUBTITLE("字幕", false, "subtitle_audio", "mdi-subtitles"),
    LYRIC("歌词", false, "subtitle_audio", "mdi-music-note"),
    AUDIO_TRACK("外挂音轨", false, "subtitle_audio", "mdi-headphones"),
    THEME_SONG("主题曲", false, "subtitle_audio", "mdi-music-circle"),

    // ── 附件：文档与元数据 ──
    NFO_META("NFO 元数据", false, "docs_meta", "mdi-xml"),
    BOOKLET("电子小册", false, "docs_meta", "mdi-book-open-variant"),

    // ── 附件：兜底 ──
    ATTACHMENT("通用附件", false, "other", "mdi-paperclip");

    private final String label;
    /** 是否为主体文件（影响落盘优先级：主体优先） */
    private final boolean mainFile;
    /** 附件在 Inspector 中的 Tab 分组（主体文件为 null） */
    private final String tab;
    /** Vuetify mdi 图标名（主体文件为 null） */
    private final String icon;
}
