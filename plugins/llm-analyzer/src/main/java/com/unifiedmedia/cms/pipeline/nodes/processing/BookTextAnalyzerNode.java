package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.spi.LlmChatService;
import com.unifiedmedia.cms.pipeline.spi.VocabularyProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pf4j.Extension;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 小说文本重度分析节点 — 基于 Map-Reduce 的全文精读与结构化元数据提取。
 * <p>
 * 执行策略：缺什么补什么，有值不覆盖。只在重要字段缺失时才调用 LLM。
 * LLM 不可用时宽容跳过（warn 日志），不中断管线。
 * <p>
 * 内置四阶段流程：
 * <ul>
 *   <li>Phase A: 首尾探测 → 提取书名、作者</li>
 *   <li>Phase B: 批次精读 → 生成各段剧情摘要与人物列表</li>
 *   <li>Phase C: 全局归约 → 生成简介、主配角、分类、标签</li>
 *   <li>Phase D: 受控词表打标 → 兜底补全分类和标签</li>
 * </ul>
 */
@Slf4j
@Extension
@NodeDef(name = "BookTextAnalyzerNode", label = "小说文本分析", icon = "🧠",
        type = NodeType.PROCESSING,
        description = "基于 Map-Reduce 的全文精读，智能提取书名、作者、简介、分类、标签、角色等元数据")
public class BookTextAnalyzerNode extends BaseProcessingNode implements EntityDataOperator {

    private static final int DEFAULT_MAX_MAP_CHARS = 80000;
    private static final int DEFAULT_CHUNK_SIZE = 20000;
    private static final int DEFAULT_HEAD_TAIL_CHARS = 4000;
    private static final int REDUCE_THRESHOLD = 40;
    private static final int REDUCE_BATCH_SIZE = 20;
    private static final int TAG_WEIGHT_THRESHOLD = 60;
    private static final int MAX_CATEGORIES = 5;
    private static final int MAX_TAGS = 20;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public BookTextAnalyzerNode() {
        super("BookTextAnalyzerNode", "小说文本分析", "🧠",
                "基于 Map-Reduce 的全文精读，智能提取书名、作者、简介、分类、标签、角色等元数据",
                List.of(
                        ConfigFieldDef.select("provider", "LLM 提供者", "ollama", List.of("ollama", "openai")),
                        ConfigFieldDef.number("maxMapChars", "最大精读字数", String.valueOf(DEFAULT_MAX_MAP_CHARS)),
                        ConfigFieldDef.number("chunkSize", "批次大小", String.valueOf(DEFAULT_CHUNK_SIZE)),
                        ConfigFieldDef.toggle("enableTagging", "启用兜底打标", true),
                        ConfigFieldDef.toggle("enableCharacterExtraction", "启用角色提取", true)
                ),
                List.of("provider", "enableTagging"));
    }

    // ==================== canExecute: 格式 + 字段空缺双重检查 ====================

    @Override
    public boolean canExecute(TaskContext context) {
        // 仲裁跳过模式：manualOverride=true 且 aiRequested=false → 跳过 LLM
        AssetDraft draft = context.getAssetDraft();
        boolean manualOverride = draft != null && draft.getDataSource() == AssetDraft.DataSource.MANUAL;
        boolean aiRequested = Optional.ofNullable(context.getPipelineData(PipelineKeys.AI_REQUESTED, Boolean.class)).orElse(false);
        if (manualOverride && !aiRequested) {
            log.debug("[BookTextAnalyzerNode] Skipping: manualOverride=true, aiRequested=false (skip mode)");
            return false;
        }

        VfsFile target = PipelineTaskContext.getTarget(context);
        if (target == null) return false;

        // Phase 1: 只支持 TXT
        boolean isTxt = target.getFormat() == MediaFormat.TXT
                || "text/plain".equals(target.getMimeType());
        if (!isTxt) return false;

        // Phase 2: 至少一个重要字段为空
        if (draft == null) return true; // 无 Draft 说明什么都没有，必须执行

        boolean titleMissing = draft.getTitle() == null || draft.getTitle().isBlank();
        boolean authorMissing = draft.getCurrentCreators()
                .getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty()
                && draft.getPendingCreators()
                .getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty();
        boolean summaryMissing = draft.getSummary() == null || draft.getSummary().isBlank();
        boolean tagsMissing = draft.getPendingTagNames().isEmpty()
                && draft.getCurrentTags().isEmpty();
        boolean categoriesMissing = draft.getPendingCategoryNames().isEmpty()
                && draft.getCurrentCategories().isEmpty();

        return titleMissing || authorMissing || summaryMissing || tagsMissing || categoriesMissing;
    }

