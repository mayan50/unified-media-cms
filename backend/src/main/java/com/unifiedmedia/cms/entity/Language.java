package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

@Entity
@Table(name = "languages")
@Getter
@Setter
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Language extends BaseEntity {

    @Column(nullable = false, unique = true, length = 20)
    private String code;  // zh-CN, en, ja, ko, etc.

    @Column(nullable = false, length = 50)
    private String name;  // 汉语（简体） / English

    @Column(name = "native_name", length = 50)
    private String nativeName;  // Chinese / Español

    @Column(name = "short_name", length = 20)
    private String shortName;  // 中文 / English

    @Column(name = "sort_order")
    private Integer sortOrder;
}
