# MAM 流水线架构重构 — Command-Executor 模式

> 版本：1.0  
> 日期：2026-06-07  
> 状态：开发中

---

## 一、重构背景与架构愿景

现有流水线系统存在以下问题：

- **文件 I/O 耦合过重**：Node 内部直接注入 Repository 和 StorageAdapter，混合计算与写入
- **内存溢出风险（OOM）**：中间产物通过 `byte[]` 在内存中传递（如 `CONVERTED_EPUB`）
- **扩展性受限**：新增存储类型或数据库表需要改动核心代码

本次重构的愿景是将系统打造为高度解耦、完全遵循开闭原则（OCP）、支持异构插件扩展的通用数据流编排平台。

### 核心架构四大支柱

| # | 支柱 | 说明 |
|---|------|------|
| 1 | 动静分离（Command-Executor） | Node 只做纯计算，产出 Command 指令；Executor 统一执行落盘 |
| 2 | 零拷贝与沙盒双轨制 | VFS URI 级零拷贝流转；CPU 产物走沙盒临时目录，禁止 `byte[]` 内存传递 |
| 3 | 模板与策略双重解耦 | VfsSaveExecutor 模板骨架 + VfsTransferStrategy / VfsDbHandler 策略群 |
| 4 | 强类型数据规约 | 全站统一枚举，取缔魔法字符串 |

---

## 二、强类型枚举定义

开发规范：在组件间传参、配置读取、构造命令时，强制使用以下枚举。

### 2.1 MediaCategory（已有，保持不变）

```java
public enum MediaCategory {
    BOOK, VIDEO, AUDIO, IMAGE, DOCUMENT, ARCHIVE, EXECUTABLE, UNKNOWN
}
```

### 2.2 AssetRole（新建 — 全局统一角色枚举）

替代所有魔法字符串（如 `"COVER"`、`"ORIGINAL"`）。

```java
public enum AssetRole {
    // 主体文件
    ORIGINAL_SOURCE, EPUB_CONVERTED,
    // 附件
    COVER, BACKDROP, SUBTITLE, NFO_META
}
```

### 2.3 TargetEntityType（新建 — 数据库写入目标指示器）

```java
public enum TargetEntityType {
    ASSET_FILE,        // 写入 asset_files 表
    ASSET_ATTACHMENT,  // 写入 asset_attachments 表
    CREATOR_PROFILE,   // 预留：创作者头像等
    NO_DB_REQUIRED     // 纯 API 通知等，无需写库
}
```

---

## 三、指令体系

### 3.1 PipelineCommand 接口（扩展性基石）

```java
public interface PipelineCommand {
    String getCommandType();
}
```

必须保留接口。未来第三方插件可实现 `PushToEmbyCommand`、`SendEmailCommand` 等。

### 3.2 VfsSaveCommand（万能落盘指令）

```java
public record VfsSaveCommand(
    String source,               // 大一统输入：http://, local://, /tmp/沙盒绝对路径
    MediaCategory mediaCategory,
    AssetRole targetRole,        // 全局统一枚举
    TargetEntityType targetEntity,
    String originalFileName      // Pebble 渲染所需的文件名
) implements PipelineCommand {

    // 静态工厂 1：URI 来源（零拷贝/边下边存）
    public static VfsSaveCommand fromUri(String uri, MediaCategory category,
                                          AssetRole role, TargetEntityType entity,
                                          String fileName) {
        return new VfsSaveCommand(uri, category, role, entity, fileName);
    }

    // 静态工厂 2：沙盒文件
    public static VfsSaveCommand fromSandbox(File sandboxFile, MediaCategory category,
                                              AssetRole role, TargetEntityType entity,
                                              String fileName) {
        return new VfsSaveCommand(sandboxFile.getAbsolutePath(), category, role, entity, fileName);
    }

    @Override
    public String getCommandType() { return "VFS_SAVE_FILE"; }
}
```

**source 字段的三种协议：**

| 前缀 | 含义 | 策略路由 |
|------|------|----------|
| `local://` | VFS URI | UriTransferStrategy：同节点 rename 零拷贝 / 跨节点传输 |
| `http://` / `https://` | 网络地址 | UriTransferStrategy：边下边存 |
| `/` 开头或 Windows 盘符 | 沙盒绝对路径 | SandboxTransferStrategy：搬运至目标节点 |

---

## 四、策略体系

### 4.1 VfsTransferStrategy（前置物理搬运）

```java
public interface VfsTransferStrategy {
    boolean supports(String source);
    VfsFile transfer(VfsSaveCommand cmd, StorageNode targetNode, String relativePath);
}
```

| 实现类 | 拦截条件 | 行为 |
|--------|----------|------|
| `UriTransferStrategy` | `local://` | 解析 nodeId，同节点 `StorageAdapter.rename()` 零拷贝；跨节点网络传输 |
| `UriTransferStrategy` | `http://` / `https://` | 网络流边下边存 |
| `SandboxTransferStrategy` | `/` 开头绝对路径 | 沙盒文件搬运至目标节点 |