    // ==================== execute: 按需分阶段执行 ====================

    @Override
    public void execute(TaskContext context) throws IOException {
        LlmChatService llm = context.getExtensionService(LlmChatService.class);
        if (llm == null) {
            context.addLog("warn", "LLM 服务不可用，跳过小说文本分析");
            log.warn("[BookTextAnalyzerNode] LlmChatService not available, skipping");
            return;
        }

        String provider = context.getPipelineData("provider", String.class);
        if (provider == null || provider.isBlank()) provider = "ollama";

        int maxMapChars = Optional.ofNullable(context.getPipelineData("maxMapChars", Integer.class))
                .orElse(DEFAULT_MAX_MAP_CHARS);
        int chunkSize = Optional.ofNullable(context.getPipelineData("chunkSize", Integer.class))
                .orElse(DEFAULT_CHUNK_SIZE);
        boolean enableTagging = Optional.ofNullable(context.getPipelineData("enableTagging", Boolean.class))
                .orElse(true);
        boolean enableCharacters = Optional.ofNullable(context.getPipelineData("enableCharacterExtraction", Boolean.class))
                .orElse(true);

        // 读取全文 — 防御性校验：路径必须存在且文件可读
        String fullPath = PipelineTaskContext.getLocalPath(context);
        if (fullPath == null || fullPath.isBlank()) {
            fullPath = PipelineTaskContext.getFileName(context);
        }
        if (fullPath == null || fullPath.isBlank()) {
            context.addLog("warn", "无法获取文件路径，跳过分析");
            log.warn("[BookTextAnalyzerNode] No file path available, skipping");
            return;
        }
        Path filePath = Path.of(fullPath);
        if (!java.nio.file.Files.exists(filePath)) {
            context.addLog("warn", "文件不存在: " + fullPath + "，跳过分析");
            log.warn("[BookTextAnalyzerNode] File not found: {}, skipping", fullPath);
            return;
        }
        if (!java.nio.file.Files.isReadable(filePath)) {
            context.addLog("warn", "文件不可读: " + fullPath + "，跳过分析");
            log.warn("[BookTextAnalyzerNode] File not readable: {}, skipping", fullPath);
            return;
        }

        String fullText;
        try {
            fullText = FileUtil.readString(filePath);
        } catch (IOException e) {
            context.addLog("warn", "文件读取失败: " + e.getMessage());
            log.warn("[BookTextAnalyzerNode] Failed to read file: {}", fullPath, e);
            return;
        }

        if (fullText == null || fullText.isBlank()) {
            context.addLog("warn", "文件内容为空，跳过分析");
            log.warn("[BookTextAnalyzerNode] File content is blank: {}", fullPath);
            return;
        }

        // 截断到最大精读字数
        String text = fullText.length() > maxMapChars
                ? fullText.substring(0, maxMapChars) : fullText;

        context.addLog("ok", "开始小说文本分析: " + text.length() + " 字符");
        AssetDraft draft = context.getAssetDraft();

        // ── Phase A: 首尾探测 ──
        boolean titleMissing = draft.getTitle() == null || draft.getTitle().isBlank();
        boolean authorMissing = draft.getCurrentCreators()
                .getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty()
                && draft.getPendingCreators()
                .getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty();

        if (titleMissing || authorMissing) {
            runPhaseA(context, llm, text, provider);
        } else {
            context.addLog("info", "Phase A 跳过: 书名和作者已有数据");
        }

        // ── Phase B+C: 全书精读 ──
        boolean summaryMissing = draft.getSummary() == null || draft.getSummary().isBlank();
        boolean tagsMissing = draft.getPendingTagNames().isEmpty() && draft.getCurrentTags().isEmpty();
        boolean categoriesMissing = draft.getPendingCategoryNames().isEmpty() && draft.getCurrentCategories().isEmpty();
        boolean charactersMissing = draft.getPendingCharacters().isEmpty()
                && draft.getCurrentCharacters().isEmpty();

        if (summaryMissing || tagsMissing || categoriesMissing || (enableCharacters && charactersMissing)) {
            runPhaseBAndC(context, llm, text, provider, chunkSize, enableCharacters);
        } else {
            context.addLog("info", "Phase B+C 跳过: 简介和标签已有数据");
        }

        // ── Phase D: 受控词表打标（兜底）──
        boolean tagsStillMissing = draft.getPendingTagNames().isEmpty() && draft.getCurrentTags().isEmpty();
        boolean catsStillMissing = draft.getPendingCategoryNames().isEmpty() && draft.getCurrentCategories().isEmpty();

        if (enableTagging && (tagsStillMissing || catsStillMissing)) {
            runPhaseD(context, llm, provider);
        } else {
            context.addLog("info", "Phase D 跳过: 标签和分类已有数据或已禁用打标");
        }

        context.addLog("ok", "小说文本分析完成");
    }

