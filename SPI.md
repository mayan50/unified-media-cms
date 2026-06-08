# 晋江刮削插件 & 搜索功能 — 实现方案

## 一、现有架构

| 组件 | 路径 | 说明 |
|------|------|------|
| `ScraperSearchProvider` | `pipeline-core/spi/ScraperSearchProvider.java` | 搜索SPI接口，已存在 |
| `SearchProviderRegistry` | `backend/plugin/SearchProviderRegistry.java` | 搜索Provider注册中心，按source和mediaType查找 |
| `ScraperSearchRequest` | `pipeline-core/ScraperSearchRequest.java` | 搜索请求基类（query/title/author/year），支持子类扩展 |
| `ScraperSearchResult` | `pipeline-core/ScraperSearchResult.java` | 统一搜索结果（AssetDraft + MediaDetailDraft + extraData） |
| `SearchFieldDef` | `pipeline-core/SearchFieldDef.java` | 动态表单字段定义（key/label/type/required/placeholder/options） |
| `DoubanScraperNode` | `backend/nodes/scraper/DoubanScraperNode.java` | 豆瓣刮削节点，参考模板 |
| `ScrapeController` | `backend/controller/ScrapeController.java` | REST端点：search / sources / apply / resume |
| `ScrapeStatus` | `pipeline-core/ScrapeStatus.java` + `backend/enums/ScrapeStatus.java` | 刮削数据状态枚举 |
| `ArbitrationRequiredException` | `pipeline-core/ArbitrationRequiredException.java` | 仲裁异常，多结果时抛出 |
| `DataWriterNode` | `pipeline-core/DataWriterNode.java` | 数据写入标记接口，用于判断重跑逻辑 |
| `AssetDraft.DataSource` | `pipeline-core/AssetDraft.java` 内部枚举 | PIPELINE / MANUAL，手动搜索标记 |

---

## 二、核心设计决策

### 2.1 搜索参数：基类继承 vs Map

**方案**：`ScraperSearchRequest` 基类 + 子类扩展

- 基类已含 query / title / author / year，覆盖大部分场景
- 晋江直接用基类（名称+作者精确搜索）
- 豆瓣可继承加 `isbn` 字段
- 比Map方案更规范化，插件开发者通过 `getSearchFields()` 声明表单，前端动态渲染

### 2.2 刮削状态：status + scrapeStatus 双字段

- `Task.status` / `TaskNodeLog.status`：节点整体执行状态（PENDING / RUNNING / SUCCESS / FAILED / SKIPPED / NO_DATA）
- `Task.scrapeStatus` / `TaskNodeLog.scrapeStatus`：刮削数据状态（NO_DATA / SINGLE_RESULT / MULTI_RESULT / ARBITRATION_RESOLVED）

两者独立不冲突，例如：
- status=SUCCESS, scrapeStatus=NO_DATA → 节点执行成功但没搜到数据
- status=FAILED, scrapeStatus=MULTI_RESULT → 不会出现，多结果是暂停不是失败
- status=RUNNING, scrapeStatus=PENDING → 正在执行中

### 2.3 多刮削节点决策逻辑

流水线中可能配置多个刮削节点（晋江、豆瓣、起点、亚马逊），执行策略：

1. **串行执行所有刮削节点**，每个节点结果记录 `scrapeStatus`
2. 如果某个节点精确命中（SINGLE_RESULT）→ 使用该结果，后续刮削节点跳过
3. 如果某个节点多结果（MULTI_RESULT）→ 暂不停，继续执行后续刮削节点
4. **全部搜完后决策**：
   - 有任意一个 SINGLE_RESULT → 用之，任务成功
   - 全部 NO_DATA → 设 scrapeStatus=NO_DATA，任务标记为待处理
   - 全部 MULTI_RESULT（无精确命中）→ 任务暂停仲裁（PENDING_ARBITRATION），展示所有候选
   - 混合（有NO_DATA有MULTI_RESULT）→ 暂停仲裁，展示有结果的候选

