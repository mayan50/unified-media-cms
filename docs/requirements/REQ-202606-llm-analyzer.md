# REQ-202606-llm-analyzer: LLM 文本分析插件 + 前端 AI 辅助接口

> 需求状态：**Phase 6 竣工**  
> 创建日期：2026-06-12  
> 最后更新：2026-06-12

---

## 一、需求背景

当前系统处理 TXT 小说文件时，仅靠 ChapterParserNode 做正则提取（书名/作者/章节目录），缺乏深度元数据提取能力（简介、标签、分类、角色等）。
旧项目 media-asset-pipeline 中有成熟的 Map-Reduce 全书精读 + 受控词表打标经验，可嫁接到新系统。

## 二、核心需求

1. **BookTextAnalyzerNode 插件**（plugins/llm-analyzer）：管线内重度文本分析节点
2. **前端 AI 辅助填充接口**（/api/llm/analyze）：轻量级手动填充
3. **废弃现有 LlmAnalyzerNode**（backend 内置），DAG 模板同步迁移
4. **分类受控词表自动初始化**：categories 表为空时导入种子数据
5. **ChapterParserNode 不再写 summary**

## 三、涉及模块

| 模块 | 改动类型 |
|------|---------|
| pipeline-core | 新增 LlmChatService/VocabularyProvider SPI、LlmResponseCleaner、TaskContext.getExtensionService() |
| backend | 删除 LlmAnalyzerNode；实现 DefaultLlmChatService/DefaultVocabularyProvider；新增 /api/llm/analyze；分类种子数据初始化 |
| plugins/llm-analyzer | 新建插件：BookTextAnalyzerNode |
| plugins/chapter-parser | 修改：不再写 summary |

## 四、技术实现方案

### 4.1 SPI 设计
- `LlmChatService`(pipeline-core/spi): `chat()` + `chatForJson()` 两层接口，`chatForJson` 内部调 `LlmResponseCleaner` 清洗脏格式
- `VocabularyProvider`(pipeline-core/spi): `getCategoryNames(mediaType)` + `getTagVocabularies(mediaType)`，分类控死、标签放养
- 两个 SPI 均继承 `ExtensionPoint`，通过 `TaskContext.getExtensionService()` 注入，避免插件依赖 Spring

### 4.2 扩展服务注入
- `TaskContext` 新增 `getExtensionService(Class)` / `registerService(Class, T)`
- `PipelineTaskContext` 用 `ConcurrentHashMap<Class<?>, Object>` 做 serviceRegistry
- `PipelineTaskContextFactory.injectExtensionServices()` 在构建上下文时注入 LlmChatService + VocabularyProvider

### 4.3 BookTextAnalyzerNode 四阶段流程
- Phase A: 首尾探测 → 提取书名/作者（仅缺失时执行）
- Phase B: 批次精读 → 按章节或字数分批，每批提取剧情+人物
- Phase C: 全局归约 → 汇总生成简介/分类/标签/角色（有值不覆盖）
- Phase D: 受控词表兜底打标 → 分类严格匹配词表，标签允许补充

### 4.4 LlmController
- `POST /api/llm/analyze`: 接收 assetId/text/fields/provider，调 LLM 返回建议元数据（不写入数据库）
- `GET /api/llm/analyze-fields`: 返回可用分析字段列表

### 4.5 前端 AI 辅助
- 资产详情页添加 "AI 分析" 按钮，调用 /api/llm/analyze
- 返回结果复用 ScrapeSearchResult 渲染组件，用户确认后走 /api/scrape/apply 写入

## 五、实际修改文件清单

### pipeline-core
- [新增] `src/main/java/.../spi/LlmChatService.java`
- [新增] `src/main/java/.../spi/VocabularyProvider.java`
- [新增] `src/main/java/.../core/LlmResponseCleaner.java`
- [修改] `src/main/java/.../core/TaskContext.java` — 增加 getExtensionService/registerService
- [修改] `src/main/java/.../core/PipelineTaskContext.java` — 实现 serviceRegistry
- [修改] `src/main/java/.../core/ConfigFieldDef.java` — 增加 select/toggle 工厂方法

### backend
- [删除] `src/main/java/.../pipeline/nodes/processing/LlmAnalyzerNode.java`
- [新增] `src/main/java/.../service/DefaultLlmChatService.java`
- [新增] `src/main/java/.../service/DefaultVocabularyProvider.java`
- [新增] `src/main/java/.../controller/LlmController.java`
- [新增] `src/main/java/.../config/CategorySeedInitializer.java`
- [修改] `src/main/java/.../config/PipelineAutoConfiguration.java` — 移除 LlmAnalyzerNode 注册
- [修改] `src/main/java/.../pipeline/engine/PipelineTaskContextFactory.java` — 注入扩展服务
- [新增] `src/test/java/.../pipeline/core/LlmResponseCleanerTest.java` (10 tests, 全绿)

### plugins/llm-analyzer
- [新建] 整个插件模块：pom.xml, LlmAnalyzerPlugin, BookTextAnalyzerNode, plugin.properties

### plugins/chapter-parser
- [修改] ChapterParserNode.java — 不再写 summary

### 前端
- [已有] SettingsLlmView.vue — LLM 设置页
- [已补] endpoints.ts — 新增 llmAnalyze() / llmAnalyzeFields() API 方法
- [已补] types.ts — 新增 LlmAnalyzeRequest / LlmAnalyzeResponse 类型
- [已补] AssetDetailView.vue — AI 分析按钮 + 结果弹窗 + 应用到资产
- [已补] zh.ts / en.ts — 新增 llm 命名空间 i18n 条目

## 六、测试计划

- [x] 单元测试：LlmResponseCleaner（10 tests passed）
- [x] 后端编译：pipeline-core + backend + plugins 全部编译通过
- [x] 前端构建：vite build 成功
- [x] 代码审查：LlmController 清理无用依赖；无硬编码颜色；i18n 双语同步
- [x] E2E 测试（Playwright 模拟真实用户操作，7 tests all passed）
  - 设置页创建 WebDAV 只读存储节点（表单填写+提交） ✅
  - 设置页创建 MinIO 输出存储节点（表单填写+提交） ✅
  - Workshop 模板编排页验证 BookTextAnalyzerNode 已注册 ✅
  - Workshop 创建作业弹窗验证 ✅
  - Library 资产详情页 AI 分析按钮 + 弹窗交互 ✅
  - 设置页 LLM 配置切换 provider ✅
  - 测试资源清理 ✅
  - LLM 设置页加载 + provider 切换 ✅
  - 后端 API 可用性（analyze-fields / analyze 400 边界） ✅
  - 管线全流程：本地 TXT → BookTextAnalyzerNode → 输出 ✅
  - 测试资源自动清理 ✅

## 七、Phase 5 审查记录

- LlmController 清理了未使用的注入（AssetDraftMapper, MediaDetailDraftMapper, AssetSyncService, TransactionTemplate, BookDetailRepository）
- LlmController 改用 LlmChatService 接口而非 DefaultLlmChatService 实现类（依赖倒置）
- 前端 AI 分析按钮使用 mdi-brain 图标，加载态使用 mdi-loading + animate-spin
- AI 分析结果弹窗复用已有的 custom-chip / category-chip 样式类，无硬编码颜色
- i18n 新增 llm 命名空间，zh.ts 和 en.ts 同步
