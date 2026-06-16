package com.unifiedmedia.cms.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.RestClient;

/**
 * Spring AI 兼容性修复 — 注册带 Jackson 序列化的 RestClient.Builder。
 * <p>
 * 根因：Spring AI 1.0.0-M4 的 OllamaApi 使用 {@code RestClient.body(Object)} 发送请求，
 * 但 OllamaApi 构造函数内部用 {@code RestClient.builder()} 创建的 RestClient 不含 Jackson converter，
 * 导致请求 body 被当做 {@code application/octet-stream} 发送，Ollama 返回 400 "missing request body"。
 * <p>
 * Spring AI 的 OllamaAutoConfiguration 通过 {@code ObjectProvider<RestClient.Builder>} 获取 builder，
 * 如果我们注册一个带 Jackson converter 的 RestClient.Builder bean，它就会被使用。
 */
@Configuration
public class SpringAiConfig {

    @Bean
    @Primary
    RestClient.Builder restClientBuilder(ObjectMapper objectMapper) {
        return RestClient.builder()
                .messageConverters(converters -> {
                    if (converters.stream().noneMatch(c -> c instanceof MappingJackson2HttpMessageConverter)) {
                        converters.add(new MappingJackson2HttpMessageConverter(objectMapper));
                    }
                });
    }
}
