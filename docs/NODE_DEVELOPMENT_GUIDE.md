# 节点组件开发指南

本文档详细说明如何在 Unified Media CMS 中开发自定义流水线节点，包括核心接口、基类、数据模型、仲裁流程、插件打包等。

---

## 目录

1. [整体架构](#1-整体架构)
2. [PipelineNode 接口](#2-pipelinenode-接口)
3. [AbstractPipelineNode 与基类体系](#3-abstractpipelinenode-与基类体系)
4. [@NodeDef 注解](#4-nodedef-注解)
5. [ConfigFieldDef 配置字段](#5-configfielddef-配置字段)
6. [TaskContext 数据上下文](#6-taskcontext-数据上下文)
7. [PipelineTaskContext 与 VfsFile](#7-pipelinetaskcontext-与-vfsfile)
8. [AssetDraft 资产草稿](#8-assetdraft-资产草稿)
9. [BookDetailDraft 图书详情草稿](#9-bookdetaildraft-图书详情草稿)
10. [EntityDataOperator 标识接口](#10-entitydataoperator-标识接口)
11. [ArbitrationRequiredException 仲裁异常](#11-arbitrationrequiredexception-仲裁异常)
12. [PipelineKeys 数据键](#12-pipelinekeys-数据键)
13. [编排器执行流程](#13-编排器执行流程)
14. [完整示例：处理节点](#14-完整示例处理节点)
15. [完整示例：刮削节点](#15-完整示例刮削节点)
16. [完整示例：输出节点](#16-完整示例输出节点)
17. [完整示例：流程控制节点](#17-完整示例流程控制节点)
18. [ScraperSearchProvider 搜索扩展](#18-scrapersearchprovider-搜索扩展)
19. [StorageAdapter 存储适配器](#19-storageadapter-存储适配器)
20. [DataWriterNode 数据写入标识](#20-datawriternode-数据写入标识)
21. [持久化机制：Draft → Entity](#21-持久化机制draft--entity)
22. [插件项目结构与打包](#22-插件项目结构与打包)
23. [内置节点 vs 插件节点](#23-内置节点-vs-插件节点)
24. [调试与日志](#24-调试与日志)
25. [常见问题与最佳实践](#25-常见问题与最佳实践)

---

## 1. 整体架构

```
┌─────────────────────────────────────────────────┐
│                  BatchJob                        │
│  (作业：包含执行图 + 一批待处理文件)              │
└──────────────────┬──────────────────────────────┘
                   │
                   ▼
┌─────────────────────────────────────────────────┐
│           PipelineOrchestrator                   │
│  (编排器：按执行图顺序依次调用节点)               │
│                                                  │
│  对每个节点：                                    │
│    1. injectNodeConfig() → 将节点配置注入 ctx    │
│    2. canExecute()       → 不满足则跳过          │
│    3. execute()          → 执行核心逻辑          │
│    4. instanceof EntityDataOperator → commitDraft│
└──────────────────┬──────────────────────────────┘
                   │
      ┌────────────┼────────────┐
      ▼            ▼            ▼
┌──────────┐ ┌──────────┐ ┌──────────┐
│ Scraper  │ │Processing│ │  Output  │
│  Node    │→│   Node   │→│   Node   │
└──────────┘ └──────────┘ └──────────┘
```

每个文件（Task）流经同一条流水线，节点通过 `TaskContext`（实际运行时为 `PipelineTaskContext`）共享数据。

---

## 2. PipelineNode 接口

```java
public interface PipelineNode extends ExtensionPoint {

    /** 引擎调度前调用：判断上下文是否满足本节点前置条件 */
    boolean canExecute(TaskContext context);

    /** 核心执行逻辑，直接修改 context；若需仲裁则抛出 ArbitrationRequiredException */
    void execute(TaskContext context) throws Exception;

    /** 本节点需要的配置字段列表，前端据此渲染配置表单 */
    default List<ConfigFieldDef> getConfigSchema() { return List.of(); }

    /** 配置项中需要在节点卡片上摘要显示的 key 列表 */
    default List<String> getUiSummaryKeys() { return List.of(); }

    // ── 元数据 getter（优先从 @NodeDef 注解读取，这些作为回退）──

    default String getNodeName() { return getClass().getSimpleName(); }
    default String getNodeLabel() { return getNodeName(); }
    default String getNodeIcon() { return ""; }
    default String getDescription() { return ""; }
    default NodeType getNodeType() { return NodeType.PROCESSING; }
}
```

| 方法 | 何时调用 | 说明 |
|------|---------|------|
| `canExecute(ctx)` | 编排器执行该节点前 | 返回 `false` 则跳过，日志记录 "Precondition not met" |
| `execute(ctx)` | 编排器调用 | 核心业务逻辑。可抛 `ArbitrationRequiredException` 或其他异常 |
| `getConfigSchema()` | UI 渲染配置表单时 | 返回 `ConfigFieldDef` 列表，定义节点需要的配置项 |
| `getUiSummaryKeys()` | UI 节点卡片展示时 | 返回需要在卡片上摘要显示的配置 key |
| `getNodeName()` | 注册/日志/执行图 | 节点唯一标识，如 `"FormatConverterNode"` |
| `getNodeLabel()` | UI 展示 | 中文名，如 `"TXT→EPUB"` |
| `getNodeIcon()` | UI 展示 | Emoji 图标，如 `"🔄"` |
| `getDescription()` | UI 展示 | 功能描述 |
| `getNodeType()` | 编排器判断执行阶段 | 节点类型枚举 |

> **注意**：`PipelineNode` 继承了 pf4j 的 `ExtensionPoint`，插件中标注 `@Extension` 的实现类会被 PF4J 自动发现。

---

## 3. AbstractPipelineNode 与基类体系

### 类继承关系

```
PipelineNode (接口)
  └── AbstractPipelineNode (抽象基类)
        ├── BaseProcessingNode    → 数据处理、提取、分析、刮削
        ├── BaseOutputNode        → 持久化结果（写文件、入库）
        └── BaseFlowControlNode   → 条件分支、延时、循环
```

### AbstractPipelineNode

```java
public abstract class AbstractPipelineNode implements PipelineNode {

    private final String nodeName;
    private final String nodeLabel;
    private final String nodeIcon;
    private final String description;
    private final NodeType nodeType;
    private final List<ConfigFieldDef> configSchema;
    private final List<String> uiSummaryKeys;

    protected AbstractPipelineNode(String nodeName, String nodeLabel, String nodeIcon,
                                   String description, NodeType nodeType,
                                   List<ConfigFieldDef> configSchema,
                                   List<String> uiSummaryKeys) {
        // ...
    }
}
```

构造函数需要传入 7 个参数：`nodeName`、`nodeLabel`、`nodeIcon`、`description`、`nodeType`、`configSchema`、`uiSummaryKeys`。

### BaseProcessingNode

```java
public abstract class BaseProcessingNode extends AbstractPipelineNode {

    protected BaseProcessingNode(String nodeName, String nodeLabel, String nodeIcon,
                                 String description, List<ConfigFieldDef> configSchema,
                                 List<String> uiSummaryKeys) {
        super(nodeName, nodeLabel, nodeIcon, description, NodeType.PROCESSING,
              configSchema, uiSummaryKeys);
    }

    /** 仅在目标字段未被锁定时写入 PipelineData */
    protected void setIntentIfUnlocked(TaskContext ctx, String fieldName,
                                        String pipelineKey, Object value) {
        AssetDraft draft = ctx.getAssetDraft();
        if (draft != null && !draft.isFieldLocked(fieldName)) {
            ctx.setPipelineData(pipelineKey, value);
        }
    }
}
```

### BaseOutputNode

```java
public abstract class BaseOutputNode extends AbstractPipelineNode {
    // type 固定为 NodeType.OUTPUT
}
```

### BaseFlowControlNode

```java
public abstract class BaseFlowControlNode extends AbstractPipelineNode {
    // type 固定为 NodeType.FLOW_CONTROL
}
```

### 选择哪个基类？

| 你的节点做什么 | 选择基类 | NodeType |
|--------------|---------|----------|
| 格式转换、章节解析、内容提取 | `BaseProcessingNode` | `PROCESSING` |
| 元数据刮削（豆瓣、晋江等） | `BaseProcessingNode` | `PROCESSING`（编排器通过类名含 "Scraper" 识别） |
| 归档写入、文件入库 | `BaseOutputNode` | `OUTPUT` |
| 等待、条件分支、路由 | `BaseFlowControlNode` | `FLOW_CONTROL` |

---

## 4. @NodeDef 注解

节点类上必须标注 `@NodeDef`，声明静态元数据。引擎通过 `NodeMetaReader` 反射读取，无需实例化节点 Bean。

```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface NodeDef {
    String name();                          // 唯一标识，如 "FormatConverterNode"
    String label() default "";              // 展示名称，如 "TXT→EPUB"
    String icon() default "";               // 图标（emoji），如 "🔄"
    NodeType type();                        // 节点类型
    String description() default "";        // 功能描述
    boolean hiddenFromUI() default false;   // 是否在前端画布中隐藏（系统级节点）
}
```

**示例**：

```java
@Extension
@NodeDef(name = "FormatConverterNode", label = "TXT→EPUB", icon = "🔄",
        type = NodeType.PROCESSING,
        description = "将 TXT 文本转换为标准 EPUB 电子书格式，含章节目录")
public class FormatConverterNode extends BaseProcessingNode {
    // ...
}
```

**注意**：

- `@NodeDef` 的 `name` 必须与构造函数传给 `super()` 的 `nodeName` 一致
- 编排器通过 `NodeMetaReader.getNodeName(node)` 读取，优先取 `@NodeDef.name()`，回退到 `getNodeName()`
- 刮削节点的识别规则：`@NodeDef.name()` 包含 `"Scraper"` → 编排器按刮削逻辑处理

---

## 5. ConfigFieldDef 配置字段

节点通过 `getConfigSchema()` 声明配置字段，前端据此渲染表单，编排器在执行前将用户填入的值注入 `TaskContext`。

```java
@Builder
public record ConfigFieldDef(
    String key,              // 字段键名，与 ctx.getPipelineData(key, ...) 对应
    String label,            // 显示名
    String type,             // text | number | textarea | storage_path
    String defaultValue,     // 默认值
    String selectableType    // file | directory | both（仅 storage_path 类型使用）
) {
    public static ConfigFieldDef text(String key, String label, String defaultValue);
    public static ConfigFieldDef number(String key, String label, String defaultValue);
    public static ConfigFieldDef textarea(String key, String label, String defaultValue);
    public static ConfigFieldDef storagePath(String key, String label, String defaultValue, String selectableType);
}
```

**示例**：

```java
public FormatConverterNode() {
    super("FormatConverterNode", "TXT→EPUB", "🔄",
          "将 TXT 文本转换为标准 EPUB 电子书格式",
          List.of(
              ConfigFieldDef.textarea("customPattern", "自定义正则", "可选：自定义章节匹配正则"),
              ConfigFieldDef.number("maxChapters", "最大章节数", "500")
          ),
          List.of());
}
```

**配置值的读取**：编排器在执行节点前调用 `injectNodeConfig()`，将执行图中该节点的 `config` 字段注入到 `ctx.setPipelineData(key, value)`。节点在 `execute()` 中通过 `ctx.getPipelineData("customPattern", String.class)` 读取。

---

## 6. TaskContext 数据上下文

`TaskContext` 是节点间传递数据的纯接口，不包含任何 JPA 实体类型。

```java
public interface TaskContext {

    // ── 系统元数据 ──
    UUID getTaskId();
    UUID getAssetId();

    // ── 草稿访问 ──
    AssetDraft getAssetDraft();
    void setAssetDraft(AssetDraft draft);

    MediaDetailDraft getDetailDraft();
    void setDetailDraft(MediaDetailDraft draft);

    // ── 临时数据总线（仅放入库的计算废料）──
    <T> T getPipelineData(String key, Class<T> type);
    void setPipelineData(String key, Object value);
    <T> List<T> getPipelineList(String key, Class<T> elementType);
    default boolean hasPipelineData(String key) { ... }

    // ── 日志收集 ──
    void addLog(String level, String message);   // level: "ok" | "warn" | "err" | "info"
    List<String> drainLogs();

    // ── 错误收集 ──
    void addError(String message);
    List<String> getErrors();
}
```

### 日志级别

| level | 前缀 | 用途 |
|-------|------|------|
| `"ok"` | `[OK]` | 操作成功 |
| `"warn"` | `[WARN]` | 警告（如搜索无结果） |
| `"err"` | `[ERR]` | 错误 |
| 其他 | 无 | 普通信息 |

### 数据总线使用

```java
// 写入
ctx.setPipelineData(PipelineKeys.CONVERTED_EPUB, epubBytes);
ctx.setPipelineData("cookie", "my_cookie_value");

// 读取
byte[] epubBytes = ctx.getPipelineData(PipelineKeys.CONVERTED_EPUB, byte[].class);
String cookie = ctx.getPipelineData("cookie", String.class);

// 读取列表
List<ChapterInfo> chapters = ctx.getPipelineList("chapters", ChapterInfo.class);

// 判断是否存在
if (ctx.hasPipelineData(PipelineKeys.SELECTED_RESULT)) { ... }
```

---

## 7. PipelineTaskContext 与 VfsFile

`PipelineTaskContext` 是 `TaskContext` 的唯一实现，扩展了以下功能：

### PipelineTaskContext 额外字段和方法

```java
public class PipelineTaskContext implements TaskContext {

    // ── 目标文件（流水线一等公民）──
    @Getter @Setter private VfsFile targetFile;

    // ── 便捷方法 ──
    public static VfsFile getTarget(TaskContext ctx);      // 安全获取 targetFile
    public static String getLocalPath(TaskContext ctx);    // 安全获取本地路径
    public static String getFileName(TaskContext ctx);     // 安全获取文件名
}
```

### VfsFile

```java
@Data
@Builder
public class VfsFile {
    private UUID storageNodeId;     // 存储节点 ID
    private String providerType;    // 存储提供者类型，如 "LOCAL"
    private String remotePath;      // 存储介质路径
    private String localPath;       // 节点处理用的本地路径
    private String fileName;        // 文件名
    private String mimeType;        // MIME 类型，如 "text/plain"
    private MediaFormat format;     // 格式枚举，如 TXT, EPUB
    private Long size;              // 文件大小
    private boolean isDirectory;
    private Long creationTime;
    private Long lastModifiedTime;
}
```

### ⚠️ 构建注意事项

1. **`providerType` 必须填充**：`TikaMediaFormatSniffer` 中 `"LOCAL".equals(file.getProviderType())` 判断分支，如果为 null 则走回退逻辑
2. **`localPath` 必须填充**：节点通过 `PipelineTaskContext.getLocalPath(ctx)` 读取文件，null 时回退到 `fileName`
3. **`storageNodeId` 必须填充**：归档节点需要用此字段写入 `AssetFile`
4. **`format` 推荐通过检测获取**：
   - `TikaMediaFormatSniffer.probeMimeType(file, adapter)` → MIME → `MediaFormat.fromMimeType(mime)`
   - 或 `MediaFormat.fromExtension(ext)` 传入扩展名（支持 `"txt"`、`".txt"` 或完整路径）
5. **重试时优先查表**：从 `AssetFile` 表恢复格式信息，如果不存在再用 sniffer 重新检测

---

## 8. AssetDraft 资产草稿

`AssetDraft` 是纯内存 POJO，无任何 JPA 依赖。节点在 `execute()` 中修改此对象，编排器在节点执行后自动持久化。

### 字段分类

```java
public class AssetDraft {

    // ── 基础字段（直接映射到 Asset 实体）──
    private String title;
    private String summary;
    private String coverUrl;
    private String tagline;           // 一句话标语
    private Integer publishYear;
    private String mediaType;

    // ── 影子字段：写入意图（sync 后清空）──
    private Set<String> pendingTagNames;
    private Set<String> pendingCategoryNames;
    private Map<String, List<String>> pendingCreators;   // Key=角色(如"作者"), Value=名字列表
    private List<ChapterInfo> pendingTracks;              // 章节列表
    private List<Map<String, Object>> pendingReviews;     // 评论
    private List<Map<String, Object>> pendingRatings;     // 评分
    private List<Map<String, String>> pendingExternalIds; // 外部 ID
    private List<Map<String, Object>> pendingCharacters;  // 角色

    // ── 快照字段：已持久化数据，供下游只读 ──
    private Set<String> currentTags;
    private Set<String> currentCategories;
    private Map<String, List<String>> currentCreators;
    private List<ChapterInfo> currentTracks;
    private List<Map<String, Object>> currentReviews;
    private List<Map<String, Object>> currentRatings;
    private List<Map<String, Object>> currentCharacters;

    // ── 字段锁（从实体同步，节点据此判断是否允许覆盖）──
    private Set<String> lockedFields;

    // ── 数据来源标记 ──
    private DataSource dataSource;    // PIPELINE | MANUAL
}
```

### 影子字段操作方法

```java
draft.addTag("言情");                    // 添加标签
draft.addCategory("原创");               // 添加分类
draft.addCreator("作者", "冷千山");      // 添加创作者
draft.addTrack("第一章", 1);             // 添加章节（lineNumber=行号）
draft.addReview(nickname, avatar, rating, content, "jjwxc");   // 添加评论
draft.addRating("jjwxc", 9.6, 10.0, 5000L);                    // 添加评分
draft.addExternalId("jjwxc", "899143", "https://...");          // 添加外部 ID
draft.addCharacter("桑稚", "PROTAGONIST", "jjwxc");             // 添加角色
draft.addCharacter("段嘉许", "SUPPORTING", "jjwxc", avatarUrl, desc); // 完整版
```

### 字段锁

```java
draft.isFieldLocked("title");   // 检查字段是否被锁定
```

当用户手动编辑了某个字段并锁定时，`lockedFields` 会包含该字段名。刮削节点写入前应检查锁状态：

```java
if (!draft.isFieldLocked("title")) {
    draft.setTitle(scrapedTitle);
}
```

### 数据来源

```java
draft.getDataSource()   // PIPELINE（自动刮削）| MANUAL（手动搜索/编辑）
draft.isManualOverride()  // dataSource == MANUAL
```

编排器判断 `isManualOverride()` 为 true 时跳过所有刮削节点。

---

## 9. BookDetailDraft 图书详情草稿

`BookDetailDraft` 是 `MediaDetailDraft` 接口的当前唯一实现，对应 `BookDetail` 实体。

```java
public class BookDetailDraft implements MediaDetailDraft {
    private String subtitle;
    private String publisher;
    private String publishedDate;       // ISO 日期字符串，如 "2026-05"
    private String language;
    private Integer pages;
    private Long wordCount;
    private Integer chapterCount;
    private String seriesName;
    private BigDecimal seriesNumber;
    private Integer totalBooks;
    private String completionStatus;    // "ongoing" / "completed"
    private BigDecimal rating;          // Decimal(3,1)
    private Map<String, Object> extraData;  // 源站特色字段，写入 BookDetail.extraData (JSONB)
}
```

### 使用

```java
// 刮削节点中创建并填充
if (context.getDetailDraft() == null) {
    context.setDetailDraft(new BookDetailDraft());
}
if (context.getDetailDraft() instanceof BookDetailDraft bd) {
    bd.setCompletionStatus("completed");
    bd.setWordCount(185107L);
    bd.setRating(BigDecimal.valueOf(9.8));
    bd.setPublisher("晋江文学城");
    bd.setLanguage("zh-CN");
}
```

> **扩展性**：未来新增 `ComicDetailDraft`、`VideoDetailDraft` 时，只需实现 `MediaDetailDraft` 接口，`MediaDetailDraftMapper` 中加 `instanceof` 分支即可。

---

## 10. EntityDataOperator 标识接口

```java
/**
 * 实体数据操作标记接口。
 * 实现了此接口的 PipelineNode，其 execute() 执行完毕后，
 * 底层 PipelineOrchestrator 会自动将 AssetDraft 的修改合并
 * 并持久化到真实的数据库实体中。
 *
 * 此接口没有任何方法，仅作为类型标记（Marker Interface）使用。
 */
public interface EntityDataOperator {}
```

### 作用

编排器在每个节点 `execute()` 执行后检查：

```java
if (node instanceof EntityDataOperator && context.getAssetDraft() != null) {
    commitDraft(context);   // 自动持久化
}
```

- **实现了 `EntityDataOperator`**：编排器在节点执行后自动调用 `commitDraft()`，将 `AssetDraft` 合并到 `Asset` 实体并保存
- **不实现**：编排器不做持久化，节点产出仅留在内存中

### 哪些节点应该实现？

| 场景 | 是否实现 |
|------|---------|
| 刮削节点（修改了 AssetDraft） | ✅ 实现 |
| 章节解析节点（修改了 AssetDraft） | ✅ 实现 |
| 归档节点（写入文件记录） | ✅ 实现 |
| 格式转换节点（只产出文件，不改草稿） | ❌ 不实现 |
| 等待节点 | ❌ 不实现 |

---

## 11. ArbitrationRequiredException 仲裁异常

```java
public class ArbitrationRequiredException extends Exception {
    private final String nodeName;
    private final Object arbitrationPayload;

    public ArbitrationRequiredException(String nodeName, String message, Object arbitrationPayload) {
        super(message);
        this.nodeName = nodeName;
        this.arbitrationPayload = payload;
    }
}
```

### 使用场景

刮削节点搜索到多个结果时，抛出此异常。编排器捕获后：
1. 暂停该任务的后续节点执行
2. 将 `arbitrationPayload` 缓存到 `Task.arbitrationData`
3. 任务状态变为 `PENDING_ARBITRATION`

### 示例

```java
if (candidates.size() > 1) {
    throw new ArbitrationRequiredException(
        getNodeName(),
        "Found " + candidates.size() + " candidates for: " + title,
        Map.of(
            "aiSuggestion", Map.of("title", title, "author", author),
            "candidates", candidates
        )
    );
}
```

`arbitrationPayload` 会序列化为 JSON 存入数据库，前端用于渲染仲裁界面。

---

## 12. PipelineKeys 数据键

```java
public final class PipelineKeys {
    public static final String TARGET_PATH      = "targetPath";       // 输出路径配置
    public static final String EXTRACTED_TEXT    = "extractedText";    // 提取的文本
    public static final String CONVERTED_EPUB    = "convertedEpubBytes"; // 转换后的 EPUB 字节
    public static final String SELECTED_RESULT   = "selectedResult";  // 选中的刮削结果
    public static final String ROUTER_CONDITION  = "routerCondition"; // 路由条件
    public static final String ROUTER_BRANCH     = "routerBranch";    // 路由分支
}
```

| 键 | 写入节点 | 读取节点 | 类型 |
|----|---------|---------|------|
| `TARGET_PATH` | 执行图配置 | ArchiveNode | `Map{path, storage_node_id}` |
| `EXTRACTED_TEXT` | TxtExtractorNode | 下游节点 | `String` |
| `CONVERTED_EPUB` | FormatConverterNode | ArchiveNode | `byte[]` |
| `SELECTED_RESULT` | 刮削节点（单结果时） | 编排器判断 | `ScrapeCandidate` |
| `ROUTER_CONDITION` | 执行图配置 | RouterNode | `String` |
| `ROUTER_BRANCH` | RouterNode | 编排器 | `String` |

> 如需新增键，在 `PipelineKeys` 中添加常量即可。

---

## 13. 编排器执行流程

编排器 `PipelineOrchestrator` 按拓扑排序执行节点，关键逻辑如下：

### 非刮削节点

```
对每个节点:
  1. injectNodeConfig() → 将执行图中该节点的 config 注入 ctx
  2. canExecute(ctx)?
     ├─ false → SKIPPED，日志 "Precondition not met"
     └─ true  → 继续
  3. execute(ctx)
     ├─ 成功 → instanceof EntityDataOperator? → commitDraft() → SUCCESS
     └─ 异常 → FAILED，break（后续节点不再执行）
```

### 刮削节点（类名含 "Scraper"）

```
对每个刮削节点:
  1. 已有 SINGLE_RESULT? → SKIPPED（"Already matched by previous scraper"）
  2. AssetDraft.isManualOverride()? → SKIPPED（"Manual override"）
  3. canExecute(ctx)? → false 则 SKIPPED
  4. execute(ctx)
     ├─ 成功:
     │   ├─ SELECTED_RESULT 存在 → hitSingleResult=true, scrapeStatus=SINGLE_RESULT
     │   └─ SELECTED_RESULT 不存在 → scrapeStatus=NO_DATA
     │   → commitDraft() → SUCCESS
     ├─ ArbitrationRequiredException → scrapeStatus=MULTI_RESULT, hasPendingArbitration=true
     │   → 缓存仲裁数据 → PENDING_ARBITRATION（不 break，继续检查其他刮削节点）
     └─ 其他异常 → FAILED，break

如果 hasPendingArbitration && !hitSingleResult:
  → 暂停，后续所有节点不执行
```

### commitDraft 做了什么

```java
private void commitDraft(PipelineTaskContext context) {
    txTemplate.executeWithoutResult(status -> {
        // 1. AssetDraft → Asset 实体（通过 AssetDraftMapper.mergeDraftToEntity）
        // 2. MediaDetailDraft → MediaDetail 实体（通过 MediaDetailDraftMapper.mergeDraftToEntity）
        // 3. AssetDraft 的 pending* 字段 → 关联表（通过 AssetSyncService → AssetDataSynchronizer 链）
        // 4. 保存 Asset
        // 5. 从最新实体重建 Draft 快照（createDraftFromEntity），供下游节点读取
    });
}
```

---

## 14. 完整示例：处理节点

以 `FormatConverterNode` 为例（TXT → EPUB 转换）：

```java
@Slf4j
@Extension
@NodeDef(name = "FormatConverterNode", label = "TXT→EPUB", icon = "🔄",
        type = NodeType.PROCESSING)
public class FormatConverterNode extends BaseProcessingNode {

    public FormatConverterNode() {
        super("FormatConverterNode", "TXT→EPUB", "🔄",
              "将 TXT 文本转换为标准 EPUB 电子书格式，含章节目录",
              List.of(),    // 无配置字段
              List.of());   // 无 UI 摘要 key
    }

    @Override
    public boolean canExecute(TaskContext context) {
        VfsFile target = PipelineTaskContext.getTarget(context);
        return target != null && target.getFormat() == MediaFormat.TXT;
    }

    @Override
    public void execute(TaskContext context) throws IOException {
        // 1. 读取标题
        String assetTitle = context.getAssetDraft() != null
                ? context.getAssetDraft().getTitle() : null;
        String title = assetTitle != null ? assetTitle : "Unknown Title";

        // 2. 读取作者（从 currentCreators 快照，已被上游 commitDraft 同步）
        List<String> authors = context.getAssetDraft()
                .getCurrentCreators().getOrDefault("作者", List.of());
        String author = !authors.isEmpty() ? String.join(", ", authors) : "Unknown Author";

        // 3. 读取源文件
        String path = PipelineTaskContext.getLocalPath(context);
        if (path == null) path = PipelineTaskContext.getFileName(context);
        String txtContent = FileUtil.readString(Path.of(path));

        // 4. 读取章节列表（上游 ChapterParserNode 写入 draft 的 currentTracks）
        List<ChapterInfo> chapters = context.getAssetDraft().getCurrentTracks();
        if (chapters == null) chapters = List.of();

        // 5. 执行转换
        byte[] epubBytes = createEpub(title, author, txtContent, chapters);

        // 6. 写入数据总线，供 ArchiveNode 消费
        context.setPipelineData(PipelineKeys.CONVERTED_EPUB, epubBytes);

        // 7. 记录日志
        context.addLog("ok", "读取源文本: " + txtContent.length() + " 字符");
        context.addLog("ok", "切分章节: " + chapters.size() + " 章");
        context.addLog("ok", "生成 EPUB: " + epubBytes.length + " 字节");
    }

    private byte[] createEpub(String title, String author,
                               String content, List<ChapterInfo> chapters) throws IOException {
        // ... 实际转换逻辑
    }
}
```

### 关键点

1. **`canExecute()`** 检查 `target.getFormat() == MediaFormat.TXT`，非 TXT 文件自动跳过
2. **`PipelineTaskContext.getTarget()`** 获取待处理的 VfsFile
3. **`FileUtil.readString()`** 自动尝试 UTF-8 → GBK → GB2312 编码
4. **`context.getAssetDraft().getCurrentTracks()`** 读取上游章节解析节点的产出
5. **`PipelineKeys.CONVERTED_EPUB`** 将 EPUB 字节写入数据总线，ArchiveNode 会读取

---

## 15. 完整示例：刮削节点

以 `JjwxcScraperNode` 为例：

```java
@Slf4j
@Extension
@NodeDef(name = "JjwxcScraperNode", label = "晋江刮削", icon = "📖",
        type = NodeType.PROCESSING,
        description = "从晋江文学城自动补全小说元数据")
public class JjwxcScraperNode extends BaseProcessingNode implements EntityDataOperator {

    public JjwxcScraperNode() {
        super("JjwxcScraperNode", "晋江刮削", "📖",
              "从晋江文学城自动补全小说元数据",
              List.of(
                  ConfigFieldDef.text("cookie", "Cookie", "可选：登录后的 Cookie"),
                  ConfigFieldDef.text("novelId", "作品ID", "可选：直接指定晋江作品ID")
              ),
              List.of());
    }

    @Override
    public boolean canExecute(TaskContext context) {
        AssetDraft draft = context.getAssetDraft();
        return draft != null && draft.getTitle() != null && !draft.getTitle().isBlank();
    }

    @Override
    public void execute(TaskContext context) throws Exception {
        AssetDraft draft = context.getAssetDraft();
        String cookie = context.getPipelineData("cookie", String.class);
        String novelId = context.getPipelineData("novelId", String.class);

        // 直接指定 novelId → 跳过搜索
        if (novelId != null && !novelId.isBlank()) {
            DetailResult result = detailClient.fetchDetail(seed);
            applyResult(context, result);
            return;
        }

        // 搜索
        String title = cleanQuery(draft.getTitle());
        String author = draft.getCurrentCreators()
                .getOrDefault("作者", List.of()).stream().findFirst().orElse(null);
        List<ScrapeCandidate> candidates = searchClient.search(title, author);

        if (candidates.isEmpty()) {
            context.addLog("warn", "晋江搜索: '" + title + "' → 无结果");
            return;
        }

        if (candidates.size() == 1) {
            // 单结果：自动确认
            DetailResult result = detailClient.fetchDetail(candidates.get(0));
            context.setPipelineData(PipelineKeys.SELECTED_RESULT, result.getCandidate());
            applyResult(context, result);
            return;
        }

        // 多结果：抛出仲裁异常
        throw new ArbitrationRequiredException(getNodeName(),
            "Found " + candidates.size() + " candidates for: " + title,
            Map.of("aiSuggestion", Map.of("title", title, "author", author),
                   "candidates", candidates));
    }

    private void applyResult(TaskContext context, DetailResult result) {
        AssetDraft draft = context.getAssetDraft();

        // 基础字段
        if (candidate.title() != null && (draft.getTitle() == null || draft.getTitle().isBlank())) {
            draft.setTitle(candidate.title());
        }
        if (candidate.summary() != null) { draft.setSummary(candidate.summary()); }
        if (candidate.coverUrl() != null) { draft.setCoverUrl(candidate.coverUrl()); }

        // 影子字段（通过 add 方法）
        draft.addCreator("作者", authorName);
        for (String tag : tags) { draft.addTag(tag); }
        for (String cat : categories) { draft.addCategory(cat); }
        draft.addExternalId("jjwxc", externalId, url);
        draft.addRating("jjwxc", rating, 10.0, count);

        // BookDetailDraft
        if (context.getDetailDraft() == null) {
            context.setDetailDraft(new BookDetailDraft());
        }
        if (context.getDetailDraft() instanceof BookDetailDraft bd) {
            bd.setCompletionStatus("completed");
            bd.setWordCount(185107L);
            bd.setPublisher("晋江文学城");
        }
    }
}
```

### 刮削节点关键点

1. **实现 `EntityDataOperator`**：让编排器在 `execute()` 后自动 `commitDraft()`
2. **`canExecute()` 检查标题**：没有标题就无法搜索
3. **三种结果处理**：空结果 → 日志 warn 返回；单结果 → `setPipelineData(SELECTED_RESULT)` + `applyResult()`；多结果 → 抛 `ArbitrationRequiredException`
4. **`SELECTED_RESULT`**：编排器检查此键判断是否命中单结果
5. **影子字段用 `add*()` 方法**：不要直接 `set` pending 列表，用 `addTag()`、`addCreator()` 等方法追加

---

## 16. 完整示例：输出节点

以 `ArchiveNode` 为例：

```java
@Slf4j
@NodeDef(name = "ArchiveNode", label = "归档写入", icon = "📦",
        type = NodeType.OUTPUT,
        description = "将处理完成的文件写入目标媒体库目录并入库")
public class ArchiveNode extends BaseOutputNode implements EntityDataOperator {

    private final AssetFileRepository mediaFileRepository;
    private final StorageAdapterRegistry adapterRegistry;

    public ArchiveNode(AssetFileRepository mediaFileRepository,
                       StorageAdapterRegistry adapterRegistry) {
        super("ArchiveNode", "归档写入", "📦",
              "将处理完成的文件写入目标媒体库目录并入库",
              List.of(), List.of());
        this.mediaFileRepository = mediaFileRepository;
        this.adapterRegistry = adapterRegistry;
    }

    @Override
    public boolean canExecute(TaskContext context) {
        AssetDraft draft = context.getAssetDraft();
        return draft != null && draft.getTitle() != null && !draft.getTitle().isBlank();
    }

    @Override
    public void execute(TaskContext context) throws IOException {
        UUID assetId = context.getAssetId();
        VfsFile target = context instanceof PipelineTaskContext ptc
                ? ptc.getTargetFile() : null;

        // 1. 写入 EPUB 文件（从数据总线读取 FormatConverterNode 的产出）
        byte[] epubBytes = context.getPipelineData(PipelineKeys.CONVERTED_EPUB, byte[].class);
        if (epubBytes != null) {
            writeEpubFile(context, target, epubBytes);
        }

        // 2. 记录原始文件到 AssetFile 表
        if (target != null) {
            AssetFile originalFile = AssetFile.builder()
                    .assetId(assetId)
                    .storageNodeId(target.getStorageNodeId())
                    .mediaFormat(target.getFormat() != null
                            ? target.getFormat().getExtension() : "UNKNOWN")
                    .remotePath(target.getRemotePath())
                    .fileName(target.getFileName())
                    .mimeType(target.getMimeType() != null
                            ? target.getMimeType() : "application/octet-stream")
                    .mediaCategory("BOOK")
                    .build();
            mediaFileRepository.save(originalFile);
        }

        // 3. 远端文件清理
        if (target != null && target.getProviderType() != null) {
            adapterRegistry.getAdapter(target.getProviderType())
                    .cleanupAfterProcessing(target);
        }
    }
}
```

### 输出节点关键点

1. **可以依赖 Spring 注入**：内置输出节点通过构造函数注入 Repository
2. **`AssetDraft` 的持久化由 `commitDraft()` 完成**：因为实现了 `EntityDataOperator`，编排器会自动调用
3. **文件记录需要手动保存**：`AssetFile` 的保存不在 `commitDraft()` 中，需要节点自己调用 `Repository`

---

## 17. 完整示例：流程控制节点

以 `WaitNode` 为例：

```java
@Slf4j
@Extension
@NodeDef(name = "WaitNode", label = "延时等待", icon = "⏳",
        type = NodeType.FLOW_CONTROL)
public class WaitNode extends BaseFlowControlNode {

    public WaitNode() {
        super("WaitNode", "延时等待", "⏱",
              "暂停指定毫秒数后继续执行",
              List.of(ConfigFieldDef.number("delayMs", "等待(ms)", "1000")),
              List.of("delayMs"));  // UI 摘要显示 delayMs 的值
    }

    @Override
    public boolean canExecute(TaskContext context) {
        return true;  // 总是可以执行
    }

    @Override
    public void execute(TaskContext context) throws InterruptedException {
        Object delayObj = context.getPipelineData("delayMs", Object.class);
        long delayMs = 1000;
        if (delayObj instanceof Number n) delayMs = n.longValue();
        else if (delayObj instanceof String s) {
            try { delayMs = Long.parseLong(s); } catch (NumberFormatException ignored) {}
        }
        Thread.sleep(delayMs);
        context.addLog("ok", "等待 " + delayMs + "ms");
    }
}
```

### 注意

- 配置值从 `ctx.getPipelineData()` 读取，类型可能是 `Number` 或 `String`（取决于 JSON 反序列化）
- `getUiSummaryKeys()` 返回 `["delayMs"]`，前端节点卡片上会显示该配置值

---

## 18. ScraperSearchProvider 搜索扩展

刮削节点如果需要支持前端"手动搜索"功能，需额外实现 `ScraperSearchProvider`：

```java
public interface ScraperSearchProvider extends ExtensionPoint {
    String getSource();                           // 如 "jjwxc"
    default String getLabel() { return getSource(); }  // 如 "晋江文学城"
    Set<String> getSupportedMediaTypes();         // 如 Set.of("Book")
    List<SearchFieldDef> getSearchFields();       // 搜索表单字段定义
    List<ScraperSearchResult> search(ScraperSearchRequest request); // 执行搜索
}
```

### SearchFieldDef

```java
public class SearchFieldDef {
    private String key;                    // 字段键名
    private String label;                  // 显示名
    private FieldType type;                // TEXT | NUMBER | SELECT | DATE
    private boolean required;             // 是否必填
    private String placeholder;            // 占位文本
    private List<SelectOption> options;    // 下拉选项（仅 SELECT 类型）
}
```

### ScraperSearchRequest

```java
public class ScraperSearchRequest {
    private String query;       // 自由文本
    private String title;       // 精确标题
    private String author;      // 作者
    private Integer year;       // 出版年
}
```

### ScraperSearchResult

```java
public class ScraperSearchResult {
    private String source;              // 来源标识，如 "jjwxc"
    private String externalId;          // 外部 ID
    private String externalUrl;         // 外部 URL
    private AssetDraft assetDraft;      // 核心资产数据
    private MediaDetailDraft detailDraft; // 类型详情（BookDetailDraft 等）
    private Map<String, String> extraData; // 额外数据
}
```

### 完整实现示例

```java
@Extension
public class JjwxcSearchProvider implements ScraperSearchProvider {

    @Override
    public String getSource() { return "jjwxc"; }

    @Override
    public String getLabel() { return "晋江文学城"; }

    @Override
    public Set<String> getSupportedMediaTypes() { return Set.of("Book"); }

    @Override
    public List<SearchFieldDef> getSearchFields() {
        return List.of(
            new SearchFieldDef("title", "作品名称", SearchFieldDef.FieldType.TEXT,
                               true, "输入小说名称"),
            new SearchFieldDef("author", "作者", SearchFieldDef.FieldType.TEXT,
                               false, "输入作者名（可选）")
        );
    }

    @Override
    public List<ScraperSearchResult> search(ScraperSearchRequest request) {
        String title = request.getTitle() != null ? request.getTitle() : request.getQuery();
        String author = request.getAuthor();
        if (title == null || title.isBlank()) return List.of();

        // 搜索 → 获取详情 → 构建 ScraperSearchResult
        List<ScrapeCandidate> candidates = searchClient.search(title, author);
        List<ScraperSearchResult> results = new ArrayList<>();

        for (ScrapeCandidate c : candidates) {
            AssetDraft draft = new AssetDraft();
            draft.setTitle(c.title());
            if (c.authors() != null) {
                for (String a : c.authors()) { draft.addCreator("作者", a); }
            }

            BookDetailDraft detail = new BookDetailDraft();
            // ... 填充详情

            results.add(new ScraperSearchResult(
                "jjwxc", c.externalId(),
                "https://www.jjwxc.net/onebook.php?novelid=" + c.externalId(),
                draft, detail, c.extraData()
            ));
        }
        return results;
    }
}
```

---

## 19. StorageAdapter 存储适配器

```java
public interface StorageAdapter {
    String supports();                     // 如 "LOCAL"
    List<VfsFile> listFiles(StorageNode node, String targetPath);
    Path downloadToSandbox(StorageNode node, VfsFile file, String taskId);
    void uploadFromSandbox(StorageNode node, Path localSandboxFile, String targetRemotePath);
    default void delete(StorageNode node, String remotePath) { ... }
    default void rename(StorageNode node, String oldPath, String newName) { ... }
    default void cleanupAfterProcessing(VfsFile file) { ... }
}
```

| 方法 | 说明 |
|------|------|
| `supports()` | 返回支持的 providerType 标识 |
| `listFiles()` | 列出目录下所有文件 |
| `downloadToSandbox()` | 拉取远端文件到本地，本地文件零拷贝直接返回路径 |
| `uploadFromSandbox()` | 将本地文件推回远端 |
| `delete()` | 删除远端文件 |
| `rename()` | 重命名远端文件 |
| `cleanupAfterProcessing()` | 处理完成后清理，本地文件不做事，远端文件推回 + 删除临时副本 |

### 获取适配器

```java
StorageAdapter adapter = storageAdapterRegistry.getAdapter("LOCAL");
```

---

## 20. DataWriterNode 数据写入标识

```java
/**
 * Marker interface for pipeline nodes that write/convert data to the system.
 * Used by the resume logic to determine whether the pipeline needs to re-run
 * after a manual scrape operation.
 */
public interface DataWriterNode {}
```

这是一个标识接口，用于编排器的 `resume()` 逻辑：判断下游是否有需要重新执行的写入节点。如果用户手动选择刮削结果后，下游有 `DataWriterNode`，则需要重跑流水线；否则可以直接应用数据。

---

## 21. 持久化机制：Draft → Entity

节点修改 `AssetDraft` 后，持久化由编排器自动完成（前提是节点实现了 `EntityDataOperator`）：

```
节点 execute() 修改 AssetDraft
    ↓
编排器检测 instanceof EntityDataOperator
    ↓
commitDraft(context)
    ↓ 事务内执行：
    ├─ AssetDraftMapper.mergeDraftToEntity(draft, managedAsset)
    │   → title/summary/coverUrl/tagline/publishYear/mediaType 写入 Asset
    ├─ MediaDetailDraftMapper.mergeDraftToEntity(detailDraft, managedDetail)
    │   → subtitle/publisher/language/wordCount/rating/... 写入 BookDetail
    ├─ AssetSyncService.syncPendingData(draft, managedAsset)
    │   → 遍历所有 AssetDataSynchronizer 实现：
    │       TagSynchronizer    → pendingTagNames → asset_tags
    │       CategorySynchronizer → pendingCategoryNames → asset_categories
    │       CreatorSynchronizer  → pendingCreators → asset_creators
    │       TrackSynchronizer    → pendingTracks → media_tracks
    │       ReviewSynchronizer   → pendingReviews → media_reviews
    │       RatingSynchronizer   → pendingRatings → media_ratings
    │       CharacterSynchronizer → pendingCharacters → asset_characters
    │       ExternalIdSynchronizer → pendingExternalIds → asset_external_ids
    ├─ assetRepository.save(managedAsset)
    └─ 重建 Draft 快照（createDraftFromEntity）→ 供下游节点读取
```

### 节点开发者需要做什么

1. 在 `execute()` 中修改 `AssetDraft` 的字段
2. 实现 `EntityDataOperator` 接口
3. **不需要**自己操作 Repository 或调用 Mapper/SyncService

---

## 22. 插件项目结构与打包

### 目录结构

```
plugins/
├── pom.xml                           # 父 POM
├── jjwxc-scraper/
│   ├── pom.xml                       # 插件 POM
│   ├── plugin.properties             # 插件描述
│   └── src/main/java/
│       └── com/unifiedmedia/cms/pipeline/nodes/scraper/jjwxc/
│           ├── JjwxcScraperNode.java        # @Extension 标注
│           ├── JjwxcSearchProvider.java      # @Extension 标注
│           ├── client/
│           │   ├── JjwxcHttpClient.java
│           │   ├── JjwxcSearchClient.java
│           │   └── JjwxcDetailClient.java
│           └── parser/
│               └── MergedDetail.java
```

### plugin.properties

```properties
plugin.id=jjwxc-scraper
plugin.version=1.0.0
plugin.class=
plugin.provider=UnifiedMedia
plugin.description=Jinjiang Literature City metadata scraper plugin
```

> **注意**：`plugin.class` 通常为空。PF4J 通过 `@Extension` 注解自动发现节点和搜索提供者，不需要显式声明入口类。

### pom.xml 关键配置

```xml
<project>
    <parent>
        <groupId>com.unifiedmedia.cms</groupId>
        <artifactId>plugins</artifactId>
        <version>1.0.0</version>
    </parent>
    <artifactId>jjwxc-scraper</artifactId>
    <packaging>jar</packaging>
</project>
```

父 POM 已配置：
- `pipeline-core` 依赖（scope=provided）
- `pf4j` 依赖（scope=provided）
- `lombok` + `slf4j-api`（scope=provided）
- `maven-shade-plugin`（打包时包含第三方依赖）
- `maven-antrun-plugin`（打包后复制到 `plugins-dist/`）

### 打包与部署

```bash
# 编译所有插件
cd plugins && mvn clean package -DskipTests

# 编译单个插件
cd plugins/jjwxc-scraper && mvn clean package -DskipTests

# 产出 jar 在 plugins-dist/ 目录
ls ../plugins-dist/
# jjwxc-scraper-1.0.0.jar

# 复制到后端 plugins 目录
cp ../plugins-dist/jjwxc-scraper-1.0.0.jar ../../backend/plugins/

# 重启后端
```

### PF4J 加载流程

1. 后端启动 → `Pf4jPluginManager.loadAllPlugins()`
2. 扫描 `backend/plugins/` 目录下的 jar
3. 读取 `plugin.properties`
4. `loadPlugins()` → `startPlugins()` → `registerExtensions()`
5. `getExtensions(PipelineNode.class)` → 反射实例化所有 `@Extension` 节点
6. 注册到 `NodeRegistry`
7. 同理注册 `ScraperSearchProvider`

---

## 23. 内置节点 vs 插件节点

| 特性 | 内置节点 | 插件节点 |
|------|---------|---------|
| 位置 | `backend/src/main/java/.../pipeline/nodes/` | `plugins/<name>/src/main/java/` |
| Spring 注入 | ✅ 构造函数自动注入 | ❌ 无参构造，PF4J 实例化 |
| 数据库操作 | 可直接注入 Repository | 通过 `EntityDataOperator` + `commitDraft()` |
| 注册方式 | `NodeRegistry.registerBuiltIn()` | PF4J `@Extension` 自动发现 |
| 生命周期 | 随后端启动，不可卸载 | 动态加载/卸载 |
| 可被覆写 | ❌ 插件不能覆写内置节点 | ✅ |
| 适用场景 | 核心功能（归档、格式检测等） | 第三方平台刮削、可选处理 |

### 内置节点的 Spring 注入

内置节点通过 Spring `@Component` 注册，可以在构造函数中注入任何 Spring Bean：

```java
@Component  // Spring 自动注册
public class ArchiveNode extends BaseOutputNode {
    private final AssetFileRepository repo;       // Spring Bean
    private final StorageAdapterRegistry registry; // Spring Bean

    public ArchiveNode(AssetFileRepository repo, StorageAdapterRegistry registry) {
        super(...);
        this.repo = repo;
        this.registry = registry;
    }
}
```

### 插件节点的限制

- **无参构造**：PF4J 通过反射调用无参构造函数，不能注入 Spring Bean
- **数据库操作**：通过 `EntityDataOperator` + `commitDraft()` 完成，不需要直接操作 Repository
- **文件读写**：通过 `StorageAdapter` 和 `FileUtil` 工具类

---

## 24. 调试与日志

### 节点日志

```java
context.addLog("ok", "处理成功: " + fileName);
context.addLog("warn", "未找到匹配结果");
context.addLog("err", "网络请求失败: " + e.getMessage());
```

日志在节点执行完毕后由编排器统一收集，存入 `NodeExecutionResult.logs()`，前端可在任务详情页查看。

### SLF4J 日志

```java
@Slf4j
public class MyNode extends BaseProcessingNode {
    @Override
    public void execute(TaskContext ctx) {
        log.info("[MyNode] Processing file: {}", fileName);   // 后端控制台
        ctx.addLog("ok", "处理完成");                           // 前端 UI
    }
}
```

- `log.info/warn/error` → 后端控制台，运维排查用
- `ctx.addLog()` → 前端 UI，用户可见

---

## 25. 常见问题与最佳实践

### Q1: canExecute() 和 execute() 里都要做 null 检查吗？

**是的**。`canExecute()` 返回 false 时节点被跳过，但如果上游数据异常，`canExecute()` 应该返回 false 而不是在 `execute()` 里抛 NPE。

```java
@Override
public boolean canExecute(TaskContext ctx) {
    VfsFile target = PipelineTaskContext.getTarget(ctx);
    return target != null && target.getFormat() == MediaFormat.TXT;
}
```

### Q2: 刮削节点什么时候抛 ArbitrationRequiredException？

搜索结果 > 1 个时抛出。编排器捕获后暂停后续节点执行，等待用户在 UI 中选择候选结果。

### Q3: 插件节点如何获取 Spring Bean？

插件节点无法通过构造函数注入 Spring Bean。解决方案：
- **数据库操作**：实现 `EntityDataOperator`，修改 `AssetDraft`，编排器自动 `commitDraft()`
- **文件读写**：使用 `FileUtil` 和 `PipelineTaskContext.getLocalPath()`
- **HTTP 客户端**：在节点内部自行创建（如 `new JjwxcHttpClient(cookie)`）

### Q4: 节点配置值怎么读取？

编排器在执行节点前调用 `injectNodeConfig()`，将执行图中的 `config` 注入到 `ctx.setPipelineData(key, value)`。节点在 `execute()` 中通过 `ctx.getPipelineData("cookie", String.class)` 读取。

### Q5: VfsFile 构建时 format/mimeType 怎么填？

- **推荐**：用 `TikaMediaFormatSniffer.probeMimeType(file, adapter)` 检测 MIME → `MediaFormat.fromMimeType(mime)`
- **扩展名**：`MediaFormat.fromExtension("txt")` 或 `MediaFormat.fromExtension("/path/to/file.txt")`（支持完整路径）
- **重试时**：优先从 `AssetFile` 表恢复，不存在再用 sniffer 重新检测

### Q6: 节点之间怎么传递自定义数据？

使用 `ctx.setPipelineData(key, value)` 和 `ctx.getPipelineData(key, type)`。建议在 `PipelineKeys` 中新增常量，避免魔法字符串。

### Q7: 节点执行失败后怎么重试？

通过 `BatchJobService.retryTask(taskId)` 重试。编排器从第一个节点重新执行。重试时 `buildVfsFileForRetry()` 会优先从 `AssetFile` 表恢复格式信息。

### Q8: 新增插件后需要重启后端吗？

是的，当前插件加载在启动时完成。

### Q9: 刮削节点修改 AssetDraft 时需要检查锁吗？

建议检查。用户可能在 UI 手动编辑并锁定了某些字段：

```java
if (!draft.isFieldLocked("title")) {
    draft.setTitle(scrapedTitle);
}
```

### Q10: 影子字段（pending*）和快照字段（current*）的区别？

| 类型 | 用途 | 何时写入 | 何时读取 |
|------|------|---------|---------|
| 影子字段 `pending*` | 待落库的写入意图 | 节点 `execute()` 中通过 `add*()` 追加 | `commitDraft()` 中由 Synchronizer 消费 |
| 快照字段 `current*` | 已持久化数据的只读副本 | `commitDraft()` 末尾从实体重建 | 下游节点读取（如格式转换节点读取章节数） |

---

## 附录：快速模板

### 最小处理节点

```java
@Extension
@NodeDef(name = "MyProcessorNode", label = "我的处理器", icon = "⚙️",
        type = NodeType.PROCESSING,
        description = "处理文件")
public class MyProcessorNode extends BaseProcessingNode {

    public MyProcessorNode() {
        super("MyProcessorNode", "我的处理器", "⚙️",
              "处理文件", List.of(), List.of());
    }

    @Override
    public boolean canExecute(TaskContext ctx) {
        VfsFile target = PipelineTaskContext.getTarget(ctx);
        return target != null;
    }

    @Override
    public void execute(TaskContext ctx) throws Exception {
        String path = PipelineTaskContext.getLocalPath(ctx);
        // TODO: 实现处理逻辑
        ctx.addLog("ok", "处理完成");
    }
}
```

### 最小刮削节点

```java
@Extension
@NodeDef(name = "MyScraperNode", label = "我的刮削器", icon = "🔍",
        type = NodeType.PROCESSING,
        description = "从某平台刮削元数据")
public class MyScraperNode extends BaseProcessingNode implements EntityDataOperator {

    public MyScraperNode() {
        super("MyScraperNode", "我的刮削器", "🔍",
              "从某平台刮削元数据",
              List.of(
                  ConfigFieldDef.text("apiKey", "API Key", "可选：API 密钥")
              ),
              List.of());
    }

    @Override
    public boolean canExecute(TaskContext ctx) {
        AssetDraft draft = ctx.getAssetDraft();
        return draft != null && draft.getTitle() != null;
    }

    @Override
    public void execute(TaskContext ctx) throws Exception {
        AssetDraft draft = ctx.getAssetDraft();
        String title = draft.getTitle();

        // 搜索
        List<ScrapeCandidate> candidates = search(title);

        if (candidates.isEmpty()) {
            ctx.addLog("warn", "搜索无结果");
            return;
        }

        if (candidates.size() == 1) {
            // 单结果
            applyResult(ctx, candidates.get(0));
            ctx.setPipelineData(PipelineKeys.SELECTED_RESULT, candidates.get(0));
        } else {
            // 多结果 → 仲裁
            throw new ArbitrationRequiredException(getNodeName(),
                "Found " + candidates.size() + " candidates",
                Map.of("candidates", candidates));
        }
    }
}
```

### 最小输出节点

```java
@NodeDef(name = "MyOutputNode", label = "我的输出", icon = "📤",
        type = NodeType.OUTPUT,
        description = "写入结果")
public class MyOutputNode extends BaseOutputNode implements EntityDataOperator {

    public MyOutputNode() {
        super("MyOutputNode", "我的输出", "📤",
              "写入结果", List.of(), List.of());
    }

    @Override
    public boolean canExecute(TaskContext ctx) {
        return ctx.getAssetDraft() != null;
    }

    @Override
    public void execute(TaskContext ctx) throws Exception {
        // 读取数据总线的产出
        byte[] data = ctx.getPipelineData(PipelineKeys.CONVERTED_EPUB, byte[].class);
        if (data != null) {
            Files.write(Path.of("/output/file.epub"), data);
        }
        ctx.addLog("ok", "输出完成");
    }
}
```
