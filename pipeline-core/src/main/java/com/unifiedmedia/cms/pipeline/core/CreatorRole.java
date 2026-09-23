package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * 全局统一创作者角色枚举 — 取缔所有中文/英文硬编码字符串。
 * <p>
 * 角色列表：AUTHOR（作者）、TRANSLATOR（译者）、ILLUSTRATOR（插画师）、EDITOR（编者）
 * <p>
 * 防腐层方法 {@link #fromLabel(String)} 支持从外部混乱字符串（中文标签、英文枚举名、别名）
 * 自动归一化为标准枚举值。
 */
@Getter
public enum CreatorRole {

    AUTHOR("作者", "原著", "原作", "writer", "author"),
    TRANSLATOR("译者", "翻译", "translator"),
    ILLUSTRATOR("插画师", "插画", "画师", "illustrator"),
    EDITOR("编者", "编辑", "主编", "editor");

    private static final Logger log = LoggerFactory.getLogger(CreatorRole.class);

    /** 默认中文标签（用于 Dict API 下发、前端展示映射） */
    private final String label;

    /** 别名列表（全部小写存储，用于 fromLabel 忽略大小写匹配） */
    private final java.util.List<String> aliases;

    CreatorRole(String label, String... aliases) {
        this.label = label;
        this.aliases = Arrays.stream(aliases)
                .map(a -> a.toLowerCase(Locale.ROOT))
                .collect(Collectors.toList());
    }

    /**
     * 防腐层核心方法：将外部混乱字符串归一化为标准枚举值。
     * <p>
     * 匹配策略：
     * 1. 优先尝试枚举名精确匹配（如 "AUTHOR"）
     * 2. 再尝试标签/别名匹配（忽略大小写）
     * 3. 兜底回退为 AUTHOR，并记录 warn 日志
     *
     * @param input 外部传入的角色字符串（可为中文标签、英文枚举名、别名）
     * @return 标准枚举值，永远不会返回 null
     */
    public static CreatorRole fromLabel(String input) {
        if (input == null || input.isBlank()) return AUTHOR;

        // 1. 优先尝试枚举名精确匹配 (例如 "AUTHOR")
        try {
            return valueOf(input.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            // 不是枚举名，继续往下匹配
        }

        // 2. 尝试标签/别名匹配 (忽略大小写)
        String cleanInput = input.trim().toLowerCase(Locale.ROOT);
        for (CreatorRole role : values()) {
            if (role.label.equalsIgnoreCase(cleanInput) ||
                    role.aliases.contains(cleanInput)) {
                return role;
            }
        }

        // 3. 兜底回退 + 记录日志
        log.warn("未知的创作者角色映射: [{}], 已默认回退为 AUTHOR", input);
        return AUTHOR;
    }
}
