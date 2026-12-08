package com.unifiedmedia.cms.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.Ordered;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 第四包根因回归：路径默认值不随启动工作目录漂移，且解析本身不创建目录。 */
class ProjectDataRootTest {

    @AfterEach
    void clearOverride() {
        System.clearProperty("cms.data-root");
    }

    @Test
    void resolvesOneProjectDataRootInsteadOfANestedBackendDataDirectory() {
        assumeTrue(System.getenv("CMS_DATA_ROOT") == null || System.getenv("CMS_DATA_ROOT").isBlank(),
                "启动器显式注入数据根时该项由启动器负责");
        Path root = ProjectDataRoot.resolve();
        assertThat(root).isAbsolute();
        assertThat(root.toString()).doesNotContain("/backend/data");
        assertThat(root.toString()).doesNotContain("media-storage");
        assertThat(Files.isRegularFile(root.getParent().resolve("AGENTS.md"))).isTrue();
        assertThat(Files.isRegularFile(root.getParent().resolve("backend/pom.xml"))).isTrue();
    }

    @Test
    void recognizesProjectRootEvenBeforeTheDataDirectoryExists(@TempDir Path temp) throws Exception {
        // 新 checkout：AGENTS.md 与 backend/pom.xml 齐备但 data/ 尚未创建，也必须识别为项目根，
        // 否则会退回临时目录或拒绝启动。
        Files.createDirectories(temp.resolve("backend"));
        Files.writeString(temp.resolve("AGENTS.md"), "entry");
        Files.writeString(temp.resolve("backend/pom.xml"), "<project/>");
        assertThat(ProjectDataRoot.isProjectRoot(temp)).isTrue();
    }

    @Test
    void doesNotRecognizeADirectoryWithoutProjectMarkers(@TempDir Path temp) {
        assertThat(ProjectDataRoot.isProjectRoot(temp)).isFalse();
    }

    @Test
    void explicitRootIsNormalisedAndNeverCreatesADirectory(@TempDir Path temp) {
        Path requested = temp.resolve("custom").resolve("..").resolve("custom");
        System.setProperty("cms.data-root", requested.toString());
        Path resolved = ProjectDataRoot.resolve();
        assertThat(resolved).isEqualTo(temp.resolve("custom").toAbsolutePath().normalize());
        assertThat(Files.exists(resolved)).isFalse();
    }

