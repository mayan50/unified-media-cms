package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.LlmChatService;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.SettingsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * LLM 辅助接口 — 前端 AI 辅助填充按钮的后端支撑。
 * <p>
 * 两种用法：
 * <ul>
 *   <li>POST /api/llm/analyze — 对指定资产调用 LLM 分析，返回建议元数据（不自动写入）</li>
 *   <li>POST /api/llm/analyze-fields — 查询可用字段列表</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/llm")
@RequiredArgsConstructor
public class LlmController {

    private final LlmChatService llmChatService;
    private final AssetRepository assetRepository;
    private final PipelineTaskRepository taskRepository;
    private final SettingsService settingsService;

    /**
     * 调用 LLM 分析资产文本，返回建议的元数据（不自动写入数据库）。
     * 前端展示后由用户确认，再调用 /api/scrape/apply 写入。
     */
    @PostMapping("/analyze")
    public ResponseEntity<?> analyze(@RequestBody AnalyzeRequest body) {
        if (body.getAssetId() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Missing assetId"));
        }

        UUID assetId;
        try {
            assetId = UUID.fromString(body.getAssetId());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid assetId format"));
        }

        Asset asset = assetRepository.findById(assetId).orElse(null);
        if (asset == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Asset not found: " + assetId));
        }

        String provider = body.getProvider() != null ? body.getProvider() : resolveProvider();

        // 获取文本
        String text = body.getText();
        if (text == null || text.isBlank()) {
            text = resolveText(asset, body.getTaskId());
        }
        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "无法获取文本内容。请提供 text 参数，或确保资产有关联的源文件。"));
        }

        // 截取前 10000 字供分析
        if (text.length() > 10000) {
            text = text.substring(0, 10000);
        }

        // 构建 Prompt
        List<String> fields = body.getFields();
        if (fields == null || fields.isEmpty()) {
            fields = List.of("title", "author", "summary", "tags", "categories");
        }

        String prompt = buildPrompt(fields, asset.getTitle());

        try {
            Map<String, Object> result = llmChatService.chatForJson(prompt, text, provider);

            // 构建 ScraperSearchResult 格式的返回（复用前端已有的渲染组件）
            AssetDraft draft = new AssetDraft();
            if (result.containsKey("title") && result.get("title") instanceof String s) draft.setTitle(s);
            if (result.containsKey("summary") && result.get("summary") instanceof String s) draft.setSummary(s);
            if (result.containsKey("author") && result.get("author") instanceof String s) {
                draft.addCreator(CreatorRole.AUTHOR, s);
            }
            if (result.containsKey("tags") && result.get("tags") instanceof List<?> tags) {
                for (Object t : tags) {
                    if (t instanceof String s) draft.addTag(s);
                    else if (t instanceof Map<?, ?> m && m.get("name") instanceof String s) draft.addTag(s);
                }
            }
            if (result.containsKey("categories") && result.get("categories") instanceof List<?> cats) {
                for (Object c : cats) {
                    if (c instanceof String s) draft.addCategory(s);
                    else if (c instanceof Map<?, ?> m && m.get("name") instanceof String s) draft.addCategory(s);
                }
            }

            Map<String, Object> responseMap = new java.util.LinkedHashMap<>();
            responseMap.put("source", "llm");
            responseMap.put("assetDraft", draft);
            // detailDraft 为 null 时 Map.of 会 NPE，使用 HashMap
            return ResponseEntity.ok(responseMap);
        } catch (Exception e) {
            log.error("[LlmController] LLM analyze failed", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "LLM 分析失败: " + e.getMessage()));
        }
    }

    /**
     * 返回可用的分析字段列表
     */
    @GetMapping("/analyze-fields")
    public ResponseEntity<?> listFields() {
        return ResponseEntity.ok(List.of(
                Map.of("key", "title", "label", "书名"),
                Map.of("key", "author", "label", "作者"),
                Map.of("key", "summary", "label", "简介"),
                Map.of("key", "tags", "label", "标签"),
                Map.of("key", "categories", "label", "分类")
        ));
    }

    // ==================== 内部方法 ====================

    private String resolveProvider() {
        Map<String, Object> llmConfig = settingsService.getLlmConfig();
        Object provider = llmConfig.get("provider");
        return provider instanceof String s ? s : "ollama";
    }

    private String resolveText(Asset asset, String taskId) {
        // 尝试从 taskId 获取源文件路径
        if (taskId != null) {
            try {
                UUID taskUuid = UUID.fromString(taskId);
                Optional<PipelineTask> task = taskRepository.findById(taskUuid);
                if (task.isPresent() && task.get().getFilePath() != null) {
                    String path = task.get().getFilePath();
                    try {
                        return com.unifiedmedia.cms.pipeline.core.FileUtil.readString(
                                java.nio.file.Path.of(path));
                    } catch (Exception e) {
                        log.warn("[LlmController] Cannot read task file: {}", path);
                    }
                }
            } catch (IllegalArgumentException ignored) {}
        }

        // TODO: 尝试从 AssetFile 表查询源文件路径，通过 VFS 读取

        return null;
    }

    private String buildPrompt(List<String> fields, String currentTitle) {
        StringBuilder sb = new StringBuilder();
        sb.append("请从以下小说文本中提取元数据。");

        List<String> jsonFields = new ArrayList<>();
        if (fields.contains("title")) jsonFields.add("\"title\": \"书名\"");
        if (fields.contains("author")) jsonFields.add("\"author\": \"作者\"");
        if (fields.contains("summary")) jsonFields.add("\"summary\": \"300字以内的精炼简介\"");
        if (fields.contains("tags")) jsonFields.add("\"tags\": [\"标签1\", \"标签2\"]");
        if (fields.contains("categories")) jsonFields.add("\"categories\": [\"分类1\", \"分类2\"]");

        sb.append("\n必须严格只返回合法的 JSON 对象，不要输出任何解释性文字：\n");
        sb.append("{").append(String.join(", ", jsonFields)).append("}");

        return sb.toString();
    }

    @lombok.Data
    public static class AnalyzeRequest {
        private String assetId;
        private String taskId;
        private List<String> fields;
        private String text;
        private String provider;
    }
}
