# 当前测试与验收规范

> 测试目标不是“得到绿色输出”，而是证明对应层级的真实契约。不同层级证据必须分开报告，
> 不能把单元测试、mock Playwright、真实数据库和真实外部系统混称为“全链路通过”。

## 1. 基本原则

### 1.1 不猜配置

测试前先读 application、Vite/Playwright、Request DTO、Controller/Service 和环境变量示例。
命令找不到、端口不通、依赖缺失时先区分项目失败、环境准备失败和 Runner PATH 差异。

### 1.2 不绕过验收目标

如果目标是“用户能在页面创建作业”，不能用 API 创建成功代替。
如果目标是“真实执行失败显示原因”，不能 mock 一个 FAILED response 代替真实失败。

API 可用于 fixture 准备、清理、查询验证和明确不属于当前 UI 验收的前置条件，但报告必须说明。

### 1.3 核心断言 fail closed

如果某个元素/edge/Task 存在本身就是验收条件，就必须强断言存在，不能用条件分支包住后续断言。

### 1.4 状态语义不混用

`FAILED`、`WARN`、`PENDING_ARBITRATION`、`CANCELLED` 是不同状态。
名为“失败”的验收不能接受 WARN / PENDING_ARBITRATION 作为替代。

## 2. 验证层级

### L1：单元 / 纯契约

证明纯算法、record 不变量、mapper、状态判断、Graph/Port 规则。

### L2：模块集成

验证 Orchestrator、node lifecycle、plugin contract、VFS service 等模块组合。
使用 mock repository/in-memory substitute 时必须写明。

### L3：真实 PostgreSQL

证明 Flyway、constraint、transaction、row lock、restart recovery、并发状态机。
测试库随机命名，并只删除本次创建的数据库。

### L4：浏览器产品流程

真实 Chromium/Playwright 操作页面，验证表单、Dialog/menu、Vue Flow、URL/Back/Forward、
错误文案和状态呈现。业务 API 是否 mock 必须明确。

### L5：真实业务链路

真实后端 + 真实数据库 + 真实插件 + 真实浏览器。

GRAPH-01C 基准：

- 一次性 PostgreSQL；
- 真实 Spring Boot；
- 真实 `backend/plugins`；
- Vite preview；
- Chromium；
- 本地合成 TXT；
- 不使用 `page.route()` mock 业务 API；
- 真实进入 Run / Task 终态。

本地合成数据是允许的，因为这一层目标是产品闭环和节点执行，不是 WebDAV 互操作性。

### L6：真实外部系统验收

只有测试目标涉及对应外部系统时才要求真实 WebDAV、MinIO/S3、Ollama/OpenAI、
晋江/豆瓣网络行为。

例如测 WebDAV 中文子目录就必须真实 WebDAV；不能为了“更真实”让所有前端回归都依赖无关外部服务。

## 3. Graph / Pipeline 专项

Graph 保存至少验证节点、edge、端口、类型、基数、required input、executionPolicy 和问题定位。

Run 不能只看 status，要结合 Task 数量/状态、NodeAttempt 和实际产出/失败原因。

Task 成功必须能解释哪些节点真正执行；关键处理节点全 SKIPPED 时不能用整体绿色掩盖缺链路。

失败路径优先构造确定性失败，例如非法 UTF-8、必需端口缺失、明确非法配置或受控 plan drift。

## 4. 远程存储专项

涉及 WebDAV/S3 时测试根目录、子目录、Unicode 文件名、URL 编码、remotePath 完整性、
sandbox 下载，以及只读源不会被 MOVE/DELETE。

## 5. 前端专项

Playwright 优先用户可见 role/label/data-test。

Vuetify overlay 不用固定 sleep 猜动画；使用 visible/hidden 状态并注意 teleport。
有状态主 Dialog 不应依赖内部 menu 的 Escape 维持。

Vue Flow 端口按 handle id 定位；drag 后先断言 edge 真实存在，再验证编译行为。

## 6. 安全专项

测试和报告不得输出 API key、Cookie、WebDAV 密码、managed secret 明文、
带 token/query 的完整 URL 或用户真实私有文件内容。

## 7. 标准收口

小阶段优先跑定向测试。大阶段按需要组合：

```bash
./scripts/check.sh
```

```bash
cd frontend
npm run typecheck
npm run build
```

```bash
cd frontend
npx playwright test --config playwright.graph-v2-template.config.ts
```

```bash
./scripts/graph01c-e2e.sh
git diff --check
```

最终报告分列说明代码检查、单元测试、真实 PostgreSQL、浏览器、外部系统、是否 mock、
skip/exclude 和未覆盖边界。

## 8. 测试失败处理

出现失败时：保留证据 → 判断环境/测试/生产代码 → 找根因 → 修最小正确层 → 重跑原场景 →
相关回归。

不能通过放宽状态集合、无条件 sleep、跳过 selector、换假数据或改成 API 把失败“修绿”。