### 4.2 VfsDbHandler（后置数据库写库）

```java
public interface VfsDbHandler {
    boolean supports(TargetEntityType targetEntity);
    void saveRecord(VfsSaveCommand cmd, VfsFile savedPhysicalFile);
}
```

| 实现类 | 拦截条件 | 操作表 |
|--------|----------|--------|
| `AssetFileDbHandler` | ASSET_FILE | asset_files |
| `AssetAttachmentDbHandler` | ASSET_ATTACHMENT | asset_attachments |

### 4.3 AssetAttachmentService — 封面同步收口

附件表是唯一真相源，`Asset.coverUrl` 是便捷缓存。任何场景触发附件变更后，统一通过 `AssetAttachmentService` 同步 Asset 上的冗余字段。

```java
@Service
public class AssetAttachmentService {
    /** 封面同步 — 刷新 Asset.coverUrl 为附件表中最优先的 COVER 附件的 VFS URI */
    @Transactional
    public void syncCoverUrl(UUID assetId);

    /** 通用角色同步 — 根据 role 分发到对应的同步方法 */
    @Transactional
    public void syncRoleField(UUID assetId, String role);
}
```

**调用方：**

| 触发场景 | 调用位置 |
|----------|----------|
| VfsSaveExecutor 落盘 COVER | AssetAttachmentDbHandler.saveRecord() |
| 手动上传封面 | AssetAttachmentController.uploadAttachment() |
| setPrimary（换主封面） | AssetAttachmentController.setPrimary() |
| 删除封面附件 | AssetAttachmentController.deleteAttachment() |

**前端展示链路：**
- `coverProxyUrl`（从附件表 COVER 附件生成）→ `/api/vfs/proxy?uri=local://...`
- `coverUrl`（Asset 表，已改为 VFS URI）→ 兼容回退
- 前端优先用 `coverProxyUrl`，无需修改

---

## 五、VfsManager 门面

Node 读取已有 VFS 文件的唯一入口，通过 `@Autowired` 注入，不通过 TaskContext。

```java
public interface VfsManager {
    InputStream getAsStream(String sourceUri);
    File downloadToSandbox(String uri, TaskContext ctx);
}
```

- `getAsStream()`：Node 读取流（如提取文本、转格式）
- `downloadToSandbox()`：第三方库需要物理路径时（如 FFmpeg）
- VfsUriResolver 降级为内部组件，Node 不直接接触
- 零拷贝优化在 VfsTransferStrategy 内部黑盒处理，不经过 VfsManager

---

## 六、TaskContext 接口变更

现有方法保持不变，新增：

| 方法 | 说明 |
|------|------|
| `UUID getJobId()` | 沙盒路径拼装需要 |
| `void addCommand(PipelineCommand cmd)` | 收集指令 |
| `List<PipelineCommand> getCommands()` | 取出指令列表 |
| `File createSandboxFile(String fileName)` | 申请沙盒文件路径 |

沙盒路径格式：`/tmp/unified-media-cms/sandbox/{jobId}/{taskId}/{fileName}`

---

## 七、Orchestrator 核心流程

### 7.1 流程骨架

```java
try {
    executeAllNodes(context);                // 1. 纯计算，收集 Command + 修改 Draft
    commitDraft(context);                    // 2. 元数据落库（解决外键依赖）
    vfsSaveExecutor.executeAll(context);     // 3. 甩锅给大总管
} catch (Exception e) {
    handleException(e);
} finally {
    cleanSandbox(context);                   // 4. 兜底清理
}
```

**顺序不可逆：** `commitDraft()` 必须在 `finalizeTasks()` 之前，因为 asset_file 和 asset_attachment 强依赖 asset_id 外键。

### 7.2 VfsSaveExecutor.executeAll() 内部流程

```java
public void executeAll(PipelineTaskContext context) {
    List<PipelineCommand> commands = context.getCommands();
    if (commands == null || commands.isEmpty()) return;

    // 1. 排序：主文件优先 → 附件其次 → NO_DB_REQUIRED 最后
    List<VfsSaveCommand> sortedCmds = sortCommandsPriority(commands);

    for (VfsSaveCommand cmd : sortedCmds) {
        // 2. 路由引擎算目标
        RoutingResult rr = routingService.resolveWithOverflow(cmd, context.getAssetDraft());

        // 3. 找搬运策略
        VfsTransferStrategy strategy = transferStrategies.stream()
            .filter(s -> s.supports(cmd.source()))
            .findFirst()
            .orElseThrow();

        // 4. 物理落地
        VfsFile result = strategy.transfer(cmd, rr.storageNode(), rr.relativePath());

        // 5. 写数据库（NO_DB_REQUIRED 跳过）
        if (cmd.targetEntity() != TargetEntityType.NO_DB_REQUIRED) {
            VfsDbHandler handler = dbHandlers.stream()
                .filter(h -> h.supports(cmd.targetEntity()))
                .findFirst()
                .orElseThrow();
            handler.saveRecord(cmd, result);
        }
    }
}
```

