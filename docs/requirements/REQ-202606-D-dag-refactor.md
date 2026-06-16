# REQ-202606-D: 真正的 DAG 编排引擎重构（模板/看板/归档节点全面改造）

> 需求状态：**进行中**
> 创建日期：2026-06-16
> 最后更新：2026-06-16

---

## 〇、防断连上下文（新会话恢复点）

如果会话意外中断，新会话 AI 只需说"继续处理 REQ-202606-D"，首读本文件即可恢复全部上下文。

**本需求的核心目标**：把"伪 DAG"变成"真 DAG"——消灭全局变量传递、硬编码节点名、上帝类 ArchiveNode，引入端口流转机制、FileSourceNode、AssetSaveNode，实现三轨制数据模型。

**讨论过的关键决策**：
1. 三轨制：白板(AssetDraft) + 端口(PortDef/PortPayload) + 控制总线(PipelineData)
2. 智能集水坑：悬空端口有 autoSaveRole 时自动隐式归档
3. 碰撞策略：AssetFile 全部共存（永远新增）；AssetAttachment 按 AssetRole.collisionPolicy 区分覆盖/降级
4. FileSourceNode 不参与 Task 级执行，只在 executeJob() 阶段被解析
5. context.getTargetFile() 保持隐式注入，V1 不端口化
6. outputPath 是幽灵字段，彻底删除
7. 删除 TxtExtractorNode（哑节点）、RenameNode（哑节点）、VideoFrameNode（TODO 空壳）
8. 删除不存在的节点名硬编码：FileSnifferNode、TmdbScraperNode

---

## 一、需求背景

当前系统的管线编排存在严重的技术债：
- ArchiveNode 是上帝类，硬编码 BOOK + ORIGINAL_SOURCE + EPUB_CONVERTED
- 节点间通过 PipelineData（全局 Map）暗度陈仓传递文件产物，连线形同虚设
- 前端 REQUIRES_INPUT / TERMINATOR_NODES / templateNeeds 硬编码节点名
- 配置对话框 v-if="name === 'RouterNode'" 特判
- PipelineJob 的 outputPath 无任何消费者（幽灵字段）
- TxtExtractorNode、RenameNode、VideoFrameNode 是哑节点/空壳
- PipelineKeys 中 CONVERTED_EPUB_SANDBOX、CONVERTED_EPUB、TARGET_PATH 是死 key

---

## 二、三轨制架构

系统内所有数据交互严格分三条轨道，禁止跨轨越界：

### 第一轨：全局白板（AssetDraft）
- **载体**：`AssetDraft` / `MediaDetailDraft`
- **用途**：元数据的提取、清洗与合并（title、summary、tags、categories 等）
- **规约**：所有节点直接读写 draft，不通过端口传递元数据
- **现有机制**：EntityDataOperator 标记的节点执行后自动 commitDraft

### 第二轨：物理传送带（端口）
- **载体**：`PortDef` / `PortPayload`
- **用途**：节点间文件/产物传递（EPUB 沙盒文件、封面 URL、采样文本等）
- **规约**：节点产出文件 → emitPortData → 引擎按连线分发 → 下游节点 getInput
- **智能集水坑**：悬空端口 + autoSaveRole → 自动生成隐式 VfsSaveCommand

### 第三轨：控制总线（PipelineData）
- **载体**：`TaskContext.setPipelineData / getPipelineData`
- **用途**：引擎策略配置（sourceFileAction）、流控信号（ROUTER_BRANCH）、节点 config 注入
- **规约**：仅限非业务控制信号，严禁传递业务数据或文件路径

---

## 三、功能需求详细清单

### D-0：死代码清理 + 哑节点删除（1天）

#### D-0.1 删除死 key
| 删除项 | 文件 | 原因 |
|--------|------|------|
| `PipelineKeys.CONVERTED_EPUB_SANDBOX` | PipelineKeys.java | 无写入者 |
| `PipelineKeys.CONVERTED_EPUB` | PipelineKeys.java | 已 @Deprecated，无消费者 |
| `PipelineKeys.TARGET_PATH` | PipelineKeys.java | 只有写入者无读取者 |
| `PipelineKeys.EXTRACTED_TEXT` | PipelineKeys.java | 只有写入者无读取者 |

