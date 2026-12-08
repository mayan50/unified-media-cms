package com.unifiedmedia.cms.pipeline.core;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 可扩展资产角色引用（PLUGIN-01B）— 桥接持久化 {@link AssetRole} 枚举与
 * 第三方插件自定义角色。
 * <p>
 * <b>设计决策（非重复 enum）：</b>现有 {@link AssetRole} 是持久化层的封闭枚举
 * （含碰撞策略、Tab 分组等存储语义），不适合让插件扩展。本类是对它的<b>引用</b>：
 * <ul>
 *   <li>标准角色：{@link #standard(AssetRole)} — 直接包装既有枚举值，无新语义；</li>
 *   <li>自定义角色：{@link #custom(String)} — {@code [a-z][a-z0-9-]{1,63}}，
 *       插件可声明（如 {@code custom:audiobook-cover}），无需修改后端 switch；</li>
 * </ul>
 * <b>映射边界：</b>当候选被采纳并落盘时，标准角色 1:1 映射到 {@link AssetRole}
 * （{@link #toPersistedRole()}）；自定义角色在本阶段没有持久化映射 —— 落盘到
 * {@code AssetRole} 是 PLUGIN-01C/01D 的责任（届时或扩展持久化字典，或映射到 ATTACHMENT）。
 * 本类不改变现有 {@code AssetRole} 的碰撞策略语义；碰撞策略不再隐式决定候选选择策略
 * （选择策略由 {@link AssetSelectionPolicy} 显式配置）。
 * <p>不可变值对象；{@code name} 统一小写存储。
 */
public final class AssetRoleRef {

    private static final Pattern CUSTOM_PATTERN = Pattern.compile("[a-z][a-z0-9-]{1,63}");

    /** 角色种类。 */
    public enum Kind { STANDARD, CUSTOM }

    private final Kind kind;
    private final AssetRole standard;
    private final String customName;

    private AssetRoleRef(Kind kind, AssetRole standard, String customName) {
        this.kind = kind;
        this.standard = standard;
        this.customName = customName;
    }

    /** 标准角色引用（包装既有 {@link AssetRole}，不新增语义）。 */
    public static AssetRoleRef standard(AssetRole role) {
        Objects.requireNonNull(role, "role 不能为 null");
        return new AssetRoleRef(Kind.STANDARD, role, null);
    }

    /** 插件自定义角色引用（小写、连字符命名；不修改后端 switch 即可扩展）。 */
    public static AssetRoleRef custom(String name) {
        if (name == null || !CUSTOM_PATTERN.matcher(name.toLowerCase(Locale.ROOT)).matches()) {
            throw new IllegalArgumentException("自定义角色名非法：必须以小写字母开头，仅含小写字母/数字/连字符，长度 2-64");
        }
        return new AssetRoleRef(Kind.CUSTOM, null, name.toLowerCase(Locale.ROOT));
    }

    public Kind getKind() {
        return kind;
    }

    /** 角色名：标准角色用枚举 name 的小写，自定义角色用声明名。 */
    public String getName() {
        return kind == Kind.STANDARD ? standard.name().toLowerCase(Locale.ROOT) : customName;
    }

    /** 展示名：标准角色用枚举 label，自定义角色用声明名。 */
    public String getLabel() {
        return kind == Kind.STANDARD ? standard.getLabel() : customName;
    }

    /**
     * 映射到持久化 {@link AssetRole}。标准角色 1:1；自定义角色返回
     * {@link java.util.Optional#empty()} —— 落盘映射是 PLUGIN-01C/01D 的责任。
     */
    public java.util.Optional<AssetRole> toPersistedRole() {
        return java.util.Optional.ofNullable(standard);
    }

    /** 是否是插件自定义角色。 */
    public boolean isCustom() {
        return kind == Kind.CUSTOM;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AssetRoleRef that)) return false;
        return kind == that.kind && getName().equals(that.getName());
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, getName());
    }

    @Override
    public String toString() {
        return getName();
    }
}
