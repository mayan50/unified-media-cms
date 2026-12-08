package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 顶层媒体业务大类 — 全站资产分类的真理之源。
 * <p>
 * COMIC 和 MUSIC 为前端展示占位，本次不修改 MediaFormat 映射。
 */
@Getter
@RequiredArgsConstructor
public enum MediaCategory {

    BOOK("图书", "📖"),
    COMIC("漫画", "📚"),
    VIDEO("视频", "🎥"),
    MUSIC("音乐", "🎶"),
    AUDIO("音频", "🎵"),
    IMAGE("图片", "🖼️"),
    DOCUMENT("文档", "📄"),
    ARCHIVE("压缩归档", "📦"),
    EXECUTABLE("可执行程序", "⚙️"),
    UNKNOWN("未知", "❓");

    private final String label;
    private final String icon;

    /** 从媒体格式推断大类（UNKNOWN/格式为 null → UNKNOWN）。 */
    public static MediaCategory categoryOf(MediaFormat format) {
        return format == null ? UNKNOWN : format.getCategory();
    }
}