### 2.4 PENDING_ARBITRATION 线程释放

- 抛出 `ArbitrationRequiredException` 后，线程立即释放，不阻塞
- 任务状态设为 PENDING_ARBITRATION，等待手动操作
- 手动搜索/仲裁后，通过 `/api/scrape/tasks/{taskId}/resume` 触发续跑

### 2.5 断点续跑策略

手动搜索/仲裁后，判断是否需要重跑：

- **如果能确定断点位置**（`lastCompletedNode` 有值）→ 从断点后续跑（C方案），跳过已成功的刮削节点
- **如果无法确定断点** → 携数据重跑（B方案），跳过所有刮削节点，不覆盖手动数据

判断是否需要重跑的依据：**后续节点是否实现了 `DataWriterNode`**
- 有 DataWriterNode（如 ArchiveNode 写入文件、FormatConverterNode 转换格式）→ 需要重跑以触发文件写入
- 没有 DataWriterNode → `/api/scrape/apply` 已直接更新数据库，不需要重跑

### 2.6 手动数据优先级

- 手动搜索/仲裁后，`AssetDraft.dataSource = MANUAL`
- 刮削节点检查此标记，MANUAL 时跳过不覆盖
- 重跑时同样跳过刮削节点

### 2.7 评论数据

- 晋江可抓取评论数据，通过 `AssetDraft.pendingReviews` 影子字段落库
- 目录/章节数据以本地解析为准，不刮削

---

## 三、功能清单

### 3.1 后端 — pipeline-core

| # | 任务 | 说明 |
|---|------|------|
| 1 | `ScraperSearchRequest` 子类扩展验证 | 确认基类字段够用，不够用时插件自行继承扩展 |
| 2 | `AssetDraft` 增加 `pendingReviews` 影子字段 | 刮削评论数据落库，`AssetSyncService` 中增加评论同步逻辑 |
| 3 | `ScrapeStatus` 枚举增加 `PENDING` / `RUNNING` | pipeline-core 和 backend/enums 两处同步更新 |
| 4 | `NodeStatus` 枚举增加 `PENDING_ARBITRATION` | pipeline-core 和 backend/enums 两处同步更新 |

### 3.2 后端 — 晋江插件 (`backend/plugins/jjwxc-scraper`)

| # | 任务 | 说明 |
|---|------|------|
| 5 | 项目骨架 | pom.xml、plugin.yml、入口类，pf4j插件规范 |
| 6 | `JjwxcScraperNode` | 继承 `BaseProcessingNode` + `EntityDataOperator`；搜索页+详情页解析；单结果自动应用；多结果抛 `ArbitrationRequiredException`；零结果设 `ScrapeStatus.NO_DATA` 并写日志 |
| 7 | `JjwxcSearchProvider` | 实现 `ScraperSearchProvider`；source="jjwxc"，supportedMediaTypes={"Book"}；搜索字段定义：title(required) + author(optional)；返回 `List<ScraperSearchResult>` |
| 8 | HTTP客户端 + 页面解析 | Cookie可配置、请求频率限制、UA轮换；搜索页解析（书名、作者、链接、封面）；详情页解析（完整元数据：简介、字数、状态、标签、评论等）；反爬策略（429重试、验证码检测提示） |

### 3.3 后端 — PipelineOrchestrator 改造

| # | 任务 | 说明 |
|---|------|------|
| 9 | 刮削阶段全搜完再决策 | 多个刮削节点串行执行，全搜完后按2.3决策逻辑处理 |
| 10 | `PENDING_ARBITRATION` 线程释放 | 抛 `ArbitrationRequiredException` 后不阻塞线程，任务挂起 |
| 11 | resume 断点续跑逻辑 | 根据 `lastCompletedNode` + `DataWriterNode` 判断续跑策略；手动数据 `dataSource=MANUAL` 时刮削节点跳过 |
| 12 | `scrapeStatus` 写入日志 | 节点执行结果中记录 scrapeStatus，写入 TaskNodeLog 和 Task |

