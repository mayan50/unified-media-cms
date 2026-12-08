# Unified Media CMS 当前功能指南

> 本文只描述**当前代码可支持的产品能力**。历史方案、已删除功能和阶段性设计请看
> `docs/archive/`。项目定位、版本和开发原则见 `docs/PROJECT.md`。

## 1. 产品范围

当前产品聚焦 **TXT / EPUB 小说整理与归档**。

核心用户流程：

```text
准备文件源
  → 工作台「文件管理」选择文件／当前目录整理，或通过「自动整理」规则执行
  → 系统读取 TXT / 完整无加密 EPUB，按配置识别并获取资料
  → 必要时人工裁决
  → 保存作品、受管正文、章节与图片
  → 首页 / 图书浏览成果，维护资料或独立下载 EPUB
```

视频、音乐、图片的数据模型仍有历史基础，但目前不属于主验收链路。

## 2. 工作台

### 2.1 普通整理与自动整理

普通整理不要求用户编排模板、指定输出目录或先生成 EPUB。处理记录展示一次运行，任务记录用于跨批次查文件、筛出失败和待裁决项。成功记录「重新处理」使用最新默认配置完整走一遍并新建运行；失败「重试」沿原运行冻结配置。

不再单设小说整理页面。文件管理的单文件、所选文件和当前目录整理均就地打开共用配置；当前目录仅一级，临时整理不需要先建规则。标签页各自保留连接和目录，刷新／返回不受另一标签影响；新标签可用最近成功位置初始化，无效目录不覆盖成功记忆，不恢复文件勾选或执行。

自动规则提供“立即整理”（间隔模式为“立即执行一次”），暂停时也能用：保存点击时现有未提交文件的范围，至少10秒后核对大小／修改时间再提交；后续新增文件不混入，变化或消失的文件跳过并显示原因。请求持久保存，重启后仍按原范围核对；不改变启用状态、自动存量登记或下次定时计划。已提交文件不重复跑，执行中防止同规则重复点击。首次是否接管存量由下方监听选项决定。

同一轮符合条件的文件统一建立一个处理批次，下面保留各文件任务；每轮最多50个，后续合格文件另批，不追加到已开始的批次。批次和去重登记同事务创建，单个失败或待裁决不阻塞其他文件；规则按文件实际状态统计，查看记录按批次显示文件数。旧记录不重新合并。

资料候选“跳过此来源”是不采用当前候选，继续冻结配置的后续查询，包含已开启且满足条件的互联网补充；“跳过全部来源”则略过剩余元数据来源和互联网补充。两者都继续后续整理，缺必需资料时仍可能再次要求确认，不保证直接成功。

“整理配置”默认全部继承整理设置；选“自定义本次”才展示来源、补充能力、封面及失败策略调整，不修改系统默认。切回继承不带入隐藏覆盖，新页面不恢复上次的自定义开关或参数；输入目录仍可记忆。默认配置读取失败时先重试，不能靠猜测值开始。

固定目录自动整理在工作台「自动整理」统一配置；普通整理及文件管理可带入当前目录。规则默认暂停，新规则默认Cron每5分钟；直接填写六段表达式及当地时区，保存前展示接下来5次执行时间，不另设执行时间框。未选目录或正在读取存储能力时也可切换定时方式，目录和能力就绪后才能保存。保留按间隔与旧每天规则；本地另支持目录监听，WebDAV仅显示定时选项。目录监听首次可勾选“同时整理目录中已有的文件”，默认不勾选；重启或恢复后补查停机期间新增文件。定时/间隔规则等待下次计划再处理现有未提交文件，重启不立即补执行。只处理当前目录一级，连续两次大小和修改时间不变且稳定10秒才提交。登记持久保存，已提交文件变化不自动重跑；暂停后再次启用仍保留去重登记。使用当前整理默认并冻结每次执行配置。手动“立即整理”或间隔的“立即执行一次”不改变启停及下次计划；列表显示待处理、整理中、需处理和已完成，记录入口查看具体失败/裁决。删除规则不删除任务、作品或原件，不取消已启动处理。监听延迟取决于系统，不补建错过的定时历史运行。