#### D-0.2 删除 ArchiveNode 死代码
- 删除 ArchiveNode 第 63-77 行的 EPUB 产出块（读 CONVERTED_EPUB_SANDBOX，永远为 null）

#### D-0.3 删除哑节点插件
| 插件 | 原因 | 操作 |
|------|------|------|
| `txt-extractor` | EXTRACTED_TEXT 无消费者，BookTextAnalyzerNode 直接读本地文件 | 删除整个模块 |
| `rename` | execute() 只打了日志，没有任何实质产出（不改 draft、不产出 command） | 删除整个模块 |
| `video-frame` | execute() 只有 TODO 和 warn 日志，FFmpeg 从未集成 | 删除整个模块 |

**删除操作清单**：
- 删除 `plugins/txt-extractor/` 目录
- 删除 `plugins/rename/` 目录
- 删除 `plugins/video-frame/` 目录
- 从 `plugins/pom.xml` 移除三个 `<module>`
- 从前端 `REQUIRES_INPUT` Set 移除 `TxtExtractorNode`、`RenameNode`、`VideoFrameNode`
- 从前端 `REQUIRES_INPUT` Set 移除不存在的 `TmdbScraperNode`
- 删除 `backend/plugins/txt-extractor-1.0.0.jar`
- 删除 `backend/plugins/rename-1.0.0.jar`
- 删除 `backend/plugins/video-frame-1.0.0.jar`

#### D-0.4 删除前端硬编码
- JobCenter.vue：删除 `FileSnifferNode` 硬编码（此节点不存在）
- TemplateBuilder.vue：删除 RouterNode 的 `v-if` 特判（condition 已在 configSchema 里声明）

#### D-0.5 删除 outputPath 幽灵字段
- PipelineJob.java：删除 `outputStorageNodeId`、`outputPathText` 字段
- PipelineJobService.java：删除 extractGlobalConfigs() 中的 targetPath 写入
- PipelineTaskContextFactory.java：删除 buildContextForResume() 中的 TARGET_PATH 写入
- JobSubmitRequest.java：删除 outputPath 字段
- JobUpdateRequest.java：删除 outputPath 相关字段
- PipelineJobController.java：删除 submitJob/updateJob 中的 outputPath 处理
- JobCenter.vue：删除新建/编辑对话框中的输出路径 StoragePathSelector
- types.ts：PipelineJob / JobSubmitRequest / JobUpdateRequest 删除 outputPath 字段

#### D-0.6 清理无效 docs
- 删除 `docs/CODE-REVIEW-REPORT.md`（一次性审查报告，已过时）
- 删除 `docs/UI-FIXES-20260616.md`（一次性修复记录，已合入代码）
- 删除 `docs/CRITICAL-TEST-CHECKLIST.md`（已被 TEST-SPECIFICATION.md 覆盖）

**D-0 验收标准**：
- 后端编译通过
- 前端编译通过
- 手动启动后端，确认无启动报错
- 手动启动前端，确认页面无白屏
- 已有模板的 graphPayload 中含 TxtExtractorNode 时，引擎静默跳过不报错

---

### D-1：端口基础设施 + FileSourceNode + AssetSaveNode（4天）

#### D-1.1 pipeline-core 新增端口契约
**新增文件**：
- `pipeline-core/.../PortDef.java` — 端口定义 record
- `pipeline-core/.../PortPayload.java` — 端口数据包 record
- `pipeline-core/.../PortDirection.java` — 端口方向枚举

**PortDef 设计**：
```java
public record PortDef(
    String id,                    // 端口 ID，如 "out_cover", "in_file"
    String label,                 // 展示名
    PortDirection direction,      // INPUT 或 OUTPUT
    String dataType,              // "file" | "vfs_file" | "text" | "url"
    AssetRole autoSaveRole,       // 仅 OUTPUT：悬空时隐式归档角色（null=不自动归档）
    MediaCategory autoSaveCategory // 仅 OUTPUT：隐式归档分类（null=从 AssetDraft 推断）
) {}
```

**PipelineNode 接口扩展**：
```java
default List<PortDef> getPortDefs() { return List.of(); }
```

