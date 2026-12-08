package com.unifiedmedia.cms.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 在 ConfigData（application.yml / spring.config.import）解析之前提供稳定的
 * {@code cms.data-root} 与 {@code cms.project-root}，避免路径默认值按启动工作目录展开。
 *
 * <p>只补缺省值：Spring 已经接收到的配置（命令行 {@code --cms.data-root}、环境变量、
 * {@code -D} 系统属性）优先，本处理器不覆盖。以最低优先级加入。
 */
public class ProjectDataRootEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final String SOURCE_NAME = "cmsProjectDataRoot";

    @Override
    public int getOrder() {
        // 必须早于 ConfigDataEnvironmentPostProcessor（HIGHEST_PRECEDENCE + 10）。
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(SOURCE_NAME)) {
            return;
        }
        // 先读 Spring 环境里已经生效的配置。命令行参数在 ApplicationEnvironmentPreparedEvent
        // 之前已进入 Environment；只调用静态解析器会忽略它，导致 JAR 脱离仓库运行时
        // 即使明确传入 --cms.data-root 也被拒绝启动。
        String configuredDataRoot = trimToNull(environment.getProperty("cms.data-root"));
        String configuredProjectRoot = trimToNull(environment.getProperty("cms.project-root"));
        Path dataRoot = ProjectDataRoot.resolve(configuredDataRoot);
        Path projectRoot = configuredProjectRoot != null
                ? Path.of(configuredProjectRoot).toAbsolutePath().normalize()
                : resolveProjectRootFor(dataRoot);

        Map<String, Object> values = new LinkedHashMap<>();
        if (configuredProjectRoot == null) {
            values.put("cms.project-root", projectRoot.toString());
        }
        if (configuredDataRoot == null) {
            values.put("cms.data-root", dataRoot.toString());
        }
        if (!values.isEmpty()) {
            environment.getPropertySources().addLast(new MapPropertySource(SOURCE_NAME, values));
        }
    }

    /**
     * 仅显式数据根、且启动目录不带项目标记时，退回数据根父目录作为源码锚点：
     * 该场景用于 JAR 脱离仓库运行，{@code spring.config.import} 仍需要一个稳定前缀。
     */
    private static Path resolveProjectRootFor(Path dataRoot) {
        Path detected = ProjectDataRoot.resolveProjectRoot();
        if (ProjectDataRoot.isProjectRoot(detected)) {
            return detected;
        }
        Path parent = dataRoot.getParent();
        return parent != null ? parent : detected;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
