# MAM 存储路由与附属媒介系统 — 功能设计文档

> 版本：1.0  
> 日期：2026-06-04  
> 状态：开发中

---

## 一、核心架构设计思想

### 1.1 大一统与物理隔离

- **主文件**（如 EPUB/视频原盘）保留在 `asset_files` 表。
- **所有附属媒介**（封面、海报、背景图、预告片、外挂字幕等）剥离至新增的 `asset_attachments` 表。
- 主副资产井水不犯河水。

### 1.2 虚拟协议寻址（VFS URI Scheme）

- 系统内部寻址全面升级为协议化 URL，格式为 `{provider_type}://{node_id}/{relative_path}`。
  - 示例：`local://a1b2c3d4/covers/封面.jpg`、`s3://node-01/books/series/title/cover.jpg`
- 彻底解耦物理存储与逻辑展现，为跨节点平滑迁移扫清障碍。
- **不冗余存储**：`asset_attachments` 表只存 `storage_node_id` + `relative_path` 两个确定信息，VFS URI 由运行时拼接或 `@Transient` 方法生成，遵循第三范式。

### 1.3 零外链污染（Zero External Link）

- 刮削器（Scraper）获取的第三方图片链接，必须在后端强制下载并落盘存储。
- `Asset.coverUrl` 等字段对外暴露的必须是本站的高性能代理 HTTP 链接（`/api/vfs/proxy?uri=...`）。
- 旧数据过渡：前端对 `http` 开头的旧外链加 `referrerpolicy="no-referrer"` 临时兼容；后续通过 `MIGRATE_LEGACY_COVERS` 批处理任务清洗。

### 1.4 按需分发的动态路由

- 支持"全局默认兜底 + 结构化例外重写"。
- 借助 **Pebble 模板引擎**实现动态路径骨架（如按年份、分类归档）。

### 1.5 持久化任务驱动迁移

- 存储节点间的文件迁移不使用危险的全局状态锁，而是拆解为基于 `sys_ops_jobs` / `sys_ops_tasks` 体系的微任务，确保断点续传与绝对的数据一致性。

---

## 二、数据库实体设计

### 2.1 存储路由策略表（`storage_routings`）

决定文件落盘时的去向与路径生成规则。

| 字段 | 类型 | 约束 / 说明 |
|------|------|-------------|
| `id` | UUID | PRIMARY KEY |
| `media_category` | VARCHAR(50) | 资产大类，如 `BOOK`, `VIDEO`。支持统配符 `ALL` |
| `attachment_role` | VARCHAR(50) | 附件职责，如 `COVER`, `BACKDROP`, `SOURCE`。支持统配符 `ALL` |
| `primary_node_id` | UUID | FOREIGN KEY → `storage_nodes(id)`，目标存储节点 |
| `path_template` | VARCHAR(512) | Pebble 模板语法的路径骨架（如 `{{asset.series}}/{{asset.title}}/{{material.role}}.{{material.ext}}`） |
| `priority` | INT | 匹配优先级。数字越大越优先命中 |

**联合唯一约束**：`(media_category, attachment_role)`，确保同一种场景下只有一条生效的路由策略。

**匹配算法（权重积分法）**：

| 匹配精度 | 得分 |
|----------|------|
| 精确匹配 Category | +100 |
| Category = ALL | +0 |
| 精确匹配 Role | +100 |
| Role = ALL | +0 |
| 配置的 priority | +n |

最终积分：**精确匹配(200+n) > 单侧ALL(100+n) > 双侧ALL(0+n)**。同级别精度下，priority 高的胜出。

**兜底规则**：项目启动时自动写入 `ALL → ALL → 默认本地节点`，priority=0。

### 2.2 附属媒介表（`asset_attachments`）

管理所有资产的非主体文件。

| 字段 | 类型 | 约束 / 说明 |
|------|------|-------------|
| `id` | UUID | PRIMARY KEY |
| `asset_id` | UUID | FOREIGN KEY → `assets(id)`，ON DELETE CASCADE |
| `storage_node_id` | UUID | FOREIGN KEY → `storage_nodes(id)`，ON DELETE RESTRICT |
| `attachment_role` | VARCHAR(50) | 附件UI职责：`COVER`, `BACKDROP`, `SUBTITLE`, `TRAILER` 等 |
| `file_name` | VARCHAR(255) | 显示用文件名（如"封面.jpg"），独立于 relative_path |
| `relative_path` | VARCHAR(1024) | 在目标节点 basePath 下的相对路径（含文件名） |
| `is_primary` | BOOLEAN | 互斥锁：同一 `asset_id + role` 下只能有一个 TRUE |
| `mime_type` | VARCHAR(128) | 物理文件 MIME 类型 |
| `file_size` | BIGINT | 物理文件大小（字节） |
| `source_url` | VARCHAR(512) | 如果是刮削来的，记录第三方原始外链（仅做历史记录防腐） |

