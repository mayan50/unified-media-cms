package com.unifiedmedia.cms.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

@Entity
@Table(name = "storage_routings")
@Getter
@Setter
@EqualsAndHashCode(callSuper = true, exclude = "primaryNode")
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class StorageRouting extends BaseEntity {

    @Column(name = "library_id")
    private java.util.UUID libraryId;

    /**
     * 资产大类，如 BOOK, VIDEO。支持统配符 ALL。
     */
    @Column(name = "media_category", nullable = false, length = 50)
    private String mediaCategory;

    /**
     * 附件职责，如 COVER, BACKDROP, SOURCE。支持统配符 ALL。
     */
    @Column(name = "attachment_role", nullable = false, length = 50)
    private String attachmentRole;

    /**
     * 目标存储节点。
     * @JsonIgnore 避免序列化 Hibernate 代理，通过 Controller DTO 暴露节点信息。
     */
    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "primary_node_id", foreignKey = @ForeignKey(name = "fk_routing_storage_node"))
    private StorageNode primaryNode;

    /**
     * Pebble 模板语法的路径骨架。
     * 示例: {{asset.title}}/{{material.fileName}}（角色不作为路径变量）
     */
    @Column(name = "path_template", nullable = false, length = 512)
    private String pathTemplate;

    /** Destination directory, independent of the connection; LOCAL uses an absolute path. */
    @Column(name = "output_directory", columnDefinition = "text")
    private String outputDirectory;

    /**
     * 匹配优先级。数字越大越优先命中（在同精度级别下）。
     * 权重积分法：精确Category +100, 精确Role +100, 再加此priority值。
     */
    @Column(nullable = false)
    private int priority;

    /**
     * 计算路由匹配得分。
     * 精确匹配Category: +100, ALL: +0
     * 精确匹配Role: +100, ALL: +0
     * 再加上priority值。
     */
    public int calculateScore(String targetCategory, String targetRole) {
        int score = this.priority;
        if (!"ALL".equals(this.mediaCategory) && this.mediaCategory.equals(targetCategory)) {
            score += 100;
        }
        if (!"ALL".equals(this.attachmentRole) && this.attachmentRole.equals(targetRole)) {
            score += 100;
        }
        return score;
    }

    /**
     * 判断此路由是否匹配给定的 category 和 role。
     */
    public boolean matches(String targetCategory, String targetRole) {
        boolean categoryMatch = "ALL".equals(this.mediaCategory) || this.mediaCategory.equals(targetCategory);
        boolean roleMatch = "ALL".equals(this.attachmentRole) || this.attachmentRole.equals(targetRole);
        return categoryMatch && roleMatch;
    }
}