### 3.4 后端 — WebSocket 增强

| # | 任务 | 说明 |
|---|------|------|
| 13 | `scrapeStatusChanged` 事件推送 | 刮削状态变更时通过WS推送至 `/topic/task/{taskId}` 和 `/topic/job/{jobId}` |
| 14 | `PipelineEventListener` 增加方法 | `onScrapeStatusChanged(taskId, jobId, scrapeStatus)` |

### 3.5 前端

| # | 任务 | 说明 |
|---|------|------|
| 15 | `usePipelineWs` composable | 提取 `TaskDetailView.vue` 和 `JobDetailView.vue` 的 `connectWs` 为通用 composable；支持 task 和 job 两种订阅模式 |
| 16 | 搜索按钮 + 搜索面板 | TaskDetailView 编辑按钮右边加搜索图标；弹出搜索面板：选择搜索源 → 动态表单 → 搜索 → 结果列表 |
| 17 | 仲裁面板 | 多结果时显示候选列表供人工选择；选择后调用 `/api/scrape/apply` |
| 18 | WebSocket 实时更新 | 节点日志、状态变更、刮削状态实时推送；前端对应更新UI，无需手动刷新 |
| 19 | API模块补充 | `modules.ts` 增加 `scrapeSearch`、`scrapeSources`、`scrapeApply`、`scrapeResume` 调用 |

---

## 四、数据流

### 4.1 自动刮削流程

```
流水线启动 → 串行执行所有刮削节点
  ├─ 单结果 → 自动应用 → scrapeStatus=SINGLE_RESULT → 继续后续节点
  ├─ 多结果 → 记录候选 → 继续执行后续刮削节点
  ├─ 零结果 → scrapeStatus=NO_DATA → 继续执行后续刮削节点
  └─ 全部刮削节点执行完毕后决策：
       ├─ 有SINGLE_RESULT → 使用该结果 → 任务继续
       ├─ 全部NO_DATA → 任务标记待处理
       └─ 有MULTI_RESULT无SINGLE_RESULT → PENDING_ARBITRATION → 线程释放
```

### 4.2 手动搜索流程

```
用户点击搜索按钮 → 选择搜索源 → 填写搜索表单 → 调用 /api/scrape/search
  → 返回结果列表 → 用户选择 → 调用 /api/scrape/apply
  → 数据写入数据库 → scrapeStatus=ARBITRATION_RESOLVED
  → 判断是否需要重跑（后续有无DataWriterNode）
       ├─ 不需要 → 完成
       └─ 需要 → 调用 /api/scrape/tasks/{taskId}/resume → 断点续跑
```

### 4.3 断点续跑流程

```
resume 触发
  ├─ lastCompletedNode 有值 且 后续有 DataWriterNode → 从 lastCompletedNode 之后继续（C方案）
  │     → 跳过所有刮削节点（dataSource=MANUAL）
  └─ lastCompletedNode 无法确定断点 → 携数据重跑（B方案）
        → 跳过所有刮削节点（dataSource=MANUAL）
        → 不覆盖已手动填充的数据
```

---

## 五、注意事项

1. **先看后干**：实现前先完整阅读相关代码逻辑，理解后再动手
2. **枚举同步**：pipeline-core 和 backend/enums 的枚举保持一致
3. **WebSocket实时性**：所有节点日志、状态变更、刮削状态变更都必须通过WS实时推送，前端无需手动刷新
4. **插件规范化**：搜索表单通过 `SearchFieldDef` 声明，前端动态渲染，方便第三方开发者开发插件
5. **ArchiveNode前置依赖**：ArchiveNode 需要 FormatConverterNode 先转EPUB，节点类型定义的更明晰化留后讨论

