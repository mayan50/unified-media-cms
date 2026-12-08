# 已实现功能需求基线

> 日期：2026-10-02；已提交基线 `01c5534`。这是待用户审核的既有功能记录，不是全部功能已获产品验收的声明。
> 以下路径均相对仓库根目录。证据引用代码入口及已有测试；本轮仅静态核对。未提交产品层改动见末尾。

> **2026-10-08归类说明**：下面36条是2026-10-02历史基线，不再承担当前完成度；其中根目录限制、重产出去重、真实下载未验等旧边界已被后续实现更新。当前产品增量及剩余范围已归入[正式需求](CONFIRMED-REQUIREMENTS.md)各REQ的实现状态，待办见[活动清单](ACTIVE-CHANGES.md)，完整验证过程见[实施证据归档](../archive/test-reports/PRODUCT-IMPLEMENTATION-2026-10-08.md)。不把未提交代码冒充已提交基线，也不按这些旧边界重复开发。

## 用户明确约束

已归入 [正式需求](CONFIRMED-REQUIREMENTS.md)：REQ-PRODUCT/BATCH/METADATA/LOCK/IMAGE/UX/DATA/QUALITY 各域。本文件只记录既有实现与证据，不维护第二份正式规则。

## 已有功能索引

以下实施状态均为“代码已存在”，需求确认细节待用户审核；明确约束以关联正式需求为依据，不能把表内代码行为自动升级为确认。