**VFS URI**：不冗余存储。运行时由 `storage_node_id` + `relative_path` 拼接为 `local://{node_id}/{relative_path}`，通过 `@Transient` 方法或 DTO 转换层生成。

### 2.3 通用运维任务表（`sys_ops_jobs` + `sys_ops_tasks`）

独立的异步任务底座，与 Pipeline 的 `pipeline_jobs` / `pipeline_tasks` 物理隔离。

#### sys_ops_jobs

| 字段 | 类型 | 约束 / 说明 |
|------|------|-------------|
| `id` | UUID | PRIMARY KEY |
| `job_type` | VARCHAR(50) | 枚举：`STORAGE_MIGRATE`, `IMAGE_COMPRESS`, `LEGACY_COVER_DOWNLOAD` 等 |
| `status` | VARCHAR(20) | `PENDING`, `RUNNING`, `COMPLETED`, `FAILED` |
| `total_count` | INT | 子任务总数 |
| `success_count` | INT | 成功数 |
| `failed_count` | INT | 失败数 |
| `created_at` | TIMESTAMP | 创建时间 |
| `finished_at` | TIMESTAMP | 完成时间 |

#### sys_ops_tasks

| 字段 | 类型 | 约束 / 说明 |
|------|------|-------------|
| `id` | UUID | PRIMARY KEY |
| `job_id` | UUID | FOREIGN KEY → `sys_ops_jobs(id)` |
| `task_type` | VARCHAR(50) | 与 job_type 对应的具体任务类型 |
| `target_id` | UUID | 关联的业务 ID（如某条附件的 UUID） |
| `payload` | JSONB | 任务执行参数，如 `{"source_node": "A", "target_node": "B", "file_path": "..."}` |
| `status` | VARCHAR(20) | `PENDING`, `RUNNING`, `SUCCESS`, `FAILED` |
| `retry_count` | INT | 重试次数 |
| `error_msg` | TEXT | 错误信息 |
| `created_at` | TIMESTAMP | 创建时间 |
| `finished_at` | TIMESTAMP | 完成时间 |

**设计价值**：今天做存储迁移，明天加 `IMAGE_COMPRESS` 做封面压缩，后天加 `LEGACY_COVER_DOWNLOAD` 做外链清洗。一劳永逸。

---

## 三、核心后端业务流转规约

### 3.1 VFS URI 寻址与代理流接口

#### URI 生成

落盘后，系统内部使用 `{provider_type}://{node_id}/{relative_path}` 格式寻址。

#### VfsUriResolver（策略+工厂模式）

- **接口定义**：在 `pipeline-core` 中定义 `VfsUriResolver` 接口。
- **实现类**：在 `backend` 中实现，注入 Spring Bean（查节点表、调适配器）。
- **职责**：解析 URI → 查库拿 StorageNode → 拼接路径 → 调用 StorageAdapter → 返回 VfsFile 对象。
- 依赖倒置：核心包不依赖 Spring，也不依赖数据库。

#### DTO 转换拦截

当后端向前端返回 Asset 数据时，在 DTO 层将 `coverUrl` 的内部 URI 动态翻译为本站代理接口：
```
local://{node_id}/covers/xxx.jpg → /api/vfs/proxy?uri=local://{node_id}/covers/xxx.jpg
```

#### 代理接口（GET /api/vfs/proxy）

- 接收 `uri` 参数，利用 `VfsUriResolver` → `StorageAdapter` 获取物理文件流。
- **必须支持 Http Range 协议**（返回 `ResourceRegion`），以便支持大文件断点续传。
- **必须注入 HTTP 强缓存头**：`Cache-Control: public, max-age=604800, immutable`，浏览器端第二次访问零网络开销。

### 3.2 刮削素材的"强制落盘"与互斥切控

#### 刮削强制下载