**TaskContext 接口扩展**：
```java
void emitPortData(String portId, Object data);
<T> T getInput(String portId, Class<T> type);
Map<String, Object> drainOutputPorts();  // 引擎收集后清空
```

**PipelineTaskContext 实现**：
- 新增 `Map<String, Object> outputPorts` 字段
- 新增 `Map<String, Object> inputPorts` 字段
- emitPortData 写入 outputPorts
- getInput 从 inputPorts 读取
- 引擎在节点执行后调用 drainOutputPorts，按连线分发到下游 inputPorts

**VfsSaveCommand 扩展**：
- 新增 `int executionIndex` 字段（来源节点在拓扑排序中的位置，碰撞排序用）

**AssetRole 枚举扩展**：
- 新增 `CollisionPolicy collisionPolicy` 字段
- COVER/BACKDROP/NFO_META → OVERWRITE
- SUBTITLE/EPUB_CONVERTED/ATTACHMENT 等 → DEMOTE
- ORIGINAL_SOURCE → OVERWRITE

**CollisionPolicy 枚举**：
```java
public enum CollisionPolicy {
    OVERWRITE,  // Last Write Wins
    DEMOTE      // 共存并降级（新 isPrimary=true，旧 isPrimary=false）
}
```

#### D-1.2 FileSourceNode
**位置**：`backend/.../pipeline/nodes/io/FileSourceNode.java`

```java
@NodeDef(name = "FileSourceNode", label = "文件源", icon = "📥",
         type = NodeType.INPUT)
public class FileSourceNode extends BaseInputNode {
    // configSchema: sourcePath(storage_path), sourceFileAction(select)
    // 不实现 execute() — INPUT 类型节点不参与 Task 级执行
    // getPortDefs(): out_file(OUTPUT, "vfs_file")
}
```

**引擎改造**：
- `PipelineJobService.executeJob()`：从图中找 FileSourceNode，读 config.sourcePath 执行扫描
- 兼容旧模板：图中无 FileSourceNode 时 fallback 到 Job 实体字段
- `buildExecutionPlan()`：FileSourceNode 作为 INPUT 类型自动过滤（现有逻辑已支持）

#### D-1.3 AssetSaveNode
**位置**：`backend/.../pipeline/nodes/io/AssetSaveNode.java`

```java
@NodeDef(name = "AssetSaveNode", label = "资产落盘", icon = "💾",
         type = NodeType.OUTPUT)
public class AssetSaveNode extends BaseOutputNode implements EntityDataOperator {
    // configSchema: 
    //   role(asset_role) — 选择 AssetRole
    //   category(media_category) — 选择 MediaCategory（可选，默认 AUTO_DETECT）
    // getPortDefs(): in_file(INPUT, "file|vfs_file|url")
    // execute():
    //   1. 从 in_file 端口获取文件数据
    //   2. 如果 in_file 为 null，从 context.getTargetFile() 获取（兼容源文件归档）
    //   3. 根据 config.role 和 config.category 产出 VfsSaveCommand
}
```

**关键逻辑**：源文件归档场景
- 用户画 FileSourceNode → AssetSaveNode(role=ORIGINAL_SOURCE)
- AssetSaveNode 的 in_file 端口接收 FileSourceNode 的 out_file
- 但 FileSourceNode 不参与 Task 执行，它的 out_file 数据由引擎注入
- AssetSaveNode fallback：如果 in_file 为 null 且 targetFile 存在，用 targetFile 构造 VfsSaveCommand

**sourceFileAction 传递**：
- FileSourceNode 的 config 中配置 sourceFileAction
- 引擎在 executeJob() 阶段读取，写入 globalConfigs（控制总线）
- AssetSaveNode 从 PipelineData 读取 sourceFileAction

#### D-1.4 VfsSaveExecutor 碰撞策略
- executeAll() 入口增加隐式 command 收集（智能集水坑）
- 按 executionIndex 排序所有 command
- AssetFile：永远新增（全部共存）
- AssetAttachment：按 AssetRole.collisionPolicy 执行 OVERWRITE 或 DEMOTE

#### D-1.5 PipelineGraphParser 端口解析
- 解析边的 sourcePort 和 targetPort 字段
- 传递给 Orchestrator 用于端口数据分发

