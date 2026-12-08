package com.unifiedmedia.cms.product;

import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 内置成品目录。
 * <p>
 * 只提供产品能力与配置约束。执行方案由 BookRunConfiguration 冻结，
 * 固定业务流程直接调用插件，不生成节点图。
 */
@Component
@RequiredArgsConstructor
public class BuiltInProductCatalog {
    private final OrganizerSourceRegistry sourceRegistry;
    public List<OrganizerSourceRegistry.Source> sources() { return sourceRegistry.current(); }
    public List<OrganizerSourceRegistry.Extension> extensions(){return sourceRegistry.extensions();}
    public java.util.Set<com.unifiedmedia.cms.pipeline.core.MediaFormat> inputFormats(){return sourceRegistry.inputFormats();}

    public static final String NOVEL_ORGANIZER_ID = "novel-organizer";
    public static final String OPTION_AI_ANALYSIS = "analysis.ai";
    public static final String OPTION_IDENTITY_AI = "identityAi";
    public static final String OPTION_JJWXC = "metadata.jjwxc";
    public static final String OPTION_DOUBAN = "metadata.douban";
    public static final String OPTION_INTERNET = "internetSupplement";
    public static final String OPTION_INTERNET_FIELDS = "internetSupplementFields";
    public static final String OPTION_RECOGNIZE_FRAGMENTS = "recognizeFragments";
    public static final String OPTION_COMPARE_TEXTS = "compareTexts";
    public static final String OPTION_TARGET_CONFLICT_POLICY = "targetConflictPolicy";

    private static final ProductDefinition NOVEL_ORGANIZER = new ProductDefinition(
            NOVEL_ORGANIZER_ID,
            1,
            "小说整理",
            "读取小说、识别并补充资料与章节，保存到资料库，原文件保持不变",
            "📚",
            true,
            List.of(
                    component("content", "内容读取", "把外部文件转换成系统可处理的正文",
                            feature("txt", "图书读取", "按文件格式读取正文与章节", true, false, true)),
                    component("metadata", "元数据", "识别并合并书名、作者等作品信息",
                            feature("local-identity", "本地书籍信息识别",
                                    "从文件名和正文中的明确标记识别书名与作者", true, false, true)),
                    component("analysis", "内容分析", "可选的内容理解与信息补充",
                            feature("ai", "AI 内容分析",
                                    "使用已配置的大模型补充简介、分类、标签和角色", false, true, true)),
                    component("delivery", "交付", "把处理结果保存到资料库或其他目标",
                            feature("library", "资料库", "保存正文、章节、资料与选用的文件产物", true, false, true))
            ));

    public List<ProductDefinition> list() {
        return List.of(organizer());
    }

    public Optional<ProductDefinition> find(String id) {
        return NOVEL_ORGANIZER_ID.equals(id) ? Optional.of(organizer()) : Optional.empty();
    }
    private ProductDefinition organizer() {
        var components=NOVEL_ORGANIZER.components().stream().map(component->{
            if(component.id().equals("content"))return new ProductComponentDefinition(component.id(),component.name(),component.description(),
                    inputFormats().stream().sorted().map(format->feature(format.name().toLowerCase(java.util.Locale.ROOT),format.name(),"读取并保存完整图书正文",true,false,true)).toList());
            if(component.id().equals("analysis"))return new ProductComponentDefinition(component.id(),"内容分析与补充","按需扩展整理能力",
                    extensions().stream().map(e->feature(e.id(),e.name(),e.description(),false,true,true)).toList());
            if(!component.id().equals("metadata")) return component;
            var features=new ArrayList<>(component.features());
            sources().forEach(source->features.add(feature(source.id(),source.name(),"搜索并补充图书资料",source.enabledByDefault(),true,true)));
            return new ProductComponentDefinition(component.id(),component.name(),component.description(),List.copyOf(features));
        }).toList();
        return new ProductDefinition(NOVEL_ORGANIZER.id(),NOVEL_ORGANIZER.version(),NOVEL_ORGANIZER.name(),NOVEL_ORGANIZER.description(),NOVEL_ORGANIZER.icon(),NOVEL_ORGANIZER.defaultProduct(),components);
    }