    // ==================== Phase A: 首尾探测 ====================

    private void runPhaseA(TaskContext context, LlmChatService llm, String text, String provider) {
        context.addLog("info", "Phase A: 首尾探测 → 提取书名/作者");
        String head = text.substring(0, Math.min(text.length(), DEFAULT_HEAD_TAIL_CHARS));
        String tail = text.length() > DEFAULT_HEAD_TAIL_CHARS
                ? text.substring(text.length() - DEFAULT_HEAD_TAIL_CHARS) : "";

        String prompt = """
                请提取以下书籍文本的客观信息。已知该文件名为:【%s】。

                【书名与作者提取规则（严格按以下优先级执行）】
                1. 最高优先级（正文明确标明）：如果文本中明确写有"书名：xxx"、"作者：xxx"等确切字眼，请直接提取。
                2. 第二优先级（解析有效文件名）：若正文无明确声明，请评估文件名是否有意义。若文件名不是无序乱码，请尝试从中解析。
                3. 【宁缺毋滥原则】：作者如果没有在正文或文件名中提供明确线索，请务必留空""，绝对不要强行捏造！

                必须严格只返回合法的 JSON，不要输出任何解释性文字：
                {"title": "书名", "author": "作者(无明确线索必须留空)"}
                """.formatted(PipelineTaskContext.getFileName(context));

        String userText = head + "\n...\n" + tail;

        try {
            Map<String, Object> result = llm.chatForJson(prompt, userText, provider);
            AssetDraft draft = context.getAssetDraft();

            String title = (String) result.get("title");
            if (title != null && !title.isBlank() && (draft.getTitle() == null || draft.getTitle().isBlank())) {
                draft.setTitle(title);
                context.addLog("ok", "Phase A: 提取书名 = " + title);
            }

            String author = (String) result.get("author");
            if (author != null && !author.isBlank()) {
                boolean authorExists = !draft.getCurrentCreators().getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty()
                        || !draft.getPendingCreators().getOrDefault(CreatorRole.AUTHOR, List.of()).isEmpty();
                if (!authorExists) {
                    draft.addCreator(CreatorRole.AUTHOR, author);
                    context.addLog("ok", "Phase A: 提取作者 = " + author);
                }
            }
        } catch (Exception e) {
            context.addLog("warn", "Phase A 执行失败: " + e.getMessage());
            log.warn("[BookTextAnalyzerNode] Phase A failed", e);
        }
    }

    // ==================== Phase B+C: Map-Reduce 全书精读 ====================

