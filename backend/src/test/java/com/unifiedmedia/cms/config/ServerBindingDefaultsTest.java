package com.unifiedmedia.cms.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A10 回归：裸跑后端默认只监听本机回环，显式配置 SERVER_ADDRESS 时才放开访问范围。
 * 只解析 application.yml，不启动 Web 容器，也不连接数据库。
 */
class ServerBindingDefaultsTest {

    private PropertySourcesPropertyResolver resolver(Map<String, Object> overrides) {
        try {
            var sources = new YamlPropertySourceLoader()
                    .load("application", new ClassPathResource("application.yml"));
            var propertySources = new MutablePropertySources();
            // 命令行/环境变量优先级高于配置文件；这里用同名属性模拟 SERVER_ADDRESS。
            overrides.forEach((key, value) -> propertySources.addFirst(new MapPropertySource("overrides", Map.of(key, value))));
            for (var source : sources) propertySources.addLast(source);
            return new PropertySourcesPropertyResolver(propertySources);
        } catch (Exception failure) {
            throw new IllegalStateException("无法读取 application.yml", failure);
        }
    }

    @Test
    void defaultBindingStaysOnLoopback() {
        assertThat(resolver(Map.of()).getProperty("server.address"))
                .as("未设置 SERVER_ADDRESS 时必须只监听 127.0.0.1，不能裸绑 0.0.0.0")
                .isEqualTo("127.0.0.1");
    }

    @Test
    void explicitAddressStillWinsForDeployment() {
        assertThat(resolver(Map.of("SERVER_ADDRESS", "0.0.0.0")).getProperty("server.address"))
                .isEqualTo("0.0.0.0");
        assertThat(resolver(Map.of("SERVER_ADDRESS", "192.168.1.20")).getProperty("server.address"))
                .isEqualTo("192.168.1.20");
    }
}
