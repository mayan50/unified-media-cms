# 流水线全链路测试规范 (Pipeline Full-Chain Test Specification)

> **文档性质**：强制执行规范。每次测试开始前必须先读本文档。
> **版本**：v1.0 | 2026-06-13
> **来源**：流水线引擎核心 Bug 排查实战（7 个 Bug，6 个致命/严重），以及用户多次纠正的汇总。

---

## 一、为什么需要这份规范

2026-06-13 的流水线引擎排查暴露了一个可怕的事实：**测试"全绿"但功能完全不能用**。

| 假象 | 真相 |
|------|------|
| Job 状态=SUCCESS | 所有处理节点被 SKIPPED，什么都没干 |
| curl 接口返回 200 | 前端页面打不开 / 数据不显示 |
| 根目录文件能下载 | 子目录文件 404（路径前缀丢失） |
| 模板创建成功 | 节点没连线，执行时只跑前置检查 |
| LLM 节点 SKIPPED=正常 | 文件根本没下载到本地，localPath=null |

**根因**：测试只验证了"接口通不通"，没有验证"流程跑不跑得通"。

---

## 二、十三条铁律（The 13 Iron Rules）

> 违反任何一条，测试结果视为无效。不商量。

### 第一条：不猜配置，不造配置

**必须做：**
- 读 `application.yml` 确认端口号、Ollama 地址、数据库连接
- 读 `playwright.config.ts` 确认前端地址
- 不确定的配置（如 Ollama 地址、API Key）**必须问用户**，用户不回答就停

**绝对不能做：**
- ❌ 猜端口是 8080（实际是 8090）
- ❌ Ollama 地址写成 localhost:11434（实际在 192.168.0.121:11434）
- ❌ API Key 写 sk-test 糊弄
- ❌ 凭经验默认配置值

**血泪案例**：LLM 节点全部失败，因为 application.yml 里 ollama.base-url 写的是 localhost:11434，而 Ollama 实际部署在 192.168.0.121。排查了 30 分钟才定位。

---

### 第二条：测试数据必须用真实环境

**必须做：**
- 用 WebDAV（只读源）+ MinIO/本地（输出端）测试
- 用 WebDAV 上真实的 .epub / .txt / .pdf / .azw3 文件
- 测试中文路径：`/蓝汐/《贤妻良妇》蓝_汐.txt`
- 测试 URL 编码路径：`/%E8%93%9D%E6%B1%90`

**绝对不能做：**
- ❌ 用 `/tmp/e2e-test-input/测试小说.txt` 代替 WebDAV 文件
- ❌ 只用 .txt 文件测试（WebDAV 上 80% 是 .epub）
- ❌ 只用英文路径测试
- ❌ 用假凭证创建存储节点

**血泪案例**：测试全用本地 .txt 文件跑通了，但 WebDAV 上实际是 .epub 文件，所有 TXT 节点被 SKIPPED。模板只支持 TXT 但数据源是 EPUB——测试数据与真实数据完全脱节。

---

### 第三条：不能只测接口通不通，必须测流程闭环

**必须做：**
- 创建存储节点 → 浏览验证能看到文件
- 创建模板 → 打开编辑器验证连线存在
- 创建 Job → 点进详情页看任务状态和节点日志
- Job SUCCESS → 验证资产被创建、输出有新文件、元数据被填充
- 点击 AI 分析 → 验证返回结果、结果可应用

**绝对不能做：**
- ❌ `curl POST /api/pipeline/jobs` 返回 200 就算通过
- ❌ Job status=SUCCESS 就算通过，不看具体跑了哪些节点
- ❌ 创建完就跑，不验证结果

**闭环检查清单：**

```
创建 → 列表可见 → 详情可点 → 数据正确 → 下游可用
  ↑                                    |
  └── 没走到这一步，测试就不算通过 ──────┘
```

**血泪案例**：Job 显示 SUCCESS，实际上所有处理节点被 SKIPPED。原因：文件没下载到本地（localPath=null），节点 canExecute 全部返回 false。测试只看了 status 字段，没看节点执行日志。

---

