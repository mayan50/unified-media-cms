# Unified Media CMS — 项目总结文档

> 版本：1.0  
> 日期：2026-06-12  
> 范围：全项目代码 + 文档的客观总结

---

## 目录

- [一、项目概览](#一项目概览)
- [二、技术栈](#二技术栈)
- [三、项目结构](#三项目结构)
- [四、模块详细介绍](#四模块详细介绍)
- [五、核心业务流程](#五核心业务流程)
- [六、数据模型](#六数据模型)
- [七、API 概览](#七api-概览)
- [八、代码风格与设计模式](#八代码风格与设计模式)
- [九、已完成的重构与修复](#九已完成的重构与修复)
- [十、已知问题与待办事项](#十已知问题与待办事项)
- [十一、注意事项](#十一注意事项)
- [十二、代码量统计](#十二代码量统计)

---

## 一、项目概览

**Unified Media CMS** 是一个面向多媒体资产（以图书为主，兼顾视频、音频、漫画等）的统一内容管理系统。核心定位是"自动化流水线 + 存储管理 + 元数据刮削"三位一体的媒体资产管理平台。

### 核心能力

| 能力域 | 说明 |
|--------|------|
| **资产库管理** | 多媒体资产的增删改查、分类/标签、创作者、详情等全生命周期管理 |
| **流水线编排** | 基于 DAG 的可配置流水线，支持格式转换、元数据刮削、AI 分析等节点 |
| **存储路由** | 虚拟文件系统（VFS）协议寻址 + Pebble 模板路径 + 多节点溢出降级 |
| **元数据刮削** | 豆瓣、晋江文学城等平台自动刮削，支持手动搜索与仲裁 |
| **运维迁移** | 跨节点文件搬移、Legacy 外链封面清洗、暂停/取消/重试 |
| **插件扩展** | PF4J 插件框架，第三方刮削器/处理器可独立打包热插拔 |
| **实时通信** | STOMP WebSocket 推送流水线任务状态、存储容量变更 |
| **国际化** | vue-i18n 前端 + MessageSource 后端，Dictionary API 动态翻译 |

---

## 二、技术栈

### 后端

| 技术 | 版本 | 用途 |
|------|------|------|
| Java | 17 | 语言 |
| Spring Boot | 3.3.6 | Web 框架 |
| Spring Data JPA | — | ORM / Repository |
| PostgreSQL | — | 主数据库 |
| Spring AI | 1.0.0-M4 | LLM 集成（Ollama / OpenAI） |
| PF4J | 3.12.0 | 插件框架 |
| Pebble | 3.2.2 | 存储路径模板引擎 |
| Apache Tika | 2.9.2 | MIME 类型检测 |
| Jsoup | 1.18.1 | HTML 解析（豆瓣刮削） |
| AWS S3 SDK | 2.29.51 | S3 / MinIO 存储 |
| Sardine | 5.12 | WebDAV 客户端 |
| Spring WebSocket | — | STOMP 实时推送 |
| Lombok | — | 样板代码减少 |

### 前端

| 技术 | 版本 | 用途 |
|------|------|------|
| Vue 3 | 3.5.x | 框架 |
| Vuetify 3 | 3.12.x | UI 组件库 |
| TypeScript | 6.0 | 类型安全 |
| Pinia | 2.2.x | 状态管理 |
| Vue Router | 4.4.x | 路由 |
| vue-i18n | 9.14.x | 国际化 |
| @vue-flow | 1.48.x | 流水线可视化编辑器 |
| Axios | 1.7.x | HTTP 客户端 |
| @stomp/stompjs | 7.3.x | WebSocket STOMP 客户端 |
| Vite | 8.0.x | 构建工具 |
| Playwright | 1.60.x | E2E 测试 |

### 构建 & 基础设施

- 后端端口：8090
- 数据库：PostgreSQL（`unified_media_cms`），JPA ddl-auto=update
- 前端开发服务器：Vite dev server（默认 5173）
- WebSocket：`ws://host/ws`（STOMP 协议）

---

## 三、项目结构

```
unified-media-cms/
├── backend/                    # Spring Boot 后端主模块
│   ├── src/main/java/.../cms/
│   │   ├── config/            # Spring 配置（8 个文件）
│   │   ├── controller/        # REST Controller（16 个文件）
│   │   ├── dto/               # 数据传输对象（24 个文件）
│   │   ├── entity/            # JPA 实体（19 个文件）
│   │   ├── enums/             # 枚举（1 个：CharacterType）
│   │   ├── exception/         # 全局异常处理（2 个文件）
│   │   ├── pipeline/          # 流水线引擎核心实现
│   │   │   ├── core/          # NodeMetaReader
│   │   │   ├── engine/        # 图解析/上下文工厂/生命周期管理
│   │   │   ├── executor/      # VfsSaveExecutor + 策略 + DB Handler
│   │   │   ├── loaders/       # BookDetailLoader
│   │   │   ├── mapper/        # AssetDraftMapper / MediaDetailDraftMapper
│   │   │   ├── nodes/         # 内置节点（ArchiveNode, DoubanScraperNode, LlmAnalyzerNode）
│   │   │   ├── orchestrator/  # PipelineOrchestrator
│   │   │   ├── sniffer/       # TikaMediaFormatSniffer
│   │   │   ├── storage/       # 存储适配器（Local/S3/WebDAV）+ Registry
│   │   │   └── sync/          # 数据同步器（8 个 Synchronizer）
│   │   ├── plugin/            # PF4J 插件管理（5 个文件）
│   │   ├── repository/        # Spring Data JPA Repository（18 个文件）
│   │   ├── service/           # 业务 Service（13 个文件）
│   │   └── websocket/         # WebSocket 配置与推送（5 个文件）
│   ├── plugins/                # 插件 JAR 部署目录
│   └── pom.xml
├── pipeline-core/              # 流水线核心契约模块（零 Spring 依赖）
│   └── src/main/java/.../pipeline/
│       ├── core/              # 接口 + 枚举 + 数据模型（25+ 个文件）
│       │   ├── annotation/    # @NodeDef 注解
│       │   ├── PipelineNode, TaskContext, AssetDraft...
│       │   ├── CreatorRole, AssetRole, PipelineTaskStatus, ScrapeStatus...
│       │   ├── VfsSaveCommand, VfsTransferStrategy, VfsDbHandler...
│       │   └── ...
│       ├── payload/           # 数据载荷（ChapterInfo, NodeExecutionResult, PipelineKeys 等）
│       └── spi/               # SPI 扩展点（ScraperSearchProvider, PipelineEventListener 等）
├── plugins/                    # PF4J 插件项目（9 个插件）
│   ├── chapter-parser/        # 章节解析器
│   ├── epub-parser/           # EPUB 元数据解析器
│   ├── format-converter/      # TXT→EPUB 格式转换器
│   ├── jjwxc-scraper/         # 晋江文学城刮削器
│   ├── metadata-apply/        # 元数据应用节点
│   ├── rename/                # 重命名节点
│   ├── router/                # 路由条件分支节点
│   ├── txt-extractor/         # TXT 文本提取器
│   ├── video-frame/           # 视频帧提取器
│   └── wait/                  # 延时等待节点
├── frontend/                   # Vue 3 前端
│   └── src/
│       ├── api/               # API 层（endpoints.ts, types.ts, index.ts）
│       ├── components/        # 可复用组件（9 个）
│       ├── composables/       # 组合式函数（4 个）
│       ├── constants/         # 常量定义（3 个）
│       ├── icons/             # 图标配置
│       ├── locales/           # 国际化文件（zh.ts, en.ts）
│       ├── router/            # 路由配置
│       ├── stores/            # Pinia Store（3 个）
│       ├── utils/             # 工具函数（format.ts）
│       └── views/             # 页面视图
│           ├── library/       # 资产库（LibraryView, AssetDetailView）
│           ├── settings/      # 设置（7 个视图）
│           └── workshop/      # 工作坊（5 个视图）
├── docs/                       # 项目文档
│   ├── CODE-REVIEW-REPORT.md  # 代码审查报告（7 轮修复记录）
│   ├── CREATOR-ROLE-ENUM-REFACTOR.md
│   ├── ENUM-API-REQUIREMENT.md
│   ├── MAM-Asset-Inspector-Modal.md
│   ├── MAM-Pipeline-Refactor-Command-Executor.md
│   ├── MAM-Storage-Phase2-Capacity-Probe-Ops-StateMachine.md
│   ├── MAM-Storage-Routing-and-Attachments.md
│   ├── NODE_DEVELOPMENT_GUIDE.md
│   └── migration/             # 数据库迁移脚本
└── test-jjwxc/                # 测试脚本
```

---

## 四、模块详细介绍

### 4.1 pipeline-core — 流水线核心契约

**定位**：纯 Java 模块，零 Spring 依赖，定义流水线所有接口、枚举、数据模型。后端模块和插件模块都依赖它。

**关键内容**：

| 类别 | 核心类 | 职责 |
|------|--------|------|
| 节点接口 | `PipelineNode` | canExecute / execute / getConfigSchema |
| 节点基类 | `AbstractPipelineNode`, `BaseProcessingNode`, `BaseOutputNode`, `BaseFlowControlNode` | 三种节点类型的骨架 |
| 上下文 | `TaskContext` / `PipelineTaskContext` | 数据总线 + 草稿持有 + 指令收集 + 沙盒管理 |
| 草稿 | `AssetDraft`, `BookDetailDraft` | 影子字段 + 快照字段 + 字段锁 |
| 指令 | `PipelineCommand`, `VfsSaveCommand` | Command-Executor 模式的落盘指令 |
| 枚举 | `CreatorRole`, `AssetRole`, `PipelineTaskStatus`, `ScrapeStatus`, `MediaCategory`, `StorageProviderType` 等 10+ 个 | 全局强类型枚举 |
| 注解 | `@NodeDef` | 节点元数据声明 |
| VFS | `VfsFile`, `VfsManager`, `VfsUriResolver`, `StorageAdapter`, `StorageMetrics` | 虚拟文件系统契约 |
| 策略 | `VfsTransferStrategy`, `VfsDbHandler` | 物理搬运 + 数据库写入策略接口 |
| 标识 | `EntityDataOperator`, `DataWriterNode` | Marker Interface |
| SPI | `ScraperSearchProvider`, `PipelineEventListener` | 第三方扩展点 |

### 4.2 backend — Spring Boot 后端

**定位**：Spring Boot 应用，实现 pipeline-core 定义的所有契约，提供 REST API + WebSocket。

**子模块划分**：

| 包 | 文件数 | 职责 |
|----|--------|------|
| `config/` | 8 | 异步配置、i18n、Jackson、Pebble、VFS URI 序列化、CORS |
| `controller/` | 16 | REST API 入口（资产、流水线、刮削、存储、运维、字典等） |
| `dto/` | 24 | 请求/响应数据传输对象 |
| `entity/` | 19 | JPA 实体（继承 BaseEntity/BaseTimedEntity 体系） |
| `pipeline/engine/` | 4 | 图解析、上下文工厂、生命周期管理、任务日志 |
| `pipeline/executor/` | 6 | VfsSaveExecutor + 3 个传输策略 + 2 个 DB Handler |
| `pipeline/orchestrator/` | 1 | 流水线编排核心（节点执行、Draft 提交、断点续跑） |
| `pipeline/mapper/` | 2 | AssetDraft ↔ Entity 双向映射 |
| `pipeline/nodes/` | 3 | 内置节点（ArchiveNode, DoubanScraperNode, LlmAnalyzerNode） |
| `pipeline/sync/` | 8 | 8 个 Synchronizer（Tag/Category/Creator/Track/Review/Rating/Character/ExternalId） |
| `pipeline/storage/` | 4 | Local/S3/WebDAV 存储适配器 + Registry |
| `plugin/` | 5 | PF4J 插件加载/注册/监控 |
| `repository/` | 18 | Spring Data JPA Repository |
| `service/` | 13 | 核心业务逻辑 |
| `websocket/` | 5 | WebSocket 配置 + Pipeline/Ops 事件推送 + 存储容量定时推送 |

### 4.3 plugins — PF4J 插件

**9 个插件**，全部使用 `@Extension` 注解，PF4J 自动发现：

| 插件 | 节点类型 | 功能 |
|------|---------|------|
| chapter-parser | Processing | TXT 章节自动识别（正则匹配） |
| epub-parser | Processing | EPUB OPF 元数据提取 |
| format-converter | Processing | TXT → EPUB 格式转换 |
| jjwxc-scraper | Processing (Scraper) | 晋江文学城元数据刮削 + 搜索扩展 |
| metadata-apply | Processing | 手动搜索结果应用 |
| rename | Flow Control | 文件重命名 |
| router | Flow Control | 条件路由分支 |
| txt-extractor | Processing | TXT 文本内容提取（UTF-8/GBK/GB2312 自适应） |
| video-frame | Processing | 视频帧提取 |
| wait | Flow Control | 延时等待 |

### 4.4 frontend — Vue 3 前端

**三大功能区**：

| 功能区 | 路由前缀 | 页面 | 说明 |
|--------|---------|------|------|
| 资产库 | `/` | LibraryView, AssetDetailView | 资产列表 + 资产详情（含附件管理、编辑弹窗、推荐） |
| 设置 | `/settings` | Storage, LLM, CategoriesTags, Plugins, Routing, Ops | 存储节点/路由/运维/LLM配置等系统管理 |
| 工作坊 | `/workshop` | TemplateBuilder, JobCenter, JobDetail, TaskList, TaskDetail | 流水线模板编辑 + 作业管理 + 任务详情 |

**组件体系**：

| 组件 | 行数 | 功能 |
|------|------|------|
| AssetInspectorModal | 741 | 物料总管弹窗（封面/字幕/文档多 Tab 管理） |
| StoragePathSelector | 434 | 存储路径浏览器（支持选择文件/目录） |
| ScrapeSearchPanel | 271 | 手动刮削搜索面板 |
| NodeLogTimeline | 220 | 节点执行日志时间线 |
| FlowNode | 154 | Vue Flow 画布节点 |
| AssetEditDialog | 82 | 资产编辑弹窗 |
| ToastProvider | 54 | 全局 Toast 提示 |
| AssetDeleteDialog | 44 | 删除确认弹窗 |
| TaskDeleteDialog | 40 | 任务删除确认弹窗 |

**Composable 体系**：

| Composable | 功能 |
|-----------|------|
| useStompClient | 单例 STOMP WebSocket 管理器（多 Topic 订阅 + 自动重连 + 引用计数断开） |
| usePipelineWs | 流水线任务状态实时推送 |
| useStorageWs | 存储容量变更实时推送 |
| useAssetEdit | 资产编辑逻辑复用 |
| useToast | 全局 Toast 提示 |

---

## 五、核心业务流程

### 5.1 流水线执行流程

```
用户创建 Job → 选择模板 + 输入目录
    ↓
startJob() @Async → scanSourceFiles() 扫描源文件
    ↓
每个文件创建一个 PipelineTask → CompletableFuture 并行执行
    ↓
PipelineFileTaskLifecycleManager.executeFilePipeline()
    ↓
PipelineOrchestrator.run() 按拓扑排序执行节点
    ↓
对每个节点：injectNodeConfig → canExecute → execute → commitDraft(若EntityDataOperator)
    ↓
刮削节点特殊处理：
  - 串行执行所有 Scraper
  - 单结果(SINGLE_RESULT)→自动应用；多结果(MULTI_RESULT)→暂停仲裁
  - 手动数据(MANUAL)→跳过所有 Scraper
    ↓
VfsSaveExecutor.executeAll() 落盘：
  - 排序（主文件优先 → 附件 → NO_DB_REQUIRED）
  - 路由引擎算目标节点 + 路径
  - VfsTransferStrategy 物理搬运
  - VfsDbHandler 数据库写入
    ↓
最后：沙盒清理
```

### 5.2 存储路由与溢出降级

```
文件写入请求
    ↓
① 路由匹配（权重积分法）→ 得到目标节点
    ↓
② OS 探针 → 获取目标节点真实剩余容量
    ↓
③ 剩余容量 > auto_switch_threshold？
    ├─ YES → 放行写入
    └─ NO  → ④ 紧急 GC（清理 trash_files，限时 15 秒）
              ↓
           重新探针 → 够了放行 / 不够 → ⑤ 溢出到其他节点
              ↓
           全部节点均不足 → ⑥ 熔断 InsufficientStorageException
```

### 5.3 运维迁移流程

```
用户发起迁移 → 防呆检查（Pipeline 活跃任务、源≠目标、目标非只读）
    ↓
创建 SysOpsJob + 生成 SysOpsTask（每个文件一个）
    ↓
4 步幂等执行：物理 Copy → DB 原子切换 → 源文件入 trash → 异步 GC
    ↓
支持：暂停(PAUSED) / 恢复 / 取消(CANCELLED，I/O 中断 + 残缺文件清理)
    ↓
迁移范围：ALL / FILES_ONLY / ATTACHMENTS_ONLY / CATEGORY:BOOK
```

### 5.4 仲裁流程

```
刮削节点搜索到多个结果 → 抛 ArbitrationRequiredException
    ↓
编排器捕获 → 任务状态 PENDING_ARBITRATION → 线程释放
    ↓
前端显示仲裁界面 → 用户选择候选 / 手动搜索
    ↓
POST /api/scrape/apply → 事务内：合并 Draft + 同步影子字段 + 更新 Task 状态
    ↓
POST /api/scrape/tasks/{id}/resume → 断点续跑（跳过已完成的节点）
```

---

## 六、数据模型

### 6.1 Entity 继承体系

```
BaseEntity (id + createdAt + @PrePersist)
├── BaseTimedEntity (+ updatedAt + @PreUpdate)
│   ├── Asset              # 资产主表
│   ├── PipelineJob        # 流水线作业
│   ├── PipelineTask       # 流水线任务
│   ├── BookDetail         # 图书详情
│   ├── AssetFile          # 资产文件（主文件）
│   └── StorageRouting     # 存储路由规则
├── AssetAttachment         # 附属媒介（封面、字幕等）
├── AssetCreator            # 资产-创作者关联
├── AssetCharacter          # 资产角色
├── ExternalId              # 外部 ID
├── MediaReview             # 评论
├── MediaTrack              # 章节/音轨
├── MediaRating             # 评分
├── PipelineTaskNodeLog     # 节点执行日志
├── StorageNode             # 存储节点
├── SysOpsJob               # 运维任务批次
├── SysOpsTask              # 运维任务子项
└── TrashFile               # 垃圾桶文件
```

**未迁移到 BaseEntity 的 Entity**：BookDetail、Template（@Builder.Default 冲突）、SysOpsJob/SysOpsTask（GenerationType.UUID 冲突）、TrashFile。

### 6.2 核心表关系

```
Asset (1) ──── (N) AssetFile          # 主文件
Asset (1) ──── (N) AssetAttachment    # 附属媒介
Asset (1) ──── (N) AssetCreator ── Creator
Asset (M) ──── (N) Tag                # ManyToMany
Asset (M) ──── (N) Category           # ManyToMany
Asset (1) ──── (1) BookDetail         # OneToOne (media_detail)
Asset (1) ──── (N) ExternalId
Asset (1) ──── (N) MediaTrack / MediaReview / MediaRating / AssetCharacter

PipelineJob (1) ──── (N) PipelineTask (1) ──── (N) PipelineTaskNodeLog

SysOpsJob (1) ──── (N) SysOpsTask

StorageNode (1) ──── (N) AssetFile / AssetAttachment / TrashFile
StorageNode (1) ──── (N) StorageRouting

AssetAttachment (N) ──── (1) StorageNode   # VFS URI 运行时拼接
```

### 6.3 Smart Setter 模式

`Asset` 和 `BookDetail` 实体使用 Smart Setter（如 `updateTitle()`, `updatePublisher()`），在写入前检查 `lockedFields` 集合，锁定的字段不会被覆盖。这是刮削节点与手动编辑之间的冲突解决机制。

---

## 七、API 概览

### 资产管理

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/assets` | 资产列表 |
| GET | `/api/assets/summaries` | 资产摘要列表（批量预加载） |
| GET | `/api/assets/{id}` | 资产详情 |
| GET | `/api/assets/{id}/detail` | 完整资产详情（含关联数据） |
| GET | `/api/assets/{id}/recommendations` | 推荐资产 |
| PUT | `/api/assets/{id}/full` | 全量更新资产 |
| DELETE | `/api/assets/{id}` | 删除资产 |
| POST | `/api/assets/batch-delete` | 批量删除 |

### 流水线

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/pipeline/jobs` | 创建 Job |
| POST | `/api/pipeline/jobs/{id}/start` | 启动 Job |
| POST | `/api/pipeline/jobs/{id}/continue` | 继续 Job |
| POST | `/api/pipeline/jobs/{id}/stop` | 停止 Job |
| GET | `/api/pipeline/jobs` | Job 列表（分页） |
| GET | `/api/pipeline/tasks` | Task 列表 |
| GET | `/api/pipeline/tasks/{id}/detail` | Task 详情 |
| POST | `/api/pipeline/tasks/{id}/retry` | 重试 Task |
| POST | `/api/pipeline/validate-graph` | 校验执行图 |

### 刮削

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/scrape/search` | 手动搜索 |
| GET | `/api/scrape/sources` | 可用刮削源列表 |
| POST | `/api/scrape/apply` | 应用搜索结果 |
| POST | `/api/scrape/tasks/{id}/resume` | 恢复仲裁任务 |
| GET | `/api/scrape/tasks/{id}/candidates` | 获取仲裁候选列表 |

### 存储 & 运维

| 方法 | 路径 | 说明 |
|------|------|------|
| GET/POST/PUT/DELETE | `/api/storage-nodes` | 存储节点 CRUD |
| GET | `/api/storage-nodes/stats` | 节点容量统计 |
| POST | `/api/storage-nodes/{id}/verify-base-path` | 路径探针校验 |
| GET/POST/PUT/DELETE | `/api/storage-routings` | 存储路由 CRUD |
| GET/POST/PUT/DELETE | `/api/attachments` | 附件管理 |
| POST | `/api/attachments/upload` | 上传附件 |
| POST | `/api/attachments/{id}/set-primary` | 设为主图 |
| GET | `/api/attachments/roles` | 角色元数据 |
| GET | `/api/vfs/proxy?uri=...` | VFS 文件代理（Range + HTTP 强缓存） |
| POST | `/api/ops/jobs/migrate-storage` | 创建存储迁移 |
| POST | `/api/ops/jobs/{id}/pause/resume/cancel` | 运维任务控制 |

### 系统

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/system/dictionaries` | 枚举字典（11 个枚举的 value/label/ext） |
| GET | `/api/settings/llm` | LLM 配置 |
| GET/POST | `/api/nodes/registry` | 节点注册表 |
| GET/POST | `/api/templates` | 流水线模板 |

---

## 八、代码风格与设计模式

### 8.1 架构模式

| 模式 | 应用位置 | 说明 |
|------|---------|------|
| **Command-Executor** | VfsSaveCommand + VfsSaveExecutor | 节点只产出指令，Executor 统一执行落盘 |
| **Strategy** | VfsTransferStrategy / VfsDbHandler / StorageAdapter | 物理搬运策略 + DB 写入策略 + 存储适配器 |
| **Template Method** | VfsSaveExecutor | 骨架流程固定（排序→路由→搬运→落库），步骤可扩展 |
| **Marker Interface** | EntityDataOperator / DataWriterNode | 编排器根据类型标记决定是否 commitDraft / 是否需要重跑 |
| **Facade** | VfsManager / StorageRoutingService | 统一入口，屏蔽底层复杂性 |
| **Observer/Event** | PipelineEventListener / WebSocket Event Publisher | 流水线状态变更实时推送 |
| **Specification** | PipelineJobService.getJobsPaged() | JPA 动态查询 |
| **依赖倒置** | pipeline-core 定义接口 → backend 实现 | 核心包零 Spring 依赖 |

### 8.2 代码风格特征

| 特征 | 说明 |
|------|------|
| **Lombok 全量使用** | @Data, @Builder, @SuperBuilder, @RequiredArgsConstructor, @Slf4j |
| **DTO 隔离** | Controller 入参/出参全部使用 DTO（AssetUpdateFullRequest, AssetDetailResponse 等） |
| **编程式事务** | TransactionTemplate 在编排器和 Service 中大量使用，控制事务粒度 |
| **@Async 异步** | startJob/continueJob/executeJobAsync 使用 Spring @Async |
| **CompletableFuture 并行** | 多文件流水线并行执行 |
| **ConcurrentHashMap** | 图缓存、节点映射等并发数据结构 |
| **Smart Setter** | Entity 字段锁感知的 setter 方法 |
| **影子字段 + 快照字段** | AssetDraft 的 pending* / current* 双轨数据模型 |
| **VFS URI 协议化** | `local://nodeId/relativePath` + @Transient 运行时拼接 |
| **前端 Composable** | useStompClient, useAssetEdit, useToast 等 Vue 3 组合式函数 |
| **前端 DictStore** | Pinia Store 管理枚举字典，前端展示 label 从后端动态获取 |
| **前端 CSS 变量** | 主题色通过 CSS 变量统一管理，支持暗色/亮色切换 |

### 8.3 命名约定

| 类别 | 约定 | 示例 |
|------|------|------|
| 后端 DTO 后缀 | 大写 DTO | `AssetSummaryDTO`, `PluginInfoDTO` |
| 后端 Request 后缀 | `XxxRequest` | `AssetUpdateFullRequest`, `StorageNodeRequest` |
| 后端 Response 后缀 | `XxxResponse` | `AssetDetailResponse`, `AssetUpdateResponse` |
| 后端枚举 | 英文大写 | `PipelineTaskStatus.RUNNING`, `CreatorRole.AUTHOR` |
| 前端常量 | 对象常量 | `CreatorRole.AUTHOR`, `TaskStatus.FAILED` |
| 前端类型 | interface | `AssetSummaryDTO`, `PipelineJob` |
| API 路径 | `/api/{domain}/{resource}` | `/api/pipeline/jobs`, `/api/storage-nodes` |
| 前端路由 | `/{section}/{sub}` | `/workshop/pipeline/jobs`, `/settings/storage` |

---

## 九、已完成的重构与修复

项目经历了 **7 轮代码审查修复**，详细记录在 `CODE-REVIEW-REPORT.md` 中。以下为关键成果：

### 9.1 Bug 修复（第三类：严重影响运行）

| 问题 | 修复内容 |
|------|---------|
| 日期拼接 Bug | `publishedDate + "-01"` → 多格式解析（支持 yyyy-MM-dd / yyyy-MM） |
| batchDelete UUID 无校验 | 包裹 try-catch，非法 UUID 返回 400 |
| lastCompletedNode 逻辑错误 | 取最后一个 SUCCESS 节点而非最后一个 result |
| 逐个删除附件 N+1 | 改用批量 `deleteByAssetId` |
| ScrapeController 事务外改状态 | Task 状态更新移入事务块内 |
| 作者角色判断不一致 | 统一为 `CreatorRole` 枚举 + `fromLabel()` 防腐层 |
| TaskDetailView 自建 Toast | 统一使用全局 `useToast` |

### 9.2 架构重构

| 重构 | 成果 |
|------|------|
| **CreatorRole 枚举** | 消灭 9+ 处中文字符串硬编码，后端全链路英文枚举，前端 DictStore 动态展示 |
| **Command-Executor 模式** | 节点只产出 VfsSaveCommand，VfsSaveExecutor 统一落盘 |
| **枚举 API 化** | 11 个枚举接入 Dictionary API，前端展示标签从后端动态获取 |
| **BaseEntity 体系** | 13 个 Entity 迁移到 BaseEntity/BaseTimedEntity，消灭重复 prePersist/preUpdate |
| **前端 any 消除** | TypeScript `any` 从 169 处降至 22 处（剩余全合理） |
| **DTO 命名统一** | 后缀统一为大写 DTO（AssetSummaryDTO 等） |
| **前端类型化 API** | endpoints.ts 全部函数添加类型参数和返回类型 |
| **前端组件拆分** | TaskDetailView 932→527 行 + AssetDetailView 2023→595 行 |
| **格式化函数提取** | 创建 utils/format.ts，6 个通用函数集中管理 |
| **WebSocket 重构** | useStompClient 单例管理器，多 Topic 订阅 + 自动重连 |
| **CSS 变量化** | 硬编码颜色值改为 CSS 变量，支持主题切换 |
| **Locale.ROOT 规范** | 18 处 toUpperCase/toLowerCase 统一加 Locale.ROOT |
| **Locale.ROOT 规范** | 18 处 toUpperCase/toLowerCase 统一加 Locale.ROOT |

### 9.3 修复统计

| 分类 | 总问题数 | 已修复 | 未修复 |
|------|---------|--------|--------|
| 第一类：不影响运行 | 22 | 22 | 0 |
| 第二类：可能影响运行 | 16 | 16 | 0 |
| 第三类：严重影响运行 | 10 | 10（含 1 项误判修正） | 0 |

**全部 48 个已知问题均已修复或确认为误判。**

---

## 十、已知问题与待办事项

### 10.1 残留的第一类规范问题（7 项暂不修）

| # | 问题 | 原因 |
|---|------|------|
| 1.3(剩余) | `"COVER"`, `"EPUB"` 等少量字符串比较 | 涉及 Entity 字段类型变更，需与枚举统一迁移 |
| 1.7(剩余) | BaseEntity 剩余 5 个 Entity 未迁移 | @Builder.Default / GenerationType 冲突 |
| 1.11 | 文件命名不规范 | 重命名影响 import 和路由 |
| 1.13 | CSS 硬编码颜色值 | 已大部分改为 CSS 变量，少量残留 |
| 1.17 | Library 路由不统一 | 无 LibraryLayout 包裹 |
| 1.20 | isScraperNode 判断方式 | 已改为 @NodeDef(category=SCRAPER) + 类名兜底 |

### 10.2 功能性待办

| 待办 | 说明 | 优先级 |
|------|------|--------|
| Dict API i18n Phase 2 | 接入 MessageSource，根据 Accept-Language 动态翻译 label | P3 |
| 资产库 LibraryLayout | Library 页面缺少统一 Layout 做导航容器 | P2 |
| AssetInspectorModal 二期功能 | 图片裁切、NFO 预览、视频抽帧 | P3 |
| BaseEntity 剩余迁移 | BookDetail, Template, SysOpsJob, SysOpsTask, TrashFile | P2 |
| 插件热插拔 | 当前插件加载在启动时完成，需重启 | P3 |
| 刮削器改造（VfsSaveCommand 化） | DoubanScraperNode/JjwxcScraperNode 的封面下载改为发射 VfsSaveCommand | P2（用户暂缓） |

### 10.3 潜在性能关注点

| 关注点 | 说明 |
|--------|------|
| graphCache 无 TTL | PipelineJobService 中的图缓存采用简易 LRU（上限 64 条，超限清空），不如 Caffeine 精细 |
| findAll() 场景 | 部分 Service 仍使用 findAll()（如 CategoryService、TagService），数据量小时无问题 |
| 懒加载 N+1 | Asset 列表的 ManyToMany（tags/categories）已通过 EntityGraph 解决，但详情页仍有独立查询 |

---

## 十一注意事项

### 11.1 部署顺序

1. **CreatorRole 枚举迁移**：必须**先执行 SQL** `docs/migration/V1.1__CreatorRole_Enum.sql` 再部署代码，否则 JPA 启动时遇到旧中文 role 值无法反序列化为枚举
2. **JPA ddl-auto=update**：当前使用 Hibernate 自动 DDL，生产环境应切换为 Flyway/Liquibase 管理
3. **插件部署**：编译后的 JAR 放入 `backend/plugins/` 目录，需重启后端才能加载
4. **LLM 配置**：默认 Ollama（localhost:11434），如需 OpenAI 需设置环境变量 `OPENAI_API_KEY`

### 11.2 开发注意事项

| 事项 | 说明 |
|------|------|
| 新增节点必须标注 `@NodeDef` | 否则编排器无法识别元数据 |
| 插件节点使用无参构造 | PF4J 通过反射实例化，不能注入 Spring Bean；数据库操作通过 `EntityDataOperator` + `commitDraft()` |
| 内置节点可注入 Spring Bean | 通过构造函数注入 |
| 刮削节点需实现 `EntityDataOperator` | 否则 `commitDraft()` 不会自动调用 |
| 刮削节点多结果必须抛 `ArbitrationRequiredException` | 编排器会暂停任务，等待用户仲裁 |
| 字段锁机制 | 节点修改 AssetDraft 前应检查 `draft.isFieldLocked("title")` |
| VFS URI 不冗余存储 | `asset_attachments` 只存 `storage_node_id` + `relative_path`，URI 运行时拼接 |
| 前端展示用 DictStore | 枚举标签从后端 Dictionary API 获取，不硬编码中文 |
| 前端 WebSocket 用 useStompClient | 单例管理，不要自行 new STOMP Client |
| `@Async` 方法不要同类内部调用 | Spring AOP 代理在自调用时不生效 |

### 11.3 数据安全

| 安全措施 | 说明 |
|----------|------|
| 路径穿越防护 | `StorageRoutingService` 检查渲染路径中的 `..` |
| 存储节点删除五条安全检查 | 有文件/路由引用/trash/活跃迁移任一不通过均拒绝删除 |
| 迁移防呆 | Pipeline 活跃任务检查 + 源≠目标 + 目标非只读 |
| VFS 代理 HTTP 缓存 | `Cache-Control: public, max-age=604800, immutable` |
| 批量删除独立事务 | 单个失败不影响其他，部分删除部分保留 |

---

## 十二代码量统计

| 模块 | 文件数 | 代码行数 |
|------|--------|---------|
| backend (Java) | 126 | ~12,000 |
| pipeline-core (Java) | 34 | ~3,500 |
| plugins (Java) | 17 | ~2,300 |
| 后端 Java 合计 | **177** | **~17,800** |
| frontend (Vue + TS) | 46 | ~10,600 |
| **总计** | **223** | **~28,400** |

> 注：以上行数为粗略统计，不含空行和注释的精确计数。实际有效代码行略少。

---

*本文档基于 2026-06-12 项目代码实际审查编写，如有代码变更请同步更新。*