点击Cron表达式会在下方展开可视化编辑，按秒／分／时／日／月／周选择范围、间隔或指定值，即时回填；也可手填并反解。特殊语法不会因展开被覆盖。时区可搜索选择，新规则默认上海；每秒表达式可以使用，但会更频繁地检查目录，默认仍为每5分钟。参考[用户提供的交互示例](https://www.matools.com/cron/)，不增加后端不支持的年份字段。

Cron格式和下一次时间统一使用Spring解析，预览不创建规则、不检查目录或调用模型／搜索；参见[官方格式说明](https://docs.spring.io/spring-framework/reference/integration/scheduling.html#scheduling-cron-expression)。夏令时跳过不存在的当地时间，重复时刻按实际时间点计算；以所选时区的执行预览为准，旧每天规则仍沿原语义。

删除处理记录或单文件任务先预览具体范围，默认只选记录，可取消。多正文区分当前正文与整作品，单正文简化为作品项；成果、原件均须明确选择。原件只核对对应输入文件；失败后可二次确认保留未删原件继续。作品删除不清历史。

### 2.1.1 高级模板编排（普通导航暂隐藏）

模板使用 Graph V2。当前行为：

- 节点来自真实 Node Registry；
- 输入/输出端口有明确数据类型、基数和格式能力；
- 连线保留 sourcePortId / targetPortId；
- 保存前执行 Graph 编译预检；
- 问题列表提供用户可理解文案和画布定位；
- 保存成功后可直接进入“用此模板创建作业”。

已经删除的旧行为：`default` 广播边、悬空端口“智能集水坑”、`AutoSaveAction` 隐式归档。
`AssetSaveNode` 已删除；当前模板统一使用
`AssetAssembler → PublicationPlanner → AssetPublisher`。

### 2.1.2 插件与节点展示

“设置 → 插件管理”区分系统内置能力与 PF4J 扩展插件。文字封面为内置插件，共用整理/转换的配置；读取、分支、等待等工程详情暂不在普通插件页展示，底层保留。

- 主展示使用用户名称和用途描述；
- 插件 ID / 节点 ID / provider 仅作为次级诊断信息；
- 节点展示信息来自同一份 `@NodeDef`，模板编排和 Run 摘要不再各自猜名称；
- 当前开发线不保留旧节点兼容；模板引用已删除节点时按无效 Graph 处理；
- `GET /api/nodes` 只返回当前可用节点，不再向产品调用方暴露 Java className。

### 2.2 作业

Job 是内部可重复运行的处理配置。普通整理自动构建它及 Run，不要求客户使用旧高级建作业表单。高级底层仍保留模板、输入与触发配置，不作为普通使用前提。

输入目录通过 `StoragePathSelector` 选择。创建作业 Dialog 是有状态表单，使用 `persistent`，
不会因为内部 teleport 菜单关闭而误关闭整个表单。

### 2.3 Run

Run 是一次具体执行。主要状态包括：

- QUEUED
- RUNNING
- CANCELLING
- CANCELLED
- SUCCESS
- WARN
- FAILED
- PENDING_ARBITRATION

这些状态有不同业务含义，不能互相替代。Run 历史显示安全摘要，不直接输出完整编译计划 JSON、
敏感配置或运行时来源信息。

### 2.4 Task / NodeAttempt

一个输入文件形成一个 Task。Task 下节点执行记录 NodeAttempt，包括节点状态、失败策略、
自动尝试次数、安全错误摘要和时间信息。Task 详情返回 Job 详情时保留原选中 Run、搜索、状态筛选及页码；同一浏览器标签页内刷新仍保留。待裁决行展示本次任务尝试的实际挂起节点，无法唯一确定则显示待确认，不以最后完成节点冒充当前节点。

图书详情的页签及章节分页按作品和正文版本分别保留，离开返回或刷新恢复；切换到不同正文时不会套用另一正文的章节位置。作者尚未识别时显示“作者未知”，不改动已有真实署名。

## 3. 显式小说数据流

```text
VfsFile
  ↓
BookDocument
  ├─→ ChapterCatalog
  ├─→ MetadataPatch
  └─→ Converter

MetadataPatch(s)
  ↓
ResolvedMetadata
  ↓
Asset candidate(s)
  ↓
ResolvedAssetManifest
  ↓
PublicationPlan
  ↓
VFS publish
```

### BookDocument

`core:book-document@1`。包含规范化正文、逻辑文件名、来源格式、charset、SHA-256 和统计信息。
正文只在内存数据流中使用，不进入 Run snapshot 或日志。

### ChapterCatalog

`core:chapter-catalog@1`。由章节解析节点生成，带来源文档 hash，防止把其他文档章节结构误用于当前正文。

### MetadataPatch / ResolvedMetadata

多个信息来源输出 MetadataPatch，统一进入 `MetadataResolverNode`。Resolver 是元数据统一决议点：
锁定字段优先，然后按来源优先级、置信度及稳定来源ID字典序逐字段决议；高优先级缺项可由低优先级补充，默认接受 HIGH / MEDIUM，LOW 不自动覆盖。不是同级先到先得。

### Asset candidates / manifest

原文件、转换产物、封面等先成为带稳定 candidateId 的候选。`AssetAssemblerNode` 负责汇聚候选、
槽位选择、判断是否需要人工裁决并产出 ResolvedAssetManifest；它不再负责隐式元数据合并。

### Publication

`PublicationPlannerNode` 生成 `PublicationPlan`；`AssetPublisherNode` 按 candidateId 从 Task 级
`ArtifactSourceRegistry` 找到真实来源，再进入统一 VFS 保存层。`PublicationPlan.targetPath`
是目标路径权威。

## 4. 当前主要插件

- `text-reader`：TXT → BookDocument；
- `chapter-parser`：BookDocument → ChapterCatalog；
- `book-metadata`：确定性书名/作者/属性提取；
- AI：当前仅提供独立多服务／多模型配置与手动测试，旧 `llm-analyzer` 已移除，正文分析等业务尚未重接。使用点与后续范围见 [AI-MODELS](../requirements/AI-MODELS.md)。
- `jjwxc-scraper`；
- `douban-scraper`；
- `format-converter`：TXT → EPUB；
- `epub-parser`；
- `router`；
- `wait`。

`web-search-scraper` 已从当前产品、构建和测试中删除，只保留历史资料。

## 5. 人工裁决

### 5.1 通用资产裁决

用于封面、转换产物等资产槽位。未解决必要槽位时 Task / Run 停在 `PENDING_ARBITRATION`，
不进行发布写入；决议完成后恢复执行图。

### 5.2 scraper 身份裁决

来源作品身份裁决由统一的SourceArbitrationCommandService协调状态与事务，与通用资产槽位裁决是不同业务领域；不能由此推断Orchestrator仍按晋江/豆瓣节点类名特殊调度。明确标题/作者证据先自动消歧，仍不确定才交人工。

## 6. 失败策略与自动重试

节点实例支持 `REQUIRED` 和 `BEST_EFFORT`。`maxAttempts` 是有界自动尝试次数。
只有节点声明 `retrySafe=true` 时才能配置多次自动执行。取消、人工裁决、端口契约错误和配置校验失败
不属于普通自动重试。

## 7. 取消

Run 支持协作式取消：

```text
QUEUED → CANCELLED
RUNNING → CANCELLING → CANCELLED
```

取消请求持久化，执行器在安全检查点收敛。系统不承诺强杀不响应中断的第三方 HTTP / LLM / 存储调用。

## 8. 存储与 VFS

统一保存主链：

```text
VfsSaveCommand
  → VfsSaveExecutor
  → StorageRoutingService
  → VfsTransferStrategy
  → StorageAdapter
  → DB handler
```

同节点本地移动优先使用 OS `Files.move()`，避免把大型媒体文件读入 JVM 内存。
真实 WebDAV 测试源默认只读；SourceFileAction 只允许 NONE / COPY，不对真实源执行 MOVE。

## 9. 安全边界

敏感 Graph 字段持久化只允许 `env:NAME` 或 `managed:<uuid>`。
远程 HTTP(S) 资产下载统一经过 SSRF、trusted host、大小、超时和重定向限制；
完整远程 URL 只在 Task 内存中存在，日志/数据库只保存安全摘要。

## 10. 当前已知边界

- 主要 Reader 仍是 TXT；
- 通用媒体不是当前完整验收目标；
- 来源身份裁决与资产槽位裁决仍是独立领域；来源详情完备性、配置继承与可用性等当前差距见需求活动清单，不从历史scraper副作用描述推导当前引擎行为；
- 插件运行时规范化 PLUGIN-01～05 已完成：唯一 manifest/schema、typed 管理 API、
  Registry 一致快照与整批替换、活跃 Run 保护的安全 reload、节点能力/配置/端口/UI 摘要同源；
- 前端主 chunk >500kB 警告未处理；
- 开发期数据库不承诺旧 Graph/Run/Template 数据兼容。

下一步具体优先级以 `docs/plans/ARCHITECTURE-ROADMAP.md` 和实际用户闭环审查为准。
