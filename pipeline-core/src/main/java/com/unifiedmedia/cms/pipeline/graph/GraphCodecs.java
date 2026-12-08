package com.unifiedmedia.cms.pipeline.graph;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Graph V2 严格 JSON 编解码（GRAPH-01A 五）— 唯一反序列化边界，fail closed。
 * <p>
 * 规则：
 * <ul>
 *   <li>未知顶层 / node / edge 字段拒绝（自定义 deserializer 逐字段白名单）；</li>
 *   <li>schemaVersion 缺失或 != 2 拒绝；</li>
 *   <li>config 中非 JSON 安全结构（null 值、NaN/Infinity、非 String key、
 *       嵌套非法类型）拒绝 —— 交由 {@link GraphNodeV2#validateAndCopyValue}；</li>
 *   <li>错误消息不含 secret/cookie/token/完整 URL 查询/配置原值；</li>
 *   <li>重复 JSON key 由 Jackson streaming parser 的严格重复检测在建树前拒绝；</li>
 * </ul>
 * 单例 codec：全部 Graph V2 反序列化共用一个私有 mapper，不得散落解析实现。
 * 反序列化产生的异常消息固定、不含原始输入值。
 */
public final class GraphCodecs {

    /** 防止验证接口接收无限大的内嵌配置；字符上限按 JSON 文本而非密钥值报告。 */
    public static final int MAX_JSON_CHARS = 4 * 1024 * 1024;

    private GraphCodecs() {
    }

    /** 反序列化失败（结构/字段/类型错误）。message 面向用户，不含原值。 */
    public static final class GraphDeserializationException extends RuntimeException {
        public GraphDeserializationException(String message) { super(message); }
        public GraphDeserializationException(String message, Throwable cause) { super(message, cause); }
    }

    /** 唯一 Graph V2 ObjectMapper：禁用一切宽松特性；数值不转 Double 以外的隐式类型。 */
    private static final ObjectMapper MAPPER = buildMapper();

    private static ObjectMapper buildMapper() {
        ObjectMapper m = new ObjectMapper();
        m.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        // 严格数字：NaN/Infinity 直接抛异常（不依赖 GraphNodeV2 兜底）
        m.configure(com.fasterxml.jackson.core.JsonParser.Feature.ALLOW_NON_NUMERIC_NUMBERS, false);
        SimpleModule module = new SimpleModule("graph-v2-strict");
        module.addDeserializer(GraphDefinitionV2.class, new StrictGraphDeserializer());
        m.registerModule(module);
        return m;
    }

    /** JSON 字符串 → GraphDefinitionV2（fail closed）。 */
    public static GraphDefinitionV2 parse(String json) {
        if (json == null || json.length() > MAX_JSON_CHARS) {
            throw new GraphDeserializationException("Graph V2 JSON 为空或超过大小上限");
        }
        try {
            return MAPPER.readValue(json, GraphDefinitionV2.class);
        } catch (GraphDeserializationException e) {
            throw e;
        } catch (Exception e) {
            throw new GraphDeserializationException(
                    "Graph V2 JSON 解析失败：结构/字段/类型非法（原因: " + safeReason(e) + "）", e);
        }
    }

    /** 异常原因脱敏：只保留异常类名（Jackson 原始消息可能含输入片段）。 */
    private static String safeReason(Exception e) {
        return e.getClass().getSimpleName();
    }

    // ==================== 严格反序列化器 ====================

    private static final class StrictGraphDeserializer extends StdDeserializer<GraphDefinitionV2> {
        private StrictGraphDeserializer() { super(GraphDefinitionV2.class); }

        @Override
        public GraphDefinitionV2 deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            JsonNode root = p.getCodec().readTree(p);
            if (root == null || !root.isObject()) {
                throw new GraphDeserializationException("Graph V2 根必须是 JSON 对象");
            }
            // 未知顶层字段拒绝
            List<String> allowedTop = List.of("schemaVersion", "nodes", "edges");
            rejectUnknownFields(root, allowedTop, "");
            // schemaVersion 必须存在且为 2
            JsonNode version = root.get("schemaVersion");
            if (version == null) {
                throw new GraphDeserializationException("缺少 schemaVersion 字段");
            }
            if (!version.isIntegralNumber() || version.asInt() != GraphDefinitionV2.SCHEMA_VERSION) {
                throw new GraphDeserializationException(
                        "schemaVersion 必须严格为 " + GraphDefinitionV2.SCHEMA_VERSION);
            }
            // nodes
            JsonNode nodesNode = root.get("nodes");
            if (nodesNode == null || !nodesNode.isArray()) {
                throw new GraphDeserializationException("nodes 必须为数组");
            }
            List<GraphNodeV2> nodes = new ArrayList<>();
            int i = 0;
            for (JsonNode n : nodesNode) {
                nodes.add(parseNode(n, "nodes[" + i + "]"));
                i++;
            }
            // edges 必须显式存在；可为空数组。
            List<GraphEdgeV2> edges = new ArrayList<>();
            JsonNode edgesNode = root.get("edges");
            if (edgesNode == null || !edgesNode.isArray()) {
                throw new GraphDeserializationException("edges 必须为数组");
            }
            int j = 0;
            for (JsonNode e : edgesNode) {
                edges.add(parseEdge(e, "edges[" + j + "]"));
                j++;
            }
            try {
                return new GraphDefinitionV2(GraphDefinitionV2.SCHEMA_VERSION, nodes, edges);
            } catch (IllegalArgumentException e) {
                throw new GraphDeserializationException(safeModelMessage(e));
            }
        }

        private GraphNodeV2 parseNode(JsonNode n, String path) {
            if (n == null || !n.isObject()) {
                throw new GraphDeserializationException("节点必须是对象（" + path + "）");
            }
            rejectUnknownFields(n, List.of("id", "typeId", "config"), path);
            JsonNode id = n.get("id");
            if (id == null || !id.isTextual()) {
                throw new GraphDeserializationException("节点缺少字符串 id（" + path + "）");
            }
            JsonNode typeId = n.get("typeId");
            if (typeId == null || !typeId.isTextual()) {
                throw new GraphDeserializationException("节点缺少字符串 typeId（" + path + "）");
            }
            Map<String, Object> config = new LinkedHashMap<>();
            JsonNode configNode = n.get("config");
            if (configNode != null) {
                if (!configNode.isObject()) {
                    throw new GraphDeserializationException(
                            "config 必须为 JSON 对象（" + path + ".config）");
                }
                config = jsonSafeMap(configNode, path + ".config");
            }
            try {
                return new GraphNodeV2(id.asText(), typeId.asText(), config);
            } catch (IllegalArgumentException e) {
                throw new GraphDeserializationException(safeModelMessage(e));
            }
        }

        private GraphEdgeV2 parseEdge(JsonNode e, String path) {
            if (e == null || !e.isObject()) {
                throw new GraphDeserializationException("边必须是对象（" + path + "）");
            }
            rejectUnknownFields(e, List.of("id", "sourceNodeId", "sourcePortId",
                    "targetNodeId", "targetPortId"), path);
            String id = requiredText(e, "id", path);
            String sourceNodeId = requiredText(e, "sourceNodeId", path);
            String sourcePortId = requiredText(e, "sourcePortId", path);
            String targetNodeId = requiredText(e, "targetNodeId", path);
            String targetPortId = requiredText(e, "targetPortId", path);
            try {
                return new GraphEdgeV2(id, sourceNodeId, sourcePortId, targetNodeId, targetPortId);
            } catch (IllegalArgumentException ex) {
                throw new GraphDeserializationException(safeModelMessage(ex));
            }
        }

        private String requiredText(JsonNode obj, String field, String path) {
            JsonNode v = obj.get(field);
            if (v == null || !v.isTextual() || v.asText().isBlank()) {
                throw new GraphDeserializationException(
                        "边缺少字符串 " + field + "（" + path + "." + field + "）");
            }
            return v.asText();
        }

        /** JsonNode 对象 → JSON 安全 Map（递归；非 String key 不可能出现于 Jackson 树）。 */
        private Map<String, Object> jsonSafeMap(JsonNode obj, String path) {
            Map<String, Object> out = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = obj.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                out.put(e.getKey(), jsonSafeValue(e.getValue(), path + "." + e.getKey()));
            }
            return out;
        }

        private Object jsonSafeValue(JsonNode v, String path) {
            if (v == null || v.isNull()) {
                throw new GraphDeserializationException("配置值不允许 null（" + path + "）");
            }
            if (v.isTextual()) return v.asText();
            if (v.isBoolean()) return v.asBoolean();
            if (v.isIntegralNumber()) {
                if (v.canConvertToLong()) return v.asLong();
                throw new GraphDeserializationException("配置整数超长（" + path + "）");
            }
            if (v.isFloatingPointNumber()) {
                double d = v.asDouble();
                if (!Double.isFinite(d)) {
                    throw new GraphDeserializationException("配置数字必须有限（" + path + "）");
                }
                return d;
            }
            if (v.isObject()) return jsonSafeMap(v, path);
            if (v.isArray()) {
                List<Object> list = new ArrayList<>();
                int i = 0;
                for (JsonNode item : v) {
                    list.add(jsonSafeValue(item, path + "[" + i + "]"));
                    i++;
                }
                return list;
            }
            // POJONode / 二进制 / MissingNode 等：一律拒绝
            throw new GraphDeserializationException(
                    "配置值类型非法（仅允许字符串/数字/布尔/对象/数组）（" + path + "）");
        }

        private void rejectUnknownFields(JsonNode obj, List<String> allowed, String path) {
            List<String> unknown = new ArrayList<>();
            Iterator<String> names = obj.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!allowed.contains(name)) unknown.add(name);
            }
            if (!unknown.isEmpty()) {
                throw new GraphDeserializationException(
                        "存在未声明字段（" + (path.isEmpty() ? "根" : path) + "）");
            }
        }

        /** 模型异常消息转安全消息：模型消息只含规则描述与 ID 键名，不含值。 */
        private String safeModelMessage(IllegalArgumentException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            // 防御：若消息中出现 "重复节点实例 ID: xxx" 等，ID 本身非敏感，保留。
            return msg.isBlank() ? "Graph V2 结构非法" : msg;
        }
    }
    /** GraphDefinitionV2 → JSON 安全 raw Map（供实体 jsonb 持久化适配层唯一转换）。 */
    public static Map<String, Object> toMap(GraphDefinitionV2 graph) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> out = MAPPER.readValue(write(graph), Map.class);
            return out;
        } catch (Exception e) {
            throw new GraphDeserializationException("Graph V2 Map 转换失败（" + e.getClass().getSimpleName() + "）");
        }
    }

    /** raw Map（实体 jsonb 读出）→ GraphDefinitionV2（唯一反序列化入口；重新执行领域不变量）。 */
    public static GraphDefinitionV2 parseMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new GraphDeserializationException("Graph V2 raw Map 为空");
        }
        try {
            return parse(MAPPER.writeValueAsString(raw));
        } catch (GraphDeserializationException e) {
            throw e;
        } catch (Exception e) {
            throw new GraphDeserializationException("Graph V2 raw Map 解析失败（" + e.getClass().getSimpleName() + "）");
        }
    }

    // ==================== 序列化（唯一写出边界） ====================

    /**
     * GraphDefinitionV2 → 严格 JSON（唯一写出边界）。
     * 输出结构即 parse 的输入结构；config 值已由模型保证 JSON 安全。
     */
    public static String write(GraphDefinitionV2 graph) {
        try {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("schemaVersion", graph.schemaVersion());
            var nodes = root.putArray("nodes");
            for (GraphNodeV2 n : graph.nodes()) {
                ObjectNode node = nodes.addObject();
                node.put("id", n.id());
                node.put("typeId", n.typeId());
                ObjectNode config = node.putObject("config");
                writeConfig(config, n.config());
            }
            var edges = root.putArray("edges");
            for (GraphEdgeV2 e : graph.edges()) {
                ObjectNode edge = edges.addObject();
                edge.put("id", e.id());
                edge.put("sourceNodeId", e.sourceNodeId());
                edge.put("sourcePortId", e.sourcePortId());
                edge.put("targetNodeId", e.targetNodeId());
                edge.put("targetPortId", e.targetPortId());
            }
            return MAPPER.writeValueAsString(root);
        } catch (GraphDeserializationException e) {
            throw e;
        } catch (Exception e) {
            throw new GraphDeserializationException("Graph V2 序列化失败（" + e.getClass().getSimpleName() + "）");
        }
    }

    private static void writeConfig(ObjectNode parent, Map<String, Object> config) {
        for (Map.Entry<String, Object> e : config.entrySet()) {
            parent.set(e.getKey(), writeValueNode(e.getValue()));
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode writeValueNode(Object value) {
        if (value == null) throw new GraphDeserializationException("配置值不允许 null");
        if (value instanceof String s) return MAPPER.getNodeFactory().textNode(s);
        if (value instanceof Boolean b) return MAPPER.getNodeFactory().booleanNode(b);
        if (value instanceof Integer i) return MAPPER.getNodeFactory().numberNode(i);
        if (value instanceof Long l) return MAPPER.getNodeFactory().numberNode(l);
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) throw new GraphDeserializationException("配置数字必须有限");
            return MAPPER.getNodeFactory().numberNode(d);
        }
        if (value instanceof Float f) {
            if (!Float.isFinite(f)) throw new GraphDeserializationException("配置数字必须有限");
            return MAPPER.getNodeFactory().numberNode(f);
        }
        if (value instanceof Map<?, ?> m) {
            ObjectNode obj = MAPPER.createObjectNode();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!(e.getKey() instanceof String k)) {
                    throw new GraphDeserializationException("配置对象 key 必须为字符串");
                }
                obj.set(k, writeValueNode(e.getValue()));
            }
            return obj;
        }
        if (value instanceof List<?> list) {
            var arr = MAPPER.createArrayNode();
            for (Object item : list) arr.add(writeValueNode(item));
            return arr;
        }
        throw new GraphDeserializationException("配置值类型非法");
    }
}