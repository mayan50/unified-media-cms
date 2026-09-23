package com.unifiedmedia.cms.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Data
@Slf4j
@EqualsAndHashCode(callSuper = true)
@Entity
@Table(name = "app_settings")
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class AppSetting extends BaseTimedEntity {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Column(name = "setting_key", nullable = false, unique = true, length = 100)
    private String settingKey;

    @JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "setting_value", nullable = false, columnDefinition = "jsonb")
    private String settingValue;

    @JsonProperty("settingValue")
    public Object getSettingValueParsed() {
        if (settingValue == null) return null;
        try { return MAPPER.readValue(settingValue, new TypeReference<>() {}); }
        catch (Exception e) { log.warn("Failed to parse settingValue for key '{}': {}", settingKey, e.getMessage()); return settingValue; }
    }
}
