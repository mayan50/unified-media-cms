package com.unifiedmedia.cms.pipeline.spi;

/** Stable cross-plugin codes. Never wrap upstream exception bodies or prompts. */
public final class AiCapabilityException extends RuntimeException {
    public enum Code { CONFIGURATION, AUTHENTICATION, BILLING, UNSUPPORTED, RATE_LIMITED, UNAVAILABLE,
        REJECTED, INVALID_RESPONSE, CANCELLED, TIMEOUT, CONNECTION, INPUT_LIMIT, OUTPUT_LIMIT, EMPTY_RESPONSE, CLOSED }
    /** Whitelisted metadata only; never model text, reasoning, prompts or upstream error bodies. */
    public record ResponseInfo(String finishReason,AiCapability.Usage usage,int outputBudget) {
        public ResponseInfo {
            finishReason=java.util.Set.of("stop","length","content_filter","").contains(java.util.Objects.toString(finishReason,""))?java.util.Objects.toString(finishReason,""):"other";
            if(outputBudget<1||outputBudget>1_000_000)throw new IllegalArgumentException("输出预算无效");
        }
        public String summary(){
            return "本次输出上限 "+outputBudget+" Token，模型报告输出 "+(usage==null||usage.outputTokens()==null?"未知":usage.outputTokens())+" Token，结束原因 "+(finishReason.isEmpty()?"未知":finishReason);
        }
    }
    private final Code code;
    private final ResponseInfo responseInfo;
    public AiCapabilityException(Code code) { this(code,null); }
    public AiCapabilityException(Code code,ResponseInfo responseInfo) {
        super("AI capability: " + code.name()+(responseInfo==null?"":"；"+responseInfo.summary()));this.code=code;this.responseInfo=responseInfo;
    }
    public Code code() { return code; }
    public ResponseInfo responseInfo(){return responseInfo;}
}