#### D-1.6 Orchestrator 端口分发
- 节点执行后，调用 context.drainOutputPorts()
- 根据图的边和端口信息，将输出数据注入下游节点的 inputPorts
- 在 orchestrator.run() 循环内，每个节点执行前注入 input 数据

**D-1 验收标准**（每个子项完成后立即测试）：
- D-1.1 完成后：后端编译通过，PipelineTaskContext 单元测试通过
- D-1.2 完成后：手动创建含 FileSourceNode 的模板，启动 Job，验证扫描逻辑
- D-1.3 完成后：手动创建 FileSourceNode → AssetSaveNode 的模板，验证源文件归档
- D-1.4 完成后：测试同角色多 command 的碰撞行为（覆盖 vs 共存）
- D-1.5+D-1.6 完成后：FormatConverterNode → AssetSaveNode 端口连线端到端测试

---

### D-2：现有节点端口化改造（2天）

#### D-2.1 FormatConverterNode 改造
- 删除 `addCommand(EPUB_CONVERTED)` — 不再自己产出 VfsSaveCommand
- execute() 末尾改为 `context.emitPortData("out_epub", sandboxFile)`
- 声明 getPortDefs()：`out_epub(OUTPUT, "file")`
- **测试**：画 FormatConverterNode → AssetSaveNode(role=EPUB_CONVERTED) 模板，验证 EPUB 落盘

#### D-2.2 刮削节点改造
- DoubanScraperNode：删除 `addCommand(封面URL)`，改为 `emitPortData("out_cover", coverUrl)`
- JjwxcScraperNode：同上
- 声明 getPortDefs()：`out_cover(OUTPUT, "url", autoSaveRole=COVER, autoSaveCategory=BOOK)`
- **测试**：只放一个 DoubanScraperNode（不连 AssetSaveNode），验证集水坑自动归档封面

#### D-2.3 ArchiveNode 标记 @Deprecated
- 添加 @Deprecated 注解和注释
- 与 AssetSaveNode 共存一个版本，给用户迁移时间
- **测试**：使用旧模板（含 ArchiveNode）仍能正常运行

#### D-2.4 集水坑逻辑实现
- 在 VfsSaveExecutor.executeAll() 入口：
  1. 收集 context.drainOutputPorts() 中未被消费的端口数据
  2. 检查端口的 autoSaveRole
  3. 有 autoSaveRole 的悬空端口 → 自动生成 VfsSaveCommand
- 仲裁场景兜底：检查 AssetDraft.coverUrl 有值但无封面 command → 自动补一条
- **测试**：只放 DoubanScraperNode 的模板，验证封面自动落盘

**D-2 验收标准**（逐节点测试）：
- FormatConverterNode → AssetSaveNode：EPUB 正确落盘
- DoubanScraperNode 悬空：封面通过集水坑自动落盘
- DoubanScraperNode → AssetSaveNode(COVER)：封面通过显式连线落盘
- 仲裁恢复后：封面正确落盘
- 旧模板（含 ArchiveNode）：仍能正常运行

---

### D-3：前端画布升级 + Schema 驱动（3天）

#### D-3.1 FlowNode 多端口渲染
- 当前 FlowNode.vue 只有固定左入右出两个 Handle
- 改为根据节点的 getPortDefs() 动态渲染多个 Handle
- 每个 Handle 带 id 属性，对应 PortDef.id
- VueFlow 连线时自动携带 sourceHandle/targetHandle

#### D-3.2 配置对话框 Schema 驱动
- 删除所有 `v-if="name === 'RouterNode'"` 等硬编码特判
- 所有字段 100% 遍历 configSchema 动态渲染
- 新增 field type 渲染组件：
  - `asset_role` → v-select，options 从 Dictionary API 获取
  - `media_category` → v-select，options 从 Dictionary API 获取
  - `select` → v-select（当前定义了但没渲染，补上）
  - `toggle` → v-switch（当前定义了但没渲染，补上）

#### D-3.3 useDagValidation composable
- 从 TemplateBuilder.vue 抽离验证逻辑
- 环检测：Kahn 算法（与后端 PipelineGraphParser 一致）
- 连通性检查：孤立节点检测
- 替换 REQUIRES_INPUT / TERMINATOR_NODES 硬编码：
  - 需要入边：nodeType 为 PROCESSING 或 OUTPUT 的节点
  - 终止节点：nodeType 为 OUTPUT 的节点
