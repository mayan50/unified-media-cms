package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 全局统一资产角色枚举 — 取缔所有魔法字符串。
 * <p>
 * 主体文件角色：ORIGINAL_SOURCE, EPUB_CONVERTED<br>
 * 附件角色：COVER, BACKDROP, LOGO, BANNER, SUBTITLE, LYRIC, AUDIO_TRACK, THEME_SONG, NFO_META, BOOKLET
 */
@Getter
@RequiredArgsConstructor
public enum AssetRole {

    // ── 主体文件 ──
    ORIGINAL_SOURCE("原始文件", true),
    EPUB_CONVERTED("EPUB 转换", true),

    // ── 附件：视觉与美术 ──
    COVER("封面", false),
    BACKDROP("背景图", false),
    LOGO("徽标", false),
    BANNER("横幅", false),

    // ── 附件：字幕与音轨 ──
    SUBTITLE("字幕", false),
    LYRIC("歌词", false),
    AUDIO_TRACK("外挂音轨", false),
    THEME_SONG("主题曲", false),

    // ── 附件：文档与元数据 ──
    NFO_META("NFO 元数据", false),
    BOOKLET("电子小册", false);

    private final String label;
    /** 是否为主体文件（影响落盘优先级：主体优先） */
    private final boolean mainFile;
}