    /** 只允许成品公开的配置键；未知键 fail closed，避免配置悄悄失效。 */
    public Map<String, Object> normalizeOptions(Map<String, Object> options) {
        return normalizeOptions(options, sources());
    }
    public Map<String, Object> normalizeOptions(Map<String, Object> options, List<OrganizerSourceRegistry.Source> sources) {
        if (options == null) options = Map.of();
        var extensions=extensions();
        var allowed = new java.util.HashSet<>(java.util.Set.of(OPTION_IDENTITY_AI,OPTION_INTERNET,OPTION_INTERNET_FIELDS,OPTION_RECOGNIZE_FRAGMENTS,OPTION_COMPARE_TEXTS,OPTION_TARGET_CONFLICT_POLICY,"extensionOrder","policyMode","retries","exhausted"));
        extensions.forEach(extension->allowed.add(extension.id()));
        if(Boolean.FALSE.equals(options.get(OPTION_AI_ANALYSIS)))allowed.add(OPTION_AI_ANALYSIS);
        sources.forEach(source -> allowed.add(source.capabilityId()));
        // Retained preferences for removed built-in sources are accepted only when disabled.
        for (String legacy : List.of(OPTION_JJWXC, OPTION_DOUBAN))
            if (Boolean.FALSE.equals(options.get(legacy))) allowed.add(legacy);
        for (String key : options.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("小说整理包含不支持的配置项");
            }
        }
        Map<String,Object> result=new java.util.LinkedHashMap<>();
        var defaults = new java.util.LinkedHashMap<String,Boolean>();
        extensions.forEach(extension->defaults.put(extension.id(),false));
        defaults.put(OPTION_IDENTITY_AI,true);
        defaults.put(OPTION_INTERNET,false);
        defaults.put(OPTION_RECOGNIZE_FRAGMENTS,true);
        defaults.put(OPTION_COMPARE_TEXTS,true);
        sources.forEach(source -> defaults.put(source.capabilityId(), source.enabledByDefault()));
        for (String key:defaults.keySet()) {
            Object value=options.getOrDefault(key,defaults.get(key));
            if (!(value instanceof Boolean)) throw new IllegalArgumentException("能力开关必须是布尔值");
            result.put(key,value);
        }
        Object rawOrder=options.getOrDefault("extensionOrder",List.of());
        if(!(rawOrder instanceof List<?> order)||order.stream().anyMatch(id->!(id instanceof String)||extensions.stream().noneMatch(e->e.id().equals(id)))
                ||new java.util.HashSet<>(order).size()!=order.size())throw new IllegalArgumentException("整理扩展顺序不合法");
        var ordered=new java.util.ArrayList<String>();order.forEach(id->ordered.add((String)id));
        extensions.forEach(e->{if(!ordered.contains(e.id()))ordered.add(e.id());});result.put("extensionOrder",List.copyOf(ordered));
        Object fields=options.getOrDefault(OPTION_INTERNET_FIELDS,com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy.DEFAULT_FIELDS);
        if(!(fields instanceof List<?> list)||list.stream().anyMatch(v->!(v instanceof String)))throw new IllegalArgumentException("资料完整性检查字段无效");
        result.put(OPTION_INTERNET_FIELDS,new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(false,list.stream().map(String.class::cast).toList()).requiredFields());
        String mode=stringOption(options,"policyMode","inherit");
        if (!List.of("inherit","custom").contains(mode)) throw new IllegalArgumentException("失败策略模式不合法");
        Object raw=options.getOrDefault("retries",3);
        int retries;
        try { retries=new java.math.BigDecimal(raw.toString()).intValueExact(); }
        catch (RuntimeException e) { throw new IllegalArgumentException("重试次数必须是非负整数"); }
        if (!(raw instanceof Number) || retries<0 || retries>10) throw new IllegalArgumentException("普通整理重试次数须在0～10之间");
        String exhausted=stringOption(options,"exhausted","continue");
        if (!List.of("continue","stop").contains(exhausted)) throw new IllegalArgumentException("失败耗尽策略不合法");
        String conflictPolicy=stringOption(options,OPTION_TARGET_CONFLICT_POLICY,com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.ASK.name());
        var parsedConflict=com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.parseOrDefault(conflictPolicy,null);
        if (parsedConflict==null) throw new IllegalArgumentException("目标同名冲突策略不合法");
        result.put("policyMode",mode); result.put("retries",retries); result.put("exhausted",exhausted);
        result.put(OPTION_TARGET_CONFLICT_POLICY,parsedConflict.name());
        return java.util.Collections.unmodifiableMap(result);
    }

    private static String stringOption(Map<String,Object> options,String key,String fallback) {
        Object value=options.getOrDefault(key,fallback);
        if (!(value instanceof String text)) throw new IllegalArgumentException("整理配置类型不合法");
        return text;
    }

    private static ProductComponentDefinition component(
            String id, String name, String description, ProductFeatureDefinition... features) {
        return new ProductComponentDefinition(id, name, description, List.of(features));
    }

    private static ProductFeatureDefinition feature(
            String id, String name, String description,
            boolean enabledByDefault, boolean configurable, boolean available) {
        return new ProductFeatureDefinition(
                id, name, description, enabledByDefault, configurable, available);
    }
}