---

## 六、当前完成进度（2025-05-29）

### 已完成

| # | 任务 | 状态 | 说明 |
|---|------|------|------|
| 1 | ScrapeStatus/NodeStatus枚举扩展 | ✅ | pipeline-core和backend/enums同步：ScrapeStatus增加PENDING/RUNNING；NodeStatus增加PENDING_ARBITRATION |
| 2 | AssetDraft增加pendingReviews | ✅ | 影子字段+addReview辅助方法+isManualOverride()+DataSource.MANUAL |
| 3 | PipelineOrchestrator改造 | ✅ | run()方法：刮削节点全搜完再决策、SINGLE_RESULT跳过后续刮削、MULTI_RESULT继续搜、全搜完有仲裁则暂停释放线程；resume()方法：断点续跑+携数据重跑；hasDownstreamDataWriter()判断重跑策略 |
| 4 | WebSocket增强 | ✅ | PipelineEventListener增加onScrapeStatusChanged；WebSocketPipelineEventPublisher实现推送；TaskLogManager聚合scrapeStatus时触发事件 |
| 5 | NodeExecutionResult扩展 | ✅ | 增加scrapeStatus字段，兼容旧构造器 |
| 6 | TaskLogManager改造 | ✅ | 记录scrapeStatus到TaskNodeLog、聚合到Task、状态判断含PENDING_ARBITRATION、触发onScrapeStatusChanged事件 |
| 7 | AssetUpdateFullRequest修复 | ✅ | CreatorRef/ExternalIdRef加@AllArgsConstructor |
| 8 | 晋江插件骨架 | ✅ | pom.xml + plugin.properties + JjwxcScraperPlugin入口类 |
| 9 | JjwxcScraperNode | ✅ | BaseProcessingNode+EntityDataOperator；searchJjwxc搜索页解析；fetchDetail详情页解析；单结果自动应用；多结果抛ArbitrationRequiredException；零结果返回空不抛异常；Cookie可配置；UA轮换 |
| 10 | JjwxcSearchProvider | ✅ | 实现ScraperSearchProvider接口；source=jjwxc；supportedMediaTypes=Book；搜索字段定义(title+author) |
| 11 | ScrapeController | ✅ | 四个端点：POST /search、GET /sources、POST /apply、POST /tasks/{taskId}/resume；apply合并搜索结果到资产；resume触发断点续跑 |
| 12 | 前端API模块 | ✅ | modules.ts增加scrapeSearch/scrapeSources/scrapeApply/scrapeResume |
| 13 | usePipelineWs composable | ✅ | 提取connect/disconnect为通用composable；支持WsEvent类型（含scrapeStatusChanged） |
| 14 | TaskDetailView WS重构 | ✅ | 使用usePipelineWs替换内联stomp代码；处理scrapeStatusChanged事件 |
| 15 | JobDetailView WS重构 | ✅ | 使用usePipelineWs替换内联stomp代码；处理scrapeStatusChanged事件 |
| 16 | 前端搜索按钮+面板 | ✅ | 搜索按钮（编辑按钮旁）；搜索面板Dialog：选源→动态表单→搜索→结果列表→点击应用 |

### 未完成 / 需要后续处理

---

## 七、未完成功能清单

### 7.1 前端构建验证

**问题**：前端代码已编写但未能成功运行 `npm run build` 或 `npx vue-tsc --noEmit` 进行类型检查和构建验证（Bash工具环境问题导致无法获取输出）。

**需要做的事**：
- 在本地终端手动执行 `cd frontend && npm run build` 确认无编译错误
- 修复任何 TypeScript 类型错误
- 确认搜索面板Dialog在实际浏览器中渲染正常

### 7.2 ScrapeController.apply 的完整数据流

