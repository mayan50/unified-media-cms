# Changelog

本文件记录 Unified Media CMS 的用户可感知变化、兼容性变化和重要工程边界。

项目目前处于 **1.0.0 开发线、尚未正式发布**。正式发布前的变化统一记录在 `Unreleased`。

格式参考 Keep a Changelog 的分类方式，但不强制逐提交记录。

## [Unreleased]

### Security

- LLM OpenAI API Key、WebDAV password、S3/MinIO accessKey/secretKey 统一接入 Managed Secret：
  持久化配置只保存安全引用，普通 GET API 仅返回 configured / missing / error 状态，不返回明文、掩码值或 secretRef。
- LLM 与 Storage 凭据更新采用显式 KEEP / REPLACE / CLEAR 语义；替换时复用既有 managed secret UUID，
  写入失败保持旧配置与旧密钥可用，避免“新密钥已创建但业务保存失败”的孤儿泄漏。
- WebDAV/S3 运行时统一通过 resolver 解析安全引用；引用非法、托管项缺失或主密钥不可用时 fail closed，
  不回退读取旧明文字段。
- Flyway V8 清理旧 LLM / Storage 明文凭据字段但保留业务行、普通配置和已有安全引用；
  启动时增加只读持久化审计，发现明文、非法引用或缺失 managed secret 时拒绝继续启动。
- OpenAI 模型列表改为 POST body 传递临时 Key，避免凭据进入 URL；上游错误不回显响应正文。
- 请求对象日志边界补强：`SecretFieldUpdate` 的 `toString()` 固定隐藏 value，
  LLM/Storage/OpenAI 模型请求 DTO 同时对敏感字段使用 `@ToString.Exclude`。
- 前端错误消息建立显式信任边界：网络/普通 Error、5xx、secretRef、managed UUID、env 引用、
  Authorization/Bearer 及常见凭据字段消息一律回退到安全文案；安全的 4xx 业务消息仍可展示。
- WebDAV 凭据状态与用户名保持一致：有用户名必须有有效 password 引用；匿名模式不得保留 password，
  从认证模式切换匿名必须显式 CLEAR。
- LLM JSON 响应解析日志不再输出完整或截断响应正文，只记录长度和异常类型。

### Changed

- 移除 `StorageNodeResponse.updatedAt` 虚假字段；StorageNode 对外契约继续保留真实的 `createdAt`。

### Added

- 建立 Graph V2 模板编排到 Job / Run / Task 的真实浏览器闭环。
- 模板编辑器支持即时 Graph 校验、保存后的下一步入口和问题画布定位。
- Job 创建流程支持从模板进入、选择真实输入目录并自动启动手动 Run。
- Run 历史显示安全摘要，避免直接暴露 `compiledPlanSnapshot` / `topoOrder` 原始 JSON。
- Task 详情返回后保留原选中 Run 上下文。
- 新增显式媒体数据流：`BookDocument`、`ChapterCatalog`、`ResolvedMetadata`、
  `ResolvedAssetManifest`、`PublicationPlan` 等。
- 建立资产候选、人工裁决、发布规划和真实 VFS 发布闭环。
- 增加严格 UTF-8 TXT Reader、TXT → EPUB、书籍身份提取、晋江/豆瓣、LLM 等节点能力。
- 建立托管密钥、敏感 Graph 写入保护、远程下载 SSRF 防护等安全边界。

### Changed

- 流水线从旧的“悬空端口 / default 广播 / 智能集水坑”逐步收敛为显式端口数据流。
- 元数据由显式 `MetadataResolverNode` 统一决议，不再由 AssetAssembler 隐式合并。
- 创建作业 Dialog 改为 persistent，避免目录选择器 teleport overlay 导致表单被意外关闭。
- Job 创建页 GRAPH-01C 涉及的触发方式、AI 模式、Cron / Watch 配置文案迁入 i18n。
- Graph / 插件路线图补充 Epic 编号与历史实施编号的区别。
- 文档结构收口：当前功能、节点开发和测试规范改为只描述现行 Graph V2/显式数据流；
  已完成阶段计划和历史存储设计移入 archive，过期指南由当前版直接替换。
- PLUGIN-01 收口插件 manifest：唯一源码位置固定为
  `plugins/<id>/src/main/resources/plugin.properties`，删除父 POM 的根目录兼容资源入口；
  启动时严格拒绝未知/缺失 manifest 字段；测试插件集合直接来自 reactor modules。