### 第四条：不能绕路，必须修根本问题

**必须做：**
- 遇到报错，看堆栈，定位根因，修复代码
- WebDAV 中文路径 404 → 排查 URL 编码问题
- 节点 SKIPPED → 打日志看 canExecute 为什么返回 false
- 子目录文件下载失败 → 排查 href 路径解析

**绝对不能做：**
- ❌ WebDAV 中文路径扫不到文件 → 换成本地文件
- ❌ Ollama 连不上 → 创建"不依赖 LLM 的简单模板"
- ❌ Vuetify v-select 难点击 → 跳过这个测试用例
- ❌ 任何"换个方式绕过去"的操作

**判断标准**：如果你在对自己说"换个简单的方式先跑通"——这是绕路信号，立刻停下，修根本问题。

---

### 第五条：远端文件必须下载到本地才能测试节点

**必须做：**
- WebDAV/S3 文件在执行节点前必须下载到沙盒
- 验证 `localPath` 不为 null
- 验证沙盒文件真实存在且可读

**绝对不能做：**
- ❌ 假设 localPath 已经设好了（WebDAV adapter 返回 localPath=null）
- ❌ 跳过下载步骤直接执行节点

**验证方法：**
```java
// 在 executeFilePipeline 之前，检查：
assert file.getLocalPath() != null : "远端文件未下载到本地沙盒";
assert java.nio.file.Files.exists(Path.of(file.getLocalPath())) : "沙盒文件不存在";
```

**血泪案例**：WebDAV adapter 的 listFiles 返回 VfsFile.localPath=null，但节点代码用 `PipelineTaskContext.getLocalPath()` 取路径。节点以为文件在本地，实际根本没下载。这个 Bug 被 canExecute=false 掩盖了——测试时只看到"SKIPPED"，以为格式不匹配，没发现是文件根本没到位。

---

### 第六条：中文路径和 URL 编码必须专项测试

**必须做：**
- 测试含中文的目录名：`/蓝汐/`、`/已整理txt文件/`
- 测试含中文的文件名：`《贤妻良妇》蓝_汐.txt`
- 测试含特殊字符的文件名：`拉模拉样完结)(GL).txt`
- 测试 URL 编码路径：`/%E8%93%9D%E6%B1%90`（蓝汐）
- 验证 browse API 和 pipeline 使用相同的路径编解码逻辑

**绝对不能做：**
- ❌ 只用英文路径测试
- ❌ 只用 URL 编码路径测试（不验证解码后是否正确）
- ❌ 假设 Sardine/Ollama/MinIO 都能正确处理中文

**已知陷阱：**
1. Sardine 返回的 href 是服务器相对路径且小写编码（`%e8` 不是 `%E8`），与 baseUrl 不匹配
2. 数据库存的路径可能是 URL 编码形式，Sardine 会双重编码
3. 文件名中的 `_` 和 `()` 可能被正则误拆

---

### 第七条：多格式文件必须都测到

**必须做：**
- 用包含多种格式的数据源测试（不能只有 .txt）
- 验证每种格式都有对应的处理节点能执行
- 验证无对应节点的格式被正确 SKIPPED（而非卡死/报错）
- 模板应包含所有支持的格式节点（利用 canExecute 隐式路由）

**绝对不能做：**
- ❌ 模板只有 TXT 节点，测试也只用 TXT 文件
- ❌ 跳过 EPUB/PDF/AZW3 格式的测试
- ❌ 测试数据和真实数据格式不一致

**隐式路由模板示例：**
```
TxtExtractorNode → ChapterParserNode → BookTextAnalyzerNode ──┐
                                                                ├→ ArchiveNode
EpubMetaParserNode ───────────────────────────────────────────┘

TXT 文件：前三个节点执行，EPUB 节点跳过
EPUB 文件：EPUB 节点执行，前三个跳过
PDF/AZW3：全部跳过，仅归档
```

---

### 第八条：全 SKIPPED 不是 SUCCESS

**必须做：**
- 检查每个节点的实际执行状态（SUCCESS / SKIPPED / FAILED）
- 所有处理节点全 SKIPPED 时，任务应标记为 SKIPPED 而非 SUCCESS
- SKIPPED 任务应记录原因（哪个格式没有匹配的处理器）