    private void runPhaseBAndC(TaskContext context, LlmChatService llm, String text,
                               String provider, int chunkSize, boolean enableCharacters) {
        context.addLog("info", "Phase B: 批次精读");

        // 获取章节列表用于章节感知分批
        List<ChapterInfo> chapters = context.getAssetDraft().getCurrentTracks();
        List<String> volumeSummaries = new ArrayList<>();
        Set<String> allCharacters = new LinkedHashSet<>();

        // 分批：优先按章节分批，无章节则按字数分批
        List<String> batches = chunkText(text, chapters, chunkSize);

        for (int i = 0; i < batches.size(); i++) {
            String batch = batches.get(i);
            // 跳过空批次（chunkText 可能产出空字符串批次）
            if (batch == null || batch.isBlank()) {
                log.debug("[BookTextAnalyzerNode] Skipping empty batch {}/{}", i + 1, batches.size());
                continue;
            }
            context.addLog("info", String.format("  精读批次 %d/%d (%d 字符)",
                    i + 1, batches.size(), batch.length()));

            String mapPrompt = """
                    请概括以下小说文本的核心剧情并列出重要人物。
                    严格 JSON 输出：{"plot": "150字左右剧情梗概", "characters": ["人物A", "人物B"]}
                    """;

            try {
                Map<String, Object> mapResult = llm.chatForJson(mapPrompt, batch, provider);
                String plot = (String) mapResult.get("plot");
                if (plot != null && !plot.isBlank()) {
                    volumeSummaries.add(plot.trim());
                }
                Object charsObj = mapResult.get("characters");
                if (charsObj instanceof List<?> charList) {
                    for (Object c : charList) {
                        if (c instanceof String s && !s.isBlank()) {
                            allCharacters.add(s.trim());
                        }
                    }
                }
            } catch (Exception e) {
                context.addLog("warn", "  批次 " + (i + 1) + " 精读失败: " + e.getMessage());
            }
        }

        if (volumeSummaries.isEmpty()) {
            context.addLog("warn", "Phase B 全部批次失败，跳过 Phase C");
            return;
        }

        // Phase B.5: 中层 Reduce（摘要过多时压缩）
        if (volumeSummaries.size() > REDUCE_THRESHOLD) {
            context.addLog("info", "Phase B.5: 中层 Reduce (" + volumeSummaries.size() + " 条摘要)");
            List<String> macroSummaries = new ArrayList<>();
            for (int i = 0; i < volumeSummaries.size(); i += REDUCE_BATCH_SIZE) {
                List<String> batch = volumeSummaries.subList(i, Math.min(i + REDUCE_BATCH_SIZE, volumeSummaries.size()));
                String batchText = batch.stream()
                        .map(s -> "阶段" + (batch.indexOf(s) + 1) + ": " + s)
                        .collect(Collectors.joining("\n"));
                String macroPrompt = "将以下细分摘要融合成连贯的大阶段总结。JSON: {\"macro_summary\": \"500字总结\"}";
                try {
                    Map<String, Object> macroResult = llm.chatForJson(macroPrompt, batchText, provider);
                    String macro = (String) macroResult.get("macro_summary");
                    if (macro != null) macroSummaries.add(macro);
                } catch (Exception e) {
                    macroSummaries.addAll(batch); // 失败则保留原摘要
                }
            }
            volumeSummaries = macroSummaries;
        }

        // Phase C: 全局归约
        runPhaseC(context, llm, provider, volumeSummaries, allCharacters, enableCharacters);
    }

