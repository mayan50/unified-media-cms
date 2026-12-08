package com.unifiedmedia.cms.pipeline.graph;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * GRAPH-01A 12.1：Graph V2 纯内核单元测试。
 * 覆盖：构造不变量、防御性复制、toString 不泄漏、issue 稳定排序、JSON codec 严格性。
 */
class GraphV2ModelTest {

    // ==================== GraphNodeV2 ====================

    @Test
    @DisplayName("节点：id/typeId 规则（小写开头/类型 ID 字母开头，长度 2-64）")
    void nodeIdRules() {
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("A-bad", "X", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("a", "X", Map.of())); // 太短
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("ok-id", "1bad", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("ok-id", "x", Map.of())); // 太短 typeId
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("ok-id", "Type With Space", Map.of()));
        var node = new GraphNodeV2("reader-1", "TxtDocumentReaderNode", Map.of());
        assertEquals("reader-1", node.id());
        assertEquals("TxtDocumentReaderNode", node.typeId());
    }

    @Test
    @DisplayName("节点 config：深度防御性复制 + 非 String key 拒绝 + null 值拒绝")
    void configDefensiveCopy() {
        Map<String, Object> mutable = new HashMap<>();
        mutable.put("sourcePriority", 10);
        mutable.put("nested", new HashMap<>(Map.of("inner", "v")));
        var node = new GraphNodeV2("n1", "TypeA", mutable);
        mutable.put("sourcePriority", 99); // 修改输入不影响模型
        assertEquals(10, ((Number) node.config().get("sourcePriority")).intValue());
        assertThrows(UnsupportedOperationException.class, () -> node.config().put("x", 1));
        // 非 String key（绕过泛型写入后传入）
        @SuppressWarnings({"unchecked", "rawtypes"})
        Map<String, Object> badKey = (Map) new java.util.LinkedHashMap<Object, Object>();
        // 直接通过 raw 形式放置 Integer key
        Map raw = new java.util.LinkedHashMap();
        raw.put(Integer.valueOf(42), "v");
        @SuppressWarnings("unchecked")
        Map<String, Object> finalBadKey = (Map<String, Object>) raw;
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("n1", "TypeA", finalBadKey));
        // null 值
        Map<String, Object> nullVal = new HashMap<>();
        nullVal.put("k", null);
        assertThrows(IllegalArgumentException.class, () -> new GraphNodeV2("n1", "TypeA", nullVal));
        // 非法值类型
        assertThrows(IllegalArgumentException.class,
                () -> new GraphNodeV2("n1", "TypeA", Map.of("k", new Object())));
        assertThrows(IllegalArgumentException.class,
                () -> new GraphNodeV2("n1", "TypeA",
                        Map.of("k", new java.util.concurrent.atomic.AtomicInteger(1))));
        assertThrows(IllegalArgumentException.class,
                () -> new GraphNodeV2("n1", "TypeA", Map.of("bad\nkey", "v")));

        Map<String, Object> cyclic = new HashMap<>();
        cyclic.put("self", cyclic);
        assertThrows(IllegalArgumentException.class,
                () -> new GraphNodeV2("n1", "TypeA", Map.of("cyclic", cyclic)));

        Map<String, Object> tooDeep = new HashMap<>();
        Map<String, Object> cursor = tooDeep;
        for (int i = 0; i <= GraphNodeV2.MAX_CONFIG_DEPTH; i++) {
            Map<String, Object> next = new HashMap<>();
            cursor.put("child", next);
            cursor = next;
        }
        assertThrows(IllegalArgumentException.class,
                () -> new GraphNodeV2("n1", "TypeA", Map.of("deep", tooDeep)));
    }

    @Test
    @DisplayName("toString 不泄漏 config 值")
    void toStringNoLeak() {
        var node = new GraphNodeV2("n1", "TypeA",
                Map.of("apiKey", "super-secret-value-123", "url", "http://host/p?token=abc"));
        String s = node.toString();
        assertFalse(s.contains("super-secret-value-123"));
        assertFalse(s.contains("token=abc"));
        assertTrue(s.contains("apiKey")); // 键名可以出现
    }

    // ==================== GraphEdgeV2 ====================

    @Test
    @DisplayName("边：自环可表达供编译器诊断 + 空白端口拒绝")
    void edgeInvariants() {
        assertDoesNotThrow(() -> new GraphEdgeV2("e1", "na", "out_x", "na", "in_x"));
        assertThrows(IllegalArgumentException.class,
                () -> new GraphEdgeV2("e1", "a", "out_x", "b", "in"));
        assertThrows(IllegalArgumentException.class,
                () -> new GraphEdgeV2("e1", "na", "", "nb", "in_x"));
        var e = new GraphEdgeV2("e1", "na", "out_doc", "nb", "in_doc");
        assertEquals("out_doc", e.sourcePortId());
    }

    // ==================== GraphDefinitionV2 ====================

    @Test
    @DisplayName("图：schemaVersion 严格 2 + null 元素拒绝；语义错误可交给编译器诊断")
    void graphInvariants() {
        assertThrows(IllegalArgumentException.class,
                () -> new GraphDefinitionV2(1, List.of(node("na", "T")), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new GraphDefinitionV2(3, List.of(node("na", "T")), List.of()));
        assertDoesNotThrow(() -> new GraphDefinitionV2(2, List.of(), List.of()));
        List<GraphNodeV2> withNull = new ArrayList<>();
        withNull.add(null);
        assertThrows(NullPointerException.class,
                () -> new GraphDefinitionV2(2, withNull, List.of()));
        assertDoesNotThrow(() -> new GraphDefinitionV2(
                2, List.of(node("na", "Tx"), node("na", "Ty")), List.of()));
    }

    @Test
    @DisplayName("图 toString 只输出版本/数量")
    void graphToString() {
        var g = new GraphDefinitionV2(2,
                List.of(new GraphNodeV2("na", "T1x", Map.of("cfg", "secret-value"))),
                List.of(new GraphEdgeV2("e1", "na", "p1", "nb", "p2")));
        String s = g.toString();
        assertTrue(s.contains("schemaVersion=2"));
        assertTrue(s.contains("nodeCount=1"));
        assertFalse(s.contains("secret-value"));
    }

    private static GraphNodeV2 node(String id, String typeId) {
        return new GraphNodeV2(id, typeId, Map.of());
    }

    // ==================== Issue 排序 ====================

    @Test
    @DisplayName("结构化问题稳定排序：code → path → nodeId → edgeId")
    void issueStableOrder() {
        var a = GraphV2Issue.node("REQUIRED_INPUT_MISSING", "nodes[1].in", "b", "x");
        var b = GraphV2Issue.node("CARDINALITY_VIOLATION", "nodes[0].in", "a", "x");
        var c = GraphV2Issue.of("CYCLE_DETECTED", GraphV2Issue.Severity.ERROR, "edges", "x");
        var one = GraphV2Issues.sorted(List.of(a, b, c));
        var two = GraphV2Issues.sorted(List.of(c, b, a));
        assertEquals(one, two);
        assertEquals("CARDINALITY_VIOLATION", one.get(0).code());
        assertEquals("CYCLE_DETECTED", one.get(1).code());
        assertEquals("REQUIRED_INPUT_MISSING", one.get(2).code());
    }

    // ==================== JSON codec ====================

    @Test
    @DisplayName("codec：合法最小图解析成功")
    void parseOk() {
        String json = """
                {"schemaVersion":2,
                 "nodes":[{"id":"reader","typeId":"TxtDocumentReaderNode","config":{}}],
                 "edges":[]}
                """;
        var g = GraphCodecs.parse(json);
        assertEquals(2, g.schemaVersion());
        assertEquals(1, g.nodes().size());
        assertEquals("TxtDocumentReaderNode", g.nodes().get(0).typeId());
    }

    @Test
    @DisplayName("codec：schemaVersion 缺失/错误 + 未知字段 + 非法 config 类型全部拒绝")
    void parseFailClosed() {
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\"}]}"));
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":1,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\"}]}"));
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\"}],\"legacyField\":1}"));
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\",\"legacy\":1}]}"));
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\",\"edges\":[]}]}"));
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\"}]}"));
        // config 冒充数字/数组/字符串
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\",\"config\":5}]}"));
        // config 内 null 值
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\",\"config\":{\"k\":null}}]}"));
        // 边缺端口
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\"}],\"edges\":[{\"id\":\"e\",\"sourceNodeId\":\"na\",\"sourcePortId\":\"p\",\"targetNodeId\":\"nb\"}]}"));
        // 边使用旧 sourceHandle 字段 → 未知字段拒绝
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("{\"schemaVersion\":2,\"nodes\":[{\"id\":\"na\",\"typeId\":\"TxT\"}],\"edges\":[{\"id\":\"e\",\"sourceNodeId\":\"na\",\"sourcePortId\":\"p\",\"targetNodeId\":\"b\",\"targetPortId\":\"q\",\"sourceHandle\":\"p\"}]}"));
    }

    @Test
    @DisplayName("codec：同一对象内重复 JSON key 在建树前拒绝")
    void duplicateJsonKeyRejected() {
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("""
                        {"schemaVersion":2,"nodes":[
                          {"id":"na","id":"nb","typeId":"TxT"}],"edges":[]}
                        """));
        assertThrows(GraphCodecs.GraphDeserializationException.class,
                () -> GraphCodecs.parse("""
                        {"schemaVersion":2,"nodes":[
                          {"id":"na","typeId":"TxT","config":{"k":1,"k":2}}],"edges":[]}
                        """));
    }


    @Test
    @DisplayName("codec：config 深度结构（嵌套对象/数组/数字/布尔）保留且不可变")
    void parseNestedConfig() {
        String json = """
                {"schemaVersion":2,
                 "nodes":[{"id":"na","typeId":"TxT","config":{
                    "num":5,"flag":true,"text":"v",
                    "obj":{"inner":1},"arr":[1,"x"]}}],
                 "edges":[]}
                """;
        var g = GraphCodecs.parse(json);
        var cfg = g.nodes().get(0).config();
        assertEquals(5L, cfg.get("num"));
        assertEquals(Boolean.TRUE, cfg.get("flag"));
        assertInstanceOf(Map.class, cfg.get("obj"));
        assertThrows(UnsupportedOperationException.class, () -> cfg.put("new", 1));
    }

    private static void assertInstanceOf(Class<?> type, Object obj) {
        assertTrue(type.isInstance(obj), "expected " + type.getSimpleName());
    }
}