**问题**：当前 `/api/scrape/apply` 端点的实现中，搜索结果到资产的映射是通过 `AssetUpdateFullRequest` 手动转换的，但这个过程不够健壮：
- `ScraperSearchResult` 中的 `AssetDraft` 数据和 `AssetUpdateFullRequest` 字段映射可能不完整
- 评论数据（`pendingReviews`）未在 apply 中处理

**需要做的事**：
1. 完善 apply 端点的数据映射逻辑，确保所有 ScraperSearchResult 字段正确映射
2. 增加 pendingReviews 的处理：如果搜索结果 AssetDraft 中有 pendingReviews，也要同步到数据库
3. 增加 MediaDetailDraft 字段的完整映射（目前只处理了 BookDetailDraft 的部分字段）
4. 考虑是否应该直接使用 AssetSyncService 而非 AssetService.updateAssetFull，这样可以通过影子字段机制自动同步

**详细需求**：
```java
// apply 端点的理想流程：
// 1. 从 ScraperSearchResult 构建 AssetDraft（含 pendingReviews、pendingCreators 等）
// 2. 标记 dataSource = MANUAL
// 3. 调用 AssetSyncService.sync(draft, assetId) 统一同步所有影子字段
// 4. 更新 Task 的 scrapeStatus = ARBITRATION_RESOLVED
// 5. 判断是否需要重跑（hasDownstreamDataWriter）
// 6. 如果需要重跑，触发 resume
```

### 7.3 ScrapeController.resume 的完整实现

**问题**：当前 `/api/scrape/tasks/{taskId}/resume` 只是更新了 Task 状态，没有实际触发 Pipeline 重新执行。注释了 `// TODO: Trigger pipeline resume via FileTaskLifecycleManager`。

**需要做的事**：
1. 在 `FileTaskLifecycleManager` 中增加 `resumeTask(UUID taskId)` 方法
2. 该方法需要：
   - 从 Task 和 TaskNodeLog 中恢复 PipelineTaskContext
   - 调用 `PipelineOrchestrator.resume()` 传入正确的参数（executionPlan、graphNodes、sortedNodeIds、nodeMap、context、lastCompletedNode）
   - 处理 resume 结果（更新 TaskNodeLog、触发 WS 事件）
3. 在 ScrapeController.resume 中注入 FileTaskLifecycleManager 并调用

**详细需求**：
```java
// FileTaskLifecycleManager.resumeTask(UUID taskId)
// 1. 查询 Task，获取 jobId
// 2. 从 Job 配置中重建 executionPlan、graphNodes、sortedNodeIds、nodeMap
// 3. 从 Asset 重建 AssetDraft，标记 dataSource=MANUAL
// 4. 调用 orchestrator.resume(plan, graphNodes, sortedNodeIds, nodeMap, context, task.lastCompletedNode)
// 5. 将结果通过 taskLogManager.persist 写入
// 6. 更新 Task 状态
```

### 7.4 PipelineOrchestrator 与 FileTaskLifecycleManager 的集成

**问题**：当前 Orchestrator 的 `run()` 和 `resume()` 方法签名与 `FileTaskLifecycleManager` 的调用方式需要对齐。需要确认：
- `executionPlan` 的构建方式（从 Job 配置中解析节点列表）
- `graphNodes` 和 `sortedNodeIds` 的来源
- `PipelineTaskContext` 的初始化（AssetDraft、DetailDraft 的构建）

**需要做的事**：
1. 检查 `FileTaskLifecycleManager` 现有的 `executeTask` 方法如何构建这些参数
2. 确保 `Orchestrator.run()` 的签名与调用方一致
3. 确保 `Orchestrator.resume()` 能正确从 Task 恢复上下文

### 7.5 晋江刮削的页面解析准确性

**问题**：JjwxcScraperNode 的 CSS 选择器是基于推测写的，未经实际测试验证。晋江的 HTML 结构可能有变化，选择器可能不准确。