- 断路器检查：有输出端口但无 autoSaveRole 且悬空 → 标红警告

#### D-3.4 JobCenter templateNeeds 改造
- 删除 `nodes.some(n => n.name === 'FileSnifferNode')` 硬编码
- 改为：检查图中是否有 nodeType 为 INPUT 的节点 → needsInput
- 新建 Job 对话框：如果有 INPUT 节点，显示输入路径选择器；否则隐藏

**D-3 验收标准**：
- 拖入 FileSourceNode，看到左侧有 out_file 端口手柄
- 拖入 AssetSaveNode，看到右侧有 in_file 端口手柄
- 连线后，Edge 数据携带 sourcePort/targetPort
- 双击 AssetSaveNode，配置弹窗显示 role 下拉和 category 下拉
- 保存模板时，断路器检查生效

---

### D-4：TemplateBuilder 拆路由 + 旧代码移除（2天）

#### D-4.1 模板页面拆分
- 列表页：`/workshop/templates` → TemplateListView.vue
- 编辑器页：`/workshop/templates/new` 和 `/workshop/templates/:id/edit` → TemplateEditorView.vue
- 编辑器状态用 Pinia store 持久化
- 新建时用 `/new`，保存时生成真实 ID

#### D-4.2 删除 ArchiveNode
- 删除 `backend/.../pipeline/nodes/io/ArchiveNode.java`
- 删除 `backend/plugins/archive-node-1.0.0.jar`（如果存在）

#### D-4.3 删除 PipelineJob 旧字段
- 已在 D-0.5 删除 outputPath 字段
- D-4 阶段清理所有剩余引用（前端 JobDetailView、JobUpdateRequest 等）
- 删除 JobCenter 编辑对话框中的 outputPath 相关 UI

#### D-4.4 全量回归测试
- 创建新模板（FileSourceNode → TxtExtractorNode已删 → ChapterParserNode → BookTextAnalyzerNode → FormatConverterNode → AssetSaveNode×2）
- 启动 Job，验证端到端流程
- 验证旧模板（含 ArchiveNode）的错误提示（ArchiveNode 已删除，引导用户用 AssetSaveNode）

**D-4 验收标准**：
- 模板列表和编辑器独立路由，刷新不丢状态
- 新模板全流程端到端通过
- 前端无硬编码节点名
- 后端无死代码、无幽灵字段

---

## 四、测试策略

### 逐节点增量测试（强制要求）

**每完成一个子项，必须立即测试，不许累积。** 具体节奏：

| 完成项 | 立即测试 |
|--------|---------|
| D-0 全部 | 后端编译 → 启动 → 前端编译 → 启动 → 页面无报错 |
| D-1.1 端口契约 | PipelineTaskContext 单元测试：emitPortData + getInput + drainOutputPorts |
| D-1.2 FileSourceNode | 手动创建模板 → 启动 Job → 验证文件扫描 |
| D-1.3 AssetSaveNode | FileSourceNode → AssetSaveNode 模板 → 验证源文件归盘 |
| D-1.4 碰撞策略 | 同角色多 command 测试（覆盖 vs 共存） |
| D-1.5+D-1.6 端口分发 | FormatConverterNode → AssetSaveNode 端到端 |
| D-2.1 FormatConverterNode | EPUB 正确落盘 |
| D-2.2 刮削节点 | 封面自动落盘（集水坑） |
| D-2.4 集水坑 | 仲裁恢复后封面落盘 |
| D-3.1 多端口渲染 | 前端能看到端口手柄 |
| D-3.2 Schema 驱动 | 双击节点弹窗全部走 configSchema |
| D-3.3 useDagValidation | 保存模板时校验生效 |
| D-4 全部 | 全流程端到端回归 |

### 测试数据
- 输入：WebDAV-只读源（CLAUDE.md 第四节定义的连接信息）
- 输出：本地存储（由 StorageRoutingService 动态路由）
- 禁止使用本地临时文件替代 WebDAV

---

## 五、文件修改预估清单

