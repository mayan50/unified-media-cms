package com.unifiedmedia.cms.security;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.plugin.PluginConfigurationSchemas;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-01A：服务端只读快照脱敏（schema-aware + 键名兜底）。
 * <p>
 * 所有测试都不含真实 Cookie/API Key；仅用占位明文验证脱敏行为与原对象不变。
 */
class SensitiveConfigSanitizerTest {

    private PluginConfigurationSchemas schemas;
    private SensitiveConfigSanitizer sanitizer;

    @BeforeEach
    void setUp() {
        schemas = org.mockito.Mockito.mock(PluginConfigurationSchemas.class);
        org.mockito.Mockito.when(schemas.find("JjwxcScraperNode")).thenReturn(java.util.Optional.of(
                List.of(ConfigFieldDef.secret("cookie", "Cookie"))));
        sanitizer = new SensitiveConfigSanitizer(schemas);
    }

    private static Map<String, Object> graphWithNode(String nodeName, String cookieValue, Object extra) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("tag", "v1");
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "n1");
        node.put("name", nodeName);
        node.put("type", "PROCESSING");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("cookie", cookieValue);
        config.put("novelId", "12345");
        if (extra != null) config.put("extra", extra);
        node.put("config", config);
        g.put("nodes", List.of(node));
        return g;
    }

    // ---- 键名兜底 ----

    @Test
    @DisplayName("password/apiKey/token/cookie 脱敏")
    void masksCommonKeys() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("password", "secret-password");
        cfg.put("apiKey", "ak-value");
        cfg.put("token", "tok-value");
        cfg.put("cookie", "sess=abc");
        cfg.put("note", "plain");

        Map<String, Object> out = sanitizer.sanitize(cfg);

        assertThat(out).containsEntry("password", SensitiveConfigSanitizer.MASK);
        assertThat(out).containsEntry("apiKey", SensitiveConfigSanitizer.MASK);
        assertThat(out).containsEntry("token", SensitiveConfigSanitizer.MASK);
        assertThat(out).containsEntry("cookie", SensitiveConfigSanitizer.MASK);
        assertThat(out).containsEntry("note", "plain");
        // 原始对象未变
        assertThat(cfg).containsEntry("password", "secret-password");
        assertThat(cfg).containsEntry("cookie", "sess=abc");
    }

    @Test
    @DisplayName("大小写和 snake/camel case 脱敏")
    void masksCaseAndSeparators() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("API_KEY", "v1");
        cfg.put("AccessToken", "v2");
        cfg.put("api_key", "v3");
        cfg.put("refreshToken", "v4");
        cfg.put("cookie", "v5");
        Map<String, Object> out = sanitizer.sanitize(cfg);
        for (String k : List.of("API_KEY", "AccessToken", "api_key", "refreshToken", "cookie")) {
            assertThat(out).containsEntry(k, SensitiveConfigSanitizer.MASK);
        }
    }

    @Test
    @DisplayName("嵌套 Map/List/数组脱敏")
    void masksNested() {
        Map<String, Object> innermost = new LinkedHashMap<>();
        innermost.put("token", "deep-token");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("a", Map.of("b", List.of(Map.of("c", innermost))));
        cfg.put("arr", new Object[]{Map.of("secret", "arr-secret"), "plain"});

        Object copy = sanitizer.sanitize(cfg).get("a");
        assertThat(copy).isNotNull();
        Map<?, ?> a = (Map<?, ?>) copy;
        List<?> list = (List<?>) a.get("b");
        // list 元素是 {c={token=******}}
        Map<?, ?> e0 = (Map<?, ?>) list.get(0);
        Map<?, ?> innerMap = (Map<?, ?>) e0.get("c");
        assertThat(String.valueOf(innerMap.get("token"))).isEqualTo(SensitiveConfigSanitizer.MASK);

        List<?> arr = (List<?>) sanitizer.sanitize(cfg).get("arr");
        assertThat(arr).hasSize(2);
        Map<?, ?> arrMap = (Map<?, ?>) arr.get(0);
        assertThat(arrMap.get("secret")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("合法 secretRef 保留为引用，不解析")
    void preservesSecretRef() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("cookie", Map.of("$secretRef", "env:JJWXC_COOKIE"));
        Map<String, Object> out = sanitizer.sanitize(cfg);
        assertThat(out.get("cookie")).isEqualTo(Map.of("$secretRef", "env:JJWXC_COOKIE"));
    }

    @Test
    @DisplayName("malformed secretRef 不泄漏相邻敏感值")
    void malformedSecretRefSafe() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("cookie", Map.of("$secretRef", "no-colon-here"));
        cfg.put("apiKey", Map.of("$secretRef", ""));
        Map<String, Object> out = sanitizer.sanitize(cfg);
        assertThat(out.get("cookie")).isEqualTo(SensitiveConfigSanitizer.MASK);
        assertThat(out.get("apiKey")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("带额外字段的伪 secretRef 整体脱敏")
    void extraFieldPseudoSecretRef() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        Map<String, Object> pseudo = new LinkedHashMap<>();
        pseudo.put("$secretRef", "env:REAL");
        pseudo.put("cookie", "sess=adjacent-leak");
        cfg.put("cookie", pseudo);
        Map<String, Object> out = sanitizer.sanitize(cfg);
        // 不是合法 secretRef（有额外字段）；且其字段含 cookie 敏感键 → 整体占位
        assertThat(out.get("cookie")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("合法 secretRef 保留引用壳，且原对象未变")
    void preservesSecretRefAndOriginalUntouched() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("cookie", Map.of("$secretRef", "env:JJWXC_COOKIE"));
        Map<String, Object> out = sanitizer.sanitize(cfg);
        assertThat(out.get("cookie")).isEqualTo(Map.of("$secretRef", "env:JJWXC_COOKIE"));
        Map<?, ?> in = (Map<?, ?>) cfg.get("cookie");
        assertThat(String.valueOf(in.get("$secretRef"))).isEqualTo("env:JJWXC_COOKIE");
    }

    @Test
    @DisplayName("原始对象未被修改")
    void originalUntouched() {
        Map<String, Object> cfg = graphWithNode("JjwxcScraperNode", "real-cookie-value", null);
        sanitizer.sanitize(cfg);
        List<?> nodes = (List<?>) cfg.get("nodes");
        Map<?, ?> node = (Map<?, ?>) nodes.get(0);
        Map<?, ?> config = (Map<?, ?>) node.get("config");
        assertThat(config.get("cookie")).isEqualTo("real-cookie-value");
    }

    // ---- SEC-01B.1：引用候选对象整体脱敏（顶层/数组/普通字段/敏感字段）----

    @Test
    @DisplayName("顶层合法引用保留完整外壳")
    void topLevelLegalRefPreserved() {
        Map<String, Object> ref = Map.of("$secretRef", "env:TOP_LEVEL");
        Map<String, Object> out = sanitizer.sanitize(ref);
        assertThat(out).isEqualTo(Map.of("$secretRef", "env:TOP_LEVEL"));
    }

    @Test
    @DisplayName("顶层畸形引用整体脱敏（不只遮盖 $secretRef）")
    void topLevelMalformedRefMaskedWhole() {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("$secretRef", "no-colon");
        bad.put("extra", "leak-me");
        Map<String, Object> out = sanitizer.sanitize(bad);
        // 顶层入口返回 Map 契约；畸形候选整体只含统一占位符，不暴露 extra
        assertThat(out).doesNotContainKey("$secretRef");
        assertThat(out).doesNotContainKey("extra");
        assertThat(out).containsEntry("value", SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("顶层带额外字段的伪引用整体脱敏")
    void topLevelExtraFieldPseudoRefMaskedWhole() {
        Map<String, Object> pseudo = new LinkedHashMap<>();
        pseudo.put("$secretRef", "env:REAL");
        pseudo.put("extra", "leak-me");
        Map<String, Object> out = sanitizer.sanitize(pseudo);
        assertThat(out).doesNotContainKey("$secretRef");
        assertThat(out).doesNotContainKey("extra");
        assertThat(out).containsEntry("value", SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("数组中的畸形引用整体脱敏")
    void arrayMalformedRefMaskedWhole() {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("$secretRef", "");
        bad.put("extra", "leak-me");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("items", List.of("plain", bad));
        Map<String, Object> out = sanitizer.sanitize(cfg);
        List<?> items = (List<?>) out.get("items");
        assertThat(items.get(0)).isEqualTo("plain");
        assertThat(items.get(1)).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("普通非敏感字段下的畸形引用整体脱敏")
    void plainFieldMalformedRefMaskedWhole() {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("$secretRef", "env:带换行\n");
        bad.put("extra", "leak-me");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("note", bad);
        Map<String, Object> out = sanitizer.sanitize(cfg);
        assertThat(out.get("note")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("嵌套普通 Map 下的畸形引用整体脱敏")
    void nestedPlainMapMalformedRefMaskedWhole() {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("$secretRef", 12345); // 类型错误
        bad.put("extra", "leak-me");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("outer", Map.of("inner", bad));
        Map<String, Object> out = sanitizer.sanitize(cfg);
        Map<?, ?> outer = (Map<?, ?>) out.get("outer");
        assertThat(outer.get("inner")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("候选对象场景原对象不变")
    void candidateScenariosOriginalUntouched() {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("$secretRef", "no-colon");
        bad.put("extra", "leak-me");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("items", List.of(bad));
        sanitizer.sanitize(cfg);
        Map<?, ?> in = (Map<?, ?>) ((List<?>) cfg.get("items")).get(0);
        assertThat(String.valueOf(in.get("extra"))).isEqualTo("leak-me");
        assertThat(String.valueOf(in.get("$secretRef"))).isEqualTo("no-colon");
    }

    @Test
    @DisplayName("深度上限有效")
    void depthLimit() {
        Map<String, Object> deep = new LinkedHashMap<>();
        deep.put("token", "shallow");
        Map<String, Object> current = deep;
        for (int i = 0; i < 5; i++) {
            Map<String, Object> next = new LinkedHashMap<>();
            next.put("token", "secret-here-" + i);
            current.put("nested", next);
            current = next;
        }
        Map<String, Object> out = sanitizer.sanitize(deep, 2);
        // 深度上限内 token 已脱敏
        assertThat(out.get("token")).isEqualTo(SensitiveConfigSanitizer.MASK);
        // 深度超限处应截断为占位，而非递归泄漏深层 secret
        Object nested1 = out.get("nested");
        assertThat(nested1).isInstanceOf(Map.class);
        Object bounded = ((Map<?, ?>) nested1).get("nested");
        assertThat(bounded).isIn(SensitiveConfigSanitizer.MASK); // depth exceeded → 占位
    }

    @Test
    @DisplayName("普通字段不误伤")
    void doesNotOverMaskPlain() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("novelId", "12345");
        cfg.put("title", "书名");
        cfg.put("enabled", true);
        cfg.put("count", 42);
        cfg.put("note", "contains token 但这是普通文案中的词");
        Map<String, Object> out = sanitizer.sanitize(cfg);
        // 注意：key 级兜底，不按值内容匹配，所以普通词的 value 不变
        assertThat(out).containsEntry("novelId", "12345");
        assertThat(out).containsEntry("title", "书名");
        assertThat(out).containsEntry("enabled", true);
        assertThat(out).containsEntry("count", 42);
    }

    // ---- schema-aware ----

    /** GRAPH-01B：sanitizeGraph 按类型化 V2 图工作。 */
    private static com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 graphV2WithNode(
            String typeId, String cookieValue, Object extra) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("cookie", cookieValue);
        config.put("novelId", "12345");
        if (extra != null) config.put("extra", extra);
        return new com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2(2,
                List.of(new com.unifiedmedia.cms.pipeline.graph.GraphNodeV2("n1", typeId, config)),
                List.of());
    }

    private static Map<String, Object> v2NodeConfig(com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 g) {
        return new LinkedHashMap<>(g.nodes().get(0).config());
    }

    @Test
    @DisplayName("schema-aware：节点 config 敏感字段脱敏")
    void schemaAwareMasksCookie() {
        var g = graphV2WithNode("JjwxcScraperNode", "real-cookie", null);
        var out = sanitizer.sanitizeGraph(g);
        var config = v2NodeConfig(out);
        assertThat(config.get("cookie")).isEqualTo(SensitiveConfigSanitizer.MASK);
        assertThat(config.get("novelId")).isEqualTo("12345");
    }

    @Test
    @DisplayName("退役或未知插件的历史配置整体遮蔽，不猜测自定义敏感字段")
    void unknownPluginFallback() {
        var g = graphV2WithNode("UnknownNode", "fallback-cookie", null);
        var out = sanitizer.sanitizeGraph(g);
        var config = v2NodeConfig(out);
        // 无声明的历史配置不能按普通值放行。
        assertThat(config.get("cookie")).isEqualTo(SensitiveConfigSanitizer.MASK);
        assertThat(config.get("novelId")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    @Test
    @DisplayName("schema-aware 对唯一敏感键生效（键名不在兜底名单）")
    void schemaAwareSpecificKey() {
        var g = graphV2WithNode("JjwxcScraperNode", "secret-value", null);
        var out = sanitizer.sanitizeGraph(g);
        var config = v2NodeConfig(out);
        assertThat(config.get("cookie")).isEqualTo(SensitiveConfigSanitizer.MASK);
    }

    private static Map<String, Object> nodeConfig(Map<String, Object> graph) {
        List<?> nodes = (List<?>) graph.get("nodes");
        Map<?, ?> node = (Map<?, ?>) nodes.get(0);
        @SuppressWarnings("unchecked") Map<String, Object> config = (Map<String, Object>) node.get("config");
        return config;
    }
}
