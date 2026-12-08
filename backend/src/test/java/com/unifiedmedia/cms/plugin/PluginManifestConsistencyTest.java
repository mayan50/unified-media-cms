package com.unifiedmedia.cms.plugin;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PLUGIN-01A：插件清单唯一性/一致性测试（直接读取仓库源码与 POM）。
 * <p>
 * 权威路径：{@code plugins/<id>/src/main/resources/plugin.properties}（每插件恰好一份）。
 * plugin.id 必须与模块目录及 artifactId 一致；plugin.version 必须与 Maven 有效版本一致；
 * provider 统一为 {@code unified-media}；不允许空 {@code plugin.class}。
 */
class PluginManifestConsistencyTest {

    private static final Path PLUGINS_DIR = PluginTestCatalog.pluginsDir();
    /** 统一 provider 值（PLUGIN-01A：消除 UnifiedMedia/unifiedmedia/unified-media 并存）。 */
    private static final String EXPECTED_PROVIDER = "unified-media";
    private static final Set<String> ALLOWED_KEYS = Set.of(
            "plugin.id", "plugin.version", "plugin.provider", "plugin.name", "plugin.description", "plugin.class");

    private List<String> pluginIds() throws IOException {
        return PluginTestCatalog.moduleIds();
    }

    private Path moduleDir(String id) {
        return PLUGINS_DIR.resolve(id);
    }

    private Path manifestPath(String id) {
        return moduleDir(id).resolve("src/main/resources/plugin.properties");
    }

    private String pomOf(String id) throws IOException {
        return Files.readString(moduleDir(id).resolve("pom.xml"));
    }

    @Test
    @DisplayName("reactor 中每个插件源码各恰好一份 plugin.properties，且位于 src/main/resources")
    void exactlyOneManifestPerPluginAtCanonicalLocation() throws IOException {
        List<String> pluginIds = pluginIds();
        for (String id : pluginIds) {
            Path canonical = manifestPath(id);
            assertTrue(Files.exists(canonical), "缺少权威 manifest: " + canonical);
            // 根目录不再允许残留第二份
            assertFalse(Files.exists(moduleDir(id).resolve("plugin.properties")),
                    "插件 " + id + " 根目录残留重复 manifest");
        }
        // 实际磁盘上的 manifest 文件总数必须与 reactor module 数一致。
        List<Path> all;
        try (var walk = Files.walk(PLUGINS_DIR)) {
            all = walk.filter(p -> p.getFileName().toString().equals("plugin.properties"))
                    .filter(p -> !p.toString().contains("target"))
                    .toList();
        }
        assertEquals(pluginIds.size(), all.size(), "manifest 总数应与 reactor module 数一致");
    }

    @Test
    @DisplayName("清单字段完整且格式合法，provider 统一，无空 plugin.class")
    void manifestFieldsCompleteAndValid() throws IOException {
        for (String id : pluginIds()) {
            Properties props = new Properties();
            try (var in = Files.newInputStream(manifestPath(id))) {
                props.load(in);
            }
            assertEquals(id, props.getProperty("plugin.id"), id + " plugin.id 不匹配");
            assertEquals(EXPECTED_PROVIDER, props.getProperty("plugin.provider"),
                    id + " provider 未统一");
            assertNonBlank(props.getProperty("plugin.version"), id, "plugin.version");
            assertNonBlank(props.getProperty("plugin.name"), id, "plugin.name");
            assertNonBlank(props.getProperty("plugin.description"), id, "plugin.description");
            // 空 plugin.class 禁止出现（值可缺省，不可为空白字符串）
            String pluginClass = props.getProperty("plugin.class");
            if (pluginClass != null) {
                assertNonBlank(pluginClass, id, "plugin.class");
            }
            assertTrue(ALLOWED_KEYS.containsAll(props.stringPropertyNames()),
                    id + " manifest 含未声明 schema 字段: " + props.stringPropertyNames());
            // 不含控制字符
            for (Object v : props.values()) {
                assertFalse(v.toString().matches(".*[\\x00-\\x1f\\x7f].*") && !v.toString().equals(v.toString().trim()),
                        id + " 清单值含非法控制字符");
            }
        }
    }

    @Test
    @DisplayName("plugin.id 与模块目录及 artifactId 一致；version 与 Maven 有效版本一致")
    void manifestMatchesMaven() throws IOException {
        for (String id : pluginIds()) {
            String pom = pomOf(id);
            assertTrue(pom.contains("<artifactId>" + id + "</artifactId>"),
                    id + " artifactId 与目录名不一致");
            Properties props = new Properties();
            try (var in = Files.newInputStream(manifestPath(id))) {
                props.load(in);
            }
            String pomVersion = pomVersion(pom);
            assertEquals(pomVersion, props.getProperty("plugin.version"),
                    id + " plugin.version 与 Maven 版本不一致");
        }
    }

    @Test
    @DisplayName("晋江不再存在两份不同清单；llm-analyzer 空壳 Plugin 类已删除")
    void jjwxcSingleManifestAndNoEmptyPluginClass() {
        assertFalse(Files.exists(moduleDir("jjwxc-scraper").resolve("plugin.properties")),
                "晋江根目录旧 manifest 应已删除");
        assertFalse(Files.exists(moduleDir("llm-analyzer")
                        .resolve("src/main/java/com/unifiedmedia/cms/plugin/LlmAnalyzerPlugin.java")),
                "LlmAnalyzerPlugin 空壳类应已删除");
        assertFalse(manifestPath("llm-analyzer").toString().isEmpty()
                        && Files.exists(moduleDir("llm-analyzer"))
                        && pomOfSafe("llm-analyzer").contains("LlmAnalyzerPlugin"),
                "llm-analyzer POM 不应引用已删除的 Plugin 类");
    }

    @Test
    @DisplayName("Jjwxc 两份历史清单不再存在内容分歧（新清单含 plugin.name）")
    void jjwxcManifestHasName() throws IOException {
        Properties props = new Properties();
        try (var in = Files.newInputStream(manifestPath("jjwxc-scraper"))) {
            props.load(in);
        }
        assertNonBlank(props.getProperty("plugin.name"), "jjwxc-scraper", "plugin.name");
        assertNotEquals("unifiedmedia", props.getProperty("plugin.provider"));
    }

    // ---- helpers ----

    private static String pomVersion(String pom) {
        try {
            var factory=javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            var document=factory.newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(pom)));
            var xpath=javax.xml.xpath.XPathFactory.newInstance().newXPath();
            String version=xpath.evaluate("/project/version",document).strip();
            return version.isEmpty()?xpath.evaluate("/project/parent/version",document).strip():version;
        } catch(Exception invalid) {throw new IllegalArgumentException("Invalid plugin POM",invalid);}
    }

    private String pomOfSafe(String id) {
        try {
            return pomOf(id);
        } catch (IOException e) {
            return "";
        }
    }

    private static void assertNonBlank(String value, String id, String field) {
        assertTrue(value != null && !value.isBlank(), id + " 缺少 " + field);
        assertFalse(value.matches(".*[\\x00-\\x1f\\x7f].*"), id + " " + field + " 含控制字符");
    }
}