    private void runPhaseC(TaskContext context, LlmChatService llm, String provider,
                           List<String> volumeSummaries, Set<String> allCharacters, boolean enableCharacters) {
        context.addLog("info", "Phase C: 全局归约 → 生成简介、分类、标签" + (enableCharacters ? "、角色" : ""));

        AssetDraft draft = context.getAssetDraft();
        String globalOutline = volumeSummaries.stream()
                .map(s -> "剧情阶段" + (volumeSummaries.indexOf(s) + 1) + ": " + s)
                .collect(Collectors.joining("\n"));
        String charactersStr = String.join(", ", allCharacters.stream().limit(100).toList());

        StringBuilder reducePromptBuilder = new StringBuilder();
        reducePromptBuilder.append(String.format("已知可能书名【%s】。", draft.getTitle() != null ? draft.getTitle() : "未知"));
        reducePromptBuilder.append("请根据以下全局大纲和出场人物池，提炼元数据。\n\n");

        reducePromptBuilder.append("要求：\n");
        reducePromptBuilder.append("1. summary: 300字以内的精炼简介，像真实书籍背面的诱导性简介。\n");
        reducePromptBuilder.append("2. categories: 分类列表（如：玄幻、都市、科幻），最多5个。\n");
        reducePromptBuilder.append("3. tags: 核心标签列表（如：穿越、系统流、无敌流），最多20个。\n");
        if (enableCharacters) {
            reducePromptBuilder.append("4. main_characters: 主角名字列表。\n");
            reducePromptBuilder.append("5. supporting_characters: 重要配角名字列表。\n");
        }

        reducePromptBuilder.append("\n必须严格返回 JSON:\n{\"summary\": \"...\", \"categories\": [...], \"tags\": [...]");
        if (enableCharacters) {
            reducePromptBuilder.append(", \"main_characters\": [...], \"supporting_characters\": [...]");
        }
        reducePromptBuilder.append("}");

        String synthesisText = "【全局大纲】\n" + globalOutline + "\n\n【人物池】\n" + charactersStr;

        try {
            Map<String, Object> finalMeta = llm.chatForJson(reducePromptBuilder.toString(), synthesisText, provider);

            // 写入 summary（有值不覆盖）
            String summary = (String) finalMeta.get("summary");
            if (summary != null && !summary.isBlank() && (draft.getSummary() == null || draft.getSummary().isBlank())) {
                draft.setSummary(summary);
                context.addLog("ok", "Phase C: 生成简介 (" + summary.length() + " 字符)");
            }

            // 写入 categories（有值不覆盖）
            Object catsObj = finalMeta.get("categories");
            if (catsObj instanceof List<?> catList && draft.getPendingCategoryNames().isEmpty()
                    && draft.getCurrentCategories().isEmpty()) {
                for (Object c : catList) {
                    if (c instanceof String s && !s.isBlank()) {
                        draft.addCategory(s.trim());
                    }
                }
                context.addLog("ok", "Phase C: 提取分类 " + catList);
            }

            // 写入 tags（有值不覆盖）
            Object tagsObj = finalMeta.get("tags");
            if (tagsObj instanceof List<?> tagList && draft.getPendingTagNames().isEmpty()
                    && draft.getCurrentTags().isEmpty()) {
                for (Object t : tagList) {
                    if (t instanceof String s && !s.isBlank()) {
                        draft.addTag(s.trim());
                    }
                }
                context.addLog("ok", "Phase C: 提取标签 " + tagList);
            }

            // 写入 characters
            if (enableCharacters && draft.getPendingCharacters().isEmpty()
                    && draft.getCurrentCharacters().isEmpty()) {
                Object mainObj = finalMeta.get("main_characters");
                if (mainObj instanceof List<?> mainList) {
                    for (Object c : mainList) {
                        if (c instanceof String s && !s.isBlank()) {
                            draft.addCharacter(s.trim(), "PROTAGONIST", "llm");
                        }
                    }
                }
                Object suppObj = finalMeta.get("supporting_characters");
                if (suppObj instanceof List<?> suppList) {
                    for (Object c : suppList) {
                        if (c instanceof String s && !s.isBlank()) {
                            draft.addCharacter(s.trim(), "SUPPORTING", "llm");
                        }
                    }
                }
                int mainCount = mainObj instanceof List<?> l ? l.size() : 0;
                int suppCount = suppObj instanceof List<?> l ? l.size() : 0;
                context.addLog("ok", "Phase C: 提取角色 主角" + mainCount + " 配角" + suppCount);
            }
        } catch (Exception e) {
            context.addLog("warn", "Phase C 归约失败: " + e.getMessage());
            log.warn("[BookTextAnalyzerNode] Phase C failed", e);
        }
    }

    // ==================== Phase D: 受控词表打标（兜底） ====================

