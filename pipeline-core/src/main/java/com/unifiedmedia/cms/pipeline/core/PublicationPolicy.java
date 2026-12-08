package com.unifiedmedia.cms.pipeline.core;

import java.util.Objects;

/**
 * 发布策略（PLUGIN-01C）— 输出路径的<b>唯一</b>决定者。
 * <p>
 * PublicationPlanner 按本策略把 manifest 条目映射为规范目标路径；
 * converter/scraper 节点不再决定输出位置。策略本身不做 I/O。
 * <p>
 * 路径模板由统一 {@link PublicationPathRenderer} 渲染；内核不定义第二套占位符语法。
 *
 * @param policyName      策略名（稳定标识）
 * @param mainTemplate    主文件相对目录模板（如 "books/{{ logicalBase }}"）
 * @param attachmentTemplate 附件相对目录模板（如 "books/{{ logicalBase }}/artwork"）
 * @param collisionPolicy 同路径资产落盘冲突处理（复用既有 CollisionPolicy）
 */
public record PublicationPolicy(
        String policyName,
        String mainTemplate,
        String attachmentTemplate,
        CollisionPolicy collisionPolicy
) {

    public PublicationPolicy {
        Objects.requireNonNull(policyName, "policyName 不能为 null");
        Objects.requireNonNull(mainTemplate, "mainTemplate 不能为 null");
        Objects.requireNonNull(attachmentTemplate, "attachmentTemplate 不能为 null");
        Objects.requireNonNull(collisionPolicy, "collisionPolicy 不能为 null");
        if (policyName.isBlank() || mainTemplate.isBlank() || attachmentTemplate.isBlank()) {
            throw new IllegalArgumentException("发布策略字段不能为空白");
        }
        if (mainTemplate.startsWith("/") || attachmentTemplate.startsWith("/")
                || mainTemplate.contains("..") || attachmentTemplate.contains("..")) {
            throw new IllegalArgumentException("发布策略模板必须是相对路径且不含 ..");
        }
    }

    /** 默认策略：主文件与附件都放在以逻辑名为基的目录下。 */
    public static PublicationPolicy defaultPolicy() {
        return new PublicationPolicy("default", "{{ logicalBase }}", "{{ logicalBase }}-artwork",
                CollisionPolicy.OVERWRITE);
    }
}
