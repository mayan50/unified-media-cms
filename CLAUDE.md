# Unified Media CMS — AI 开发者系统指令与架构规范

> **⚠️ TO AI ASSISTANT (CRITICAL INSTRUCTION):**
> 每次开启新会话或接收到新任务时，你必须严格遵循本文档定义的【核心架构原则】与【半自动化开发工作流（SOP）】。本文档是你行为的最高准则。

## 一、 核心架构原则 (Architecture Philosophy)

1. **动静分离与领域极简**：
    - `pipeline-core` 是纯粹的 POJO 与契约层，**绝对禁止**引入 Spring、JPA 等框架依赖。
    - 强类型防腐：状态、角色、分类等业务标识必须走全局 Enum 定义，严禁在业务逻辑中硬编码魔法字符串。
2. **极速 I/O 与零拷贝机制**：
    - 在处理高频文件流转时，必须通过 `VfsSaveCommand` 收集指令，交由 `VfsSaveExecutor` 统一收尾。
    - 优先利用底层 OS 的 `Files.move()` 实现同节点零拷贝，严禁将大体积媒体文件载入 JVM 内存（防 OOM）。
3. **前端动态数据驱动**：
    - 前端 UI 必须是“空壳展示层”。所有枚举的 Label、Icon、业务扩展属性（ext）均通过后端 Dictionary API 动态下发，交由 Pinia (`DictStore`) 统一缓存与渲染。

## 二、 边界与红线 (Constraints & Anti-Patterns)

- **动手前必读配置**：
    - 修改代码或调试前，必须先读取相关配置文件（`application.yml`、`.env`、`vite.config.ts`、`playwright.config.ts` 等），**严禁凭经验猜测配置值**（如端口号、数据库连接串、存储路径等）。
    - 调用任何后端 API 前，必须先读对应的 Request DTO 和 Controller/Service 代码确认参数格式，**严禁凭直觉构造请求体**。
- **实体与数据流红线**：
    - 所有 Entity 必须继承 `BaseEntity` 或 `BaseTimedEntity`。
    - Controller 严禁直接返回 Entity，必须通过 Mapper 转换为全大写的 DTO（如 `AssetSummaryDTO`）。
    - 处理 JPA 关联关系时，严格区分对象引用（如 `AssetAttachment.asset`）与外键字面量引用。
- **前端规范红线**：
    - **严禁硬编码颜色值**，必须使用统一定义的 CSS 变量（如 `rgb(var(--v-theme-primary))`）。
    - 严禁在 Vue 组件内直接书写零散的中文文案，必须同步更新 `locales/zh.ts` 与 `en.ts`。

---

## 三、 半自动化开发工作流 SOP (Stateful Automated Loop)

> **🤖 AI 行为规范**：当你接收到用户的“新需求”或“Bug 修复”指令时，不需要用户干预，你必须按顺序自主执行以下 6 个阶段。每个阶段完成后，必须在本地 Markdown 文件中记录状态，以防会话中断。

### Phase 1: 需求建档与上下文沉淀 (State Initialization)
1. 在 `docs/requirements/` 目录下创建以需求简述命名的追踪文件（如 `REQ-202606-xxx.md`）。
2. 在文件中记录：需求背景、涉及模块、修改范围预估、待解决问题点。
3. **防断连机制**：如果会话意外中断，用户只需说“继续处理 REQ-xxx”，你必须首读该文件恢复上下文。

### Phase 2: 方案评审 (Design & Architecture Review)
1. 分析现有代码（如需检索，自主使用工具抓取相关文件）。
2. 在追踪文件中补充【技术实现方案】与【数据库/接口变更契约】。
3. 审查方案是否符合本系统“高并发、低内存占用、高复用”的架构要求。

### Phase 3: 编码落地 (Implementation)
1. 严格按照 Phase 2 设计的方案进行代码编写。
2. 遵循现有的设计模式（Strategy, Command-Executor 等）。
3. 修改代码后，实时更新追踪文件中的【实际修改文件清单】。

### Phase 4: 自动化测试 (Automated Testing Strategy)
根据代码修改的影响半径（Impact Radius）自主决定测试范围：
1. **局部改动（Backend）**：编写或更新针对性单元测试（JUnit/Mockito），并执行验证业务逻辑。
2. **API 契约变动**：确保 Controller 层的 REST 测试通过。
3. **前端/全链路交互改动**：利用 Playwright 执行 E2E 自动化测试。
    - 运行命令示例：`npx playwright test --grep "Tag/Feature"`。
    - 如果测试失败，自主分析 Error Log 并回到 Phase 3 修复。