### 7.3 多 Command 执行顺序

串行执行，优先级排序：

| 优先级 | AssetRole 分类 | 示例 |
|--------|----------------|------|
| 最高 | 主文件 | ORIGINAL_SOURCE, EPUB_CONVERTED |
| 其次 | 附件 | COVER, BACKDROP, SUBTITLE, NFO_META |
| 最低 | 无需写库 | NO_DB_REQUIRED |

---

## 八、容灾策略（极简版）

| 场景 | 处理 |
|------|------|
| Command 持久化 | **不入库**，纯内存 |
| Executor 落盘失败 | Task 标记 FAILED / SAVING_FAILED |
| 重试 | 整个 Task 从头重跑 Node |
| 沙盒清理 | finally 块兜底，Task 级清理 `{taskId}/`；守护进程 Job 级清理 `{jobId}/` |

**不追求断点续传**，轻量级计算，心智负担最低。

---

## 九、现有 Node 改造范围

| Node | 改造动作 |
|------|----------|
| `ArchiveNode` | **彻底废弃**，逻辑下沉到 VfsSaveExecutor |
| `DoubanScraperNode` / `TmdbScraperNode` 等 | 删掉底层 StorageAdapter 注入和直接下载逻辑，改为发射 `VfsSaveCommand.fromUri("http://...", ...)` |
| `TxtToEpubNode`（未来） | 删掉 `byte[]` 传递和直接写文件逻辑，改为 `ctx.createSandboxFile()` + `VfsSaveCommand.fromSandbox(...)` |
| `FormatSnifferNode` | **不改**，只做信息 probe |
| `LlmAnalyzerNode` | **不改**，只修改 Draft |

---

## 十、PipelineKeys 清理

| Key | 处置 | 原因 |
|-----|------|------|
| `CONVERTED_EPUB` | **废弃** | byte[] 内存传递，OOM 风险，改用沙盒 + Command |
| `TARGET_PATH` | **废弃** | 硬编码输出路径，改用 StorageRoutingService 动态路由 |
| `EXTRACTED_TEXT` | 保留 | 纯内存数据，不涉及 I/O |
| `SELECTED_RESULT` | 保留 | 刮削结果选择 |
| `ROUTER_CONDITION` | 保留 | 流程控制 |
| `ROUTER_BRANCH` | 保留 | 流程控制 |

---

## 十一、开发任务清单

### Pipeline-Core 包（9 项，纯契约，零 Spring 依赖）

| # | 组件 | 类型 | 状态 |
|---|------|------|------|
| 1 | `PipelineCommand` | 接口 | ✅ |
| 2 | `AssetRole` | 枚举 | ✅ |
| 3 | `TargetEntityType` | 枚举 | ✅ |
| 4 | `VfsSaveCommand` | record | ✅ |
| 5 | `TaskContext` 扩展 | +getJobId, +addCommand, +getCommands, +createSandboxFile | ✅ |
| 6 | `PipelineTaskContext` 扩展 | 实现新增方法，内存 List 收集 Command，沙盒路径拼装 | ✅ |
| 7 | `VfsTransferStrategy` | 接口 | ✅ |
| 8 | `VfsDbHandler` | 接口 | ✅ |
| 9 | `VfsManager` | 门面接口 | ✅ |

### Backend 包（9 项，Spring 托管落地）

| # | 组件 | 说明 | 状态 |
|---|------|------|------|
| 10 | `VfsSaveExecutor` | 骨架类，Spring 自动收集策略 | ✅ |
| 11 | `UriTransferStrategy` | local:// 零拷贝 / http 边下边存 | ✅ |
| 12 | `SandboxTransferStrategy` | 沙盒绝对路径搬运 | ✅ |
| 13 | `VfsManagerImpl` | 对接 VfsUriResolver + StorageAdapter | ✅ |
| 14 | `AssetFileDbHandler` | ASSET_FILE → asset_files 表 | ✅ |
| 15 | `AssetAttachmentDbHandler` | ASSET_ATTACHMENT → asset_attachments 表 | ✅ |
| 16 | `ArchiveNode` 重构 | 删掉 I/O 逻辑，改为产出 VfsSaveCommand | ✅ |
| 17 | `DoubanScraperNode` 重构 | 封面改为 VfsSaveCommand.fromUri() | ✅ |
| 18 | `LifecycleManager` 改造 | 加入 VfsSaveExecutor + 沙盒清理 | ✅ |

---

## 十二、里程碑排期

| Step | 内容 | 状态 |
|------|------|------|
| Step 1 | 字典定义与基建搭棚 | ✅ 已完成 |
| Step 2 | 策略工厂落地 — 实现 VfsTransferStrategy 和 VfsDbHandler 体系 | ✅ 已完成 |
| Step 3 | 上下文与沙盒改造 — 扩充 TaskContext，实现沙盒创建与自动销毁 | ✅ 已完成 |
| Step 4 | 业务 Node 批量清洗 — 剥离现存 Node 中的 IO 操作与 Spring 依赖 | ✅ 已完成 |