**绝对不能做：**
- ❌ 只要 Job 整体 status=SUCCESS 就算通过
- ❌ 不看节点级日志，只看任务级状态
- ❌ ArchiveNode 执行了就认为任务成功（归档≠处理）

**验证 SQL：**
```sql
-- 不只看任务状态，必须看节点执行明细
SELECT t.file_path, nl.node_name, nl.status
FROM pipeline_task_node_logs nl
JOIN pipeline_tasks t ON nl.task_id = t.id
ORDER BY t.file_path, nl.start_time;
```

---

### 第九条：子目录和根目录必须分别测试

**必须做：**
- 测试根目录扫描（`/`）
- 测试一级子目录（`/蓝汐/`）
- 测试含中文的子目录
- 验证子目录文件的 remotePath 包含目录前缀

**绝对不能做：**
- ❌ 只测根目录，假设子目录也一样
- ❌ 不验证 VfsFile.remotePath 是否包含完整路径

**血泪案例**：根目录文件下载正常，但子目录文件的 remotePath 只有文件名没有目录前缀。原因是 Sardine 返回的 href 是服务器相对路径（`/book/unfinished/%e8%93%9d/...`），与 baseUrl（`https://webdav.mayan50.cn/book/unfinished/`）不匹配，回退到只用文件名。

---

### 第十条：前端测试不能退化为 API 测试

**必须做：**
- Playwright 测试模拟用户操作：打开页面→填表→点按钮→验证结果
- 用户说了用 Playwright 就用 Playwright，不要回到 curl
- 前端无法自动化的部分（如 VueFlow 拖拽连线），可以用 API 保证数据正确性，但必须在前端验证展示

**绝对不能做：**
- ❌ `request.post('/api/pipeline/jobs', ...)` 代替用户在页面创建 Job
- ❌ `request.post('/api/storage-nodes', ...)` 代替用户填写存储配置
- ❌ 用户说用 Playwright，你又回到 curl

**例外（有限允许）：**
- VueFlow 拖拽连线用 Playwright 确实难以自动化 → 可以用 API 创建连线的模板数据，但**必须**在前端打开模板编辑器验证连线显示正确
- Vuetify v-select 复杂交互 → 可以用 `page.evaluate()` + fetch，但**必须**在前端验证结果

---

### 第十一条：模板没有连线等于没有模板

**必须做：**
- 模板保存时后端必须校验：至少有 1 个节点、至少有 1 条边、边的 source/target 指向存在的节点
- 创建模板后，在前端打开编辑器验证节点和连线都渲染了
- 测试无连线模板应被拒绝（400 而非 200）

**绝对不能做：**
- ❌ 只 POST 了 nodes 没有 edges，就认为模板创建成功
- ❌ 不验证模板编辑器里连线是否真的存在
- ❌ 跳过 DAG 校验

---

### 第十二条：LLM 配置必须真实连通

**必须做：**
- 配置 Ollama/OpenAI 时，先验证连通性（curl 测试 /api/tags 或 /v1/models）
- 使用真实的模型名称（从 Ollama 模型列表拉取，而非手写）
- LLM 配置页做成动态的：填地址 → 拉取模型列表 → 下拉选择

**绝对不能做：**
- ❌ apiKey 写 sk-test
- ❌ baseUrl 写 localhost（除非 Ollama 真在本地）
- ❌ 创建"不依赖 LLM 的简单模板"来绕过 LLM 连接问题
- ❌ 不验证 LLM 是否真的在运行

---

### 第十三条：不确认的就不做

**必须做：**
- 不确定的配置，问用户
- 用户不回答，就停下来等，不要自作主张
- 修复 Bug 时，先确认修复方向对不对（加日志→看现象→确认根因→修代码）

**绝对不能做：**
- ❌ 不确定 Ollama 地址就瞎写
- ❌ 不确定 API 参数格式就猜
- ❌ 不确定节点为什么 SKIPPED 就加"跳过该节点"的逻辑

---