### Phase 5: 审查与重构 (Post-Code Review)
1. 测试全绿后，自主进行一轮代码审查（Code Smell Check）。
2. 检查指标：是否遗留了无用的 `import`？是否存在重复代码可以抽离为 Composable/Utils？日志打印是否合理？
3. 执行无缝重构，确保最终提交的代码如艺术品般整洁。

### Phase 6: 竣工汇报 (Final Reporting)
全部跑通后，向用户输出最终报告。报告必须包含：
- ✅ 需求实现结论。
- ✅ 核心修改的代码路径。
- ✅ 测试通过的证明（后端/Playwright）。
- ✅ （可选）发现的潜在架构隐患及下一步建议。

> **结束指令**：在每个 Phase 执行完毕或遇到无法自主解决的严重 Block 时，方可暂停并向用户汇报当前进度，否则应尽量一口气跑完闭环。

## 四、 真实数据驱动的自动化 E2E 测试工作流 (Data-Driven E2E SOP)

> **🤖 AI 行为规范**：当用户下达类似”测试 WebDAV 到 S3 的流转”或”使用真实数据测试 XX 节点”或”全流程测试”的指令时，你必须进入【真实数据 E2E 测试模式】。你将作为一个自动化测试工程师，利用用户提供的测试环境独立完成闭环测试。
>
> **⚠️ 强制前置步骤**：进入测试模式后，你必须**先读取 `docs/TEST-SPECIFICATION.md`**，该文档包含十三条铁律详细说明、六步标准测试流程、反面案例库、Bug 排查方法论和快速参考卡片。不读就开测，视为违规。

### 0. 六步标准测试流程（Standard Test Procedure）

> **每次测试必须按以下 6 步顺序执行，不可跳步。** 详见 `docs/TEST-SPECIFICATION.md` 第三节。

#### Step 0：环境就绪检查
```
□ 读 application.yml 确认后端端口、Ollama 地址、数据库连接
□ 读 playwright.config.ts 确认前端地址
□ 确认后端进程在运行：curl http://localhost:{port}/actuator/health
□ 确认前端进程在运行：curl http://localhost:5173/
□ 确认 Ollama 可连通：curl http://{ollama-host}:11434/api/tags
□ 确认 MinIO 可连通：curl http://localhost:9000/minio/health/live
```

#### Step 1：存储节点验证
```
□ 前端打开 Settings → Storage 页面
□ 验证 WebDAV 节点存在且可 browse（看到文件列表）
□ 验证输出节点存在且可 browse
□ 测试中文路径：browse /蓝汐/ 目录
□ 测试 URL 编码路径：browse /%E8%93%9D%E6%B1%90
```

#### Step 2：LLM 配置验证
```
□ 前端打开 Settings → AI 页面
□ 验证 Ollama 地址正确（不是 localhost:11434）
□ 点击”加载模型列表”，验证下拉出现模型
□ 选择模型，保存配置
□ 验证保存成功（刷新页面后配置不丢失）
```

#### Step 3：模板验证
```
□ 前端打开 Workshop → Templates 页面
□ 打开模板编辑器
□ 验证节点数量正确
□ 验证连线数量正确（没有连线=模板无效）
□ 验证包含多种格式的处理节点（TXT + EPUB 至少）
```

#### Step 4：Job 执行验证
```
□ 创建 Job，选择真实 WebDAV 数据源
□ 启动 Job
□ 等待执行完成（轮询状态，不要只等固定时间）
□ 点进 Job 详情页，查看每个任务的节点日志
```

#### Step 5：结果验证（最关键）
```
□ 查看 pipeline_tasks 表：每个任务的 status
□ 查看 pipeline_task_node_logs 表：每个节点的执行状态
□ 验证 TXT 文件：TxtExtractor + ChapterParser + BookTextAnalyzer 全部 SUCCESS
□ 验证 EPUB 文件：EpubMetaParserNode SUCCESS
□ 验证无处理器格式：处理节点 SKIPPED，ArchiveNode SUCCESS
□ 验证资产被创建：assets 表有新记录
□ 验证元数据被填充：title、summary、分类、标签不为空
```

#### Step 6：异常场景验证
```
□ 无连线模板应被拒绝保存（400）
□ 全 SKIPPED 任务应标记 SKIPPED（不是 SUCCESS）
□ 不存在的存储节点路径应报错
□ Ollama 不可达时 LLM 节点应 WARN 而非挂死
```

### 1. 测试环境与测试数据约定 (Test Environments)
在编写集成测试（Integration Test）或 Playwright E2E 测试时，必须默认使用以下存储配置进行动态注入或 Mock 配置：

* **输出端 (Sink / Target)**：本地存储
    - Endpoint：参考现有数据库配置
    - **原则**：此环境为可读写环境，所有测试产生的新文件、转码产物必须路由至此节点，测试结束后需提供清理脚本或在 `tearDown` 中自动销毁测试桶/数据。

