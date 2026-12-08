package com.unifiedmedia.cms.pipeline.graph;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.IdentityHashMap;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.regex.Pattern;

/**
 * Graph V2 节点实例（GRAPH-01A）— 图内稳定节点实例 ID + Node Registry 类型 ID + 私有配置。
 * <p>
 * 不变量（canonical constructor 强制，fail closed）：
 * <ul>
 *   <li>{@code id}：图内稳定实例 ID，规则 {@code [a-z][a-z0-9_-]{1,63}}（与端口 ID 同风格，
 *       小写开头避免 JSON/JS 环境大小写歧义），长度 2–64，不含控制字符；</li>
 *   <li>{@code typeId}：Node Registry 的稳定节点类型 ID（权威规则与
 *       {@code NodeMetadata} 一致：字母开头，字母/数字/下划线，2–64）。
 *       本类绝不从 label/name 反射或回退 typeId —— typeId 只能来自图定义显式声明；</li>
 *   <li>{@code config}：节点私有配置；深度防御性复制为不可变 Map；禁止 null key/value
 *       与非 String key（JSON 对象 key 恒为 String，其他 key 一律非法）。值只要求
 *       "JSON 安全"（String/Number/Boolean/Map/List 递归），语义校验由编译器按
 *       ConfigFieldDef schema 进行 —— 本类不做 secretRef 解析（结构合法性由
 *       {@link GraphCodecs} 在反序列化边界检查，provider/存在性校验由编译器/安全层进行）。</li>
 * </ul>
 * {@code toString()} 只输出 id/typeId 与 config 键集合，绝不输出 config 值。
 * 不依赖 Spring/JPA/PF4J。
 */
public final class GraphNodeV2 {