    private void runPhaseD(TaskContext context, LlmChatService llm, String provider) {
        AssetDraft draft = context.getAssetDraft();
        VocabularyProvider vocab = context.getExtensionService(VocabularyProvider.class);

        if (vocab == null) {
            context.addLog("warn", "Phase D: VocabularyProvider 不可用，跳过受控词表打标");
            return;
        }

        context.addLog("info", "Phase D: 受控词表兜底打标");

        // 获取词表
        List<String> categoryVocab = vocab.getCategoryNames("BOOK");
        List<VocabularyProvider.TagVocabulary> tagVocab = vocab.getTagVocabularies("BOOK");

        // 构建约束 Prompt
        StringBuilder constraintBuilder = new StringBuilder();
        if (!categoryVocab.isEmpty()) {
            constraintBuilder.append("【受控分类库 (必须从中选)】:\n");
            constraintBuilder.append(String.join("、", categoryVocab));
            constraintBuilder.append("\n\n");
        }

        if (!tagVocab.isEmpty()) {
            // 标签太多时只取前 200 个，避免 token 爆炸
            List<VocabularyProvider.TagVocabulary> limitedTags = tagVocab.stream().limit(200).toList();
            constraintBuilder.append("【参考标签库 (可从中选，也允许自行补充)】:\n");
            for (VocabularyProvider.TagVocabulary tv : limitedTags) {
                constraintBuilder.append("- ").append(tv.name());
                if (tv.description() != null && !tv.description().isBlank()) {
                    constraintBuilder.append(": ").append(tv.description());
                }
                constraintBuilder.append("\n");
            }
            constraintBuilder.append("\n");
        }

        constraintBuilder.append("⚠️ 约束：\n");
        constraintBuilder.append("1. categories 必须且只能从受控分类库中选择！\n");
        constraintBuilder.append("2. tags 优先从参考标签库选择，也允许补充合理的标签。\n");
        constraintBuilder.append("3. 宁缺毋滥，不要凑数。\n");
        constraintBuilder.append("4. 每个选择必须赋予 weight (0-100)。90+极度吻合，60擦边勉强。\n");

        String prompt = """
                请仔细阅读以下小说的简介，并进行多维度打标。
                %s
                严格返回 JSON:
                {"categories": [{"name": "分类名", "weight": 95}], "tags": [{"name": "标签名", "weight": 85}]}
                """.formatted(constraintBuilder.toString());

        // 使用已有简介作为输入，不再读全文
        String inputText = draft.getSummary() != null ? draft.getSummary() : "暂无简介";

        try {
            Map<String, Object> tagResult = llm.chatForJson(prompt, inputText, provider);

            // 处理分类（有值不覆盖）
            Object catsObj = tagResult.get("categories");
            if (catsObj instanceof List<?> catList && draft.getPendingCategoryNames().isEmpty()
                    && draft.getCurrentCategories().isEmpty()) {
                List<String> finalCats = extractWeightedItems(catList, MAX_CATEGORIES);
                for (String cat : finalCats) {
                    // 分类模糊匹配：尝试匹配词表中的标准名称
                    String matched = fuzzyMatch(cat, categoryVocab);
                    draft.addCategory(matched);
                }
                context.addLog("ok", "Phase D: 受控分类 " + finalCats);
            }

            // 处理标签（有值不覆盖）
            Object tagsObj = tagResult.get("tags");
            if (tagsObj instanceof List<?> tagList && draft.getPendingTagNames().isEmpty()
                    && draft.getCurrentTags().isEmpty()) {
                List<String> finalTags = extractWeightedItems(tagList, MAX_TAGS);
                for (String tag : finalTags) {
                    draft.addTag(tag);
                }
                context.addLog("ok", "Phase D: 标签 " + finalTags);
            }
        } catch (Exception e) {
            context.addLog("warn", "Phase D 打标失败: " + e.getMessage());
            log.warn("[BookTextAnalyzerNode] Phase D failed", e);
        }
    }

    // ==================== 工具方法 ====================