## 三、标准测试流程（Standard Test Procedure）

以下流程是每次测试必须遵守的步骤，按顺序执行，不可跳步。

### Step 0：环境就绪检查

```
□ 读 application.yml 确认后端端口、Ollama 地址、数据库连接
□ 读 playwright.config.ts 确认前端地址
□ 确认后端进程在运行：curl http://localhost:{port}/actuator/health
□ 确认前端进程在运行：curl http://localhost:5173/
□ 确认 Ollama 可连通：curl http://{ollama-host}:11434/api/tags
□ 确认 MinIO 可连通：curl http://localhost:9000/minio/health/live
```

### Step 1：存储节点验证

```
□ 前端打开 Settings → Storage 页面
□ 验证 WebDAV 节点存在且可 browse（看到文件列表）
□ 验证输出节点存在且可 browse
□ 测试中文路径：browse /蓝汐/ 目录
□ 测试 URL 编码路径：browse /%E8%93%9D%E6%B1%90
```

### Step 2：LLM 配置验证

```
□ 前端打开 Settings → AI 页面
□ 验证 Ollama 地址正确（不是 localhost:11434）
□ 点击"加载模型列表"，验证下拉出现模型
□ 选择模型，保存配置
□ 验证保存成功（刷新页面后配置不丢失）
```

### Step 3：模板验证

```
□ 前端打开 Workshop → Templates 页面
□ 打开模板编辑器
□ 验证节点数量正确
□ 验证连线数量正确（没有连线=模板无效）
□ 验证包含多种格式的处理节点（TXT + EPUB 至少）
```

### Step 4：Job 执行验证

```
□ 创建 Job，选择真实 WebDAV 数据源
□ 启动 Job
□ 等待执行完成（轮询状态，不要只等固定时间）
□ 点进 Job 详情页，查看每个任务的节点日志
```

### Step 5：结果验证（最关键）

```
□ 查看 pipeline_tasks 表：每个任务的 status
□ 查看 pipeline_task_node_logs 表：每个节点的执行状态
□ 验证 TXT 文件：TxtExtractor + ChapterParser + BookTextAnalyzer 全部 SUCCESS
□ 验证 EPUB 文件：EpubMetaParserNode SUCCESS
□ 验证无处理器格式：处理节点 SKIPPED，ArchiveNode SUCCESS
□ 验证资产被创建：assets 表有新记录
□ 验证元数据被填充：title、summary、分类、标签不为空
```

### Step 6：异常场景验证

```
□ 无连线模板应被拒绝保存（400）
□ 全 SKIPPED 任务应标记 SKIPPED（不是 SUCCESS）
□ 不存在的存储节点路径应报错
□ Ollama 不可达时 LLM 节点应 WARN 而非挂死
```

---

## 四、反面案例库（Anti-Pattern Gallery）

> 以下是真实发生过的错误操作，以后绝对禁止。

### 反面案例 1：用 API 代替前端操作

```
❌ curl -X POST /api/pipeline/jobs -d '{"name":"test",...}'
✅ Playwright: 打开 Workshop → 点创建 → 填表 → 点启动
```

### 反面案例 2：测试数据与真实数据脱节

```
❌ 用 /tmp/test-input/测试小说.txt 测试 TXT 流水线
✅ 用 WebDAV /蓝汐/ 目录下的真实 TXT 文件
```

### 反面案例 3：只看状态码不看内容

```
❌ Job status=SUCCESS → 测试通过
✅ 查节点日志：4个SKIPPED + 1个ArchiveNode → 实际什么都没处理
```

### 反面案例 4：遇到困难绕路

```
❌ WebDAV 中文路径 404 → 换本地文件
✅ 排查 Sardine href 编码问题，修复 resolveRelativePath()
```

### 反面案例 5：配置瞎猜

```
❌ Ollama 大概在 localhost:11434 吧
✅ 问用户确认 → http://192.168.0.121:11434
```

### 反面案例 6：绕过 LLM 测试

```
❌ LLM 连不上 → 创建"不依赖 LLM 的简单模板"
✅ 排查连接问题 → Ollama 地址配错了 → 修复后重新测试
```

