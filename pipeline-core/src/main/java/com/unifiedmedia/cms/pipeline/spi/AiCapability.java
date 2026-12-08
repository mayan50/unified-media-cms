package com.unifiedmedia.cms.pipeline.spi;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Internal host capability v1. No URLs, credentials, provider SDKs or test endpoints. */
public interface AiCapability {
    List<Model> models();
    Session open(ModelRef model, Context context);

    record ModelRef(UUID serviceId, String modelKey) {
        public static ModelRef parse(String value){
            if(value==null||value.length()<38||value.charAt(36)!='/')throw new IllegalArgumentException("请选择有效的AI模型");
            return new ModelRef(UUID.fromString(value.substring(0,36)),value.substring(37));
        }
        public String configurationValue(){return serviceId+"/"+modelKey;}
        public ModelRef {
            Objects.requireNonNull(serviceId, "serviceId");
            if (modelKey == null || modelKey.isBlank() || modelKey.length() > 250
                    || modelKey.chars().anyMatch(c -> c < 32 || c == 127))
                throw new IllegalArgumentException("模型标识无效");
        }
    }
    record Model(ModelRef ref, String serviceName, String name, Integer contextWindow,
                 Integer maxOutputTokens, Set<String> capabilities) {
        public Model { capabilities = Set.copyOf(capabilities); }
    }
    /** Host/plugin identity is bound by the host, not supplied in this record. */
    record Context(UUID runId, UUID taskId, String purpose) {
        public Context {
            if (purpose == null || !purpose.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,79}"))
                throw new IllegalArgumentException("调用用途无效");
        }
    }
    enum Role { SYSTEM, USER, ASSISTANT }
    record Message(Role role, String content) {
        public Message {
            Objects.requireNonNull(role, "role");
            if (content == null || content.isBlank()) throw new IllegalArgumentException("消息不能为空");
        }
        @Override public String toString() { return "AiMessage{content=***}"; }
    }
    enum Output { TEXT, JSON_OBJECT }
    record Request(List<Message> messages, int maxOutputTokens, Output output) {
        public Request {
            messages = List.copyOf(messages);
            if (messages.isEmpty() || messages.size() > 64 || maxOutputTokens < 1 || maxOutputTokens > 1_000_000)
                throw new IllegalArgumentException("AI请求范围无效");
            Objects.requireNonNull(output, "output");
        }
        @Override public String toString() { return "AiRequest{messages=***}"; }
    }
    /** Null means the provider did not report a valid value; never infer billing. */
    record Usage(Long inputTokens, Long outputTokens, Long totalTokens) { }
    record Result(String text, Usage usage, String finishReason, long elapsedMillis) {
        @Override public String toString() { return "AiResult{content=***}"; }
    }
    @FunctionalInterface interface Cancellation {
        boolean cancelled();
        static Cancellation none() { return () -> false; }
    }
    /** Frozen for this execution only. Host persists durable run snapshots separately. */
    interface Session extends AutoCloseable {
        Model model();
        Result complete(Request request, Cancellation cancellation);
        @Override void close();
    }
}