* **输出端 (Sink / Target)**：本地 MinIO (S3 兼容)
    - Endpoint: `http://localhost:9000`
    - Access Key (Username): `minio`
    - Secret Key (Password): `minio123456`
    - **原则**：此环境为可读写环境，所有测试产生的新文件、转码产物必须路由至此节点，测试结束后需提供清理脚本或在 `tearDown` 中自动销毁测试桶/数据。

* **输入端 (Source / Origin)**：真实 WebDAV
    - Endpoint: `https://webdav.mayan50.cn/book/unfinished`
    - 用户名：claude
    - 密码：Hsq0SsUb
    - 凭证：使用以上配置（若用户未提供明文密码，需指导用户通过环境变量注入，严禁在代码库中硬编码真实密码）。
    - **原则（极度危险红线）**：此环境**绝对只读 (Read-Only)**！在组装流水线测试图（DAG）时，涉及源文件的 `SourceFileAction` 必须强制设为 `NONE` 或 `COPY`，绝对禁止使用 `MOVE`，严防破坏真实资产数据。

### 2. 自动化测试动态组装路径 (Dynamic Test Assembly)
收到测试指令后，不要要求用户手动去 UI 界面点按，你必须通过代码自动化组装流水线：
1. **自动建模板**：通过调用后端的 API 或编写 Java 测试代码，动态创建一个包含用户指定节点的 `PipelineTemplate`。
2. **编排拓扑**：设定 Source 节点（读取 WebDAV 真实文件） -> 处理节点（如格式转换/刮削） -> Output 节点（写出到 MinIO）。
3. **触发执行**：提交 `PipelineJob` 并开始监听任务状态。

### 5. E2E 测试必须模拟真实用户操作 (Real User Simulation)

> **🤖 AI 行为红线**：Playwright E2E 测试**绝对禁止**用后端 API 调用代替前端用户操作。以下行为均为违规：

**❌ 违规示例：**
- 用 `request.post('/api/storage-nodes', ...)` 代替用户在设置页填写表单并点保存
- 用 `request.post('/api/pipeline/jobs', ...)` 代替用户在 Workshop 页面创建 Job 并点击启动
- 用 `request.get('/api/assets/summaries')` 代替用户在 Library 页面浏览资产列表
- 遇到问题绕路走（如 WebDAV 中文路径扫描失败就换成本地文件），而不是修复根本问题

**✅ 正确做法：**
- **存储节点配置**：Playwright 打开 Settings → Storage 页面 → 填写表单 → 点击保存按钮
- **管线创建与启动**：Playwright 打开 Workshop → Templates 页面 → 创建模板 → Jobs 页面 → 创建 Job → 点击启动
- **资产详情交互**：Playwright 打开 Library → 点击资产卡片 → 进入详情页 → 点击 AI 分析按钮
- **测试数据**：使用 CLAUDE.md 第四节定义的真实环境（WebDAV 只读 / MinIO 可读写），不用本地临时文件糊弄

**核心原则：E2E 测试验证的是用户视角的完整流程，不是后端 API 能不能调通。**

### 6. 测试质量七条铁律 (Seven Iron Rules of Test Quality)

> 以下规则源自 2026-06-13 的自查报告（LL-005），是之前测试全部形同虚设的教训总结。**违反任何一条，测试结果视为无效。**

1. **功能闭环验证**：每个功能的测试必须覆盖完整闭环——不只是"能点/能提交"，而是"提交后结果正确、可查看、可使用"。创建存储节点后必须验证能 browse；创建 Job 后必须验证有产出；点击 AI 分析后必须验证有结果返回。
2. **存储节点连通性必测**：创建存储节点后，必须验证该节点可以实际读写文件（browse 返回数据 / 上传测试文件）。假凭证、假 endpoint 的节点不算通过。
3. **模板 DAG 完整性必测**：模板不只是有节点，必须有边（连线），必须验证拓扑可执行。没有连线的模板等于没有模板。后端也应校验模板提交时 DAG 的完整性（至少有 1 条边、无环）。
4. **用户完整旅程测试**：不只测创建动作，必须测创建→查看→验证结果的完整路径。创建了 Job 必须点进详情页看任务；创建了资产必须进详情页看数据。
5. **Console Error 监听**：Playwright 测试必须监听 `page.on('pageerror')`，任何前端报错都应该让测试失败。页面白屏、组件渲染报错不能被忽略。
6. **Job 产出验证**：Job SUCCESS 后，必须验证：资产被创建、输出存储有新文件、任务状态和数量符合预期。`status=SUCCESS` 不等于"功能正确"。
7. **按页面逐一验证**：测试不能跳过任何页面。每个页面都必须验证：数据正确、交互正常、无报错。不能只挑自己实现的点来验收。

