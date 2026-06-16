package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.LlmResponseCleaner;
import com.unifiedmedia.cms.pipeline.spi.LlmChatService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.concurrent.*;

/**
 * LLM 对话服务默认实现。
 * Ollama provider 使用直接 HTTP 调用（绕过 Spring AI 1.0.0-M4 的 RestClient 序列化 bug），
 * OpenAI provider 使用 Spring AI ChatClient。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultLlmChatService implements LlmChatService {

    private final OllamaChatModel ollamaChatModel;
    private final OpenAiChatModel openAiChatModel;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Value("${spring.ai.ollama.base-url:http://localhost:11434}")
    private String ollamaBaseUrl;

    @org.springframework.beans.factory.annotation.Value("${spring.ai.ollama.chat.options.model:qwen3.5:9b}")
    private String ollamaModel;

    private static final long LLM_TIMEOUT_SECONDS = 600;
    private static final ScheduledExecutorService timeoutExecutor =
            Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "llm-timeout-guard");
                t.setDaemon(true);
                return t;
            });

    private volatile RestClient ollamaDirectRestClient;

    @Override
    public String chat(String systemPrompt, String userPrompt, String provider) {
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new IllegalArgumentException("LLM chat failed: systemPrompt must not be null or blank");
        }
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new IllegalArgumentException("LLM chat failed: userPrompt must not be null or blank");
        }

        if ("ollama".equalsIgnoreCase(provider)) {
            return callOllamaDirect(systemPrompt, userPrompt);
        }
        return callViaSpringAi(systemPrompt, userPrompt, provider);
    }

    private String callOllamaDirect(String systemPrompt, String userPrompt) {
        if (ollamaDirectRestClient == null) {
            ollamaDirectRestClient = RestClient.create();
        }

        try {
            Map<String, Object> requestMap = new LinkedHashMap<>();
            requestMap.put("model", ollamaModel);
            requestMap.put("stream", false);
            requestMap.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)
            ));

            String jsonBody = objectMapper.writeValueAsString(requestMap);

            log.info("[OllamaDirect] Sending: url={}, model={}, systemLen={}, userLen={}",
                    ollamaBaseUrl, ollamaModel, systemPrompt.length(), userPrompt.length());

            Future<String> future = timeoutExecutor.submit(() -> {
                String response = ollamaDirectRestClient.post()
                        .uri(ollamaBaseUrl + "/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(jsonBody)
                        .retrieve()
                        .body(String.class);

                if (response == null || response.isBlank()) return "";

                Map<String, Object> parsed = objectMapper.readValue(response, Map.class);
                Object message = parsed.get("message");
                if (message instanceof Map<?, ?> msg) {
                    Object content = msg.get("content");
                    return content instanceof String s ? s : "";
                }
                return "";
            });

            String result = future.get(LLM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            log.info("[OllamaDirect] Response length={}", result != null ? result.length() : 0);
            return result != null ? result : "";
        } catch (TimeoutException e) {
            throw new RuntimeException("Ollama direct call timed out after " + LLM_TIMEOUT_SECONDS + "s", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Ollama direct call interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.error("[OllamaDirect] Call failed: {}", cause.getMessage(), cause);
            throw new RuntimeException("Ollama direct call failed: " + cause.getMessage(), cause);
        } catch (Exception e) {
            log.error("[OllamaDirect] Setup failed: {}", e.getMessage(), e);
            throw new RuntimeException("Ollama direct call failed: " + e.getMessage(), e);
        }
    }

    private String callViaSpringAi(String systemPrompt, String userPrompt, String provider) {
        ChatClient chatClient = resolveChatClient(provider);
        Future<String> future = null;
        try {
            future = timeoutExecutor.submit(() ->
                    chatClient.prompt()
                            .system(systemPrompt)
                            .user(userPrompt)
                            .call()
                            .content()
            );
            log.info("[DefaultLlmChatService] Spring AI chat started: provider={}", provider);
            String response = future.get(LLM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            log.info("[DefaultLlmChatService] Spring AI chat completed: response length={}",
                    response != null ? response.length() : 0);
            return response != null ? response : "";
        } catch (TimeoutException e) {
            if (future != null) future.cancel(true);
            throw new RuntimeException("LLM chat timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("LLM chat interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.error("[DefaultLlmChatService] Spring AI chat failed: {}", cause.getMessage(), cause);
            throw new RuntimeException("LLM chat failed: " + cause.getMessage(), cause);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> chatForJson(String systemPrompt, String userPrompt, String provider) {
        String rawResponse = chat(systemPrompt, userPrompt, provider);
        log.info("[DefaultLlmChatService] chatForJson: rawResponse length={}, content=[{}]", rawResponse.length(), rawResponse);
        String cleaned = LlmResponseCleaner.clean(rawResponse);
        log.info("[DefaultLlmChatService] chatForJson: cleaned length={}", cleaned.length());
        try {
            return objectMapper.readValue(cleaned, Map.class);
        } catch (Exception e) {
            log.warn("[DefaultLlmChatService] JSON parse failed, attempting fallback. Error: {}", e.getMessage());
            try {
                String retry = LlmResponseCleaner.clean(cleaned);
                return objectMapper.readValue(retry, Map.class);
            } catch (Exception e2) {
                log.error("[DefaultLlmChatService] JSON parse彻底失败。Raw response (first 500 chars): {}",
                        rawResponse.substring(0, Math.min(rawResponse.length(), 500)));
                return Map.of();
            }
        }
    }

    private ChatClient resolveChatClient(String provider) {
        if ("openai".equalsIgnoreCase(provider)) {
            return ChatClient.create(openAiChatModel);
        }
        return ChatClient.create(ollamaChatModel);
    }
}