- 完成插件运行时规范化：插件管理改为 typed DTO 与真实 PF4J state；NodeRegistry /
  SearchProviderRegistry 使用完整集合一致快照/原子替换；节点 config/port/capability/UI summary
  均从 canonical 节点契约派生。
- 热重载改为安全流程：保护活跃/待裁决 Run，逐 JAR 完整性与 SHA-256 稳定快照，隔离
  PF4J 预加载，成功后才切换正式 Registry；失败时恢复 last-known-good 插件集合。
- 插件/节点产品展示规范化：设置页改为“插件与节点”，系统内置与扩展插件分组；
  插件和节点的名称/用途改为面向用户的 canonical 文案，插件 ID / 节点 ID 仅作为次级诊断信息。
- 模板列表、节点配置和 Run 摘要统一使用 Node Registry 的用户名称，不再从 Java typeId
  生成展示名；插件 API 改为强类型节点展示摘要。
- 删除旧 `AssetSaveNode` 与“仅兼容旧模板”模式；当前开发线不保留旧 Graph 节点兼容，
  模板统一使用 `AssetAssemblerNode → PublicationPlannerNode → AssetPublisherNode` 发布链。
- 旧阶段 Playwright 夹具从 `frontend/tests/` 移入 `docs/archive/test-fixtures/`，
  当前测试目录只保留现行节点/Graph 契约的测试。
- 设置区产品表面继续统一：存储路由/运维统计不再直出 `BOOK/COVER` 等内部枚举，
  存储 provider/media category/asset role 统一使用 DictStore 用户标签；AI、路由、存储和运维
  的加载失败改为统一 i18n/API 错误反馈，不再静默忽略。
- 本地 UI 导航与上下文保持统一：顶部工作台/设置均作为一级导航；Settings/Workshop 使用明确
  的资料库 Home 入口；Job/Task 详情保持父栏目高亮，列表视图/搜索/状态/页码写入 URL，
  详情返回时恢复原列表状态。
- Job/Task 状态筛选由“看似多选、实际只提交第一项”改为真实单选；空资料库、空作业和空任务
  增加直接下一步操作。
- 分类/标签页面改为 Tab 并使用用户媒体类型标签；存储路由将路径模板语法和匹配细节降到高级设置；
  AI 设置移除模型特定固定性能倍数文案。
- 未正式发布期间前端版本标识改为 `v1.0.0-dev`。

### Fixed

- 修复“插件与节点”卡片视图中分组标题未继承卡片网格水平留白，导致“扩展插件”等标题贴边/被裁切的问题。
- 修复多端口 FlowNode 端口命中问题。
- 修复 GRAPH-01C E2E 中目录菜单关闭与外层创建对话框之间的竞态。
- 修复 E2E 核心断言可被条件分支跳过导致的 false-green：
  - R4 必须真实形成非法 edge；
  - R3 必须真实进入 Task 并返回；
  - R5 必须严格得到 `FAILED`。
- R5 改用独立非法 UTF-8 TXT 触发真实 Reader 失败，不再用 WARN /
  `PENDING_ARBITRATION` 冒充执行失败。
- 插件管理页面不再无条件显示绿色“运行中”或静默吞掉 reload 错误。
- 安全 reload 显式拒绝 PF4J 可能静默忽略的损坏/伪造 `*.jar`，避免插件目录带病运行。
- `GET /api/nodes` 不再暴露 Java `className`，只返回当前可用节点。
- 修复作业创建后的“去 AI 设置”仍指向已不存在的 `/settings/ai` 路由。

### Compatibility

- 当前仍是开发期数据库策略：旧开发数据库、旧 Graph V1、旧 Run snapshot 不承诺兼容。
- Flyway 是数据库 schema 的唯一来源；禁止恢复 `ddl-auto=update` 或启动期 Java DDL 补丁。

### Known limitations

- 通用媒体（视频 / 音乐 / 图片）仍是后续方向；当前产品闭环聚焦 TXT / EPUB 小说。
- Reader 当前主要支持 TXT；其他格式 Reader 仍需按统一 `BookDocument` 契约扩展。
- 前端主 chunk > 500 kB 的构建警告尚未处理。
- 部分历史 reference 文档可能滞后于当前代码，架构判断应以代码、测试和当前 roadmap 为准。
- 开发环境中单独启动 backend 前，新的 Maven 本地仓库可能需要先安装 sibling
  `pipeline-core:1.0.0`。

## [1.0.0] - Unreleased

预留正式发布条目。只有形成可复现发布物、统一模块版本、固定数据库升级策略并创建 Git tag 后，才填写发布日期。