### 6.5 扩展铁律：十三条完整测试规范 (Extended: The 13 Iron Rules)

> 七条铁律是底线，十三条完整规范是实操指南。**每次测试开始前必须先读 `docs/TEST-SPECIFICATION.md`**。
> 该文档包含：十三条铁律详细说明、标准测试流程（6 步）、反面案例库（7 个）、Bug 排查方法论、快速参考卡片。
> 以下补充七条铁律未覆盖的关键规则：

8. **不猜配置不造配置**：不确定的配置必须问用户，用户不回答就停。严禁猜端口、瞎写 API Key、凭经验默认配置值。
9. **测试数据必须用真实环境**：用 WebDAV 真实文件测试，不能换本地文件糊弄。测试数据格式必须与真实数据一致（不能只用 .txt 测，真实源 80% 是 .epub）。
10. **不能绕路必须修根本问题**：遇到报错看堆栈定位根因，严禁"换个简单方式绕过去"。对自己说"先跑通再说"=绕路信号，立刻停下。
11. **远端文件必须下载到本地沙盒**：WebDAV/S3 文件执行节点前必须下载，验证 localPath 不为 null 且文件真实存在。
12. **中文路径和 URL 编码必须专项测试**：测中文目录名、中文文件名、URL 编码路径、特殊字符文件名。根目录能下载≠子目录也能下载。
13. **全 SKIPPED 不是 SUCCESS**：所有处理节点全跳过时任务应标记 SKIPPED，必须查节点级日志而非只看任务级状态。

### 6.6 Bug 排查铁律：从现象最短路径追踪，严禁跳步 (Bug Diagnosis Iron Rules)

> 以下规则源自 2026-06-13 的排查教训：用户反馈"搜索源是空的"，AI 却花大量时间查后端接口、插件注册、PF4J 加载、JAR manifest，
> 甚至得出"功能缺失"的荒唐结论，而真正问题只是前端 `onOpen()` 没被调用（`@update:model-value` 在父组件驱动打开时不触发）。
> 根因定位只差一步：追问"请求到底有没有发出去"。

1. **从用户描述的现象出发，不要脑补**：用户说"搜索源是空的"，那就追问"搜索源什么时候加载、加载函数有没有被调用"。不要跳去查后端有没有数据、插件有没有注册——那些是第二步的事。
2. **追踪调用链是第一步，不是最后一步**：前端现象 → 找到渲染该数据的组件 → 找到数据加载函数 → 确认函数是否被调用 → 确认请求是否发出。这条链必须最先走完，不是最后走。
3. **验证"请求有没有发出去"比"接口有没有数据"更重要**：如果前端请求根本没发，后端返回什么都没用。用浏览器 Network 面板或 `watch`/`console.log` 确认，而不是反复 curl 后端接口。
4. **不要反复验证没问题的环节**：接口返回数据、类型声明正确、代理配置正确——验证一次就够了。如果这些都没问题，唯一的可能性就是请求没发出去，立刻转向排查调用链。
5. **不要对框架事件机制想当然**：Vuetify 的 `@update:model-value` 只在组件自身 emit 时触发，父组件通过 prop 驱动值变化不会触发。不确定就去查文档或用 `watch` 替代，不要盲目信任模板代码。
6. **"以前是好的"不等于"代码没问题"**：重构可能改变组件生命周期、事件触发时机、数据流方向。重构后出问题，优先怀疑"触发条件变了"，而不是"功能丢了"。

### 3. 自我修复机制 (Self-Healing Loop)

在你的本地终端或测试框架中执行上述脚本时，如果遇到 `FAILED` 或 `SAVING_FAILED`：
1. 拦截错误日志（Console Error, Spring Boot Stacktrace, 或 Playwright Trace）。
2. 自主分析是**网络连通性问题**（如凭证错误）、**业务逻辑问题**（如 VfsManager 零拷贝判断失效）还是**测试代码本身的 Bug**。
3. 自主修改源代码或测试脚本，并**重新触发执行**。
4. 该循环最多重试 3 次。若依然失败，必须暂停并向用户输出包含关键堆栈的排查报告。

### 4. 最终测试报告 (Test Debrief)
测试成功通过后，必须向用户汇报：
- [x] 测试场景（如：WebDAV 读取 -> 格式分析 -> S3 写入）。
- [x] 耗时与性能指标（重点关注大文件处理时是否有 OOM 风险，零拷贝策略是否成功命中）。
- [x] 沙盒环境（Sandbox）是否已在 `finally` 块中被正确物理清理。