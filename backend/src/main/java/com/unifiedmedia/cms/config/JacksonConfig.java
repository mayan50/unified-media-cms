package com.unifiedmedia.cms.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.unifiedmedia.cms.pipeline.core.BookDetailDraft;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Jackson 全局配置 — 注册多态类型映射。
 * <p>
 * MediaDetailDraft 是接口，Jackson 无法自动反序列化。
 * 此配置注册 BookDetailDraft 为 "book" 子类型，
 * 使 {@code objectMapper.convertValue()} 能正确处理多态。
 */
@Configuration
public class JacksonConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jsonCustomizer() {
        return builder -> {
            builder.modules(new JavaTimeModule());
            builder.postConfigurer(objectMapper -> {
                objectMapper.registerSubtypes(
                        new NamedType(BookDetailDraft.class, "book")
                );
            });
        };
    }
}