    @Test
    void applicationYmlDefaultsResolveToTheStableDataRoot() throws Exception {
        assumeTrue(System.getenv("CMS_CONTENT_ROOT") == null || System.getenv("CMS_CONTENT_ROOT").isBlank());
        assumeTrue(System.getenv("CMS_SECRET_KEY_FILE") == null || System.getenv("CMS_SECRET_KEY_FILE").isBlank());
        assumeTrue(System.getenv("CMS_RESOURCE_ROOT") == null || System.getenv("CMS_RESOURCE_ROOT").isBlank());
        var yml = new YamlPropertySourceLoader().load("applicationYml", new ClassPathResource("application.yml")).get(0);
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new PropertiesPropertySource("systemProperties", System.getProperties()));
        new ProjectDataRootEnvironmentPostProcessor().postProcessEnvironment(environment, null);
        environment.getPropertySources().addLast(yml);
        PropertySourcesPropertyResolver resolver = new PropertySourcesPropertyResolver(environment.getPropertySources());
        Path root = ProjectDataRoot.resolve();
        assertThat(resolver.getProperty("cms.content.root", String.class)).isEqualTo(root.resolve("content").toString());
        assertThat(resolver.getProperty("cms.security.secrets.key-file", String.class))
                .isEqualTo(root.resolve("local-secrets").resolve("master.key").toString());
        assertThat(resolver.getProperty("cms.resources.temporary-root", String.class))
                .isEqualTo(root.resolve("resources").toString());
        assertThat(resolver.getProperty("spring.config.import", String.class))
                .startsWith("optional:file:" + ProjectDataRoot.resolveProjectRoot() + "/backend/cache-local.properties");
    }

    @Test
    void applicationYmlFailsClosedWhenTheStableDataRootIsUnresolvable() throws Exception {
        // EPP 缺失（或数据根无法定位）时，正文根与密钥路径不得退回临时目录：
        // 占位符必须不可解析、启动失败，逼使用户显式配置。
        var yml = new YamlPropertySourceLoader().load("applicationYml", new ClassPathResource("application.yml")).get(0);
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(yml);
        PropertySourcesPropertyResolver resolver = new PropertySourcesPropertyResolver(environment.getPropertySources());
        assertThatThrownBy(() -> resolver.getProperty("cms.content.root", String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cms.data-root");
        assertThatThrownBy(() -> resolver.getProperty("cms.security.secrets.key-file", String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cms.data-root");
    }

    @Test
    void environmentPostProcessorIsRegisteredViaSpringFactories() {
        // Spring Boot 3.3.x 仍通过 META-INF/spring.factories 加载 EPP；
        // 误用 META-INF/spring/*.imports 会导致 EPP 静默不生效、占位符启动失败。
        var names = SpringFactoriesLoader.loadFactoryNames(
                EnvironmentPostProcessor.class, getClass().getClassLoader());
        assertThat(names).contains(ProjectDataRootEnvironmentPostProcessor.class.getName());
    }

    @Test
    void environmentPostProcessorExposesBothRootsBeforeConfigData() {
        ProjectDataRootEnvironmentPostProcessor processor = new ProjectDataRootEnvironmentPostProcessor();
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new MapPropertySource("preexisting", Map.of("keep", "yes")));
        processor.postProcessEnvironment(environment, null);
        assertThat(environment.getProperty("keep")).isEqualTo("yes");
        assertThat(environment.getProperty("cms.project-root"))
                .isEqualTo(ProjectDataRoot.resolveProjectRoot().toString());
        assertThat(environment.getProperty("cms.data-root")).isEqualTo(ProjectDataRoot.resolve().toString());
        assertThat(processor.getOrder()).isLessThan(Ordered.HIGHEST_PRECEDENCE + 10);
    }

    @Test
    void commandLineDataRootIsAcceptedWhenTheJarRunsOutsideTheRepository(@TempDir Path outside) {
        // 复核反例：JAR 脱离仓库运行、Spring 已接收 --cms.data-root=/persistent/cms 时，
        // EPP 不能先用只读环境变量/系统属性的静态解析器拒绝启动。
        String previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", outside.toString());
        try {
            MockEnvironment environment = new MockEnvironment();
            environment.getPropertySources().addFirst(
                    new SimpleCommandLinePropertySource("--cms.data-root=/persistent/cms"));
            new ProjectDataRootEnvironmentPostProcessor().postProcessEnvironment(environment, null);
            assertThat(environment.getProperty("cms.data-root")).isEqualTo("/persistent/cms");
            // 无项目标记时以数据根父目录作为稳定前缀，保证 spring.config.import 不按 CWD 展开。
            assertThat(environment.getProperty("cms.project-root")).isEqualTo("/persistent");
        } finally {
            System.setProperty("user.dir", previousUserDir);
        }
    }

    @Test
    void commandLineProjectRootIsNotOverwrittenByThePostProcessor(@TempDir Path outside) {
        String previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", outside.toString());
        try {
            MockEnvironment environment = new MockEnvironment();
            environment.getPropertySources().addFirst(new MapPropertySource("commandLineArgs", Map.of(
                    "cms.data-root", "/persistent/cms",
                    "cms.project-root", "/opt/cms-src")));
            new ProjectDataRootEnvironmentPostProcessor().postProcessEnvironment(environment, null);
            assertThat(environment.getProperty("cms.data-root")).isEqualTo("/persistent/cms");
            assertThat(environment.getProperty("cms.project-root")).isEqualTo("/opt/cms-src");
        } finally {
            System.setProperty("user.dir", previousUserDir);
        }
    }
}
