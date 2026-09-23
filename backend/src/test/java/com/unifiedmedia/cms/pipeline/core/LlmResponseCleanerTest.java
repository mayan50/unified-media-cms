package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LlmResponseCleanerTest {

    @Test
    @DisplayName("纯 JSON 对象直接通过")
    void testPureJsonObject() {
        String input = "{\"title\": \"诡秘之主\", \"author\": \"爱潜水的乌贼\"}";
        String result = LlmResponseCleaner.clean(input);
        assertEquals(input, result);
    }

    @Test
    @DisplayName("Markdown 代码块包裹的 JSON")
    void testMarkdownCodeBlock() {
        String input = "```json\n{\"title\": \"诡秘之主\"}\n```";
        String result = LlmResponseCleaner.clean(input);
        assertTrue(result.contains("\"title\""));
        assertTrue(result.startsWith("{"));
        assertTrue(result.endsWith("}"));
    }

    @Test
    @DisplayName("推理标签 ohl思考包裹")
    void testThinkTags() {
        String input = "<ohl>让我想想...这是关于一本小说的分析</ohl>{\"title\": \"斗破苍穹\"}";
        String result = LlmResponseCleaner.clean(input);
        assertFalse(result.contains("ohl"));
        assertTrue(result.contains("\"title\""));
    }

    @Test
    @DisplayName("reasoning 标签包裹")
    void testReasoningTags() {
        String input = "<reasoning>分析一下... 这是一本玄幻小说</reasoning>{\"tags\": [\"玄幻\", \"热血\"]}";
        String result = LlmResponseCleaner.clean(input);
        assertFalse(result.contains("reasoning"));
        assertTrue(result.contains("\"tags\""));
    }

    @Test
    @DisplayName("前后有多余文字")
    void testExtraTextAroundJson() {
        String input = "好的，以下是提取结果：\n{\"title\": \"凡人修仙传\", \"author\": \"忘语\"}\n希望对你有帮助！";
        String result = LlmResponseCleaner.clean(input);
        assertTrue(result.startsWith("{"));
        assertTrue(result.endsWith("}"));
        assertTrue(result.contains("\"title\""));
    }

    @Test
    @DisplayName("混合场景：推理标签 + Markdown + 多余文字")
    void testMixedDirtyFormat() {
        String input = "我来分析一下。\n<ohl>这本书讲的是...</ohl>\n```json\n{\"summary\": \"一个普通少年的逆袭之路\"}\n```\n分析完毕。";
        String result = LlmResponseCleaner.clean(input);
        assertTrue(result.startsWith("{"));
        assertTrue(result.contains("\"summary\""));
    }

    @Test
    @DisplayName("JSON 内部含嵌套括号和字符串")
    void testNestedJson() {
        String input = "{\"title\": \"测试{书名}\", \"data\": {\"nested\": true}}";
        String result = LlmResponseCleaner.clean(input);
        assertTrue(result.contains("\"nested\""));
    }

    @Test
    @DisplayName("空输入返回空字符串")
    void testEmptyInput() {
        assertEquals("", LlmResponseCleaner.clean(""));
        assertEquals("", LlmResponseCleaner.clean(null));
    }

    @Test
    @DisplayName("JSON 数组格式")
    void testJsonArray() {
        String input = "以下是标签：\n[\"玄幻\", \"修仙\", \"热血\"]";
        String result = LlmResponseCleaner.clean(input);
        assertTrue(result.startsWith("["));
        assertTrue(result.endsWith("]"));
    }

    @Test
    @DisplayName("DeepSeek R1 风格响应")
    void testDeepSeekR1Style() {
        String input = "<ohl>\n首先，我需要分析这段文本...\n1. 书名识别...\n2. 作者识别...\n</ohl>\n\n根据分析，结果如下：\n```json\n{\"title\": \"遮天\", \"author\": \"辰东\", \"tags\": [\"玄幻\", \"修仙\"]}\n```";
        String result = LlmResponseCleaner.clean(input);
        assertTrue(result.contains("\"title\""));
        assertTrue(result.contains("\"遮天\""));
        assertFalse(result.contains("ohl"));
    }
}