爬虫节点获取图片外链后：
1. HttpClient 请求获取 `byte[]`
2. 调用 `StorageRoutingService` 获取节点与路径
3. 利用 `StorageAdapter` 强制落盘
4. 将本站代理链接写入 `AssetDraft.coverUrl`

#### Context 门面模式（ctx.downloadAndPersist）

- 刮削插件（无参构造，无法注入 Spring Bean）只负责"脑力劳动"：拿到外链。
- 插件遇到需要下载的活儿，调用 `ctx.downloadAndPersist(url, "COVER")`。
- `PipelineTaskContext`（属于 Backend，被 Spring 托管）接管：调路由、下载字节流、写硬盘，返回本地代理 URI。
- 插件不需要关心存储在哪，也不需要操心网络 IO，职责解耦到极致。

#### Set Primary API（PUT /api/attachments/{id}/set-primary）

- 开启事务，将同一资产及 Role 下的所有旧附件 `is_primary` 设为 `false`，当前附件设为 `true`。
- 同步将计算出的代理访问 URL 写回 `Asset.coverUrl`（或通过 DTO 动态映射）。

### 3.3 Pebble 模板引擎路由解析

当发生文件写入时：

1. 根据 `media_category` 和 `attachment_role` 匹配 `storage_routings` 表（按权重积分法）。
2. 构建上下文 Context（注入 Asset 数据、时间数据、Material 扩展名等）。
3. 调用 Pebble 引擎渲染 `path_template`，生成最终物理保存路径。

**Pebble 必须立刻引入**：未来马上会遇到 `{% if series %}{{series}}/{% endif %}` 带条件和判空的目录生成规则，简单 String.replace() 无法胜任。

### 3.4 asset_attachments 与 asset_files 的边界

判断标准遵循 **"载荷 (Payload) vs 修饰 (Decorator)"**：

| 分类 | 归属 | 示例 |
|------|------|------|
| 核心载荷 | `asset_files` | EPUB 源文件、转换后的 EPUB、视频 MKV、有声书 MP3 章节 |
| 附属修饰 | `asset_attachments` | 封面、海报、同人图、外挂字幕文件、NFO 描述文件 |

---

## 四、存储迁移状态机（Migration Lifecycle）

### 4.1 设计原则

- **严禁**在迁移过程中使用粗暴的全局锁或单线程内存循环。
- 必须复用 `sys_ops_jobs` / `sys_ops_tasks` 体系。

### 4.2 触发与任务生成

1. 系统接收到"节点 A 迁移至 节点 B"的指令。
2. 创建一条类型为 `STORAGE_MIGRATION` 的 `sys_ops_job`。
3. 查库获取所有归属节点 A 的文件记录，为每一份文件创建一条 `sys_ops_task`。

### 4.3 微任务 4 步执行法则（保证幂等与抗中断）

| 步骤 | 操作 | 说明 |
|------|------|------|
| 1. 物理 Copy | 从节点 A 读取流并写入节点 B | 幂等：目标已存在则跳过 |
| 2. DB 原子切换 | 事务内将该附件/文件的 `storage_node_id` 变更为 B | 幂等：已是 B 则跳过 |
| 3. 软删除标记 | 在任务记录或垃圾回收表中记录源文件待删除 | 确保回滚可能 |
| 4. 物理 Cleanup | 调用适配器删除节点 A 的源文件，任务状态标记为 SUCCESS | 最后一步，不可逆 |

---

## 五、现有 Asset.coverUrl 的过渡方案

| 场景 | 处理方式 |
|------|----------|
| **新数据** | 必须强制落盘，写本站 URI 代理链接 |
| **旧数据展示** | 前端判断如果是 `http` 开头的旧链接，直接使用并加 `<img referrerpolicy="no-referrer">` |
| **旧数据清洗** | 利用 `sys_ops_tasks` 写一个 `MIGRATE_LEGACY_COVERS` 批处理任务，后台静默把外链全下载落盘，将数据库刷成本地 URI |

---

## 六、开发实施阶段划分（Milestones）

### 阶段一【基建层】 ✅

- [x] 建立 `storage_routings` 数据库表及 JPA 实体
- [x] 建立 `asset_attachments` 数据库表及 JPA 实体
- [x] 在项目启动时写入基础兜底路由规则（`ALL → ALL → 默认本地节点`）

### 阶段二【核心管线】 ✅

