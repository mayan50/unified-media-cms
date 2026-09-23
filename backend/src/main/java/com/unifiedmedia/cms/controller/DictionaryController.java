package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.core.*;
import org.springframework.context.MessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.*;

/**
 * 系统字典 API — 为前端提供枚举的 value/label/ext 映射。
 * <p>
 * 前端通过 DictStore 统一消费，实现"属性驱动"：
 * - 展示翻译：dictStore.getLabel('AssetRole', role)
 * - 下拉选项：dictStore.getOptions('AssetRole')
 * - 属性判断：item.ext?.isMainFile、item.ext?.isTerminal 等
 * <p>
 * i18n：接口读取 Accept-Language 请求头，通过 MessageSource 翻译 label。
 * Key 格式：enum.{EnumName}.{VALUE}
 */
@RestController
@RequestMapping("/api/system")
public class DictionaryController {

    private final MessageSource messageSource;

    public DictionaryController(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    @GetMapping("/dictionaries")
    public ResponseEntity<Map<String, List<Map<String, Object>>>> getDictionaries(
            @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage) {
        Locale locale = resolveLocale(acceptLanguage);
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        result.put("CreatorRole", buildCreatorRoleDict(locale));
        result.put("AssetRole", buildAssetRoleDict(locale));
        result.put("MediaCategory", buildMediaCategoryDict(locale));
        result.put("SourceFileAction", buildSourceFileActionDict(locale));
        result.put("PipelineTaskStatus", buildPipelineTaskStatusDict(locale));
        result.put("ScrapeStatus", buildScrapeStatusDict(locale));
        result.put("NodeType", buildNodeTypeDict(locale));
        result.put("NodeCategory", buildNodeCategoryDict(locale));
        result.put("StorageProviderType", buildStorageProviderTypeDict(locale));
        result.put("OpsJobStatus", buildOpsJobStatusDict(locale));
        result.put("OpsTaskStatus", buildOpsTaskStatusDict(locale));
        return ResponseEntity.ok()
                .header("Content-Language", locale.toLanguageTag())
                .body(result);
    }

    /**
     * 解析 Accept-Language 头为 Locale。
     * 正确解析质量值（q=），选择优先级最高的语言。
     * 支持 zh, zh-CN, en, en-US, zh-CN;q=0.8,en-US;q=0.9 等格式。
     */
    private Locale resolveLocale(String acceptLanguage) {
        if (acceptLanguage == null || acceptLanguage.isBlank()) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        try {
            // 解析所有语言项，按 q 值排序取最高
            String[] parts = acceptLanguage.split(",");
            double bestQ = -1;
            String bestLang = null;
            for (String part : parts) {
                String[] segs = part.trim().split(";");
                String lang = segs[0].trim();
                double q = 1.0; // 默认 q=1.0
                for (int i = 1; i < segs.length; i++) {
                    if (segs[i].trim().startsWith("q=")) {
                        q = Double.parseDouble(segs[i].trim().substring(2));
                    }
                }
                if (q > bestQ) {
                    bestQ = q;
                    bestLang = lang;
                }
            }
            if (bestLang != null) {
                return Locale.forLanguageTag(bestLang);
            }
            return Locale.SIMPLIFIED_CHINESE;
        } catch (Exception e) {
            return Locale.SIMPLIFIED_CHINESE;
        }
    }

    /**
     * 通过 MessageSource 翻译枚举 label。
     * Key 格式：enum.{enumName}.{value}
     * 找不到翻译时 fallback 到枚举自带的中文 label。
     */
    private String translateLabel(String enumName, String value, String fallbackLabel, Locale locale) {
        String key = "enum." + enumName + "." + value;
        try {
            return messageSource.getMessage(key, null, locale);
        } catch (Exception e) {
            return fallbackLabel;
        }
    }

    // ═══════════════════════════════════════
    //  各枚举构建
    // ═══════════════════════════════════════

    private List<Map<String, Object>> buildCreatorRoleDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (CreatorRole role : CreatorRole.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", role.name());
            item.put("label", translateLabel("CreatorRole", role.name(), role.getLabel(), locale));
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildAssetRoleDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (AssetRole role : AssetRole.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", role.name());
            item.put("label", translateLabel("AssetRole", role.name(), role.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("isMainFile", role.isMainFile());
            if (role.getTab() != null) ext.put("tab", role.getTab());
            if (role.getIcon() != null) ext.put("icon", role.getIcon());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildMediaCategoryDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (MediaCategory cat : MediaCategory.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", cat.name());
            item.put("label", translateLabel("MediaCategory", cat.name(), cat.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("icon", cat.getIcon());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildSourceFileActionDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (SourceFileAction action : SourceFileAction.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", action.name());
            item.put("label", translateLabel("SourceFileAction", action.name(), action.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("desc", action.getDesc());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildPipelineTaskStatusDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (PipelineTaskStatus status : PipelineTaskStatus.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", status.name());
            item.put("label", translateLabel("PipelineTaskStatus", status.name(), status.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("isTerminal", status.isTerminal());
            ext.put("isError", status.isError());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildScrapeStatusDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (ScrapeStatus status : ScrapeStatus.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", status.name());
            item.put("label", translateLabel("ScrapeStatus", status.name(), status.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("isTerminal", status.isTerminal());
            ext.put("isError", status.isError());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildNodeTypeDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (NodeType type : NodeType.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", type.name());
            item.put("label", translateLabel("NodeType", type.name(), type.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("icon", type.getIcon());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildNodeCategoryDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (NodeCategory cat : NodeCategory.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", cat.name());
            item.put("label", translateLabel("NodeCategory", cat.name(), cat.getLabel(), locale));
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildStorageProviderTypeDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (StorageProviderType type : StorageProviderType.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", type.name());
            item.put("label", translateLabel("StorageProviderType", type.name(), type.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("icon", type.getIcon());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildOpsJobStatusDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (OpsJobStatus status : OpsJobStatus.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", status.name());
            item.put("label", translateLabel("OpsJobStatus", status.name(), status.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("isTerminal", status.isTerminal());
            ext.put("isError", status.isError());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> buildOpsTaskStatusDict(Locale locale) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (OpsTaskStatus status : OpsTaskStatus.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", status.name());
            item.put("label", translateLabel("OpsTaskStatus", status.name(), status.getLabel(), locale));
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("isTerminal", status.isTerminal());
            ext.put("isError", status.isError());
            item.put("ext", ext);
            items.add(item);
        }
        return items;
    }
}
