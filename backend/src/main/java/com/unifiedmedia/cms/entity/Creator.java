package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@Data
@EqualsAndHashCode(callSuper = true)
@Entity
@Table(name = "creators")
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Creator extends BaseEntity {

    @Column(nullable = false, unique = true, length = 100)
    private String name;
}
