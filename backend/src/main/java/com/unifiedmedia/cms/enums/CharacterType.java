package com.unifiedmedia.cms.enums;

/**
 * 角色类型枚举 — 统一图书与影视的角色重要性语义。
 * <p>
 * 图书：PROTAGONIST / SUPPORTING / ANTAGONIST
 * 影视：LEAD / MAIN / GUEST
 */
public enum CharacterType {

    // ── 图书大类 ──
    PROTAGONIST("主角"),
    ANTAGONIST("反派"),
    SUPPORTING("配角"),

    // ── 影视大类 ──
    LEAD("领衔主演"),
    MAIN("主要演员"),
    GUEST("客串");

    private final String label;

    CharacterType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
