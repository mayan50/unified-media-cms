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

> **🤖 AI 行为规范**：当用户下达类似“测试 WebDAV 到 S3 的流转”或“使用真实数据测试 XX 节点”的指令时，你必须进入【真实数据 E2E 测试模式】。你将作为一个自动化测试工程师，利用用户提供的测试环境独立完成闭环测试。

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