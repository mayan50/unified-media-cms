package com.unifiedmedia.cms.pipeline.spi;

import org.pf4j.ExtensionPoint;

import java.util.Map;

/**
 * LLM 对话服务 SPI — 提供统一的 LLM 调用能力，供管线插件消费。
 * <p>
 * 主程序提供实现（包装 Spring AI），插件通过 TaskContext.getExtensionService() 获取。
 * 接口定义在 pipeline-core（纯 POJO），不含任何 Spring 依赖。
 */
public interface LlmChatService extends ExtensionPoint {

    /**
     * 发送对话请求，返回原始文本响应。
     *
     * @param systemPrompt 系统提示词
     * @param userPrompt   用户消息
     * @param provider     LLM 提供者（"ollama" / "openai"）
     * @return LLM 返回的原始文本
     */
    String chat(String systemPrompt, String userPrompt, String provider);

    /**
     * 发送对话请求，期望返回 JSON 格式，自动清洗并解析为 Map。
     * <p>
     * 内部使用 {@link com.unifiedmedia.cms.pipeline.core.LlmResponseCleaner} 处理
     * Markdown 代码块、推理标签等脏格式，确保稳健的 JSON 解析。
     *
     * @param systemPrompt 系统提示词
     * @param userPrompt   用户消息
     * @param provider     LLM 提供者
     * @return 解析后的 JSON Map；解析失败时返回空 Map
     */
    Map<String, Object> chatForJson(String systemPrompt, String userPrompt, String provider);
}