**需要做的事**：
1. 实际访问晋江搜索页和小说详情页，确认 CSS 选择器
2. 特别需要确认的页面元素：
   - 搜索结果列表：`table.cy_table tr[id^=tr_]` 是否正确？
   - 详情页标题：`h1, .novel_title, .book_title`
   - 详情页简介：`.novel_intro, .book_intro, #novel_intro, .intro`
   - 详情页封面：`img.novel_cover, .book_cover img, .novelimg img`
   - 详情页标签：`.novel_tag a, .book_tag a, .tag_list a`
   - 详情页状态：`.novel_status, .book_status, .novelinfo_status`
3. 晋江可能有反爬措施（验证码、IP限制等），需要：
   - 检测验证码页面并提示用户
   - 实现 429 Too Many Requests 的重试策略（指数退避）
   - 记录被限制的日志到 TaskNodeLog

**详细需求**：
```
反爬策略细节：
- 请求频率：每次请求间隔 2-5 秒（随机）
- 429 处理：指数退避重试，最多 3 次，间隔 5s/15s/45s
- 验证码检测：检查响应中是否包含验证码相关关键词，如包含则：
  - 抛出特定异常，状态标记为 PENDING_ARBITRATION
  - 日志输出提示用户配置 Cookie
- Cookie 配置：通过节点配置的 cookie 字段传入
- UA 轮换：已有 3 个 UA，可继续扩充
```

### 7.6 仲裁面板（多结果人工选择）的前端完善

**问题**：当前搜索面板已实现基本功能，但仲裁场景（流水线执行中遇到多结果暂停）的前端展示需要额外处理。

**需要做的事**：
1. TaskDetailView 中，当 `task.scrapeStatus === 'MULTI_RESULT'` 且 `task.status === 'PENDING_ARBITRATION'` 时，自动弹出仲裁面板
2. 仲裁面板展示所有候选结果，让用户选择一个
3. 用户选择后调用 `scrapeApply`，然后调用 `scrapeResume`
4. 仲裁面板的 UI 设计：
   - 候选列表展示：封面缩略图 + 标题 + 作者 + 简介（截断）+ 来源标记
   - 每个候选有"选择"按钮
   - 底部有"跳过"按钮（选择不使用任何搜索结果）
5. WS 实时更新：当 scrapeStatus 变化时，前端自动更新仲裁面板状态

**详细需求**：
```vue
<!-- 仲裁面板状态 -->
const showArbitrationPanel = ref(false)
const arbitrationCandidates = ref<any[]>([])

// 当 task.scrapeStatus === 'MULTI_RESULT' 时自动加载候选
watch(() => task.value?.scrapeStatus, (val) => {
  if (val === 'MULTI_RESULT') {
    loadArbitrationCandidates()
    showArbitrationPanel.value = true
  }
})

// 加载候选：从 TaskNodeLog 的 scrapeStatus 和 logOutput 中解析
async function loadArbitrationCandidates() {
  // 方案1: 从 nodeLogs 中提取 ArbitrationRequiredException 的 candidates 数据
  // 方案2: 调用后端 API 获取缓存的候选
}
```

### 7.7 后端缓存仲裁候选数据

**问题**：当刮削节点抛出 `ArbitrationRequiredException` 时，候选数据（多个搜索结果）需要存储下来，以便用户在前端仲裁面板中查看。

**需要做的事**：
1. 在 Task 或 TaskNodeLog 中增加 `arbitrationData` 字段（JSON），存储多结果候选
2. 在 `ArbitrationRequiredException` 被捕获时，将候选数据序列化存入该字段
3. 增加 API 端点 `GET /api/scrape/tasks/{taskId}/candidates` 返回缓存的候选列表
4. 前端仲裁面板通过此端点获取候选数据