    /** 图内节点实例 ID 规则：小写字母开头，小写字母/数字/下划线/连字符，长度 2–64。 */
    public static final Pattern NODE_ID_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
    /** 节点类型 ID 规则：与 NodeMetadata 一致（字母开头，字母/数字/下划线，2–64）。 */
    public static final Pattern TYPE_ID_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9_]{1,63}");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");
    public static final int MAX_CONFIG_DEPTH = 32;
    public static final int MAX_CONTAINER_ENTRIES = 10_000;

    private final String id;
    private final String typeId;
    private final Map<String, Object> config;

    public GraphNodeV2(String id, String typeId, Map<String, Object> config) {
        this.id = validateId(id);
        this.typeId = validateTypeId(typeId);
        this.config = deepCopyConfig(config);
    }

    private static String validateId(String value) {
        if (value == null || !NODE_ID_PATTERN.matcher(value).matches()
                || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException(
                    "图节点实例 ID 非法：必须以小写字母开头，仅含小写字母/数字/下划线/连字符，长度 2-64");
        }
        return value;
    }

    private static String validateTypeId(String value) {
        if (value == null || !TYPE_ID_PATTERN.matcher(value).matches()
                || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException(
                    "图节点 typeId 非法：必须以字母开头，仅含字母/数字/下划线，长度 2-64");
        }
        return value;
    }

    /** 深度防御性复制；键必须为 String；值必须 JSON 安全；null 值拒绝（缺字段与 null 值同语义）。 */
    private static Map<String, Object> deepCopyConfig(Map<String, Object> source) {
        if (source == null || source.isEmpty()) return Map.of();
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : source.entrySet()) {
            Object key = e.getKey();
            if (!(key instanceof String k) || !isSafeConfigKey(k)) {
                throw new IllegalArgumentException("节点 config 的 Map key 必须为非空白字符串");
            }
            copy.put(k, validateAndCopyValue(e.getValue(), "config." + k));
        }
        return Collections.unmodifiableMap(copy);
    }

    /** JSON 安全值校验 + 递归不可变复制；任何 null/非法结构 fail closed。 */
    public static Object validateAndCopyValue(Object value, String path) {
        return validateAndCopyValue(value, path, 0, new IdentityHashMap<>());
    }

    private static Object validateAndCopyValue(Object value, String path, int depth,
                                               IdentityHashMap<Object, Boolean> visiting) {
        if (value == null) {
            throw new IllegalArgumentException("配置值不允许 null（" + safePath(path) + "）");
        }
        if (value instanceof String || value instanceof Boolean) return value;
        if (value instanceof Number n) return jsonSafeNumber(n, path);
        if (value instanceof Map<?, ?> m) {
            checkContainer(value, m.size(), path, depth, visiting);
            Map<String, Object> copy = new LinkedHashMap<>();
            try {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (!(e.getKey() instanceof String k) || !isSafeConfigKey(k)) {
                        throw new IllegalArgumentException(
                                "配置对象 key 必须为非空白且不含控制字符的字符串（" + safePath(path) + "）");
                    }
                    copy.put(k, validateAndCopyValue(e.getValue(), path + "." + k,
                            depth + 1, visiting));
                }
            } finally {
                visiting.remove(value);
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            checkContainer(value, list.size(), path, depth, visiting);
            List<Object> copy = new ArrayList<>(list.size());
            try {
                for (int i = 0; i < list.size(); i++) {
                    copy.add(validateAndCopyValue(list.get(i), path + "[" + i + "]",
                            depth + 1, visiting));
                }
            } finally {
                visiting.remove(value);
            }
            return Collections.unmodifiableList(copy);
        }
        throw new IllegalArgumentException(
                "配置值类型非法（仅允许字符串/数字/布尔/对象/数组）（" + safePath(path) + "）");
    }

    /** 仅接受可无损表达的 JSON 数字（整数与有限十进制），拒绝 NaN/Infinity。 */
    private static Number jsonSafeNumber(Number n, String path) {
        if (n instanceof Double d && (!Double.isFinite(d))) {
            throw new IllegalArgumentException("配置数字必须有限（" + safePath(path) + "）");
        }
        if (n instanceof Float f && (!Float.isFinite(f))) {
            throw new IllegalArgumentException("配置数字必须有限（" + safePath(path) + "）");
        }
        if (n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long
                || n instanceof BigInteger || n instanceof BigDecimal || n instanceof Float
                || n instanceof Double) {
            return n;
        }
        throw new IllegalArgumentException("配置数字类型不是 JSON 数字（" + safePath(path) + "）");
    }

    private static void checkContainer(Object container, int size, String path, int depth,
                                       IdentityHashMap<Object, Boolean> visiting) {
        if (depth >= MAX_CONFIG_DEPTH) {
            throw new IllegalArgumentException("配置嵌套深度超限（" + safePath(path) + "）");
        }
        if (size > MAX_CONTAINER_ENTRIES) {
            throw new IllegalArgumentException("配置容器条目数超限（" + safePath(path) + "）");
        }
        if (visiting.put(container, Boolean.TRUE) != null) {
            throw new IllegalArgumentException("配置结构不得循环引用（" + safePath(path) + "）");
        }
    }

    private static boolean isSafeConfigKey(String key) {
        return !key.isBlank() && !CONTROL_CHARS.matcher(key).find();
    }

    /** 错误路径脱敏：路径本身由模型构造（键名），额外防御性过滤控制字符。 */
    private static String safePath(String path) {
        return path == null ? "" : CONTROL_CHARS.matcher(path).replaceAll("?");
    }

    public String id() { return id; }
    public String typeId() { return typeId; }
    /** 不可变配置视图（本类构造时已深拷贝；调用方不得也无法修改）。 */
    public Map<String, Object> config() { return config; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GraphNodeV2 other)) return false;
        return id.equals(other.id) && typeId.equals(other.typeId) && config.equals(other.config);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, typeId, config);
    }

    @Override
    public String toString() {
        // 绝不输出 config 值 —— 只输出键名集合（键名本身非敏感）。
        return "GraphNodeV2{id=" + id + ", typeId=" + typeId
                + ", configKeys=" + config.keySet() + "}";
    }
}
