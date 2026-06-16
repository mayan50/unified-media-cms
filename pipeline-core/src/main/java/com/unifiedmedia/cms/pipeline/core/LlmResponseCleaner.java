package com.unifiedmedia.cms.pipeline.core;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.StringReader;

/**
 * LLM 响应清洗器 — 强行从大模型返回的脏格式中提取合法 JSON。
 * <p>
 * 处理的典型脏格式：
 * <ul>
 *   <li>推理标签：{@code <think>...</think>}、{@code <reasoning>...</reasoning>}</li>
 *   <li>Markdown 代码块：{@code ```json ... ```}</li>
 *   <li>前后多余文字："好的，以下是结果：{...}"</li>
 *   <li>混合以上几种</li>
 * </ul>
 * <p>
 * 策略：先正则剔除已知标签 → 再用 Jackson JsonParser 做稳健的 JSON 结构体定位。
 */
public final class LlmResponseCleaner {

    private static final Logger log = LoggerFactory.getLogger(LlmResponseCleaner.class);

    private LlmResponseCleaner() {}

    /**
     * 清洗 LLM 原始响应，提取其中第一个完整的 JSON 对象或数组。
     *
     * @param rawResponse LLM 返回的原始文本
     * @return 清洗后的 JSON 字符串；无法提取时返回原文本（由调用方兜底处理）
     */
    public static String clean(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return "";
        }

        String cleaned = rawResponse.trim();

        // Step 1: 剔除推理标签 <think>...</think> 和 <reasoning>...</reasoning>
        cleaned = cleaned.replaceAll("(?s)<think>.*?</think>", "").trim();
        cleaned = cleaned.replaceAll("(?s)<reasoning>.*?</reasoning>", "").trim();

        // Step 2: 剔除 Markdown 代码块标记
        cleaned = cleaned.replaceAll("```json\\s*", "").trim();
        cleaned = cleaned.replaceAll("```\\s*", "").trim();

        // Step 3: 使用 Jackson JsonParser 定位第一个完整的 JSON 结构体
        String extracted = extractJsonStructure(cleaned);
        if (extracted != null) {
            return extracted;
        }

        // Step 4: 兜底 — 返回清洗后的原文
        log.warn("[LlmResponseCleaner] 无法提取 JSON 结构体，返回清洗后原文（长度={}）", cleaned.length());
        return cleaned;
    }

    /**
     * 使用 Jackson JsonParser 在文本中定位第一个完整的 JSON 对象 ({...}) 或数组 ([...])。
     * <p>
     * 这种方式比正则更稳健，能正确处理 JSON 内部嵌套的括号和转义字符串。
     */
    private static String extractJsonStructure(String text) {
        JsonFactory factory = new JsonFactory();

        // 找到文本中第一个 { 或 [ 的位置
        int objStart = text.indexOf('{');
        int arrStart = text.indexOf('[');

        if (objStart < 0 && arrStart < 0) {
            return null;
        }

        // 优先尝试对象 {}，其次数组 []
        int[] startPositions;
        if (objStart >= 0 && arrStart >= 0) {
            startPositions = new int[]{Math.min(objStart, arrStart), Math.max(objStart, arrStart)};
        } else if (objStart >= 0) {
            startPositions = new int[]{objStart};
        } else {
            startPositions = new int[]{arrStart};
        }

        for (int startPos : startPositions) {
            if (startPos < 0) continue;
            String subText = text.substring(startPos);
            try {
                JsonParser parser = factory.createParser(new StringReader(subText));
                // 尝试解析一个完整的 JSON 值
                if (parser.nextToken() != null) {
                    // 找到了一个完整的 JSON token，计算其结束位置
                    int endPos = (int) parser.getTokenLocation().getCharOffset() 
                            + parser.getText().length();
                    // 对于对象/数组，我们需要更精确的结束位置
                    // 通过深度遍历来找到匹配的结束括号
                    String result = extractCompleteJson(subText);
                    if (result != null) {
                        return result;
                    }
                }
            } catch (IOException ignored) {
                // 这个起始位置不是合法 JSON，尝试下一个
            }
        }
        return null;
    }

    /**
     * 通过括号深度计数提取完整的 JSON 结构体。
     * 处理字符串内的转义括号（不会误判字符串中的 { } [ ] 为结构边界）。
     */
    private static String extractCompleteJson(String text) {
        if (text.isEmpty()) return null;

        char openBrace = text.charAt(0);
        char closeBrace;
        if (openBrace == '{') {
            closeBrace = '}';
        } else if (openBrace == '[') {
            closeBrace = ']';
        } else {
            return null;
        }

        int depth = 0;
        boolean inString = false;
        boolean escape = false;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            if (escape) {
                escape = false;
                continue;
            }

            if (c == '\\' && inString) {
                escape = true;
                continue;
            }

            if (c == '"') {
                inString = !inString;
                continue;
            }

            if (inString) continue;

            if (c == openBrace) {
                depth++;
            } else if (c == closeBrace) {
                depth--;
                if (depth == 0) {
                    return text.substring(0, i + 1);
                }
            }
        }

        return null;
    }
}
