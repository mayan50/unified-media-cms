package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.List;

/** Generates a draft only. The existing rule editor owns adoption and saving. */
@Service
@RequiredArgsConstructor
public class RoutingTemplateAssistant {
    private final AiCapabilityService ai;
    private final ObjectMapper mapper;
    private final OutputPathRenderer renderer;

    public record ModelChoice(String value, String title) {}
    public record Draft(String template, String explanation) {}
    public List<ModelChoice> models() {
        return ai.forConsumer("system.storage-paths").models().stream()
                .map(m -> new ModelChoice(m.ref().configurationValue(), m.serviceName()+" / "+m.name())).toList();
    }
    public Draft generate(String model, String requirement, String mediaType) {
        if (requirement == null || requirement.isBlank() || requirement.length() > 2000)
            throw new IllegalArgumentException("请填写2000字以内的整理诉求");
        var capability=ai.forConsumer("system.storage-paths");
        var reference=AiCapability.ModelRef.parse(model);
        String system="""
                你为媒体整理软件生成 Pebble 相对路径模板。仅返回JSON对象，字段 template 和 explanation（简短中文）。
                不输出代码围栏。路径相对于用户已选目标目录，不生成盘符、绝对路径、上级路径或存储节点。
                根据诉求使用变量和 if/endif、first、join 等 Pebble 语法。缺失作者、系列、卷章须用条件跳过，
                不臆造变量，不硬编码样本作品。保留文件扩展名；需要保留原文件名用 material.fileName。
                不要使用 material.role 或按附件角色分目录，角色不是路径变量；默认按作品名归类。
                只生成模板草稿，不执行文件操作。可用变量（scope仅标识适用类型，不是变量前缀）：
                """+OutputPathContext.variableCatalog();
        try (var session=capability.open(reference,new AiCapability.Context(null,null,"storage-path-template"))) {
            // Reasoning models count internal reasoning against their output budget too.
            int budget=session.model().maxOutputTokens()==null?8192:Math.min(8192,session.model().maxOutputTokens());
            var result=session.complete(new AiCapability.Request(List.of(new AiCapability.Message(AiCapability.Role.SYSTEM,system),
                    new AiCapability.Message(AiCapability.Role.USER,"资源类型："+mediaType+"\n整理诉求："+requirement)),budget,AiCapability.Output.JSON_OBJECT),AiCapability.Cancellation.none());
            if ("length".equalsIgnoreCase(result.finishReason()) || "max_tokens".equalsIgnoreCase(result.finishReason()))
                throw new IllegalArgumentException("AI回答被截断，请简化诉求后重试");
            var value=mapper.readTree(result.text());
            if (!value.isObject() || !value.path("template").isTextual() || !value.path("explanation").isTextual())
                throw new IllegalArgumentException("AI未返回有效的模板草稿，请调整诉求后重试");
            String template=value.path("template").textValue();
            if (template.length()>4000 || value.path("explanation").textValue().length()>2000)
                throw new IllegalArgumentException("AI生成的模板过长，请简化诉求");
            renderer.render(template,OutputPathContext.sample(mediaType));
            return new Draft(template,value.path("explanation").textValue());
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("AI未返回有效的模板草稿，请调整诉求后重试");
        }
    }
}
