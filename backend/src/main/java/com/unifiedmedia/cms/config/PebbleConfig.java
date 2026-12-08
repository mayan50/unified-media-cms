package com.unifiedmedia.cms.config;

import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.loader.StringLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Pebble 模板引擎配置。
 * 用于存储路由的路径模板渲染。
 * 使用 StringLoader 以支持运行时动态模板字符串。
 */
@Configuration
public class PebbleConfig {

    @Bean
    public PebbleEngine pebbleEngine() {
        return new PebbleEngine.Builder()
                .loader(new StringLoader())
                .strictVariables(true)
                .autoEscaping(false)
                .build();
    }
}
