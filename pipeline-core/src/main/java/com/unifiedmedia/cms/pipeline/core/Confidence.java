package com.unifiedmedia.cms.pipeline.core;

/**
 * 元数据增强字段的置信度等级。
 * <p>
 * 元数据合并器按阈值过滤：只接受 ordinal <= threshold.ordinal 的字段值写入 Draft。
 * <ul>
 *   <li>HIGH — 多源交叉验证或权威站点（豆瓣、维基百科），可信度高</li>
 *   <li>MEDIUM — 单源或较可靠站点，可信度中等</li>
 *   <li>LOW — 不可靠来源或矛盾信息，可信度低</li>
 * </ul>
 */
public enum Confidence {
    HIGH,
    MEDIUM,
    LOW
}
