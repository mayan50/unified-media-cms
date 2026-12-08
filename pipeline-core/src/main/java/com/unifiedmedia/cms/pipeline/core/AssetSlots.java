package com.unifiedmedia.cms.pipeline.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 标准槽位契约（PLUGIN-01C.2）— 生产候选与 Assembler 默认槽位的<b>唯一</b>事实源。
 * <p>
 * 取代双方各写一套槽位名导致的错配（旧默认槽位 cover/illustration 与生产候选
 * primary-source/converted-book 不匹配 → 主文件候选完全不参与组装）。
 * <p>
 * <b>TXT→EPUB 官方链路槽位：</b>
 * <table border="1">
 *   <tr><th>槽位</th><th>角色</th><th>基数</th><th>required</th><th>主产物</th><th>说明</th></tr>
 *   <tr><td>{@link #ORIGINAL_SOURCE}</td><td>ORIGINAL_SOURCE</td><td>OPTIONAL_ONE</td><td>false</td><td>否</td>
 *       <td>原始 TXT；是否发布由发布策略决定（原文件保留策略）</td></tr>
 *   <tr><td>{@link #CONVERTED_BOOK}</td><td>CONVERTED_DOCUMENT</td><td>OPTIONAL_ONE</td><td>false</td><td><b>是</b>
 *       <td>TXT→EPUB 主发布产物</td></tr>
 *   <tr><td>{@link #COVER}</td><td>COVER</td><td>OPTIONAL_ONE</td><td>false</td><td>否</td>
 *       <td>封面（刮削器候选）</td></tr>
 *   <tr><td>{@link #ILLUSTRATION}</td><td>ILLUSTRATION</td><td>MANY</td><td>false</td><td>否</td>
 *       <td>插图（多值）</td></tr>
 * </table>
 * <p>
 * required 全部为 false：纯元数据任务/格式不支持转换时槽位自然为空（SKIPPED），
 * 不阻塞组装；主产物判定通过 {@code primaryArtifactSlot} 显式表达，不靠 required 偶然决定。
 * 生产者必须引用本类常量声明候选槽位；Assembler 默认槽位由 {@link #defaultSlots()} 构建。
 */
public final class AssetSlots {

    private AssetSlots() {
    }

    /** 原始文件槽位（TXT 等输入源文件候选）。 */
    public static final String ORIGINAL_SOURCE = "original-source";
    /** 转换后书籍槽位（TXT→EPUB 主发布产物）。 */
    public static final String CONVERTED_BOOK = "converted-book";
    /** 封面槽位。 */
    public static final String COVER = "cover";
    /** 插图槽位（多值）。 */
    public static final String ILLUSTRATION = "illustration";

    /**
     * Assembler 默认槽位定义（与生产候选槽位名严格一致）。
     * 顺序稳定（LinkedHashMap → 决策按 slotKey 字典序，最终输出仍确定）。
     */
    public static Map<String, AssetDecisionEngine.AssetSlot> defaultSlots() {
        Map<String, AssetDecisionEngine.AssetSlot> slots = new LinkedHashMap<>();
        slots.put(ORIGINAL_SOURCE, new AssetDecisionEngine.AssetSlot(
                ORIGINAL_SOURCE, AssetRoleRef.standard(AssetRole.ORIGINAL_SOURCE),
                PortCardinality.OPTIONAL_ONE, false));
        slots.put(CONVERTED_BOOK, new AssetDecisionEngine.AssetSlot(
                CONVERTED_BOOK, AssetRoleRef.standard(AssetRole.CONVERTED_DOCUMENT),
                PortCardinality.OPTIONAL_ONE, false));
        slots.put(COVER, new AssetDecisionEngine.AssetSlot(
                COVER, AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.OPTIONAL_ONE, false));
        slots.put(ILLUSTRATION, new AssetDecisionEngine.AssetSlot(
                ILLUSTRATION, AssetRoleRef.standard(AssetRole.ILLUSTRATION),
                PortCardinality.MANY, false));
        return java.util.Collections.unmodifiableMap(slots);
    }
}
