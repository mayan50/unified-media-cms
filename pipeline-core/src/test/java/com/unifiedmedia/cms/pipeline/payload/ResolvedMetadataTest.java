package com.unifiedmedia.cms.pipeline.payload;

import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.DataTypeRef;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ResolvedMetadataTest {

    private static Map<String, FieldValue> baseFields() {
        Map<String, FieldValue> m = new LinkedHashMap<>();
        m.put("title", FieldValue.of("虚构书名", Confidence.MEDIUM));
        m.put("author", FieldValue.of("虚构作者", Confidence.MEDIUM));
        m.put("summary", FieldValue.of("虚构简介", Confidence.HIGH));
        m.put("tags", FieldValue.of(List.of("标签甲", "标签乙"), Confidence.MEDIUM));
        m.put("language", FieldValue.of("zh", Confidence.HIGH));
        m.put("chapterCount", FieldValue.of(12, Confidence.HIGH));
        m.put("wordCount", FieldValue.of(54321L, Confidence.HIGH));
        return m;
    }

    @Test
    @DisplayName("正常构造 + typed accessors")
    void constructionAndAccessors() {
        ResolvedMetadata rm = ResolvedMetadata.of(baseFields());
        assertEquals("虚构书名", rm.title());
        assertEquals("虚构作者", rm.author());
        assertEquals("虚构简介", rm.summary());
        assertEquals(List.of("标签甲", "标签乙"), rm.tags());
        assertEquals("zh", rm.language());
        assertEquals(12, rm.chapterCount());
        assertEquals(54321L, rm.wordCount());
        assertTrue(rm.has("title"));
        assertFalse(rm.has("nonexistent"));
    }

    @Test
    @DisplayName("防御性复制：外部 map/列表修改不影响内部")
    void defensiveCopy() {
        Map<String, FieldValue> src = baseFields();
        List<String> tagList = new ArrayList<>(List.of("标签甲", "标签乙"));
        src.put("tags", FieldValue.of(tagList, Confidence.MEDIUM));

        ResolvedMetadata rm = ResolvedMetadata.of(src);
        tagList.add("外部篡改");
        assertEquals(List.of("标签甲", "标签乙"), rm.tags());

        // fields() 不可变
        assertThrows(UnsupportedOperationException.class, () -> rm.fields().put("x",
                FieldValue.of("y", Confidence.LOW)));
        // tags() 不可变
        assertThrows(UnsupportedOperationException.class, () -> rm.tags().add("x"));
    }

    @Test
    @DisplayName("嵌套 List/Map 值递归不可变化")
    void nestedImmutable() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("k", List.of("a", "b"));
        Map<String, FieldValue> src = new LinkedHashMap<>();
        src.put("author", FieldValue.of(List.of("作者一", "作者二"), Confidence.MEDIUM));
        src.put("extension", FieldValue.of(nested, Confidence.MEDIUM));

        ResolvedMetadata rm = ResolvedMetadata.of(src);
        List<?> authors = (List<?>) rm.fields().get("author").value();
        assertThrows(UnsupportedOperationException.class, () -> ((List<Object>) authors).add("x"));
        nested.put("later", "外部篡改");
        Map<?, ?> frozen = (Map<?, ?>) rm.fields().get("extension").value();
        assertFalse(frozen.containsKey("later"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<Object, Object>) frozen).put("x", "y"));
        assertEquals("作者一", rm.author());
    }

    @Test
    @DisplayName("拒绝任意可变对象、null 和非字符串嵌套 Map key")
    void rejectsNonJsonValues() {
        assertThrows(IllegalArgumentException.class, () -> ResolvedMetadata.of(Map.of(
                "bad", FieldValue.of(new StringBuilder("mutable"), Confidence.MEDIUM))));
        assertThrows(IllegalArgumentException.class, () -> ResolvedMetadata.of(Map.of(
                "bad", FieldValue.of(null, Confidence.MEDIUM))));
        Map<Object, Object> badMap = new LinkedHashMap<>();
        badMap.put(42, "value");
        assertThrows(IllegalArgumentException.class, () -> ResolvedMetadata.of(Map.of(
                "bad", FieldValue.of(badMap, Confidence.MEDIUM))));
    }

    @Test
    @DisplayName("null / 空白 key / null FieldValue 拒绝")
    void illegalEntriesRejected() {
        assertThrows(NullPointerException.class, () -> ResolvedMetadata.of(null));
        Map<String, FieldValue> nullKey = new LinkedHashMap<>();
        nullKey.put(null, FieldValue.of("v", Confidence.LOW));
        assertThrows(IllegalArgumentException.class, () -> ResolvedMetadata.of(nullKey));

        Map<String, FieldValue> blankKey = new LinkedHashMap<>();
        blankKey.put("  ", FieldValue.of("v", Confidence.LOW));
        assertThrows(IllegalArgumentException.class, () -> ResolvedMetadata.of(blankKey));

        Map<String, FieldValue> nullValue = new LinkedHashMap<>();
        nullValue.put("title", null);
        assertThrows(NullPointerException.class, () -> ResolvedMetadata.of(nullValue));
    }

    @Test
    @DisplayName("toString 只输出字段名与数量，不输出值")
    void toStringRedacted() {
        ResolvedMetadata rm = ResolvedMetadata.of(baseFields());
        String s = rm.toString();
        assertTrue(s.contains("count=7"));
        assertTrue(s.contains("title"));
        assertFalse(s.contains("虚构书名"), "不得输出字段值");
        assertFalse(s.contains("虚构简介"), "不得输出字段值");
        assertFalse(s.contains("标签甲"), "不得输出字段值");
    }

    @Test
    @DisplayName("DataTypeRef.RESOLVED_METADATA 契约")
    void dataTypeRef() {
        assertEquals("core:resolved-metadata@1", DataTypeRef.RESOLVED_METADATA.toString());
        assertTrue(DataTypeRef.RESOLVED_METADATA.isCompatibleWith(DataTypeRef.RESOLVED_METADATA));
        assertFalse(DataTypeRef.RESOLVED_METADATA.isCompatibleWith(DataTypeRef.BOOK_DOCUMENT));
    }
}
