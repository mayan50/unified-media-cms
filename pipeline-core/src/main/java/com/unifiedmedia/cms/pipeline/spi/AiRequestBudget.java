package com.unifiedmedia.cms.pipeline.spi;

/** Shared request allowance, not a model specification or an estimate of billed tokens. */
public final class AiRequestBudget {
    private AiRequestBudget() {}
    public static final int DEFAULT_OUTPUT_TOKENS = 32 * 1024;
    private static final int UNKNOWN_CONTEXT = 8192;
    public record Plan(int outputTokens, int inputBytes) {}

    /**
     * Allow up to 32K for thinking plus the final answer, respecting configured model limits.
     * Keep at least half a small context for input. A larger model never expands the caller's
     * evidence/privacy boundary. UTF-8 bytes conservatively bound input; they are not billed tokens.
     */
    public static Plan plan(AiCapability.Model model, int maximumInputBytes) {
        if(model==null||maximumInputBytes<1)throw new IllegalArgumentException("AI预算参数无效");
        // A known maximum output is also a lower bound on the model's total capacity.
        // Do not let an empty context field impose an artificial 8K/4K limit on that model.
        int context=model.contextWindow()==null?Math.max(UNKNOWN_CONTEXT,model.maxOutputTokens()==null?0:model.maxOutputTokens()):model.contextWindow();
        int outputLimit=model.maxOutputTokens()==null?DEFAULT_OUTPUT_TOKENS:model.maxOutputTokens();
        if(context<2||outputLimit<1)throw new AiCapabilityException(AiCapabilityException.Code.INPUT_LIMIT);
        int output=Math.min(DEFAULT_OUTPUT_TOKENS,Math.min(outputLimit,context/2));
        return new Plan(output,Math.min(maximumInputBytes,context-output));
    }
}