- [x] 引入 Pebble 模板引擎 Maven 依赖
- [x] 编写 `StorageRoutingService` 路由解析器（权重积分法匹配 + Pebble 渲染路径）
- [x] 改造 EPUB 转换节点，实现强制本地化落盘
- [ ] ~~改造刮削器（DoubanScraperNode / JjwxcScraperNode）~~ → **暂缓，用户有其他想法待后续讨论**

### 阶段三【业务控制】 ✅

- [x] 完成 `AssetAttachmentController`（多附件上传、查询、Set Primary）
- [x] 完成 `VfsUriResolver` 接口定义（pipeline-core）+ 实现（backend）
- [x] 完成高吞吐带缓存的 `/api/vfs/proxy` 文件流代理接口（Range + HTTP强缓存）
- [x] DTO 转换层：内部 URI 动态翻译为代理链接

### 阶段四【迁移与运维】 ✅

- [x] 建立 `sys_ops_jobs` / `sys_ops_tasks` 数据库表及 JPA 实体
- [x] 实现通用任务调度底座（任务创建、状态流转、重试）
- [x] 实现基于 4 步幂等状态机的单文件安全迁移逻辑
- [x] 实现 `MIGRATE_LEGACY_COVERS` 批处理任务

### 阶段五【前端适配】 ✅

- [x] 前端 UI 交互设计与接入
  - [x] API 层：types.ts（StorageRouting / AssetAttachmentDTO / SysOpsJobDTO / SysOpsTaskDTO / coverProxyUrl）
  - [x] API 层：modules.ts（路由CRUD / 附件CRUD+上传 / SysOps操作 / VFS代理URL构建）
  - [x] AssetDetailView：附件 Tab（按角色分组、上传、设主图、删除）+ 封面走 proxyUrl
  - [x] LibraryView：封面优先走 coverProxyUrl，旧数据兼容 referrerpolicy="no-referrer"
  - [x] 设置页：存储路由管理（CRUD + Pebble 模板编辑）
  - [x] 设置页：运维任务（Job 列表 / 执行 / 重试 / 封面迁移触发）
  - [x] 路由注册：/settings/routing、/settings/ops

---

## 七、暂缓事项

### 刮削器改造（阶段二的一部分）

用户原话：

> 刮削器改造除了你说的我还有点其他想法，不过这个我们完了再看，倒是不着急。改造完了再看。

当前刮削节点（`DoubanScraperNode` / `JjwxcScraperNode`）只把外部 URL 存到 `AssetDraft.coverUrl`，不下载图片。计划改造方案：

- 插件通过 `ctx.downloadAndPersist(url, "COVER")` 门面模式调用
- `PipelineTaskContext` 底层走 `StorageRoutingService` → `StorageAdapter` 强制落盘
- 返回本站代理 URI 写入 `AssetDraft.coverUrl`

**此改造暂缓执行，等用户确认后再推进。**

---

## 八、关键设计决策记录

| 决策点 | 结论 | 理由 |
|--------|------|------|
| VFS URI 存储方式 | 运行时从 storage_node_id + relative_path 拼接，不冗余存字段 | 遵循3NF，避免节点迁移时数据不一致 |
| VfsUriResolver 归属 | 接口在 pipeline-core，实现在 backend | 依赖倒置原则，核心包不依赖 Spring/DB |
| 刮削器封面下载方式 | ctx.downloadAndPersist() 门面模式 | 插件无法注入 Spring Bean，通过 Context 解耦 |
| TaskNodeLog/TaskStatus 重命名 | 已改为 PipelineTaskNodeLog / PipelineTaskStatus | 避免与 sys_ops_tasks 歧义 |
| 后端 API 路径 | `/api/pipeline/jobs`、`/api/pipeline/tasks` | 语义清晰，与运维 API 区分 |
| 前端路由 | `/workshop/pipeline/jobs`、`/workshop/pipeline/tasks` | 与后端 API 对齐 |
| sys_ops_jobs/tasks 与 Pipeline 关系 | 完全独立建表 | Pipeline 是 DAG 流水线编排，Ops 是幂等状态机，模型不同不可复用 |
| Pebble 模板引擎 | 必须立刻引入 | 未来复杂条件逻辑（if/else/判空）String.replace 无法胜任 |
| 存储迁移 | 必须在阶段四落地 | 系统扩展会重度依赖此底座 |
