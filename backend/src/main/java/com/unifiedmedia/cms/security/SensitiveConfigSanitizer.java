package com.unifiedmedia.cms.security;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.plugin.PluginConfigurationSchemas;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 服务端敏感配置快照脱敏（SEC-01A）— 无副作用的关键安全边界。
 * <p>
 * <b>职责：</b>输入任意嵌套 Map/List/数组，输出脱敏副本；不修改原始对象。
 * 对原始密钥值输出统一占位符 {@code ******}；对合法
 * {@code {"$secretRef": "env:..."}} 引用保留引用而不解析；对 malformed secretRef
 * 安全处理（脱敏为占位符，不抛出内部信息）。
 * <p>
 * <b>两条规则配合（schema-aware + 键名兜底）：</b>
 * <ul>
 *   <li><b>schema-aware：</b>对 {@code executionGraphSnapshot}，通过直接插件配置声明中
 *       {@link ConfigFieldDef#sensitive()} 判定节点 {@code config} 中敏感字段（如晋江/豆瓣 Cookie）；</li>
 *   <li><b>键名兜底：</b>对旧图、未知插件、独立字段，按敏感键名（大小写及 snake/camel 不敏感）
 *       做防御性脱敏。</li>
 * </ul>
 * <p>
 * 不记录被替换的原始值；不把整个普通配置对象粗暴替换成字符串；不误伤 secretRef 本身。
 * <p>
 * <b>SEC-01A 边界：</b>本组件只做对外 DTO 的脱敏副本。数据库中的原始 Run 实体
 * （含明文 Cookie/API Key）不被修改；历史图已不可执行；新运行使用独立的业务计划。
 * 静态存储保护（加密 / 迁移）在 SEC-01B/C 完成。
 */
@Component
public class SensitiveConfigSanitizer {

    /** 统一占位符。 */
    public static final String MASK = "******";

    /** secretRef 标记键（只读审计与脱敏共用常量；指向 pipeline-core SecretRef.REF_KEY）。 */
    public static String refKeyForAudit() {
        return com.unifiedmedia.cms.pipeline.core.SecretRef.REF_KEY;
    }

    /** 默认最大递归深度。 */
    static final int DEFAULT_MAX_DEPTH = 32;

    /** 敏感键名（小写）— 唯一定义移入 {@link SensitiveKeys}，避免第二份会漂移的关键词表。 */
    static final Set<String> SENSITIVE_KEYS = SensitiveKeys.DEFAULT;

    private final PluginConfigurationSchemas schemas;

    public SensitiveConfigSanitizer(PluginConfigurationSchemas schemas) {
        this.schemas = schemas;
    }

    /**
     * 脱敏任意嵌套结构（不拆解 node-config 语义，纯键名兜底）。用于 jobConfigs 等
     * 无节点 schema 的配置快照。
     */
    public Map<String, Object> sanitize(Map<String, Object> value) {
        return sanitize(value, DEFAULT_MAX_DEPTH);
    }

    public Map<String, Object> sanitize(Map<String, Object> value, int maxDepth) {
        if (value == null) return null;
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
        Object copy = deepRedactValue(value, maxDepth, seen, ".", SENSITIVE_KEYS);
        if (copy instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<String, Object> out = (Map<String, Object>) copy;
            return out;
        }
        // 顶层候选对象畸形（如伪 secretRef）→ 整体脱敏为一个含占位符的 Map，
        // 保持入口 Map 返回契约；调用方按值使用时得到的也是统一占位符。
        Map<String, Object> masked = new LinkedHashMap<>();
        masked.put("value", copy);
        return masked;
    }

    /**
     * schema-aware 脱敏 Graph V2 快照（GRAPH-01B 五.3：节点识别唯一依据
     * {@code GraphNodeV2.typeId}）：对每个节点的敏感 config 字段统一脱敏为 MASK，
     * secretRef 外壳保留（外壳本身非密钥）。返回全新不可变 Graph V2。
     */
    public com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 sanitizeGraph(
            com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2 graph) {
        if (graph == null) return null;
        java.util.List<com.unifiedmedia.cms.pipeline.graph.GraphNodeV2> sanitized = new java.util.ArrayList<>();
        for (var node : graph.nodes()) {
            var declared = schemas.find(node.typeId());
            java.util.Set<String> schemaKeys = new java.util.LinkedHashSet<>();
            if (declared.isPresent()) {
                for (ConfigFieldDef f : declared.get()) {
                    if (f != null && f.sensitive()) schemaKeys.add(f.key());
                }
            }
            java.util.Map<String, Object> config = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<String, Object> e : node.config().entrySet()) {
                String k = e.getKey();
                if (declared.isEmpty() || schemaKeys.stream().anyMatch(key -> key.equalsIgnoreCase(k)) || isSensitiveKey(k, SENSITIVE_KEYS)) {
                    config.put(k, redactSensitiveValue(e.getValue()));
                } else {
                    config.put(k, deepRedactValue(e.getValue(), DEFAULT_MAX_DEPTH, new IdentityHashMap<>(), ".", SENSITIVE_KEYS));
                }
            }
            sanitized.add(new com.unifiedmedia.cms.pipeline.graph.GraphNodeV2(
                    node.id(), node.typeId(), config));
        }
        return new com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2(
                graph.schemaVersion(), sanitized, graph.edges());
    }

    // ==================== 内部实现 ====================

    private Object deepRedactValue(Object value, int depth, IdentityHashMap<Object, Boolean> seen,
                                   String path, Set<String> fallbackKeys) {
        if (value == null) return null;
        if (depth <= 0) {
            // 深度上限：不再深入。普通标量原样，容器截断为占位兜底，宁可过 sanitize 也不可能泄漏深层。
            return maskOrScalar(value);
        }
        if (value instanceof Map<?, ?> m) {
            // 引用候选对象（SEC-01B.1）：任意对象只要含有 $secretRef 键即视为候选——
            // 合法精确结构保留完整外壳；畸形/额外字段/类型错误整体脱敏，
            // 绝不只遮盖 $secretRef 后继续暴露其他字段。
            if (m.containsKey(SecretRef.REF_KEY)) {
                return handleSecretRef(m);
            }
            if (isNodeDefMap(m)) {
                // 节点定义：若形如 node {name, config}，进入 schema-aware 分支。
                // 构造拷贝时跳过 config（避免先经通用递归再被 schema-aware 覆盖，见 seen 守卫），
                // config 走 schema-aware 的 copyConfig。
                Map<String, Object> copy = new LinkedHashMap<>();
                if (!seen.containsKey(m)) {
                    seen.put(m, Boolean.TRUE);
                }
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    String k = String.valueOf(e.getKey());
                    if (k.equals("config")) continue;
                    Object v = e.getValue();
                    if (isSensitiveKey(k, fallbackKeys)) {
                        copy.put(k, redactSensitiveValue(v));
                    } else {
                        copy.put(k, deepRedactValue(v, depth - 1, seen, path + "/" + k, fallbackKeys));
                    }
                }
                Object config = m.get("config");
                if (config instanceof Map<?, ?>) {
                    Map<String, String> sensitiveKeys = sensitiveConfigKeys(m);
                    Map<String, Object> configCopy = copyConfig(
                            (Map<?, ?>) config, depth, seen, path + "/config", sensitiveKeys);
                    copy.put("config", configCopy);
                } else if (config != null) {
                    // config 非 Map（异常数据）：直接深度拷贝
                    copy.put("config", deepRedactValue(config, depth - 1, seen, path + "/config", fallbackKeys));
                }
                return copy;
            }
            // 普通 Map
            return copyMap(m, depth, seen, path, fallbackKeys);
        }
        if (value instanceof List<?> l) {
            List<Object> copy = new ArrayList<>(l.size());
            for (int i = 0; i < l.size(); i++) {
                copy.add(deepRedactValue(l.get(i), depth - 1, seen, path + "[" + i + "]", fallbackKeys));
            }
            return copy;
        }
        if (value instanceof Object[]) {
            Object[] arr = (Object[]) value;
            List<Object> copy = new ArrayList<>(arr.length);
            for (int i = 0; i < arr.length; i++) {
                copy.add(deepRedactValue(arr[i], depth - 1, seen, path + "[" + i + "]", fallbackKeys));
            }
            return copy;
        }
        // 标量：String/Number/Boolean 等不可变值原样
        return value;
    }

    private boolean isNodeDefMap(Map<?, ?> m) {
        return m.containsKey("name") && m.containsKey("config")
                && (m.containsKey("type") || m.containsKey("id"));
    }

    private Map<String, Object> copyMap(Map<?, ?> m, int depth, IdentityHashMap<Object, Boolean> seen,
                                        String path, Set<String> fallbackKeys) {
        if (seen.containsKey(m)) {
            // 循环引用保护：截断而不是无限递归
            return new LinkedHashMap<>();
        }
        seen.put(m, Boolean.TRUE);
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object v = e.getValue();
            if (isSensitiveKey(k, fallbackKeys)) {
                copy.put(k, redactSensitiveValue(v));
            } else {
                copy.put(k, deepRedactValue(v, depth - 1, seen, path + "/" + k, fallbackKeys));
            }
        }
        return copy;
    }

    /** 复制节点 config（schema-aware 深度）。 */
    private Map<String, Object> copyConfig(Map<?, ?> config, int depth, IdentityHashMap<Object, Boolean> seen,
                                           String path, Map<String, String> sensitiveKeys) {
        if (seen.containsKey(config)) return new LinkedHashMap<>();
        seen.put(config, Boolean.TRUE);
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : config.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object v = e.getValue();
            // schema-aware 优先：节点敏感字段（即使键名不在兜底名单）一律脱敏
            boolean schemaSensitive = sensitiveKeys.containsKey(k.toLowerCase(Locale.ROOT));
            if (schemaSensitive || isSensitiveKey(k, SENSITIVE_KEYS)) {
                copy.put(k, redactSensitiveValue(v));
            } else {
                copy.put(k, deepRedactValue(v, depth - 1, seen, path + "/" + k, SENSITIVE_KEYS));
            }
        }
        return copy;
    }

    /** 根据节点的 ConfigFieldDef.sensitive() 计算 config 的关键字集合。 */
    private Map<String, String> sensitiveConfigKeys(Map<?, ?> nodeMap) {
        Object nodeNameObj = nodeMap.get("name");
        String nodeName = nodeNameObj != null ? String.valueOf(nodeNameObj) : null;
        if (nodeName == null) return Map.of();
        List<ConfigFieldDef> schema = schemas.find(nodeName).orElseGet(() ->
                nodeMap.get("config") instanceof Map<?, ?> config
                        ? config.keySet().stream().map(key -> ConfigFieldDef.secret(String.valueOf(key), "历史配置")).toList()
                        : List.of());
        Map<String, String> keys = new LinkedHashMap<>();
        for (ConfigFieldDef f : schema) {
            if (f.sensitive()) keys.put(f.key().toLowerCase(Locale.ROOT), f.key());
        }
        return keys;
    }

    private boolean isSensitiveKey(String key, Set<String> allowed) {
        return SensitiveKeys.isSensitive(key, allowed);
    }

    /** 敏感键的值：合法 secretRef（候选对象整体判定）保留引用；否则脱敏为占位符。 */
    private Object redactSensitiveValue(Object v) {
        if (v == null) return null;
        if (v instanceof Map<?, ?> m && m.containsKey(SecretRef.REF_KEY)) {
            return handleSecretRef(m);
        }
        return MASK;
    }

    /** 处理 secretRef：合法保留引用；malformed 安全处理为占位符，不抛内部信息。 */
    private Object handleSecretRef(Map<?, ?> m) {
        try {
            SecretRef ref = SecretRef.fromMap(m);
            return ref.toMap();
        } catch (IllegalArgumentException e) {
            // malformed secretRef：不返回内部错误信息，统一脱敏为占位符
            return MASK;
        }
    }

    private Object maskOrScalar(Object v) {
        if (v instanceof String || v instanceof Number || v instanceof Boolean || v == null) {
            return v;
        }
        return MASK;
    }
}