### pipeline-core（纯 POJO 层）
| 文件 | 改动 |
|------|------|
| `PortDef.java` | 新建 |
| `PortPayload.java` | 新建 |
| `PortDirection.java` | 新建 |
| `CollisionPolicy.java` | 新建 |
| `AssetRole.java` | +collisionPolicy 字段 |
| `PipelineNode.java` | +getPortDefs() default 方法 |
| `TaskContext.java` | +emitPortData / getInput / drainOutputPorts |
| `PipelineTaskContext.java` | 实现端口方法，+outputPorts/inputPorts 字段 |
| `VfsSaveCommand.java` | +executionIndex 字段 |
| `PipelineKeys.java` | 删除 CONVERTED_EPUB_SANDBOX、CONVERTED_EPUB、TARGET_PATH、EXTRACTED_TEXT |

### backend
| 文件 | 改动 |
|------|------|
| `FileSourceNode.java` | 新建 |
| `AssetSaveNode.java` | 新建 |
| `ArchiveNode.java` | D-0 删死代码，D-2 标记 @Deprecated，D-4 彻底删除 |
| `DoubanScraperNode.java` | 封面走端口 |
| `JjwxcScraperNode.java` | 封面走端口 |
| `PipelineJob.java` | 删除 outputPath 相关字段 |
| `PipelineJobService.java` | 扫描逻辑从 FileSourceNode config 读取 |
| `PipelineTaskContextFactory.java` | 删除 TARGET_PATH 写入 |
| `VfsSaveExecutor.java` | +集水坑 +碰撞策略 |
| `AssetFileDbHandler.java` | 去重逻辑改为永远新增 |
| `AssetAttachmentDbHandler.java` | +碰撞策略（DEMOTE 时设置 isPrimary） |
| `PipelineGraphParser.java` | +边端口解析 |
| `PipelineOrchestrator.java` | +端口数据分发 |
| `JobSubmitRequest.java` | 删除 outputPath |
| `JobUpdateRequest.java` | 删除 outputPath |
| `PipelineJobController.java` | 删除 outputPath 处理 |

### plugins
| 模块 | 改动 |
|------|------|
| `txt-extractor/` | 整个删除 |
| `rename/` | 整个删除 |
| `video-frame/` | 整个删除 |
| `format-converter/FormatConverterNode.java` | addCommand → emitPortData |
| `jjwxc-scraper/JjwxcScraperNode.java` | 封面走端口 |
| `plugins/pom.xml` | 移除三个 module |

### frontend
| 文件 | 改动 |
|------|------|
| `FlowNode.vue` | 多端口 Handle 渲染 |
| `TemplateBuilder.vue` | 拆分为 ListView + EditorView |
| `JobCenter.vue` | 删除 FileSnifferNode 硬编码、删除 outputPath UI |
| `types.ts` | PipelineJob 删除 outputPath 字段 |
| `useDagValidation.ts` | 新建 composable |

### docs
| 文件 | 改动 |
|------|------|
| `CODE-REVIEW-REPORT.md` | 删除（已过时） |
| `UI-FIXES-20260616.md` | 删除（一次性记录） |
| `CRITICAL-TEST-CHECKLIST.md` | 删除（被 TEST-SPECIFICATION.md 覆盖） |

---

## 六、总工期：9 天

| Phase | 天数 | 内容 |
|-------|------|------|
| D-0 | 1 | 死代码清理 + 哑节点删除 + outputPath 删除 + docs 清理 |
| D-1 | 4 | 端口基础设施 + FileSourceNode + AssetSaveNode + 碰撞策略 |
| D-2 | 2 | 现有节点端口化 + 集水坑 + ArchiveNode @Deprecated |
| D-3 | 3 | 前端多端口 + Schema 驱动 + useDagValidation |
| D-4 | 2 | TemplateBuilder 拆路由 + 旧代码移除 + 全量回归 |

---

## 七、进度追踪

| Phase | 状态 | 完成日期 | 备注 |
|-------|------|---------|------|
| D-0 | ⬜ 未开始 | — | — |
| D-1 | ⬜ 未开始 | — | — |
| D-2 | ⬜ 未开始 | — | — |
| D-3 | ⬜ 未开始 | — | — |
| D-4 | ⬜ 未开始 | — | — |