| 编号 | 用户能力 | 实现与证据入口 | 验证边界 |
| --- | --- | --- | --- |
| LIB-01 | 资料库海报墙、浏览与搜索作品 | `frontend/src/views/library/LibraryView.vue`、`SearchView.vue`；`AssetController`、`AssetService` | 页面/API存在；完整规模下搜索/分页未重新验收 |
| LIB-02 | 作品详情查看元数据、作者、章节、关联文件 | `AssetDetailView.vue`、`AssetService.getAssetDetail`、`MediaTrackSynchronizer` | 有现存详情测试；TXT到所有最终结果的浏览器闭环仍待验收 |
| LIB-03 | 下载作品关联文件 | `AssetDetailView.vue`、`VfsProxyController` | VFS下载路径存在；用户真实EPUB下载/阅读器检查仍待做 |
| LIB-04 | 人工编辑元数据及整本自动化锁 | `AssetController` `/full`、`/automation-lock`；`AutomationLockIntegrationTest`、`automation-lock-panel.spec.ts` | 历史PG/浏览器契约证据；锁不限制人工操作 |
| LIB-05 | 上传、查看、设主附件、修改/删除物料 | `AssetAttachmentController`、详情页附件区域 | API/页面存在；多封面主图选择规则需确认 Q-04 |
| LIB-06 | 查重、合并预览、合并与删除作品 | `AssetController` `/duplicates`、`/merge-preview`、`/merge`、`/auto-merge`、`/batch-delete` | 能力存在；物理文件删除/保留及回收规则未冻结，见 Q-03 |
| LIB-07 | 对关联文件重产出 | `ReprocessController`、`ReprocessService`、详情页 | 路径存在；不在 Run 取消范围，重跑去重未完成 |
| GR-01 | 可视化模板创建、编辑、复制、删除 | `TemplateBuilder.vue`、`TemplateController`、`TemplateService` | Graph V2模型、保存预检和即时校验已有历史测试 |
| GR-02 | 类型端口连线、闭环/拓扑/必需输入等校验与定位 | `pipeline-core` GraphCompiler、`GraphValidateController`、`graph-v2-template.spec.ts` | 单测/浏览器证据存在；禁止旧default广播/V1回退 |
| GR-03 | 保存模板后创建作业，保留画布布局 | 模板页、`graph01c-real-flow.spec.ts`、Graph V2 G10 | 历史真实后端浏览器证明；G10曾有时序波动 |
| JOB-01 | 作业创建、编辑、列表搜索筛选分页 | `JobCenter.vue`、`PipelineJobController` | 输入限制在存储节点允许根目录内；列表上下文进入URL |
| JOB-02 | 手动及定时/轮询触发 | `JobTriggerManager`、Job表单、`/trigger-capabilities` | 实际各provider支持范围有待核实，不能把WEBHOOK宣称为已完整上线，见 Q-05 |
| RUN-01 | 每次执行独立历史、概览和任务分页 | `JobDetailView.vue`、Run三个面板、`PipelineRunController` | `run-history.spec.ts`；历史有46项模拟API浏览器测试 |
| RUN-02 | 新运行使用配置/编译计划快照 | `PipelineRunService`、`CompiledPlanRuntimeResolver`、`Graph01bRunPlanIntegrationTest` | 插件/快照漂移失败关闭；不回退当前模板 |
| RUN-03 | continue原运行、失败Task重试、节点Attempt重试 | Job/Task Controller、`NodeAttemptIntegrationTest`、`RetryLifecycleIntegrationTest` | 保留历史、同Job单活跃Run；并非任意节点独立执行 |
| RUN-04 | 节点记录、自动重试与错误说明 | Task详情、`NodeExecutionPolicy`、`node-attempt.spec.ts` | REQUIRED默认；retrySafe节点可默认2次，其他默认1次；策略作用当前文件 |
| RUN-05 | 批处理串行/并行，失败或裁决不拖住其他文件 | `PipelineJobService`、`MetadataBatch100IntegrationTest`、`FailurePolicyFileSchedulingIntegrationTest` | 有100文件PG场景；不代表所有压力/规模已验证 |
| RUN-06 | 取消单次运行与重启状态恢复 | `PipelineRunCancellationService`、`PipelineStartupRecovery`、两组CancellationIntegrationTest | 协作取消；IO自然返回、外部副作用不回滚；重启恢复仅单实例 |
| RUN-07 | 实时状态与页面返回上下文 | `usePipelineWs.ts`、Run/Task详情、`run-history.spec.ts` | 按runId隔离、请求竞态守卫、活跃轮询；stop调度与cancel运行区别保留 |
| MET-01 | 晋江/豆瓣查找、采用候选与来源裁决 | `ScrapeController`、`SourceArbitrationCommandService`、`source-arbitration-panel.spec.ts`、`SourceArbitrationClosedLoopIntegrationTest` | 查询/采用不同动作；取消优先；待裁决来源与资产槽位为不同领域 |
| MET-02 | 多来源按字段优先级、置信度和人工锁合并 | `MetadataPatchMerger.mergeRanked`、`MetadataMergePriorityTest` | 锁→来源优先级→置信度→来源ID字典序；非“同级先到先得” |
| MET-03 | 必需字段检查、人工补充或豁免后恢复 | `MetadataResolverNode`、`MetadataDecisionController`、`MetadataCompletenessIntegrationTest` | 默认title，rating非默认；空配置可关闭；目前提交要求覆盖全部缺失字段 |
| ART-01 | 原文件/转换产物/封面/多图候选统一组装 | `AssetAssemblerNode`、纯内核AssetAssembler/AssetDecisionEngine | 明确单候选仍过阈值；MANY去重；无封面不制造空附件 |
| ART-02 | 一次展示多槽位裁决、批量决定后自动恢复 | `AssetDecisionController`、`AssetDecisionPanel.vue`、`AssetDecisionIntegrationTest`、`asset-decision.spec.ts` | 必要裁决未完成禁止发布；取消冲突拒绝；决议后提交再派发 |
| ART-03 | 显式发布路径与来源统一落盘、落库 | Planner→Publisher→`VfsSaveExecutor`、`Plugin01c2ProofIntegrationTest`、`CoverWorkflow03cIntegrationTest` | 有真实PG/本地HTTP/文件证据；AssetFile重跑仍会新增重复记录 |
| ST-01 | 本地/WebDAV/S3/MinIO配置与连接测试、目录浏览 | `SettingsStorageView.vue`、`StorageNodeController`、StorageAdapter实现 | 文件访问以服务端节点根目录为边界；真实远端需用户环境验收 |
| ST-02 | 按规则选目标存储、容量阈值及路径规则 | `SettingsRoutingView.vue`、`StorageRoutingController`、`StorageRoutingService` | 发布计划路径权威；输入/输出用途尚未明确拆分 |
| ST-03 | 存储运维作业、迁移、暂停恢复取消及失败重试 | `SettingsOpsView.vue`、`SysOpsController`、`SysOpsService` | 能力入口存在；详细迁移/源删除规则待确认，见 Q-03 |
| SET-01 | 分类、标签及字典展示管理 | 设置分类标签页、Category/Tag/DictionaryController | 用户名称替代内部enum；数据模型含多媒体不等于该领域完整支持 |
| SET-02 | Ollama/OpenAI兼容服务、模型选择与执行配置 | `SettingsLlmView.vue`、`SettingsController`、`DefaultLlmChatService` | 模型查询可用临时Key；具体重试参数按现有策略，未宣称通用LLM平台 |
| PLG-01 | 插件清单、节点用途/端口/格式/LLM能力展示 | 插件设置页、`Pf4jPluginManager`、`NodeRegistry` | 唯一manifest、注册冲突失败、真实PF4J加载测试 |
| PLG-02 | 安全插件重新加载、活跃运行保护与失败回退 | `plugin/PluginController`、插件管理Service、PF4J测试 | 隔离预检、JAR校验与一致Registry；不是插件市场或自动升级 |
| SEC-01 | Cookie及敏感Graph字段只存密钥引用 | `security/resolve`、`security/store`、Template/Job/Run保护路径 | AES-GCM、env/managed、启动校验；删除/轮换UI未实现 |
| SEC-02 | LLM/WebDAV/S3凭据保留/替换/清除 | `SecretFieldUpdate`、Settings/StorageService、`CredentialProtectionIntegrationTest`、`settings-credential-security.spec.ts` | 普通API不返回密钥/引用；V8清旧明文；浏览器专项模拟API |
| SEC-03 | 远程图片下载资源限制和安全摘要 | `pipeline/fetch`、`RemoteArtifactDownloaderTest` | 私网限制、精确信任、逐跳校验、大小限制；DNS重绑定TOCTOU仍存在 |
| DB-01 | Flyway唯一结构管理、开发期拒绝旧图兼容 | `backend/src/main/resources/db/migration/V1…V8`、DatabaseMigrationIntegrationTest | Hibernate只validate；无自动删除用户旧库 |

