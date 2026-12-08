package com.unifiedmedia.cms.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final String frontendDir;

    public WebConfig() {
        this("");
    }

    @Autowired
    public WebConfig(@Value("${cms.frontend.dir:}") String frontendDir) {
        this.frontendDir = frontendDir == null ? "" : frontendDir.trim();
    }

    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();

        // The frontend uses same-origin API requests, including through the local Vite proxy.
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return new CorsFilter(source);
    }

    /**
     * 单容器部署 SPA 静态资源与 History API 回退：
     * 优先从 {@code cms.frontend.dir}（如容器内 /app/frontend-dist）提供静态文件，
     * 其次回退到 classpath:/static/；未命中真实静态资源且不属于 /api 或 /ws 时返回 index.html。
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Resource indexResource = resolveIndexResource();
        if (indexResource == null) {
            return;
        }
        String location = !frontendDir.isEmpty()
                ? Path.of(frontendDir).toAbsolutePath().normalize().toUri().toString()
                : "classpath:/static/";
        if (!location.endsWith("/")) {
            location += "/";
        }
        registry.addResourceHandler("/**")
                .addResourceLocations(location)
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource loc) throws IOException {
                        Resource requested = loc.createRelative(resourcePath);
                        if (requested.exists() && requested.isReadable()) {
                            return requested;
                        }
                        if (resourcePath.startsWith("api/") || resourcePath.equals("api")
                                || resourcePath.startsWith("ws/") || resourcePath.equals("ws")) {
                            return null;
                        }
                        return indexResource.exists() && indexResource.isReadable() ? indexResource : null;
                    }
                });
    }

    private Resource resolveIndexResource() {
        if (!frontendDir.isEmpty()) {
            Path indexPath = Path.of(frontendDir).toAbsolutePath().normalize().resolve("index.html");
            if (Files.isRegularFile(indexPath)) {
                return new FileSystemResource(indexPath);
            }
        }
        ClassPathResource cp = new ClassPathResource("static/index.html");
        return cp.exists() ? cp : null;
    }
}