    /**
     * 将全文分批：优先按章节分批，无章节则按字数分批。
     */
    private List<String> chunkText(String text, List<ChapterInfo> chapters, int chunkSize) {
        List<String> batches = new ArrayList<>();
        String[] lines = text.split("\\R");

        if (chapters != null && !chapters.isEmpty()) {
            // 按章节分批：相邻小章节合并，大章节独立
            StringBuilder currentBatch = new StringBuilder();
            for (int i = 0; i < chapters.size(); i++) {
                ChapterInfo ch = chapters.get(i);
                int startLine = ch.lineNumber() - 1;
                int endLine = (i + 1 < chapters.size())
                        ? chapters.get(i + 1).lineNumber() - 1 : lines.length;

                // 防御：跳过非法行号范围
                if (startLine >= endLine || startLine < 0) continue;

                StringBuilder chapterText = new StringBuilder();
                for (int j = Math.max(0, startLine); j < Math.min(endLine, lines.length); j++) {
                    chapterText.append(lines[j]).append('\n');
                }

                // 如果加入当前章节会超出批次大小，先提交当前批次
                if (currentBatch.length() + chapterText.length() > chunkSize && currentBatch.length() > 0) {
                    String trimmed = currentBatch.toString().trim();
                    if (!trimmed.isEmpty()) batches.add(trimmed);
                    currentBatch = new StringBuilder();
                }
                currentBatch.append(chapterText);
            }
            if (currentBatch.length() > 0) {
                String trimmed = currentBatch.toString().trim();
                if (!trimmed.isEmpty()) batches.add(trimmed);
            }
        } else {
            // 纯字数分批
            int pos = 0;
            while (pos < text.length()) {
                int end = Math.min(pos + chunkSize, text.length());
                // 在批次末尾尝试在句号/换行处断句
                if (end < text.length()) {
                    int searchStart = Math.max(pos, end - 500);
                    String window = text.substring(searchStart, Math.min(text.length(), end + 500));
                    int cutOffset = window.lastIndexOf("\n\n");
                    if (cutOffset > 0) {
                        end = searchStart + cutOffset + 2;
                    }
                }
                String trimmed = text.substring(pos, end).trim();
                if (!trimmed.isEmpty()) batches.add(trimmed);
                pos = end;
            }
        }

        return batches;
    }

    /**
     * 从带 weight 的列表中提取通过阈值过滤的名称。
     * 支持两种格式：{"name": "xx", "weight": 90} 或纯字符串。
     */
    @SuppressWarnings("unchecked")
    private List<String> extractWeightedItems(Object itemsObj, int maxCount) {
        if (!(itemsObj instanceof List<?> items)) return List.of();

        List<Map<String, Object>> validItems = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> m) {
                String name = m.get("name") instanceof String s ? s : null;
                int weight = 0;
                Object wObj = m.get("weight");
                if (wObj instanceof Number n) weight = n.intValue();

                if (name != null && !name.isBlank() && weight >= TAG_WEIGHT_THRESHOLD) {
                    Map<String, Object> entry = new HashMap<>();
                    entry.put("name", name.trim());
                    entry.put("weight", weight);
                    validItems.add(entry);
                }
            } else if (item instanceof String s && !s.isBlank()) {
                // 无 weight 的字符串默认 weight=100
                Map<String, Object> entry = new HashMap<>();
                entry.put("name", s.trim());
                entry.put("weight", 100);
                validItems.add(entry);
            }
        }

        return validItems.stream()
                .sorted((a, b) -> ((Integer) b.get("weight")).compareTo((Integer) a.get("weight")))
                .limit(maxCount)
                .map(m -> (String) m.get("name"))
                .collect(Collectors.toList());
    }

    /**
     * 分类模糊匹配：LLM 返回 "玄幻小说" → 词表有 "玄幻" → 归一化为 "玄幻"。
     * 匹配不到则原样返回（宁缺毋滥由上层处理）。
     */
    private String fuzzyMatch(String input, List<String> vocabulary) {
        if (vocabulary == null || vocabulary.isEmpty()) return input;

        // 精确匹配
        if (vocabulary.contains(input)) return input;

        // 包含匹配：词表项包含在输入中（如 "玄幻" in "玄幻小说"）
        for (String vocab : vocabulary) {
            if (input.contains(vocab) || vocab.contains(input)) {
                return vocab; // 返回词表中的标准名称
            }
        }

        return input; // 匹配不到则原样返回
    }
}