## 文本插件与实际支持范围

| 插件/能力 | 已有输入与产出 | 已知限制 |
| --- | --- | --- |
| text-reader | TXT → BookDocument，严格UTF-8/BOM，大小有上限 | GB18030尚未实现，非法字节失败 |
| chapter-parser | BookDocument → ChapterCatalog，hash绑定，真实偏移 | 无完整用户规则预览/修改闭环 |
| book-metadata | BookDocument → 书名/作者等MetadataPatch | 识别准确率与默认命名规则尚待用户样本验证 |
| llm-analyzer | BookDocument + 可选章节 → 分析元数据 | 外部服务/成本与复杂拆分后续讨论 |
| jjwxc / douban | 站点查找、候选元数据/封面 | 网络及站点限制；不能把“节点存在”写成真实站点稳定可用 |
| format-converter | 文档、章节、最终元数据 → EPUB | 基础EPUB结构已做；内嵌封面/CSS仍待产品收口 |
| epub-parser | EPUB元数据解析 | 不等于EPUB正文Reader或EPUB通用重生成已支持 |
| router / wait | 条件控制 / 等待 | 非领域处理、独立来源 |

`web-search-scraper` 已删除。不会因整理需求重新恢复旧插件、隐式集水池或V1图。

## 正常用户流程及验收缺口

已有流程：设置输入/输出节点 → 编排模板 → 创建作业 → 运行 → 必要时补充/裁决 → 资料库 → 详情 → 文件下载。

历史Graph真实浏览器套件证明模板、作业、Run/Task、错误和返回上下文，不能代替“资料库最终元数据/章节/EPUB下载与阅读器打开”的完整验收。

尚未实现或未完整验收，不能标完成：

1. 同一派生产物重跑幂等：`AssetFileDbHandler` 明确“永远新增”，重复EPUB记录是已知缺口。
2. GB18030与明确编码诊断。
3. 无需用户手工编图的默认小说整理入口。
4. EPUB内嵌封面、基础阅读CSS及实际阅读器质量。
5. 章节识别预览、规则修正和必要阶段重跑。
6. 字段来源/置信度在作品详情的完整持久化与可见性。
7. 输入源与输出存储的用户用途区分。
8. 多实例租约、IO强制打断、任意SINGLE_NODE/FROM_NODE、密钥轮换/删除/引用计数、PDF/DOCX/音视频主流程。

这些是既有待做记录，本次不自动授权开发；后续逐项核对、提问并确认。

## 未提交的产品层工作

当前分支 `refactor/product-layer-lego` 的未提交修改包含 ProductController/product包、内部节点展示与执行边界、节点配置传递、显式目标存储等。`docs/plans/PRODUCT-LAYER-LEGO-REFACTOR.md` 描述默认“小说整理”及Product→Component→Node方向。

2026-10-08状态：后续已确认产品方向与行为以正式需求为准；普通整理、独立转换下载、纠错等已有实现及分段证据，未实现项和整体待验范围按对应REQ分别记录。不能再笼统写全部“产品决策来源待核对”，也不能把计划全部内容升级为已确认。本次不修改或提交业务代码。

## 导入记录

2026-10-02：首次按现存API、路由、实现和测试文件导入36条功能记录；保留实现事实与需求确认的区分。待用户回答OPEN-QUESTIONS后，逐条补确认记录，不静默改写原意。