**详细需求**：
```java
// Task 实体增加字段
@Column(columnDefinition = "TEXT")
private String arbitrationData; // JSON 格式存储候选列表

// TaskLogManager 中，当状态为 PENDING_ARBITRATION 时
if ("PENDING_ARBITRATION".equals(nodeResult.status())) {
    // 从 ArbitrationRequiredException 的 context 中提取 candidates
    // 序列化为 JSON 存入 task.setArbitrationData(json)
}

// 新增 API 端点
@GetMapping("/tasks/{taskId}/candidates")
public ResponseEntity<?> getCandidates(@PathVariable UUID taskId) {
    Task task = taskRepository.findById(taskId).orElseThrow();
    if (task.getArbitrationData() == null) return ResponseEntity.ok(List.of());
    // 反序列化 JSON 返回
}
```

### 7.8 SearchProviderRegistry 的完善

**问题**：`SearchProviderRegistry` 需要确认以下方法是否已实现：
- `getBySource(String source)` → `Optional<ScraperSearchProvider>`
- `getProvidersByMediaType(String mediaType)` → `List<ScraperSearchProvider>`
- 自动发现并注册插件中的 ScraperSearchProvider 实现

**需要做的事**：
1. 确认 `SearchProviderRegistry` 的方法签名与 `ScrapeController` 的调用一致
2. 确认 pf4j 插件加载时能自动注册 `ScraperSearchProvider`（可能需要 `@Extension` 注解或手动注册）
3. 如果 `ScraperSearchProvider` 不实现 `ExtensionPoint`，需要在 `Pf4jPluginManager` 中手动扫描和注册

### 7.9 AssetDraft.dataSource 字段的持久化

**问题**：`AssetDraft.dataSource`（MANUAL/PIPELINE）目前只在内存中存在，没有持久化到数据库。如果任务重启，这个标记会丢失。

**需要做的事**：
1. 考虑在 Task 实体中增加 `manualOverride` 布尔字段
2. 或者在 Asset 表中增加 `dataSource` 字段
3. 在 resume 时从持久化数据恢复这个标记

### 7.10 前端搜索面板的细节完善

**需要做的事**：
1. 搜索表单中，`title` 字段默认填入当前资产的名称（已有），`author` 字段默认填入当前资产的作者
2. 搜索结果列表展示更丰富的信息：评分、状态、标签等
3. 点击"应用"后显示确认对话框，列出将被更新的字段
4. 应用成功后刷新任务详情和节点日志
5. 搜索面板的样式优化：结果卡片、高亮选中项、loading 动画

### 7.11 JobDetailView 的搜索支持

**问题**：目前搜索面板只在 TaskDetailView 中实现。JobDetailView 中也有任务列表，可能需要在任务级别支持搜索操作。

**需要做的事**：
1. 在 JobDetailView 的任务列表中，对于 PENDING_ARBITRATION 状态的任务，显示"裁决"按钮
2. 点击"裁决"按钮跳转到 TaskDetailView 或弹出内联仲裁面板
3. 在任务行中显示 scrapeStatus 标记

### 7.12 数据库迁移

**需要做的事**：
1. Task 表增加 `arbitration_data` TEXT 字段
2. Task 表增加 `manual_override` BOOLEAN 字段（可选，见7.9）
3. TaskNodeLog 表已有 `scrape_status` 字段（需确认）
4. 确认所有新枚举值在数据库中兼容（字符串存储，无需迁移）

### 7.13 集成测试

**需要做的事**：
1. 测试单刮削节点精确命中 → 自动应用 → 后续节点正常执行
2. 测试单刮削节点零结果 → scrapeStatus=NO_DATA → 任务标记待处理
3. 测试单刮削节点多结果 → PENDING_ARBITRATION → 线程释放
4. 测试多刮削节点（晋江+豆瓣）→ 第一个多结果但第二个精确命中 → 使用第二个结果
5. 测试多刮削节点全部多结果 → PENDING_ARBITRATION
6. 测试手动搜索 → apply → 判断重跑 → resume
7. 测试 WS 事件推送：scrapeStatusChanged 实时到达前端
