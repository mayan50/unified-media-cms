package com.unifiedmedia.cms.pipeline.core;

/**
 * 端口基数（PLUGIN-01B）— 精确区分"是否允许无输入"与"是否允许多个输入"，
 * 不得再以 nullable / List 容器或端口命名猜测。
 *
 * <ul>
 *   <li>{@link #ONE} — 恰好一个值：必需且单一。输入端口缺值即违规；输出端口总产生一个值。</li>
 *   <li>{@link #OPTIONAL_ONE} — 零或一个值：允许缺省，但不允许多值。</li>
 *   <li>{@link #MANY} — 零或多个值：允许为空集合，也允许多值。</li>
 *   <li>{@link #NON_EMPTY_MANY} — 一个或多个值：至少一个，允许集合。</li>
 * </ul>
 *
 * <p>语义速查（输入端口视角）：
 * <table border="1">
 *   <tr><th>基数</th><th>允许零值</th><th>允许多值</th></tr>
 *   <tr><td>ONE</td><td>否（必需）</td><td>否</td></tr>
 *   <tr><td>OPTIONAL_ONE</td><td>是</td><td>否</td></tr>
 *   <tr><td>MANY</td><td>是</td><td>是</td></tr>
 *   <tr><td>NON_EMPTY_MANY</td><td>否（必需）</td><td>是</td></tr>
 * </table>
 *
 * <p>输出端口视角：ONE 表示输出端口确定产生单值；MANY/NON_EMPTY_MANY 表示可能产生集合；
 * OPTIONAL_ONE 表示可能不产生。required 标志与基数的组合约束由 {@link PortDef} 构造时校验
 * （ONE/NON_EMPTY_MANY 的输入端口 required 必须为 true）。
 */
public enum PortCardinality {
    ONE,
    OPTIONAL_ONE,
    MANY,
    NON_EMPTY_MANY;

    /** 是否允许"没有任何值"。 */
    public boolean allowsZero() {
        return this == OPTIONAL_ONE || this == MANY;
    }

    /** 是否允许"多于一个值"。 */
    public boolean allowsMultiple() {
        return this == MANY || this == NON_EMPTY_MANY;
    }

    /** 输入端口视角：缺失值是否构成违约（required 判断的基数下限）。 */
    public boolean requiresAtLeastOne() {
        return this == ONE || this == NON_EMPTY_MANY;
    }
}