### 反面案例 7：不验证子目录

```
❌ 根目录文件能下载 → 子目录应该也行
✅ 单独测试子目录 → 发现 remotePath 丢了目录前缀
```

---

## 五、Bug 排查方法论

当节点被 SKIPPED 或 Job 失败时，按以下顺序排查：

### 第一步：看节点日志

```sql
SELECT t.file_path, nl.node_name, nl.status, nl.log_output
FROM pipeline_task_node_logs nl
JOIN pipeline_tasks t ON nl.task_id = t.id
ORDER BY t.file_path, nl.start_time;
```

### 第二步：看 canExecute 原因

在 PipelineOrchestrator 里加临时日志：
```java
VfsFile target = PipelineTaskContext.getTarget(context);
log.info("[canExecute] node={} target={} mimeType={} format={} localPath={}",
    nodeName, target != null ? target.getFileName() : "NULL",
    target != null ? target.getMimeType() : "N/A",
    target != null ? target.getFormat() : "N/A",
    target != null ? target.getLocalPath() : "N/A");
```

**关键指标：**
- `localPath=NULL` → 文件没下载到沙盒（致命）
- `mimeType=NULL` / `format=UNKNOWN` → 格式检测失败
- `format=EPUB` 但 `canExecute` 检查的是 `TXT` → 模板格式不匹配

### 第三步：看文件下载日志

```
grep "LifecycleManager.*Downloaded\|LifecycleManager.*Failed to download" /tmp/cms-backend.log
```

### 第四步：看 Ollama 连通性

```bash
curl http://{ollama-host}:11434/api/ps  # 查看当前加载的模型
curl http://{ollama-host}:11434/api/tags  # 查看可用模型
```

### 第五步：看 WebDAV 路径解析

```
grep "WebDAV.*href\|resolveRelativePath\|resolveUrl" /tmp/cms-backend.log
```

---

## 六、快速参考卡片

### 关键端口和地址

| 服务 | 地址 | 来源 |
|------|------|------|
| 后端 | `http://localhost:8090` | application.yml |
| 前端 | `http://localhost:5173` | vite.config.ts |
| Ollama | `http://192.168.0.121:11434` | 问用户 |
| MinIO | `http://localhost:9000` | CLAUDE.md |
| PostgreSQL | `localhost:5432/unified_media_cms` | application.yml |

### 关键数据库查询

```sql
-- 任务状态统计
SELECT status, count(*) FROM pipeline_tasks GROUP BY status;

-- 节点执行明细
SELECT t.file_path, nl.node_name, nl.node_label, nl.status, nl.duration_ms
FROM pipeline_task_node_logs nl
JOIN pipeline_tasks t ON nl.task_id = t.id
ORDER BY t.file_path, nl.start_time;

-- 资产元数据检查
SELECT title, summary, media_type FROM assets ORDER BY created_at DESC LIMIT 10;
```

### 模板格式标准

```json
{
  "nodes": [
    { "id": "n1", "name": "TxtExtractorNode", "type": "processing", "position": {"x": 100, "y": 100} },
    { "id": "n2", "name": "ChapterParserNode", "type": "processing", "position": {"x": 300, "y": 100} },
    { "id": "n3", "name": "BookTextAnalyzerNode", "type": "processing", "position": {"x": 500, "y": 100} },
    { "id": "n4", "name": "EpubMetaParserNode", "type": "processing", "position": {"x": 300, "y": 300} },
    { "id": "n5", "name": "ArchiveNode", "type": "output", "position": {"x": 700, "y": 200} }
  ],
  "edges": [
    { "source": "n1", "target": "n2" },
    { "source": "n2", "target": "n3" },
    { "source": "n3", "target": "n5" },
    { "source": "n4", "target": "n5" }
  ]
}
```

**关键**：必须有 edges！没有 edges 的模板等于没有模板。

---

## 七、版本历史

| 版本 | 日期 | 变更 |
|------|------|------|
| v1.0 | 2026-06-13 | 初始版本，基于流水线引擎 7 个 Bug 排查实战和用户 4 次纠正 |
