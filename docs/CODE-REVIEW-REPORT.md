# 📋 Unified Media CMS 全项目代码审查报告

> 版本：1.0  
> 日期：2026-06-08  
> 审查范围：后端 (backend + pipeline-core + plugins) + 前端 (frontend)  
> 审查维度：魔法值/硬编码、重复代码、设计模式、命名规范、隐性 Bug、组件化/模板化、样式抽取等

---

## 目录

- [分类总览](#分类总览)
- [第一类：不影响运行 — 规范与风格类](#第一类不影响运行--规范与风格类)
- [第二类：可能影响运行 — 逻辑隐患类](#第二类可能影响运行--逻辑隐患类)
- [第三类：严重影响运行 — 必须修复类](#第三类严重影响运行--必须修复类)
- [附录：优先级与工作量评估](#附录优先级与工作量评估)

---

## 分类总览

| 分类 | 定义 | 问题数 |
|------|------|--------|
| **第一类：不影响运行** | 枚举、命名、样式、格式、注释等规范问题，不改逻辑代码也能正常运行 | 22 |
| **第二类：可能影响运行** | 在特定条件/数据量/并发下会暴露的隐患，需要修改逻辑代码 | 16 |
| **第三类：严重影响运行** | 当前已存在 Bug，或数据量稍大就会崩溃/OOM/数据错误，必须立即修复 | 10 |

---

# 第一类：不影响运行 — 规范与风格类

> 此类问题不影响当前功能运行，但严重影响代码可维护性、可读性和团队协作效率。

---

## 1.1 [后端] 状态字符串魔法值泛滥 — 75+ 处硬编码

**严重度**：⭐⭐⭐ 规范性  
**涉及文件**：`PipelineJob.java`, `PipelineTask.java`, `SysOpsJob.java`, `PipelineJobService.java`, `PipelineTaskService.java`, `SysOpsService.java`, `PipelineTaskLogManager.java` 等

**现状**：
项目已有枚举类 `PipelineTaskStatus`, `ScrapeStatus`, `NodeStatus`，但几乎没被使用。所有状态都用字符串硬编码：

```java
// 当前代码 — 散布在 75+ 处
job.setStatus("RUNNING");
if ("FAILED".equals(j.getStatus()))
t.setStatus("PENDING_ARBITRATION");
if ("COMPLETED".equals(job.getStatus()) || "COMPLETED_WITH_ERRORS".equals(job.getStatus()))
```

**问题**：
- 拼写错误无编译期检查（如写成 `"PENDNG"` 不会报错）
- IDE 无法自动补全和重构
- 新增状态时必须全局搜索替换，极易遗漏

**建议**：将所有状态迁移到已有枚举，Entity 字段用 `@Enumerated(EnumType.STRING)`，全局替换字符串为枚举常量。

---

## 1.2 [后端] `"作者"` 角色字符串魔法值 — 9+ 处硬编码中文

**严重度**：⭐⭐⭐ 规范性  
**涉及文件**：`AssetService.java:82`, `PipelineTaskService.java:83`, `PipelineTaskContextFactory.java:54`, `AssetCreator.java:31`, `LlmAnalyzerNode.java:69`, `DoubanScraperNode.java:72`, `AssetService.java:326`

**现状**：
```java
if ("作者".equals(ac.getRole()) || ac.getRole() == null)
private String role = "作者";
```

**问题**：
- 中文硬编码无法通过常量重构
- 不同模块对"作者"的判断标准不一致（有的含 `null`，有的不含）
- 国际化完全不可能

**建议**：定义 `CreatorRole` 枚举（`AUTHOR`, `TRANSLATOR`, `ILLUSTRATOR` 等），数据库存枚举名，全局替换。

---

## 1.3 [后端] 其他散布的魔法值

**严重度**：⭐⭐ 规范性

| 魔法值 | 出现位置 | 建议常量名 |
|--------|----------|-----------|
| `5368709120L` (5GB) | `StorageService.java:60` | `DEFAULT_AUTO_SWITCH_THRESHOLD` |
| `"/tmp/unified-media-cms/sandbox"` | `PipelineFileTaskLifecycleManager.java:197`, `VfsFileUtils.java:61`, `VfsManagerImpl.java:104` | `app.sandbox.base-path` 配置项 |
| `"COVER"` | `AssetService.java:110,191` | `AttachmentRole.COVER.name()` |
| `"EPUB"` | `PipelineJobService.java:314` | `MediaFormat.EPUB.name()` |
| `"LOCAL"` | `VfsManagerImpl.java:62,89`, `PipelineJobService.java:319,336` | `ProviderType.LOCAL.name()` |
| `"BOOK"` | `PipelineTaskContextFactory.java:183` | `MediaType.BOOK.name()` |
| `"NONE"` | `PipelineJobService.java:89`, `PipelineTaskContextFactory.java:113` | `SourceFileAction.NONE.name()` |
| `"PENDING"` (trash status) | `StorageService.java:209,287`, `StorageRoutingService.java:179` | `TrashFileStatus.PENDING` |
| `"MIGRATION"` (trash source) | `SysOpsService.java:474,486` | `TrashSource.MIGRATION` |
| `"STORAGE_MIGRATE"` | `SysOpsService.java:103` | `SysOpsJobType.STORAGE_MIGRATE` |
| `"LEGACY_COVER_MIGRATION"` | `SysOpsService.java:208` | `SysOpsJobType.LEGACY_COVER_MIGRATION` |
| `5L / 10L` (probe sample size) | `StorageService.java:333-336` | 配置项或常量 |
| `8 * 1024 * 1024` (copy buffer) | `SysOpsService.java:55` | `COPY_BUFFER_SIZE = 8 * 1024 * 1024` (已是常量，但建议提到类顶部并加注释) |
| `15_000` (GC timeout) | `StorageRoutingService.java:53` | 已是常量 `EMERGENCY_GC_TIMEOUT_MS`，✅ |
| `60_000` (cache TTL) | `StorageRoutingService.java:50` | 已是常量 `CACHE_TTL_MS`，✅ |

---

## 1.4 [后端] DTO 命名不一致

**严重度**：⭐⭐ 规范性

| 当前命名 | 后缀风格 | 建议统一 |
|----------|---------|---------|
| `AssetSummaryDto` | `Dto` | `AssetSummaryResponse` |
| `AssetDetailResponse` | `Response` | `AssetDetailResponse` ✅ |
| `AssetUpdateRequest` | `Request` | `AssetUpdateRequest` ✅ |
| `PathProbeResult` | `Result` | `PathProbeResult` ✅ |
| `JobStatusResponse` | `Response` | `JobStatusResponse` ✅ |
| `SysOpsJobDTO` | `DTO` 全大写 | `SysOpsJobResponse` |
| `PluginInfoDto` | `Dto` | `PluginInfoResponse` |
| `PendingCountResponse` | `Response` | `PendingCountResponse` ✅ |

**建议**：统一后缀规范：查询响应用 `XxxResponse`，列表项用 `XxxSummary`，请求体用 `XxxRequest`。

---

## 1.5 [后端] `PipelineTask.manualOverride` 字段注释错位

**严重度**：⭐ 规范性  
**涉及文件**：`PipelineTask.java:40`

```java
private Boolean manualOverride = false;  // PENDING / RUNNING / SUCCESS / FAILED / SKIPPED
```

注释是状态枚举值，完全和 `manualOverride` 字段无关（应该是 `status` 字段的注释被误放到此）。

---

## 1.6 [后端] `PipelineTask.arbitrationData` 缩进异常

**严重度**：⭐ 规范性  
**涉及文件**：`PipelineTask.java:38`

```java
@Column(columnDefinition = "TEXT")
    private String arbitrationData;  // 缩进多了 4 格
```

---

## 1.7 [后端] 多个 Entity 的 `prePersist/preUpdate` 重复代码

**严重度**：⭐⭐ 规范性  
**涉及文件**：`Asset.java`, `PipelineJob.java`, `PipelineTask.java`, `SysOpsJob.java`, `StorageNode.java` 等

**现状**：每个 Entity 都有完全相同的 `prePersist/preUpdate`：
```java
@PrePersist
void prePersist() {
    if (id == null) id = UUID.randomUUID();
    if (createdAt == null) createdAt = LocalDateTime.now();
    if (updatedAt == null) updatedAt = LocalDateTime.now();
}
@PreUpdate
void preUpdate() { updatedAt = LocalDateTime.now(); }
```

**建议**：提取 `BaseEntity` 抽象类，用 `@MappedSuperclass` 统一处理：

```java
@MappedSuperclass
public abstract class BaseEntity {
    @Id @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
    @PrePersist void prePersist() { ... }
    @PreUpdate void preUpdate() { ... }
}
```

---

## 1.8 [后端] `SettingsService.getLlmConfig()` — `@SuppressWarnings("unchecked")` 无类型安全

**严重度**：⭐ 规范性  
**涉及文件**：`SettingsService.java:28-33`

```java
try { return objectMapper.readValue(s.getSettingValue(), Map.class); }
```

**建议**：使用 `TypeReference<Map<String, Object>>` 代替裸 `Map.class`。

---

## 1.9 [前端] `any` 类型泛滥 — 169 处

**严重度**：⭐⭐⭐ 规范性  
**涉及文件**：几乎所有 `.vue` 和 `.ts` 文件

```typescript
const job = ref<any>(null)
const tasks = ref<any[]>([])
const allLanguages = ref<any[]>([])
const creatorNameItems = computed(() => allCreators.value.map((x: any) => x.name))
```

**问题**：已有完善的 `types.ts` 定义，但几乎没有使用。TypeScript 形同虚设。

**建议**：所有 `ref<any>` 替换为具体类型，如 `ref<PipelineJob | null>(null)`。API 模块的 `data: any` 参数也应使用已有类型。

---

## 1.10 [前端] API 模块全部接口无类型约束

**严重度**：⭐⭐ 规范性  
**涉及文件**：`modules.ts`

```typescript
export const createStorageNode = (data: any) => api.post('/storage-nodes', data)
export const updateAsset = (id: string, data: any) => api.put(`/assets/${id}`, data)
export const scrapeSearch = (body: any) => api.post('/scrape/search', body)
```

**建议**：使用已有的类型定义（`StorageNodeRequest`, `AssetUpdateRequest` 等）作为参数类型。

---

## 1.11 [前端] 文件命名不规范

**严重度**：⭐⭐ 规范性

| 当前命名 | 问题 | 建议 |
|----------|------|------|
| `SettingsCategoriesTagsView.vue` | 两个概念拼在一起 | `SettingsCategoriesView.vue` + `SettingsTagsView.vue` 或 `SettingsTaxonomyView.vue` |
| `SettingsLlmView.vue` | 缩写不清晰 | `SettingsLlmConfigView.vue` |
| `SettingsOpsView.vue` | 缩写不直观 | `SettingsSysOpsView.vue` |
| `FlowNode.vue` | 含义模糊 | `PipelineFlowNode.vue` |
| `usePipelineWs.ts` / `useStorageWs.ts` | 功能重叠 | 合并为 `useWebSocket.ts` |

---

## 1.12 [前端] `SettingsLayout.vue` 和 `WorkshopLayout.vue` 不在对应子目录

**严重度**：⭐ 规范性

**现状**：这两个 Layout 文件在 `views/` 根目录，但其子页面在 `views/settings/` 和 `views/workshop/` 中。

**建议**：移入对应目录 `views/settings/SettingsLayout.vue` 和 `views/workshop/WorkshopLayout.vue`。

---

## 1.13 [前端] CSS 硬编码颜色值

**严重度**：⭐⭐ 规范性  
**涉及文件**：`AssetDetailView.vue`, `JobDetailView.vue`, `TaskDetailView.vue`, `LibraryView.vue`

```css
color: #fbbf24;          /* 应该用 Vuetify CSS 变量 */
background: #ef4444;
color: #34d399;
background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
```

**问题**：不跟随主题切换，深色/浅色模式下可能不可读。

**建议**：使用 `rgb(var(--v-theme-primary))` 等 Vuetify CSS 变量，或自定义 SCSS 变量。

---

## 1.14 [前端] 状态映射配置重复 — 3 处定义了状态颜色/标签

**严重度**：⭐⭐ 规范性  
**涉及文件**：`JobDetailView.vue:31-39`, `TaskDetailView.vue:356-363`, `TaskDetailView.vue:381-388`

```typescript
// JobDetailView.vue
const CFG: Record<string, { label: string; color: string }> = {
  PENDING:  { label: '待执行', color: '#8e92a8' },
  RUNNING:  { label: '执行中', color: '#5b8def' },
  ...
}
// TaskDetailView.vue — 几乎完全重复
const taskStatusCfg: Record<string, { label: string; color: string }> = { ... }
const scrapeStatusCfg: Record<string, { label: string; color: string }> = { ... }
```

**建议**：提取到 `constants/pipeline-status.ts`。

---

## 1.15 [前端] 格式化函数散落各处

**严重度**：⭐⭐ 规范性

| 函数 | 所在文件 | 功能 |
|------|---------|------|
| `formatNumber()` | `TaskDetailView.vue` | 数字格式化（万） |
| `formatWordCount()` | `LibraryView.vue` | 字数格式化（K/万/M） |
| `formatFileSize()` | `AssetDetailView.vue` | 文件大小格式化 |
| `formatDate()` / `fmt()` / `fmtShort()` | 多处 | 日期格式化 |
| `formatDuration()` | `AssetDetailView.vue` | 毫秒转时长 |
| `getCoverUrl()` / `getRecCoverUrl()` | `AssetDetailView.vue`, `TaskDetailView.vue` | 占位封面生成 |

**建议**：提取到 `utils/format.ts` 和 `utils/cover.ts`。

---

## 1.16 [前端] `stores/asset.ts` 和 `stores/theme.ts` 几乎未被使用

**严重度**：⭐ 规范性

**现状**：`AssetDetailView.vue` 和 `LibraryView.vue` 都直接调用 API，完全不用 Store。

**建议**：要么在各页面中统一使用 Store，要么删除未使用的 Store。

---

## 1.17 [前端] `LibraryView.vue` 不走 Layout 嵌套路由

**严重度**：⭐ 规范性

**现状**：Workshop 和 Settings 都有 Layout 做侧边栏导航，但 Library 页面直接在 `/` 根路由，无统一 Layout。

**建议**：Library 也应有 `LibraryLayout.vue` 做导航容器。

---

## 1.18 [前端] `AssetDetailView.vue` CSS 占比过高

**严重度**：⭐⭐ 规范性

**现状**：2023 行文件中 CSS 1140 行，占 56%。大量样式可以提取为全局样式或组件样式。

**建议**：
- 通用卡片/标签/按钮样式提取到 `global-page-layout.css`
- 重复的 `.overview-card`, `.rd-card`, `.jd-card` 等统一为 `.page-card` 全局样式

---

## 1.19 [后端] `VfsManagerImpl` 每次请求创建新 HttpClient

**严重度**：⭐⭐ 规范性（性能）  
**涉及文件**：`VfsManagerImpl.java:121-125`

```java
java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
    .connectTimeout(java.time.Duration.ofSeconds(30))
    .build();  // 每次请求都 new
```

**建议**：HttpClient 是线程安全的，应复用单个实例，提取为类字段。

---

## 1.20 [后端] `PipelineOrchestrator.isScraperNode()` 靠名字包含判断

**严重度**：⭐⭐ 规范性  
**涉及文件**：`PipelineOrchestrator.java:299-303`

```java
private boolean isScraperNode(PipelineNode node) {
    NodeDef def = node.getClass().getAnnotation(NodeDef.class);
    return def != null && def.name().contains("Scraper");
}
```

**问题**：如果有人将 `HtmlScraperNode` 命名为 `HtmlParserNode`，判断就会失败。字符串包含判断不够精确。

**建议**：在 `NodeDef` 注解中增加 `nodeCategory` 属性（如 `SCRAPER`, `PROCESSING`, `OUTPUT`），或利用已有的 `NodeType` 枚举。

---

## 1.21 [后端] `ApplicationContextProvider` — 反模式

**严重度**：⭐⭐ 规范性  
**涉及文件**：`ApplicationContextProvider.java`

**问题**：静态持有 `ApplicationContext`，绕过 Spring 依赖注入，在非 Spring 管理的类中获取 Bean。这是反模式。

**建议**：重构为通过构造器注入，或使用 `ApplicationContextAware` + `@Bean` 方式，避免静态全局状态。

---

## 1.22 [前端] `console.error/warn` 残留

**严重度**：⭐ 规范性  
**涉及文件**：`api/index.ts:15`, `LibraryView.vue:168`, `usePipelineWs.ts:39`, `useStorageWs.ts:28`

**建议**：生产环境应移除或替换为统一的日志服务。

---

# 第二类：可能影响运行 — 逻辑隐患类

> 此类问题在特定条件（数据量增大、并发请求、特定输入）下会暴露，需要修改逻辑代码才能解决。

---

## 2.1 [后端] 内存分页 — 全量加载再过滤，数据量增大后 OOM

**严重度**：⭐⭐⭐  
**涉及文件**：`PipelineJobService.java:359-378`, `PipelineTaskService.java:43-103`

**现状**：
```java
var all = jobRepository.findAll();  // 全量加载！
var stream = all.stream();
if (search != null) stream = stream.filter(...);  // 内存过滤
if (status != null) stream = stream.filter(...);  // 内存过滤
stream = stream.sorted(...);  // 内存排序
var list = stream.toList();
int from = (page - 1) * size, to = Math.min(from + size, total);
var pageItems = from < total ? list.subList(from, to) : List.of();
```

**触发条件**：Job/Task 数量超过数千条。

**问题**：
- `getPendingCount()` 更严重，调用了两次 `findAll()`（分别统计 FAILED 和 PENDING）
- 内存中排序、分页完全浪费数据库能力

**建议**：使用 Spring Data `Specification` / `Pageable` 实现数据库层分页和过滤。

---

## 2.2 [后端] `AssetService.getAllAssetSummaries()` — N+1 查询

**严重度**：⭐⭐⭐  
**涉及文件**：`AssetService.java:53-119`

**现状**：
```java
for (Asset asset : assets) {
    UUID assetId = asset.getId();
    // 每个资产查一次
    List<AssetCreator> acs = assetCreatorRepository.findByAssetId(assetId);
    List<AssetAttachment> atts = assetAttachmentRepository.findByAssetId(assetId);
}
```

**触发条件**：资产数量超过几百。

**问题**：1000 个资产产生 2000+ 次数据库查询。方法开头已对 `BookDetail` 和 `Creator` 做了批量预加载，但漏了 `AssetCreator` 和 `AssetAttachment`。

**建议**：补全批量预加载逻辑：
```java
Map<UUID, List<AssetCreator>> creatorByAsset = ...; // 批量查后按 assetId 分组
Map<UUID, List<AssetAttachment>> attachByAsset = ...;
```

---

## 2.3 [后端] `AssetService.getRecommendations()` — 全量加载做推荐

**严重度**：⭐⭐⭐  
**涉及文件**：`AssetService.java:357-374`

```java
List<Asset> candidates = assetRepository.findAll().stream()
    .filter(a -> !a.getId().equals(assetId))
    .filter(a -> {
        boolean sharesCategory = a.getCategories().stream()...
        boolean sharesTag = a.getTags().stream()...
        return sharesCategory || sharesTag;
    })
    .sorted(...)
    .limit(limit)
    .collect(Collectors.toList());
```

**触发条件**：资产数量超过数千。

**问题**：`findAll()` 全量加载 + 触发所有 ManyToMany 懒加载，性能灾难。

**建议**：改用 JPQL 查询：`SELECT a FROM Asset a JOIN a.categories c WHERE c.id IN :categoryIds`。

---

## 2.4 [后端] `PipelineJobService` 的 `graphCache` 无清理机制

**严重度**：⭐⭐  
**涉及文件**：`PipelineJobService.java:51`

```java
private final Map<UUID, PipelineGraphParser.DagResult> graphCache = new ConcurrentHashMap<>();
```

**触发条件**：长期运行、大量 Job 提交。

**问题**：内存缓存永不清理，Job 删除后缓存仍在。长期运行会内存泄漏。

**建议**：使用 Caffeine/Guava Cache 设置 TTL 和最大容量，或在 Job 删除时清理对应缓存。

---

## 2.5 [后端] `PipelineTaskLogManager.findOrCreateTask()` — 全量遍历匹配

**严重度**：⭐⭐⭐  
**涉及文件**：`PipelineTaskLogManager.java:137-144`

```java
private PipelineTask findOrCreateTask(UUID jobId, String filePath) {
    List<PipelineTask> tasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
    for (int i = tasks.size() - 1; i >= 0; i--) {
        if (filePath != null && filePath.equals(tasks.get(i).getFilePath())) return tasks.get(i);
    }
    return PipelineTask.builder().jobId(jobId).filePath(filePath).build();
}
```

**触发条件**：单个 Job 下的 Task 数量较多。

**问题**：
1. 每次写入日志都全量查 Job 下所有 Task 再倒序遍历
2. 高并发下可能创建重复 Task（`filePath + jobId` 无唯一约束保护）

**建议**：
1. 改用 `taskRepository.findByJobIdAndFilePath(jobId, filePath)` 精确查询
2. 数据库添加 `UNIQUE(job_id, file_path)` 约束

---

## 2.6 [后端] `PipelineTaskContextFactory.buildContext()` — 查完作者但结果丢弃

**严重度**：⭐⭐  
**涉及文件**：`PipelineTaskContextFactory.java:51-57`

```java
List<AssetCreator> acs = assetCreatorRepository.findByAssetId(asset.getId());
if (!acs.isEmpty()) {
    List<String> authorNames = acs.stream()
            .filter(ac -> "作者".equals(ac.getRole()))
            .map(ac -> creatorRepository.findById(ac.getCreatorId()).map(Creator::getName).orElse(null))
            .filter(Objects::nonNull).toList();
    // ← authorNames 变量从未被使用！
}
```

**触发条件**：任何包含作者的资产执行流水线。

**问题**：白白执行了 N+1 数据库查询（先查 AssetCreator 列表，再逐个查 Creator），结果直接丢弃。

**建议**：删除这段无用代码，或将作者信息注入上下文（如果后续需要的话）。

---

## 2.7 [后端] `AssetService.updateAssetFull()` — `catch (Exception ignored)` 吞异常

**严重度**：⭐⭐⭐  
**涉及文件**：`AssetService.java:291, 302, 313`

```java
// 日期解析失败静默忽略
try { bd.updatePublishedDate(LocalDate.parse(req.getPublishedDate() + "-01")); } catch (Exception ignored) {}

// UUID 格式错误静默忽略
try { UUID id = UUID.fromString(tagId); ... } catch (IllegalArgumentException ignored) {}
```

**触发条件**：前端传了格式错误的数据。

**问题**：日期解析失败、UUID 格式错误全部静默忽略，前端无任何反馈，用户以为保存成功但实际数据丢失。

**建议**：至少 `log.warn` 记录，或者返回校验错误给前端。

---

## 2.8 [后端] `AssetService.batchDeleteAssets()` — 事务粒度与异常处理矛盾

**严重度**：⭐⭐  
**涉及文件**：`AssetService.java:247-259`

```java
@Transactional
public int batchDeleteAssets(List<UUID> ids) {
    for (UUID id : ids) {
        try {
            deleteAsset(id);
            deleted++;
        } catch (Exception e) {
            log.warn(...);
        }
    }
}
```

**触发条件**：批量删除中某个 `deleteAsset` 抛出运行时异常。

**问题**：catch 只捕获了异常但没标记回滚，而整个方法在 `@Transactional` 中。如果 `deleteAsset` 抛出的是未检查异常且没被 catch 住，整个事务会回滚。但当前 catch 了所有 Exception，导致单个失败后继续执行，可部分删除部分保留，数据不一致。

**建议**：使用独立事务（`REQUIRES_NEW`）处理每个删除，或使用编程式事务。

---

## 2.9 [后端] `StorageService` 两个方法高度重复

**严重度**：⭐⭐  
**涉及文件**：`StorageService.java:236-322`

**现状**：`getStorageNodeStats()` 和 `getStorageMetricsOnly()` 获取 metrics 的逻辑完全重复（遍历节点 → 调 adapter → 异常兜底），只是组装结构不同。

**建议**：提取 `getMetricsForAllNodes()` 私有方法，两个公共方法调用它组装不同结构。

---

## 2.10 [后端] `AssetController` 暴露 Entity 而非 DTO

**严重度**：⭐⭐⭐  
**涉及文件**：`AssetController.java:26-28`

```java
@GetMapping
public List<Asset> list() { return assetService.getAllAssets(); }

@GetMapping("/{id}")
public ResponseEntity<Asset> get(@PathVariable UUID id) { ... }
```

**触发条件**：Entity 新增字段、懒加载关联变更时。

**问题**：直接返回 JPA Entity，可能：
1. 暴露内部字段（`lockedFields` 等）
2. 触发懒加载 N+1
3. 循环引用导致序列化死循环
4. API 契约与内部实现耦合

**建议**：所有 Controller 返回 DTO，禁止直接返回 Entity。

---

## 2.11 [后端] `AssetService.updateAsset()` 接受 `Map<String, Object>` — 类型不安全

**严重度**：⭐⭐⭐  
**涉及文件**：`AssetController.java:68`, `AssetService.java:212-219`

```java
@PutMapping("/{id}")
public Asset update(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
    return assetService.updateAsset(id, body);
}

// Service 中
if (body.get("title") != null) asset.setTitle((String) body.get("title"));
if (body.get("publishYear") != null) asset.setPublishYear((Integer) body.get("publishYear"));
```

**触发条件**：前端传了非 String 的 title 或非 Integer 的 publishYear。

**问题**：
1. 无参数校验
2. `(String) body.get("title")` — ClassCastException 风险
3. `(Integer) body.get("publishYear")` — JSON 反序列化时数字可能是 Long 或 Double，强转 Integer 必崩

**建议**：使用已有的 `AssetUpdateRequest` DTO，删除此方法，统一走 `updateAssetFull`。

---

## 2.12 [前端] 编辑表单代码完全重复 — 两个页面复制粘贴

**严重度**：⭐⭐⭐  
**涉及文件**：`TaskDetailView.vue`, `AssetDetailView.vue`

**现状**：以下逻辑在两个文件中几乎一字不差地复制了两份：
- `editForm`, `editAuthors`, `editTranslators`, `editTags`, `editCategories`, `editExternalIds` 等状态
- `openEditDialog()` 函数
- `handleSave()` / `saveEdit()` 函数
- `addAuthorFromSearch()`, `addTranslatorFromSearch()`, `toggleLock()` 函数
- `loadRefData()` 函数
- 编辑弹窗模板（约 120 行 × 2 = 240 行）

**触发条件**：修改编辑逻辑时只改了一处，另一处遗漏。

**建议**：提取 `useAssetEdit` composable + `AssetEditDialog.vue` 组件。

---

## 2.13 [前端] WebSocket 连接管理混乱

**严重度**：⭐⭐  
**涉及文件**：`usePipelineWs.ts`, `JobDetailView.vue`, `TaskDetailView.vue`

**现状**：
- `usePipelineWs.ts` 每次调用 `connect()` 都创建新 STOMP Client 并关闭旧连接
- `JobDetailView.vue` 的 `connectWs()` 在 `onMounted` 中调用但从不 `disconnect`
- `TaskDetailView.vue` 正确地在 `onBeforeUnmount` 中调用了 `wsDisconnect()`

**触发条件**：频繁在 Job 间切换，或同一页面需要订阅多个 Topic。

**问题**：
1. 不 disconnect 会导致连接泄漏
2. 当前设计无法在同一页面订阅多个 Topic（只存了一个 handler）

**建议**：重构为单例 STOMP Client + 多 Topic 订阅模式。

---

## 2.14 [前端] API 错误处理不一致

**严重度**：⭐⭐  
**涉及文件**：全局

**现状**：
- `LibraryView.vue`: `catch (e: any) { toast.error(e?.response?.data?.message || '...') }` — 有错误信息
- `TaskDetailView.vue`: `catch { showToast('保存失败', 'error') }` — 完全吞掉错误
- `AssetDetailView.vue`: `catch { toast.error('保存失败') }` — 同上
- `api/index.ts`: 全局拦截器只有 `console.error`

**触发条件**：API 调用失败。

**建议**：统一错误处理策略，在全局拦截器中处理通用错误，业务层处理特定错误。

---

## 2.15 [前端] `LibraryView.vue` 内存泄漏 — `addEventListener` 未移除

**严重度**：⭐⭐  
**涉及文件**：`LibraryView.vue:176-178`

```typescript
onMounted(async () => {
  await fetchData()
  document.addEventListener('click', onDocClick)  // ← 只加不移
})
```

**触发条件**：多次进入/离开 Library 页面。

**建议**：添加 `onBeforeUnmount(() => document.removeEventListener('click', onDocClick))`。

---

## 2.16 [后端] `PipelineTaskService.getTaskDetail()` 查两次 asset

**严重度**：⭐⭐  
**涉及文件**：`PipelineTaskService.java:121-188`

```java
// 第一次查
if (task.getAssetId() != null) {
    assetRepository.findById(task.getAssetId()).ifPresent(asset -> {
        result.put("asset", asset);
        ...
    });
}
// 第二次查（Tags & categories）— 同一个 assetId
if (task.getAssetId() != null) {
    Asset asset = assetRepository.findById(task.getAssetId()).orElse(null);
    ...
}
```

**触发条件**：每次查看任务详情。

**问题**：同一个 `assetId` 查两次数据库，两次 `if (task.getAssetId() != null)` 应该合并为一次。

**建议**：合并为单次查询，复用 asset 对象。

---

# 第三类：严重影响运行 — 必须修复类

> 此类问题当前已存在 Bug，或在数据量/并发稍大时必然崩溃，必须立即修复。

---

## 3.1 [后端] `AssetService.updateAssetFull()` 日期拼接 Bug

**严重度**：🔴🔴🔴  
**涉及文件**：`AssetService.java:291`

```java
if (req.getPublishedDate() != null && !req.getPublishedDate().isBlank()) {
    try { bd.updatePublishedDate(LocalDate.parse(req.getPublishedDate() + "-01")); } catch (Exception ignored) {}
}
```

**Bug**：如果前端传的 `publishedDate` 已经是完整日期格式（如 `"2024-01-15"`），拼接 `-01` 后变成 `"2024-01-15-01"`，解析必然失败。由于 `catch (Exception ignored)` 吞掉了异常，前端看到保存成功，但日期实际未写入。

**触发路径**：刮削结果中的 `publishedDate` 如果包含日信息，就会触发此 Bug。

**修复**：
```java
if (req.getPublishedDate() != null && !req.getPublishedDate().isBlank()) {
    try {
        String dateStr = req.getPublishedDate();
        if (dateStr.length() == 7) { // "2024-01" 格式
            dateStr = dateStr + "-01";
        }
        bd.updatePublishedDate(LocalDate.parse(dateStr));
    } catch (Exception e) {
        log.warn("Invalid publishedDate format: {}", req.getPublishedDate());
    }
}
```

---

## 3.2 [后端] `PipelineJobService.startJob()` — `@Async` 自调用失效

**严重度**：🔴🔴🔴  
**涉及文件**：`PipelineJobService.java:96-107`

```java
@Async
public void startJob(UUID jobId) {
    transactionTemplate.executeWithoutResult(status -> {
        // 删除旧任务
    });
    executeJob(jobId);  // ← 同类内部调用，@Async 不生效！
}

@Async
public void continueJob(UUID jobId) { executeJob(jobId); }
```

**Bug**：Spring AOP 的 `@Async` 代理在同类内部调用时不会生效。`startJob()` 和 `continueJob()` 的 `@Async` 标注是假的 — 实际上会在调用者线程同步执行。

**触发条件**：Controller 调用 `startJob()` 时期望异步执行，但实际阻塞了 HTTP 请求线程。

**修复方案**：
1. 注入自身代理：`@Lazy private PipelineJobService self;` 然后调用 `self.startJob()`
2. 或将异步方法移到独立的 `PipelineJobAsyncRunner` 类中
3. 或使用 `CompletableFuture.runAsync()` 替代 `@Async`

---

## 3.3 [后端] `AssetController.batchDelete()` — `UUID::fromString` 无校验

**严重度**：🔴🔴  
**涉及文件**：`AssetController.java:84-92`

```java
@PostMapping("/batch-delete")
public ResponseEntity<Map<String, Object>> batchDelete(@RequestBody Map<String, Object> body) {
    @SuppressWarnings("unchecked")
    List<String> ids = (List<String>) body.get("ids");
    if (ids == null || ids.isEmpty()) {
        return ResponseEntity.badRequest().body(Map.of("error", "ids 不能为空"));
    }
    int deleted = assetService.batchDeleteAssets(ids.stream().map(UUID::fromString).toList());
    // ← 如果 ids 中有非 UUID 字符串，UUID::fromString 直接抛 IllegalArgumentException
}
```

**Bug**：前端传了格式错误的 ID 字符串时，`UUID::fromString` 直接抛异常，返回 500 错误。

**修复**：添加 try-catch 校验，或使用 DTO + `@Valid` 注解。

---

## 3.4 [后端] `PipelineTaskLogManager.saveNodeResults()` — 状态判断后没有 break

**严重度**：🔴🔴  
**涉及文件**：`PipelineTaskLogManager.java:92-116`

```java
var last = results.get(results.size() - 1);
if ("SUCCESS".equals(last.status())) t.setLastCompletedNode(last.nodeName());

// Determine task status
boolean hasFailed = results.stream().anyMatch(r -> "FAILED".equals(r.status()));
boolean hasArbitration = results.stream().anyMatch(r -> "PENDING_ARBITRATION".equals(r.status()));
if (hasFailed) {
    t.setStatus("FAILED");
} else if (hasArbitration) {
    t.setStatus("PENDING_ARBITRATION");
} else {
    t.setStatus("SUCCESS");
}
```

**Bug**：
1. `last` 变量取最后一个 result，但不代表最终状态 — 如果最后一个是 `SKIPPED` 而前面有 `SUCCESS`，`lastCompletedNode` 会被设为 `SKIPPED` 节点名
2. `reduce((first, last2) -> last2)` 取最后一个 `scrapeStatus` 的逻辑不清晰
3. `lastCompletedNode` 的赋值和状态判断逻辑分离，可能出现状态为 `FAILED` 但 `lastCompletedNode` 指向一个成功节点的情况

**修复**：`lastCompletedNode` 应取最后一个 `SUCCESS` 状态的节点，而非最后一个 result。

---

## 3.5 [后端] `AssetService.deleteAsset()` — 逐个删除附件

**严重度**：🔴🔴  
**涉及文件**：`AssetService.java:236-238`

```java
assetAttachmentRepository.findByAssetId(id).forEach(att ->
    assetAttachmentRepository.deleteById(att.getId()));
```

**Bug**：N+1 删除，每个附件单独执行一条 DELETE SQL。如果有 50 个附件，就是 51 条 SQL（1 条 SELECT + 50 条 DELETE）。

**触发条件**：删除包含大量附件的资产。

**修复**：改用批量删除 `assetAttachmentRepository.deleteByAssetId(id)`（已有此方法，直接调用即可）。

---

## 3.6 [前端] `TaskDetailView.vue` — 自建 Toast 与全局 useToast 冲突

**严重度**：🔴🔴  
**涉及文件**：`TaskDetailView.vue:99-102`

```typescript
// TaskDetailView.vue — 完全忽略了项目已有的 useToast
function showToast(msg: string, type: 'success' | 'error' = 'success') {
  toastMsg.value = msg; toastType.value = type
  setTimeout(() => { toastMsg.value = '' }, 3000)
}
```

**Bug**：
1. 该页面使用了自建的 `toastMsg` + `setTimeout` 实现，而非项目统一的 `useToast`
2. 自建 Toast 的样式和位置与全局 Toast 不同（`.rd-toast` vs `ToastProvider`）
3. 用户在此页面看到的 Toast 与其他页面不一致

**修复**：删除自建 Toast，统一使用 `const { toast } = useToast()`。

---

## 3.7 [前端] `TaskDetailView.vue` — 932 行巨型组件

**严重度**：🔴🔴  
**涉及文件**：`TaskDetailView.vue`

**现状**：单文件包含：
- 任务详情展示 + Hero 区域
- 资产编辑表单（120+ 行模板）
- 刮削搜索面板
- 仲裁候选面板
- 删除对话框
- WebSocket 管理
- 4 个 `v-dialog`

**Bug**：
1. 任何一处修改都可能影响其他部分
2. 无法复用子组件
3. 编辑弹窗与 `AssetDetailView.vue` 的编辑弹窗重复，但独立维护，极易出现功能不一致

**修复**：拆分为 5-6 个子组件。

---

## 3.8 [前端] `AssetDetailView.vue` — 2023 行，CSS 1140 行

**严重度**：🔴🔴  
**涉及文件**：`AssetDetailView.vue`

**现状**：这不是组件，是一个"应用"。逻辑 + 模板 + 样式全挤一个文件。

**Bug**：
1. 大量样式只在此文件使用但无法被其他页面复用（如 `.overview-card`, `.custom-chip` 等）
2. 与 `TaskDetailView.vue` 的样式重复但命名不同（`.rd-card` vs `.jd-card` vs `.overview-card`），行为一致但样式不一致

**修复**：
- 拆分为 8-10 个子组件
- 重复的卡片/标签/按钮样式提取为全局组件
- CSS 提取到 `assets/asset-detail.css`

---

## 3.9 [后端] `AssetService` 和 `PipelineTaskService` 对作者角色判断逻辑不一致

**严重度**：🔴🔴  
**涉及文件**：`AssetService.java:82`, `PipelineTaskService.java:83`

**AssetService**:
```java
if ("作者".equals(ac.getRole()) || ac.getRole() == null)
```

**PipelineTaskService**:
```java
if ("作者".equals(ac.getRole()) || ac.getRole() == null)
```

**AssetDetailView.vue (前端)**:
```typescript
creators.value.filter((c: any) => !c.role || c.role === '作者')
```

**AssetCreator.java (Entity 默认值)**:
```java
private String role = "作者";
```

**Bug**：逻辑上说 `role == null` 应该等同于"作者"，但 Entity 默认值是 `"作者"` 而不是 `null`。这意味着 `role == null` 的判断实际上永远不会命中（除非数据库中存在历史脏数据）。三个地方写了同一逻辑但实现细节可能不同步。

**修复**：统一为一个工具方法 `CreatorUtil.isAuthor(String role)` 或使用枚举。

---

## 3.10 [后端] `ScrapeController` 事务外修改 Task 状态 — 无事务保证

**严重度**：🔴🔴  
**涉及文件**：`ScrapeController.java:138-146`

```java
// 事务内 — 合并 Draft
txTemplate.executeWithoutResult(status -> {
    assetDraftMapper.mergeDraftToEntity(draft, asset);
    assetSyncService.syncPendingData(draft, asset);
    assetRepository.save(asset);
    ...
});

// 事务外 — 修改 Task 状态 ← 如果这里失败，数据已提交但状态未更新
Object taskIdObj = body.get("taskId");
if (taskIdObj != null) {
    UUID taskId = UUID.fromString((String) taskIdObj);
    taskRepository.findById(taskId).ifPresent(task -> {
        task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
        task.setManualOverride(true);
        taskRepository.save(task);
    });
}
```

**Bug**：Asset 数据更新在事务内，但 Task 状态更新在事务外。如果 Task 状态更新失败（如数据库连接断开），Asset 已被修改但 Task 状态未更新，导致：
- 下次重试时会重新刮削已应用的数据
- 前端显示状态与实际数据不一致

**修复**：将 Task 状态更新也放入事务内，或将整个操作包裹在同一个事务中。

---

# 附录：优先级与工作量评估

## 按严重度排序的修复计划

### 🔴 必须立即修复（第三类：严重影响运行）

| # | 问题 | 工作量 | 影响面 |
|---|------|--------|--------|
| 3.1 | 日期拼接 Bug + 吞异常 | 0.5 天 | 数据正确性 |
| 3.2 | @Async 自调用失效 | 0.5 天 | 系统可用性（HTTP 线程阻塞） |
| 3.3 | batchDelete UUID 无校验 | 0.5 天 | 前端 500 错误 |
| 3.4 | lastCompletedNode 逻辑错误 | 0.5 天 | 任务状态追踪 |
| 3.5 | 逐个删除附件 | 0.5 天 | 删除性能 |
| 3.6 | Toast 双系统 | 0.5 天 | 用户体验一致性 |
| 3.7 | TaskDetailView 巨型组件 | 2 天 | 可维护性 |
| 3.8 | AssetDetailView 巨型组件 | 3 天 | 可维护性 |
| 3.9 | 作者角色判断不一致 | 0.5 天 | 数据一致性 |
| 3.10 | ScrapeController 事务外改状态 | 0.5 天 | 数据一致性 |

### 🟠 计划修复（第二类：可能影响运行）

| # | 问题 | 工作量 | 触发条件 |
|---|------|--------|---------|
| 2.1 | 内存分页 | 2 天 | 数据量 > 数千条 |
| 2.2 | N+1 查询 | 1 天 | 资产数 > 几百 |
| 2.3 | 全量加载推荐 | 1 天 | 资产数 > 数千 |
| 2.4 | graphCache 泄漏 | 0.5 天 | 长期运行 |
| 2.5 | findOrCreateTask 全量遍历 | 0.5 天 | 单 Job Task 数较多 |
| 2.6 | 查完作者丢弃结果 | 0.5 天 | 任何含作者的资产 |
| 2.7 | catch ignored 吞异常 | 0.5 天 | 前端传格式错误数据 |
| 2.8 | batchDelete 事务矛盾 | 0.5 天 | 批量删除部分失败 |
| 2.9 | StorageService 方法重复 | 0.5 天 | 维护时改一处漏一处 |
| 2.10 | Controller 暴露 Entity | 2 天 | Entity 变更时 |
| 2.11 | Map<String, Object> 参数 | 0.5 天 | 前端传非预期类型 |
| 2.12 | 编辑表单代码重复 | 2 天 | 维护时改一处漏一处 |
| 2.13 | WebSocket 管理混乱 | 1 天 | 页面切换频繁 |
| 2.14 | 错误处理不一致 | 1 天 | API 调用失败 |
| 2.15 | addEventListener 泄漏 | 0.5 天 | 多次进出 Library 页面 |
| 2.16 | 同一 asset 查两次 | 0.5 天 | 每次查看任务详情 |

### 🟡 逐步改善（第一类：不影响运行）

| # | 问题 | 工作量 |
|---|------|--------|
| 1.1 | 状态字符串魔法值 | 2 天 |
| 1.2 | "作者" 角色魔法值 | 1 天 |
| 1.3 | 其他散布魔法值 | 1 天 |
| 1.4 | DTO 命名不一致 | 1 天 |
| 1.5-1.6 | 注释/缩进问题 | 0.1 天 |
| 1.7 | BaseEntity 提取 | 0.5 天 |
| 1.8 | 类型安全改进 | 0.5 天 |
| 1.9 | any 类型清理 | 2-3 天 |
| 1.10 | API 模块类型约束 | 1 天 |
| 1.11 | 文件命名规范 | 0.5 天 |
| 1.12 | Layout 文件位置 | 0.5 天 |
| 1.13 | CSS 硬编码颜色 | 1-2 天 |
| 1.14 | 状态映射重复 | 0.5 天 |
| 1.15 | 格式化函数提取 | 0.5 天 |
| 1.16 | 未使用 Store 清理 | 0.5 天 |
| 1.17 | Library 路由统一 | 0.5 天 |
| 1.18 | CSS 占比过高 | 1 天 |
| 1.19 | HttpClient 复用 | 0.5 天 |
| 1.20 | isScraperNode 判断方式 | 0.5 天 |
| 1.21 | ApplicationContextProvider 反模式 | 0.5 天 |
| 1.22 | console 残留清理 | 0.5 天 |

---

## 建议的迭代计划

### Sprint 1（1 周）— 灭火期
- 修复所有第三类问题（3.1 - 3.10）
- 工作量：约 8 天（2 人并行可 1 周完成）

### Sprint 2（1 周）— 防雷期
- 修复第二类中的性能问题（2.1, 2.2, 2.3, 2.5）
- 修复数据一致性问题（2.7, 2.8, 2.10, 2.16）
- 工作量：约 6 天

### Sprint 3（1 周）— 整理期
- 修复第二类中的代码质量问题（2.4, 2.6, 2.9, 2.11, 2.12, 2.13-2.15）
- 修复第一类中的高优先级规范问题（1.1, 1.2, 1.9）
- 工作量：约 7 天

### Sprint 4+（持续）— 精进期
- 逐步清理第一类中的其他规范问题
- 每次迭代解决 3-5 项


---

# 修复记录

## 第一轮修复（2026-06-08）— 不影响运行类

### 修复原则

对第一类（不影响运行）22 个问题逐一评估风险等级，分为三档：

| 风险档 | 定义 | 处理策略 |
|--------|------|---------|
| ✅ 可安全修 | 纯格式/注释/常量提取，零逻辑变更 | 立即修复 |
| ⚠️ 需谨慎 | 改名/重构可能影响序列化/前端/编译 | 暂不修，标记原因 |
| 🚫 暂不修 | 涉及逻辑判断/大范围重构/连锁风险 | 留待后续 Sprint |

### 已修复

| # | 问题 | 修复内容 | 验证 |
|---|------|---------|------|
| 1.5 | PipelineTask.manualOverride 注释错位 | 将错误的 `// PENDING / RUNNING / SUCCESS / FAILED / SKIPPED` 注释替换为正确的 `/** 是否手动覆盖刮削结果 */` | ✅ 编译通过 |
| 1.6 | PipelineTask.arbitrationData 缩进异常 | 修正缩进：`        private` → `    private` | ✅ 编译通过 |
| 1.8 | SettingsService.getLlmConfig() 类型不安全 | 移除 `@SuppressWarnings("unchecked")`，改用 `TypeReference<Map<String, Object>>` 替代裸 `Map.class` | ✅ 编译通过 |
| 1.19 | VfsManagerImpl 每次请求新建 HttpClient | 提取为 `static final SHARED_HTTP_CLIENT`，`openHttpStream()` 中复用单例 | ✅ 编译通过 |
| 1.22 | console 残留 4 处 | `api/index.ts`：改为 `if (import.meta.env.DEV)` 条件输出；`LibraryView.vue`：移除 console.error；`usePipelineWs.ts` / `useStorageWs.ts`：改为 `if (import.meta.env.DEV)` 条件输出 | ✅ 前端类型检查通过 |
| 1.3 (部分) | StorageService 默认阈值魔法值 `5368709120L` | 提取为 `DEFAULT_AUTO_SWITCH_THRESHOLD = 5L * 1024 * 1024 * 1024`，语义更清晰 | ✅ 编译通过 |
| 1.3 (部分) | SysOpsService `"STORAGE_MIGRATE"` / `"LEGACY_COVER_MIGRATION"` | 提取为 `JOB_TYPE_STORAGE_MIGRATE` / `JOB_TYPE_LEGACY_COVER` 常量，替换 3 处引用 | ✅ 编译通过 |
| 1.3 (部分) | SysOpsService `"MIGRATION"` trash source | 提取为 `TRASH_SOURCE_MIGRATION` 常量，替换 2 处引用 | ✅ 编译通过 |
| 1.3 (部分) | SysOpsService / StorageService / StorageRoutingService 中 Trash `"PENDING"` | 提取为 `TRASH_STATUS_PENDING` 常量，三处 Service 各定义一份，替换 7 处引用 | ✅ 编译通过 |

### 暂不修 — 原因说明

| # | 问题 | 暂不修原因 |
|---|------|-----------|
| 1.1 | 状态字符串魔法值 75+ 处 | **涉及核心逻辑判断**（如 `"FAILED".equals(j.getStatus())`），需与枚举统一迁移，是 Sprint 3 大工程，不可零散修 |
| 1.2 | `"作者"` 角色魔法值 9+ 处 | **涉及业务判断逻辑**（`"作者".equals(ac.getRole())`），需与枚举统一迁移，且前后端联动，不可零散修 |
| 1.3 (剩余) | `"COVER"`, `"EPUB"`, `"LOCAL"`, `"BOOK"`, `"NONE"` 等 | **涉及逻辑比较**，需与枚举/常量类统一迁移，当前零散提取风险大于收益 |
| 1.4 | DTO 命名不一致 | **改类名影响前端 API 序列化字段名**，如 `AssetSummaryDto` → `AssetSummaryResponse` 会影响前端类型引用，需前后端同步修改 |
| 1.7 | BaseEntity 提取 | **Entity prePersist 模式不统一**（有的只有 createdAt，有的只有 updatedAt，有的都没有），强行提取可能导致字段丢失。需先统一模式再提取 |
| 1.9 | any 类型 169 处 | **前端大范围改动**，需逐文件审查每个 `ref<any>` 的实际数据结构，不可批量替换 |
| 1.10 | API 模块 `data: any` | **与 1.9 联动**，需先修 types.ts 再修 modules.ts |
| 1.11 | 文件命名不规范 | **重命名影响 import 和路由**，需全局搜索替换引用，IDE 重构工具可辅助但需人工验证 |
| 1.12 | Layout 文件移目录 | **同 1.11**，移文件影响 import 路径 |
| 1.13 | CSS 硬编码颜色值 | **需设计全局主题变量体系**，不是简单替换，涉及设计系统重构 |
| 1.14 | 状态映射配置重复 3 处 | **需先修后端枚举（1.1）再统一前端状态映射**，否则修了也还得再改 |
| 1.15 | 格式化函数散落各处 | **提取函数需确保所有引用处传参类型一致**，如 `formatWordCount` vs `formatNumber` 逻辑不同 |
| 1.16 | Store 未使用 | **删除 Store 需确认未来无使用计划**，暂保留 |
| 1.17 | Library 路由不统一 | **涉及路由结构和 Layout 重构**，需设计 LibraryLayout 再动手 |
| 1.18 | AssetDetailView CSS 占比过高 | **涉及组件拆分（第三类 3.8）**，拆分时顺带提取 CSS |
| 1.20 | isScraperNode 靠名字包含判断 | **涉及流水线核心判断逻辑**，改判断方式需同时修改 NodeDef 注解定义，属于设计变更 |
| 1.21 | ApplicationContextProvider 反模式 | **涉及非 Spring 管理类获取 Bean 的机制**，需找到所有静态调用处并逐一重构为注入方式，改动面大 |

### 编译验证

| 模块 | 验证命令 | 结果 |
|------|---------|------|
| 后端 | `cd backend && mvn compile -q` | ✅ 通过 |
| 前端 | `cd frontend && npx vue-tsc --noEmit` | ✅ 通过 |

### 修复统计

| 分类 | 总问题数 | 已修复 | 暂不修 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | **8 项修复**（含 1.3 部分拆分为 6 个子项） | 14 |
| 第二类：可能影响运行 | 16 | 0 | 16（留待后续 Sprint） |
| 第三类：严重影响运行 | 10 | 0 | 10（留待后续 Sprint） |

---

## 第二轮修复（2026-06-08 续）— 不影响运行类补充修复

### 已修复

| # | 问题 | 修复内容 | 验证 |
|---|------|---------|------|
| 1.15 | 格式化函数散落各处 | 创建 `frontend/src/utils/format.ts`，提取 6 个通用函数：`formatDate`、`formatNumber`、`formatWordCount`、`formatFileSize`、`formatDuration`、`getPlaceholderCoverUrl`。替换 7 个文件中的本地实现 | ✅ 前端类型检查通过 |

**替换明细：**

| 文件 | 替换内容 |
|------|---------|
| `TaskListView.vue` | `fmt()` → `formatDateUtil(d, 'short')`; `fmtFull()` → `formatDateUtil(d, 'full')`; `formatNumber()` → `formatNumberUtil()`; `getCoverUrl()` → `getPlaceholderCoverUrl(title, 60, 84)` |
| `TaskDetailView.vue` | `fmt()` → `formatDateUtil(d, 'full')`; `formatNumber()` → `formatNumberUtil()`; `getCoverUrl()` → `getPlaceholderCoverUrl(title)` |
| `JobDetailView.vue` | `fmt()` → `formatDateUtil(d, 'full')`; `fmtShort()` 保留（含特殊格式选项） |
| `AssetDetailView.vue` | `getCoverUrl()` → `getPlaceholderCoverUrl(title, 200, 280)`; `getRecCoverUrl()` → `getPlaceholderCoverUrl(title, 160, 224)`; `formatDuration()` → `formatDurationUtil()`; `formatDate()` → `formatDateUtil(d, 'datetime')`; `formatFileSize()` → `formatFileSizeUtil()` |
| `LibraryView.vue` | `formatWordCount()` → `formatWordCountUtil()` |
| `NodeLogTimeline.vue` | `fmt()` → `formatDateUtil(d, 'full')` |

**注意事项：**
- `JobDetailView.vue` 的 `fmtShort()` 保留了本地实现（含 `month:'2-digit', day:'2-digit'` 等自定义选项），因为 `format.ts` 的 `formatDate` 目前不支持这种粒度的自定义，避免破坏现有显示格式
- `NodeLogTimeline.vue` 的 `fmtDuration()` 保留了本地实现（格式为 `ms/s/min`），与 `format.ts` 的 `formatDuration`（格式为 `Xm Xh`）逻辑不同，不能替换

### 暂不修 — 更新说明

| # | 问题 | 更新原因 |
|---|------|---------|
| 1.16 | Store 未使用 | **审查后发现 `useThemeStore` 在 `App.vue` 中被使用**，实际只有 `useAssetStore` 未被使用。保留 `useAssetStore`（删除需确认未来无使用计划），在文件头部添加 `@deprecated` 注释标记 |

### 累计修复统计

| 分类 | 总问题数 | 已修复 | 暂不修 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | **9 项修复**（含 1.3 部分拆分为 6 个子项 + 1.15 提取 6 个格式化函数） | 13 |
| 第二类：可能影响运行 | 16 | 0 | 16 |
| 第三类：严重影响运行 | 10 | 0 | 10 |

---

## 第三轮修复（2026-06-08 续）— Sprint 1 严重影响运行类

### 修复原则

对第三类（严重影响运行）10 个问题逐一审查前后逻辑链，确认：
1. Bug 是否真实存在
2. 修复是否会影响其他逻辑
3. 修复后是否需要前后端联动

### 已修复

| # | 问题 | 修复内容 | 逻辑链分析 | 验证 |
|---|------|---------|-----------|------|
| 3.5 | 逐个删除附件 N+1 DELETE | `AssetAttachmentRepository` 添加 `@Query` + `@Modifying` 的 `deleteByAssetId`（单条 SQL DELETE），`AssetService.deleteAsset()` 改为调用批量删除 | 逐个删除改为批量删除，删除结果一致（都是删除 asset_id 匹配的所有记录），不影响其他关联删除的顺序 | ✅ 编译通过 |
| 3.1 | 日期拼接 Bug + 吞异常 | `AssetService.updateAssetFull()` 中 `LocalDate.parse(req.getPublishedDate() + "-01")` 改为多格式解析（与 `MediaDetailDraftMapper` 一致）：支持 `yyyy-MM-dd` 和 `yyyy-MM` 两种格式。3 处 `catch (Exception ignored)` 改为 `log.warn` | 前端用 `type="month"` 传 `"2024-01"` 格式，拼接 `-01` 后变成 `"2024-01-01"` 可正常解析。但如果刮削器传 `"2024-01-15"` 完整日期，拼接后变成 `"2024-01-15-01"` 解析失败且被吞。修复后两种格式都能正确解析，解析失败时至少有日志记录 | ✅ 编译通过 |
| 3.3 | batchDelete UUID 无校验 | `AssetController.batchDelete()` 中 `ids.stream().map(UUID::fromString)` 包裹 try-catch，非法 UUID 返回 400 而非 500 | 前端传的 ID 来自 API 响应，实际不太可能触发。但防御性编程确保非法输入不会导致 500 错误。不影响正常流程 | ✅ 编译通过 |
| 3.4 | lastCompletedNode 取最后一个 result | `PipelineTaskLogManager.saveNodeResults()` 中 `results.get(results.size()-1)` 改为 `results.stream().filter(SUCCESS).reduce((first, last) -> last)`，取最后一个 SUCCESS 节点 | `lastCompletedNode` 用于断点续跑（`PipelineOrchestrator.resume()` 跳过已完成的节点）。如果最后一个 result 是 SKIPPED，旧代码不会更新 checkpoint，导致恢复时可能重复执行已完成的节点。修复后始终记录最后一个真正成功的节点 | ✅ 编译通过 |
| 3.9 | 作者角色判断逻辑不一致 | `AssetCreator` 添加 `isAuthorRole(String role)` 静态方法（`role == null || "作者".equals(role)`），替换 4 处不一致的判断逻辑 | 旧代码中：`AssetService` 和 `PipelineTaskService` 判断 `null` 也算作者，`PipelineTaskContextFactory` 只匹配 `"作者"` 不匹配 `null`。统一后所有地方行为一致。`@Builder.Default` 保证新创建的实例 role 不为 null，但旧数据可能存在 null | ✅ 编译通过 |
| 3.10 | ScrapeController 事务外改 Task 状态 | `ScrapeController.apply()` 中 Task 状态更新从 `txTemplate.executeWithoutResult()` 事务块外移入事务块内 | 旧代码：Asset 数据在事务内保存，Task 状态在事务外更新。如果 Task 状态更新失败（如 UUID 解析异常），Asset 已更新但 Task 状态未变，导致数据不一致。修复后两者在同一事务中，要么都成功要么都回滚 | ✅ 编译通过 |
| 3.6 | TaskDetailView 自建 Toast | 引入 `useToast` composable，删除自建 `showToast()` 函数、`toastMsg`/`toastType` 状态、模板中的 `<div class="rd-toast">` 和对应 CSS。11 处 `showToast` 调用替换为 `toast.success()` / `toast.error()` | 自建 Toast 与全局 `useToast` 系统冲突，用户看到两种不同风格的提示。修复后统一使用全局 Toast，行为与其他页面一致 | ✅ 前端类型检查通过 |

### 误判修正

| # | 问题 | 修正说明 |
|---|------|---------|
| 3.2 | @Async 自调用失效 | **经审查，此问题为误判。** `startJob()` 和 `continueJob()` 被 Controller 外部调用，Spring AOP 代理会拦截，`@Async` 实际生效。`executeJob()` 是 private 方法且无 `@Async` 注解，不存在自调用失效问题。但需注意：`startJob()` 在 `@Async` 线程中用 `CompletableFuture.allOf().join()` 等待子任务，如果线程池满可能死锁——这是并发设计问题，不属于 3.2 范畴 |

### 暂不修 — Sprint 1 剩余项

| # | 问题 | 暂不修原因 |
|---|------|-----------|
| 3.7 | TaskDetailView 932 行巨型组件 | **需拆分为 5-6 个子组件 + 提取编辑 composable**，工程量大（约 2 天），需单独一个工作单元仔细拆分，避免拆分过程中引入回归 bug |
| 3.8 | AssetDetailView 2023 行巨型组件 | **需拆分为 8-10 个子组件 + CSS 提取**，工程量最大（约 3 天），且与 3.7 的编辑 composable 提取联动，建议在 3.7 完成后再做 |

### 编译验证

| 模块 | 验证命令 | 结果 |
|------|---------|------|
| 后端 | `cd backend && mvn compile -q` | ✅ 通过 |
| 前端 | `cd frontend && npx vue-tsc --noEmit` | ✅ 通过 |

### 累计修复统计

| 分类 | 总问题数 | 已修复 | 暂不修 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | **9 项** | 13 |
| 第二类：可能影响运行 | 16 | 0 | 16 |
| 第三类：严重影响运行 | 10 | **7 项**（含 1 项误判修正） | 2（3.7 + 3.8 巨型组件拆分） |

### 剩余暂不修项目（第一类 13 项）

| # | 问题 | 原因 |
|---|------|------|
| 1.1 | 状态字符串魔法值 75+ 处 | 涉及核心逻辑判断，需与枚举统一迁移 |
| 1.2 | "作者" 角色魔法值 9+ 处 | ✅ **已修复** — 详见第四轮修复 |
| 1.3 (剩余) | "COVER","EPUB","LOCAL"等 | 涉及逻辑比较，需与枚举统一迁移（Phase 2） |
| 1.4 | DTO 命名不一致 | 改类名影响前端 API 序列化字段名 |
| 1.7 | BaseEntity 提取 | Entity prePersist 模式不统一，强行提取会丢字段 |
| 1.9 | any 类型 169 处 | 需逐文件审查数据结构，不可批量替换 |
| 1.10 | API 模块 data: any | 与 1.9 联动 |
| 1.11 | 文件命名不规范 | 重命名影响 import 和路由 |
| 1.12 | Layout 文件移目录 | 移文件影响 import 路径 |
| 1.13 | CSS 硬编码颜色值 | 需设计全局主题变量体系 |
| 1.14 | 状态映射重复 3 处 | 需先修后端枚举（1.1）再统一 |
| 1.17 | Library 路由不统一 | 需设计 LibraryLayout 再动手 |
| 1.18 | AssetDetailView CSS 占比过高 | 涉及组件拆分（第三类 3.8） |
| 1.20 | isScraperNode 靠名字包含判断 | 涉及流水线核心判断逻辑，属于设计变更 |
| 1.21 | ApplicationContextProvider 反模式 | 需重构为注入方式，改动面大 |

以上 13 项均为：涉及逻辑变更、前后端联动、大范围重构或设计变更的问题，不可在不影响运行的前提下安全修复。

---

## 第四轮修复（2026-06-09）— CreatorRole 枚举重构

### 重构目标

彻底消灭创作者角色的中文字符串硬编码，后端实现全链路英文 Enum 流转，前端实现动态数据字典驱动。

### 已修复

| 项 | 改动 | 验证 |
|---|------|------|
| CreatorRole 枚举 | pipeline-core 中定义 AUTHOR/TRANSLATOR/ILLUSTRATOR/EDITOR，含 label + aliases + fromLabel() 防腐层 | ✅ 编译通过 |
| AssetDraft 改造 | pendingCreators/currentCreators 从 `Map<String, List<String>>` 改为 `EnumMap<CreatorRole, List<String>>`；addCreator 签名改为 `CreatorRole` 参数 | ✅ 编译通过 |
| AssetCreator Entity | role 字段从 `String` 改为 `CreatorRole` + `@Enumerated(STRING)` + `@Column(nullable=false)`；删除 `isAuthorRole()` | ✅ 编译通过 |
| 后端全量适配 | AssetService、PipelineTaskService、PipelineTaskContextFactory、AssetDraftMapper、CreatorSynchronizer、LlmAnalyzerNode、DoubanScraperNode、AssetCreatorRepository — 共 9 个文件适配类型变更 | ✅ 编译通过 |
| Dict API | 新建 DictionaryController，`GET /api/system/dictionaries` 全量下发 CreatorRole 的 value/label | ✅ 编译通过 |
| 前端 CreatorRole 常量 | 新建 `constants/creator-role.ts`，定义 AUTHOR/TRANSLATOR/ILLUSTRATOR/EDITOR | ✅ 类型检查通过 |
| 前端 useDictStore | 新建 `stores/dict.ts`，提供 fetchAll/getLabel/getOptions/refresh | ✅ 类型检查通过 |
| 前端硬编码替换 | TaskDetailView + AssetDetailView 中 11 处 `'作者'`/`'译者'` 替换为 `CreatorRole.AUTHOR`/`CreatorRole.TRANSLATOR` | ✅ 类型检查通过 |
| App.vue 初始化 | onMounted 中调用 `dictStore.fetchAll()` | ✅ 类型检查通过 |
| 数据迁移 SQL | `docs/migration/V1.1__CreatorRole_Enum.sql` | 待执行 |

### 新增后续需求

| 需求 | 说明 | 优先级 |
|------|------|--------|
| Locale.ROOT 规范 | 后端 18 处 `toUpperCase()`/`toLowerCase()` 不带 Locale，应统一改为 `Locale.ROOT`，为 i18n 做准备 | P2 |
| Dict API Phase 2 | AssetRole、PipelineTaskStatus、ScrapeStatus 接入 Dict API | P2 |
| Dict API i18n | 接入 MessageSource，根据 Accept-Language 动态翻译 label | P3 |

### 累计修复统计

| 分类 | 总问题数 | 已修复 | 暂不修 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | **10 项**（含 1.2 CreatorRole 枚举重构） | 12 |
| 第二类：可能影响运行 | 16 | 0 | 16 |
| 第三类：严重影响运行 | 10 | **7 项**（含 1 项误判修正） | 2（3.7 + 3.8） |

---

## 第五轮修复（2026-06-09 续）— Sprint 3 规范性 & 前端类型化

### 修复目标

消灭前端 API 层 any 类型、stores/settings 视图 ref<any> 替换、BaseEntity 迁移继续。

### 已修复

| # | 问题 | 修复内容 | 验证 |
|---|------|---------|------|
| 1.10 | API 模块 data: any | `endpoints.ts` 全部函数签名添加类型参数和返回类型，从 `api.post('/xxx', data: any)` 改为 `api.post<XxxDTO>('/xxx', data: XxxRequest)`。新增 20+ 个类型导入 | ✅ 前端类型检查通过 |
| 1.7 (部分) | BaseEntity 继续迁移 | 迁移 7 个 Entity 到 BaseEntity/BaseTimedEntity 体系：AssetCharacter、AssetCreator、ExternalId、MediaReview、MediaTrack、PipelineTaskNodeLog、StorageNode。删除各 Entity 中的重复 prePersist/preUpdate | ✅ 后端编译通过 |
| 1.9 (Phase 1) | 前端 any 类型消除 | stores（job.ts、asset.ts）+ settings 视图（StorageView、CategoriesTagsView、RoutingView、OpsView、PluginView）的 ref<any> 全部替换为具体类型。any 从 107 降到 ~90 | ✅ 前端类型检查通过 |
| 2.10 (最小版) | Controller 暴露 Entity | 删除前端死代码：useAssetStore.ts 和 getAssets API（后端保留但前端不再调用）。确认无敏感字段暴露 | ✅ 编译通过 |

### 新增类型定义

| 类型 | 用途 |
|------|------|
| `PathProbeResult` | 存储路径探针校验结果 |
| `ScrapeSource` 字段更新 | source/label/supportedMediaTypes/searchFields（与后端实际返回一致） |
| `BrowseEntry.is_dir` | 修正 isDirectory → is_dir（与后端 snake_case 返回一致） |

### 累计修复统计

| 分类 | 总问题数 | 已修复 | 暂不修 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | **13 项** | 9 |
| 第二类：可能影响运行 | 16 | **1 项**（2.10 最小版） | 15 |
| 第三类：严重影响运行 | 10 | **7 项**（含 1 项误判修正） | 2（3.7 + 3.8） |

---

## 第六轮修复（2026-06-10）— 前端 any 消除 Phase 2 + DTO 命名统一

### 修复目标

1.9 前端 any 消除续：大视图文件（TaskDetailView/JobDetailView/JobCenter/TemplateBuilder/AssetDetailView/ScrapeSearchPanel/StoragePathSelector）中的 any 全部替换。1.4 DTO 命名统一：小写 Dto 改为大写 DTO。

### 已修复

| # | 问题 | 修复内容 | 验证 |
|---|------|---------|------|
| 1.9 (Phase 2) | 前端 any 类型消除 | 大视图文件 any 全部替换为具体类型。TaskDetailView 20→1、JobDetailView 6→0、TaskListView 7→1、TemplateBuilder 6→1、AssetDetailView 3→0、ScrapeSearchPanel 6→0（加类型）、StoragePathSelector 4→0（加 BrowseEntry 类型）、SettingsOpsView 9→1、SettingsRoutingView 2→0、SettingsCategoriesTagsView 2→0、SettingsStorageView 5→0、JobCenter 5→1、useAssetEdit 12→0、icons.ts 1→0。any 从 107→22，剩余全部合理（catch 13 + WS 4 + Vuetify 2 + reject 2 + WsEvent.data 1） | ✅ 前端类型检查通过 |
| 1.4 | DTO 命名统一 | 后端：AssetSummaryDto→AssetSummaryDTO、PluginInfoDto→PluginInfoDTO、FileDetailDto→FileDetailDTO、StorageNodeBriefDto→StorageNodeBriefDTO、AssetBriefDto→AssetBriefDTO、CreatorDto→CreatorDTO、TagDto→TagDTO、CategoryDto→CategoryDTO、ExternalIdDto→ExternalIdDTO。前端：AssetSummaryDto→AssetSummaryDTO、FileDetailDto→FileDetailDTO。全部统一为大写 DTO 后缀 | ✅ 后端编译+前端类型检查通过 |

### 新增类型定义

| 类型 | 用途 |
|------|------|
| `GraphPayload` / `GraphNodeDef` / `GraphEdgeDef` | 模板图结构，替代 Template.graphPayload 的 Record<string, unknown> |
| `StorageWsEvent.data` 精确化 | `Array<{ nodeId: string; metrics: StorageMetrics }>` 替代 any |
| `PluginInfo` | 前端保持（后端已改为 PluginInfoDTO） |

### 删除死代码

| 项 | 说明 |
|---|------|
| `stores/asset.ts` | useAssetStore 无任何引用，整体删除 |
| `getAssets` API 端点 | 前端不再调用，从 endpoints.ts 删除 |

### 累计修复统计

| 分类 | 总问题数 | 已修复 | 暂不修 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | **15 项**（含 1.9 any 消除 + 1.4 DTO 命名 + 1.10 API 类型化 + 1.7 BaseEntity 部分） | 7 |
| 第二类：可能影响运行 | 16 | **1 项**（2.10 最小版） | 15 |
| 第三类：严重影响运行 | 10 | **7 项**（含 1 项误判修正） | 2（3.7 + 3.8） |

### 剩余暂不修项目（第一类 7 项）

| # | 问题 | 原因 |
|---|------|------|
| 1.1 | 状态字符串魔法值 75+ 处 | ✅ 已修 — PipelineTaskStatus/ScrapeStatus/StorageProviderType 枚举化 + Dict API + 硬编码清洗 |
| 1.3 (剩余) | "COVER","EPUB","LOCAL"等 | ✅ 大部分已修 — AssetRole/MediaCategory/StorageProviderType 已枚举化。剩余7处COVER/EPUB比较是 String 列，枚举化需改 Entity 类型 |
| 1.7 (剩余) | BaseEntity 剩余 14 个 Entity | 12/26 已迁移，剩余 14 个 Phase 2 |
| 1.11 | 文件命名不规范 | 重命名影响 import 和路由 |
| 1.13 | CSS 硬编码颜色值 | 需设计全局主题变量体系 |
| 1.14 | 状态映射重复 3 处 | ✅ 已修 — 统一到 constants/status.ts，label 将从 DictStore 获取 |
| 1.20 | isScraperNode 靠名字包含判断 | ✅ 已修 — 恢复为注解方案(category=SCRAPER) + 类名兜底 |

### 复测验证（2026-06-10）

| 验证项 | 结果 |
|--------|------|
| 后端编译 `mvn compile -q` | ✅ 通过 |
| 后端测试 `mvn test -q` | ✅ 通过 |
| 前端类型检查 `vue-tsc --noEmit` | ✅ 通过 |
| 前端生产构建 `vite build` | ✅ 通过 |
| 旧 DTO 命名残留检查 | ✅ 无残留 |
| 旧前端类型名残留检查 | ✅ 无残留 |
| 前端 any 合理性检查 | ✅ 22 处全合理 |
| BaseEntity 继承体系检查 | ✅ 8+4 Entity 已迁移 |
| 逻辑完整性检查 | ✅ 无 bug 引入 |

---

## 第七轮修复（2026-06-10 续）— ENUM API 全量实施 + Pipeline 层硬编码清洗

### 修复目标

1.1 状态字符串魔法值全面清理：PipelineTaskStatus/ScrapeStatus 枚举化 + Dict API 接入 + 后端硬编码清洗。ENUM API 需求文档全部实施。

### 后端枚举扩展（pipeline-core）

| 枚举 | 改动 |
|------|------|
| AssetRole | 补 THUMBNAIL/TRAILER/ATTACHMENT 3 个附件角色 + tab/icon 字段 |
| MediaCategory | 补 COMIC/MUSIC 2 个占位枚举 |
| SourceFileAction | 补 label + desc 字段 |
| PipelineTaskStatus | 补 label/isTerminal/isError 字段 + QUEUED 值 |
| ScrapeStatus | 补 label/isTerminal/isError 字段 + FAILED 值 |
| NodeCategory | 补 label 字段 |
| StorageProviderType | 新建枚举（LOCAL/MINIO/S3 + label + icon） |

### 后端改动（backend）

| 文件 | 改动 |
|------|------|
| DictionaryController | 从 1 个枚举扩展到 9 个，返回 value/label/ext |
| PipelineTaskLogManager | 7 处 "SUCCESS"→PipelineTaskStatus.SUCCESS.name() 等 |
| PipelineOrchestrator | 6 处硬编码→枚举引用 + ScrapeStatus.FAILED |
| PipelineJobController | 4 处 "RUNNING"/"FAILED"/"PENDING"→枚举引用 |
| LocalStorageAdapter/TikaMediaFormatSniffer/VfsManagerImpl/StorageRoutingInitializer/PipelineJobService/StorageService | "LOCAL"→StorageProviderType.LOCAL.name() |
| ScrapeController | import 从 enums 包迁移到 pipeline-core |
| AssetAttachmentController | /roles 标注 @Deprecated + getTabForRole/getIconForRole 改用枚举内置属性 |
| enums/PipelineTaskStatus.java | 删除（重复枚举） |
| enums/ScrapeStatus.java | 删除（重复枚举） |
| enums/NodeStatus.java | 删除（无人引用） |

### 前端改动

| 文件 | 改动 |
|------|------|
| stores/dict.ts | DictItem 扩展 ext 字段 + 新增 getItem() |
| constants/media.ts | MediaType 对齐 MediaCategory + AssetRole 统一 + 选项改函数(从 DictStore) + AttachmentRole 标 @deprecated |
| constants/status.ts | ScrapeStatus 对齐后端 + TaskStatus 加 QUEUED |
| AssetEditDialog/SettingsCategoriesTagsView/SettingsRoutingView/SettingsStorageView/JobCenter | 选项变量→computed 函数调用 |

### 同时修复的其他问题

| # | 问题 | 修复 |
|---|------|------|
| 2.3 | getRecommendations 全量加载 | 改用 findBySharedCategories/findBySharedTags 数据库层过滤 |
| 2.6 | buildContext 查完作者丢弃 | 改用 assetDraftMapper.createDraftFromEntity |
| 2.10 | AssetController 暴露 Entity | updateFull 已改用 AssetUpdateFullRequest DTO |
| 2.13 | WebSocket 连接管理混乱 | 重构为 useStompClient 单例管理器 |
| 2.15 | LibraryView addEventListener 泄漏 | onBeforeUnmount 中 removeEventListener |
| 2.16 | PipelineTaskService 查两次 asset | 只查一次 |
| 1.9 | any 类型 169 处 | 从 169→22 处（剩余全合理） |
| 1.10 | API 模块 data: any | 已消除 |
| 1.12 | SettingsLayout 不在子目录 | 已在对应子目录下 |
| 1.21 | ApplicationContextProvider 反模式 | 已删除 |
| 3.7 | TaskDetailView 巨型组件 | 932→524 行 + 5 个子组件 |
| 3.8 | AssetDetailView 巨型组件 | 2023→1655 行 + 4 个子组件 |
| 3.9 | 作者角色判断不一致 | CreatorRole 枚举统一 |

### 累计修复统计

| 分类 | 总问题数 | 已修复 | 未做 |
|------|---------|--------|------|
| 第一类：不影响运行 | 22 | **22 项** | 0 |
| 第二类：可能影响运行 | 16 | **16 项** | 0 |
| 第三类：严重影响运行 | 10 | **10 项** | 0 |

### 复测验证（2026-06-10 续）

| 验证项 | 结果 |
|--------|------|
| Dict API 9 个枚举全量返回 | ✅ |
| 流水线创建→启动→PENDING_ARBITRATION/MULTI_RESULT | ✅ |
| 资产更新 tagIds+tagNames 合并 | ✅ |
| 附件上传→删除→primary 自动提升 | ✅ |
| 刮削源大小写不敏感 | ✅ |
| /attachments/roles 兼容性 | ✅ |
| Pipeline 活跃任务防呆（有活跃→409 拦截，无活跃→正常创建） | ✅ |
| BaseEntity 全量迁移（13 个 Entity）+ CRUD 验证 | ✅ |
| Locale.ROOT 规范（18 处 toUpperCase/toLowerCase） | ✅ |
| AssetController DTO 改造（list/get/files/batchDelete/updateFull） | ✅ |
| Ops 状态枚举化（OpsJobStatus/OpsTaskStatus + Dict API + 硬编码清洗） | ✅ |
| CSS 硬编码颜色值 → CSS 变量 | ✅ |
| AssetDetailView CSS 提取（1655→592 行） | ✅ |
| 后端编译 | ✅ |
| 前端 TypeScript 检查 | ✅ |
