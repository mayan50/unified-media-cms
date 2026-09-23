# MAM 存储系统二期开发白皮书：容量探针、溢出降级与运维状态机

> 版本：2.0  
> 日期：2026-06-05  
> 状态：开发中  
> 前置依赖：一期文档 `MAM-Storage-Routing-and-Attachments.md`

---

## 一、概述

一期已完成 VFS 寻址、表结构物理隔离、强制落盘、路由匹配、附件管理、基础迁移等核心骨架。二期聚焦于三大能力建设：

1. **实时容量探针与溢出降级** — 写入前拦截，容量不足自动切换，全盘熔断保护
2. **运维状态机升级** — 暂停/取消、I/O 中断、trash_files 异步 GC、asset_files 兼容迁移
3. **监控大盘与 WS 零损耗广播** — 前端实时感知容量变化，无连接时零性能损耗

---

## 二、核心铁律

| # | 铁律 | 理由 |
|---|------|------|
| 1 | **严禁将易变的物理磁盘容量写入数据库** | 容量随文件系统实时变化，DB 不是真相源 |
| 2 | **严禁复用 Pipeline 的 batch_jobs/tasks 表** | Pipeline 是 DAG 编排，Ops 是幂等状态机，模型不同不可复用 |
| 3 | **严禁让物理删除失败拖垮或回滚已成功的迁移事务** | 迁移完成 = DB 指针切换成功，源文件入垃圾桶异步清理 |

---

## 三、数据库变更

### 3.1 `storage_nodes` 新增字段

```sql
ALTER TABLE storage_nodes ADD COLUMN auto_switch_threshold BIGINT DEFAULT 5368709120;
-- 5GB = 5368709120 字节，新建本地节点时后端隐式赋予此默认值
-- 前端允许管理员修改
```

| 字段 | 类型 | 说明 |
|------|------|------|
| `auto_switch_threshold` | BIGINT | 自动切换阈值（字节）。当节点剩余容量低于此值时，写入操作溢出到其他可用节点 |

### 3.2 `sys_ops_jobs` 新增状态值

现有状态：`PENDING`、`RUNNING`、`COMPLETED`、`COMPLETED_WITH_ERRORS`、`FAILED`

新增状态：

| 状态 | 说明 |
|------|------|
| `PAUSED` | 用户暂停。停止分发后续 PENDING task，已执行的 task 等其自然完成 |
| `CANCELLED` | 用户取消。停止分发后续 PENDING task，正在执行的 I/O 任务被中断，残缺文件被清理 |

### 3.3 新建 `trash_files` 表（异步 GC 垃圾桶）

```sql
CREATE TABLE trash_files (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    storage_node_id UUID NOT NULL REFERENCES storage_nodes(id),
    file_path VARCHAR(1024) NOT NULL,
    file_size BIGINT,
    source VARCHAR(50) NOT NULL,       -- MIGRATION, ORPHAN_CLEANUP
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',  -- PENDING, DELETED
    created_at TIMESTAMP NOT NULL DEFAULT now(),
    deleted_at TIMESTAMP
);

CREATE INDEX idx_trash_node_status ON trash_files(storage_node_id, status);
```

| 字段 | 类型 | 约束 / 说明 |
|------|------|-------------|
| `id` | UUID | PRIMARY KEY |
| `storage_node_id` | UUID | FK → `storage_nodes(id)`，待删文件所在节点 |
| `file_path` | VARCHAR(1024) | 待删除的物理文件绝对路径 |
| `file_size` | BIGINT | 文件大小（字节），用于统计可释放空间 |
| `source` | VARCHAR(50) | 来源标识：`MIGRATION`（迁移产生）、`ORPHAN_CLEANUP`（孤儿文件）等 |
| `status` | VARCHAR(20) | `PENDING`（待删除）、`DELETED`（已删除） |
| `created_at` | TIMESTAMP | 入库时间 |
| `deleted_at` | TIMESTAMP | 实际删除时间 |

**设计价值**：
- 迁移 task 只要 DB 指针切换成功，源文件入 trash 即可标 COMPLETED，不因物理删除失败回滚
- 写入前空间不足时，查 trash 算可释放空间，执行紧急 GC
- 定时任务（半夜 3 点）慢慢清理 PENDING 的 trash 文件

### 3.4 `asset_files` 兼容迁移 — payload 结构扩展

`sys_ops_tasks.payload` JSONB 结构：

```json
{
  "targetTable": "asset_attachments",
  "fileId": "uuid-string",
  "relativePath": "covers/xxx.jpg",
  "sourceNodeId": "uuid-string",
  "targetNodeId": "uuid-string",
  "fileSize": 123456
}
```

任务执行器根据 `targetTable` 字段路由到不同的 DB 切换逻辑：

```java
if ("asset_attachments".equals(targetTable)) {
    attachmentRepository.updateStorageNodeId(fileId, targetNodeId);
} else if ("asset_files".equals(targetTable)) {
    assetFileRepository.updateStorageNodeId(fileId, targetNodeId);
}
```

### 3.5 `AssetFileRepository` 需新增方法

```java
@Modifying
@Query("UPDATE AssetFile f SET f.storageNodeId = :nodeId WHERE f.id = :id")
void updateStorageNodeId(@Param("id") UUID id, @Param("nodeId") UUID nodeId);

List<AssetFile> findByStorageNodeId(UUID storageNodeId);
```

---

## 四、实时容量探针与溢出降级流转

### 4.1 StorageAdapter 扩展

在 `pipeline-core` 的 `StorageAdapter` 接口中新增：

```java
/**
 * 获取存储节点的容量指标。
 * 本地存储：FileStore.getTotalSpace/getUsableSpace（毫秒级，零 DB I/O）
 * 远端存储：Admin API 或 ListObjects 累加
 */
StorageMetrics getStorageMetrics(StorageNode node);
```

返回值类型：

```java
public record StorageMetrics(
    long totalCapacity,       // 总容量（字节）
    long usedCapacity,        // 已用容量（字节）
    long availableCapacity    // 可用容量（字节）
) {
    /** 可用容量百分比（0~100） */
    public double availablePercent() {
        return totalCapacity > 0 ? (availableCapacity * 100.0 / totalCapacity) : 0;
    }
}
```

### 4.2 LocalStorageAdapter 实现

```java
@Override
public StorageMetrics getStorageMetrics(StorageNode node) {
    Path root = resolveBasePath(node);
    FileStore store = Files.getFileStore(root);
    long total = store.getTotalSpace();
    long usable = store.getUsableSpace();
    return new StorageMetrics(total, total - usable, usable);
}
```

**性能要求**：`FileStore.getUsableSpace()` 是 OS 级系统调用，耗时在毫秒级，可随时频繁调用。

### 4.3 溢出降级防呆链路（Spillover Fallback）

每次发生文件写入（如刮削下载、EPUB 生成、附件上传）前，`StorageRoutingService` 必须执行以下拦截链路：

```
文件写入请求
    │
    ▼
① 路由匹配 → 得到目标节点
    │
    ▼
② OS 探针 → 获取目标节点真实剩余容量
    │
    ▼
③ 剩余容量 > auto_switch_threshold？
    │
    ├─ YES → 放行写入
    │
    └─ NO  → ④ 紧急 GC
              查 trash_files 表，该节点是否有 PENDING 的可清理文件？
              │
              ├─ 有 → 执行紧急 GC（物理删除，限时 15 秒）
              │        │
              │        ▼
              │     重新探针 → 剩余容量 > 阈值？
              │        ├─ YES → 放行写入
              │        └─ NO  → 进入 ⑤
              │
              └─ 无 → ⑤ 遍历其他【已激活且非只读】的存储节点
                       调用 OS 探针获取剩余容量，选最大的作为备用着陆点
                       │
                       ├─ 找到且剩余 > 阈值 → 溢出到该节点写入
                       │
                       └─ 全部节点均 < 阈值 → ⑥ 熔断！
                            抛出 InsufficientStorageException
                            日志输出：[FATAL] 所有存储节点容量均已触达安全红线，写操作已被拦截
```

### 4.4 紧急 GC 机制

**触发条件**：写入前容量检查发现目标节点剩余 < 阈值，且 trash_files 中有该节点的 PENDING 记录

**执行规则**：
- 查询 `trash_files WHERE storage_node_id = ? AND status = 'PENDING' ORDER BY file_size DESC`（优先删大文件释放更多空间）
- 逐个物理删除，每删完一条更新 status 为 DELETED
- **限时 15 秒**：超时则停止删除，已删除的算数，没删的留给半夜定时任务
- 删完后重新探针，够了就放行，不够继续走溢出降级

### 4.5 定时 GC（异步垃圾回收器）

```java
@Scheduled(cron = "0 0 3 * * ?")  // 每天凌晨 3 点
public void scheduledTrashCleanup() {
    // 查询所有 PENDING 的 trash_files
    // 逐个物理删除，更新 status 为 DELETED
    // 无时间限制，慢慢清理
}
```

### 4.6 InsufficientStorageException

```java
public class InsufficientStorageException extends RuntimeException {
    private final UUID targetNodeId;
    private final long requiredBytes;
    private final long availableBytes;
    
    public InsufficientStorageException(UUID targetNodeId, long requiredBytes, long availableBytes) {
        super(String.format("[FATAL] 所有存储节点容量均已触达安全红线，写操作已被拦截。" +
                "目标节点: %s, 需要: %d bytes, 可用: %d bytes", targetNodeId, requiredBytes, availableBytes));
        this.targetNodeId = targetNodeId;
        this.requiredBytes = requiredBytes;
        this.availableBytes = availableBytes;
    }
}
```

---

## 五、存储路由引擎改造

### 5.1 StorageRoutingService.resolveWithOverflow()

在现有 `resolve()` 方法基础上，增加容量检查与溢出降级逻辑：

```java
/**
 * 解析路由并执行容量检查与溢出降级。
 * 如果命中节点的剩余容量 < auto_switch_threshold，自动寻找备用节点。
 * 如果全站节点均不足，抛出 InsufficientStorageException。
 */
public RoutingResult resolveWithOverflow(String mediaCategory, String attachmentRole, 
                                          Map<String, Object> contextVars, long fileSize) {
    // 1. 常规路由匹配
    RoutingResult primary = resolve(mediaCategory, attachmentRole, contextVars);
    
    // 2. 容量探针
    StorageAdapter adapter = adapterRegistry.getAdapter(primary.storageNode().getProviderType());
    StorageMetrics metrics = adapter.getStorageMetrics(primary.storageNode());
    long threshold = primary.storageNode().getAutoSwitchThreshold();
    
    if (metrics.availableCapacity() > threshold) {
        return primary;  // 放行
    }
    
    // 3. 紧急 GC
    if (tryEmergencyGc(primary.storageNode(), threshold - metrics.availableCapacity())) {
        metrics = adapter.getStorageMetrics(primary.storageNode());
        if (metrics.availableCapacity() > threshold) {
            return primary;  // GC 后放行
        }
    }
    
    // 4. 溢出降级：遍历其他激活节点
    StorageNode fallback = findFallbackNode(threshold);
    if (fallback != null) {
        // 使用备用节点，但路径模板仍按原路由生成
        return new RoutingResult(fallback, primary.relativePath());
    }
    
    // 5. 熔断
    throw new InsufficientStorageException(primary.storageNode().getId(), fileSize, metrics.availableCapacity());
}
```

---

## 六、运维状态机升级

### 6.1 暂停机制（PAUSED）

**行为**：
- 用户点击"暂停" → Job 状态变为 PAUSED
- 执行器在开始处理下一个 PENDING task 前，检查 Job 状态
- 如果 PAUSED，停止分发，已执行的 task 让其自然完成
- Job 状态保持 PAUSED，直到用户手动"恢复"（状态改回 RUNNING）

**API**：
```
POST /api/ops/jobs/{id}/pause   → Job.status = PAUSED
POST /api/ops/jobs/{id}/resume  → Job.status = RUNNING，继续执行未完成的 task
```

### 6.2 取消机制（CANCELLED）

**行为**：
- 用户点击"取消" → Job 状态变为 CANCELLED
- 执行器在开始处理下一个 PENDING task 前，检查 Job 状态，不再分发
- 正在执行 I/O 拷贝的线程：拷贝循环中检查 `Supplier<Boolean> isCancelled`
- 一旦发现取消：break 跳出循环 → 关闭流 → 删除目标节点残缺文件 → task 标记 CANCELLED
- 所有 PENDING 的 task 状态也标记为 CANCELLED

**API**：
```
POST /api/ops/jobs/{id}/cancel  → Job.status = CANCELLED
```

### 6.3 I/O 中断实现

```java
/**
 * 带中断检查的文件拷贝工具方法。
 * 在每次 buffer 读取后检查取消标志，一旦取消立即中断并清理残缺文件。
 */
public static void copyWithInterruptCheck(
        Path source, Path target,
        Supplier<Boolean> isCancelled,
        int bufferSize) throws IOException {
    try (InputStream in = new BufferedInputStream(Files.newInputStream(source));
         OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
        byte[] buffer = new byte[bufferSize];  // 默认 8MB
        int bytesRead;
        while ((bytesRead = in.read(buffer)) != -1) {
            if (isCancelled.get()) {
                out.close();
                in.close();
                Files.deleteIfExists(target);
                throw new IOException("Copy cancelled by user, partial file deleted: " + target);
            }
            out.write(buffer, 0, bytesRead);
        }
    }
}
```

### 6.4 防呆机制：Pipeline 活跃任务检查

迁移前必须检查源节点是否有 Pipeline 流水线任务正在执行（写操作），如果有则拦截迁移请求：

```java
/**
 * 检查指定存储节点是否有活跃的 Pipeline 任务。
 * 如果有，拒绝创建迁移 Job。
 */
public void checkPipelineActivity(UUID storageNodeId) {
    boolean hasActivePipeline = pipelineTaskRepository.existsActiveByStorageNodeId(storageNodeId);
    if (hasActivePipeline) {
        throw new ResponseStatusException(HttpStatus.CONFLICT,
            "源节点上有正在执行的 Pipeline 任务，请等待完成后再发起迁移");
    }
}
```

### 6.5 迁移范围选项

| 选项 | 值 | 说明 | 生成的 Task 范围 |
|------|----|------|-----------------|
| 全部 | `ALL` | 整盘搬迁 | 该节点上所有 `asset_files` + `asset_attachments` |
| 仅主文件 | `FILES_ONLY` | 只搬主资产 | `asset_files` 表中 `storage_node_id = ?` 的记录 |
| 仅附件 | `ATTACHMENTS_ONLY` | 只搬附件 | `asset_attachments` 表中 `storage_node_id = ?` 的记录 |
| 按分类 | `CATEGORY:BOOK` | 指定分类 | 关联 assets 表按 `media_type` 过滤 |

### 6.6 四步幂等迁移法则（完整版）

| 步骤 | 操作 | 幂等保证 |
|------|------|----------|
| 1. 物理 Copy | 从源节点读取文件流写入目标节点，拷贝循环中检查取消标志 | 目标已存在且大小一致则跳过 |
| 2. DB 原子切换 | 事务内将 `asset_attachments.storage_node_id` 或 `asset_files.storage_node_id` 更新为目标节点 | 已是目标节点则跳过 |
| 3. 源文件入 trash | 在 `trash_files` 表中插入源文件记录，task 标记为 COMPLETED | 已入 trash 则跳过 |
| 4. 物理 Cleanup | 由定时 GC 或紧急 GC 异步删除 | 不在迁移关键路径上 |

### 6.7 任务触发机制

**即时触发**：创建 Job 后通过 Spring `@Async` 方法立即开始执行

```java
@Async
public void executeJobAsync(UUID jobId) {
    executeJob(jobId);
}
```

**定时兜底**：扫描 PENDING 且 created_at 超过 1 分钟仍未 RUNNING 的 Job

```java
@Scheduled(fixedDelay = 30000)
public void scanOrphanedJobs() {
    List<SysOpsJob> orphans = jobRepository.findOrphanedJobs(LocalDateTime.now().minusMinutes(1));
    for (SysOpsJob job : orphans) {
        executeJobAsync(job.getId());
    }
}
```

---

## 七、监控大盘与 WebSocket 零损耗广播

### 7.1 HTTP 初次加载

前端进入 `/settings/storage` 页面时，发起 `GET /api/storage-nodes/stats`：

- 后端实时穿透调一次 OS 探针获取各节点容量
- 做一次 DB 聚合统计（`GROUP BY media_type`），返回资产分类分布
- 一次性返回完整数据，前端立即渲染

**返回结构**：

```json
[
  {
    "nodeId": "uuid",
    "nodeName": "本地 NAS",
    "providerType": "LOCAL",
    "metrics": {
      "totalCapacity": 1000000000000,
      "usedCapacity": 600000000000,
      "availableCapacity": 400000000000
    },
    "autoSwitchThreshold": 5368709120,
    "categoryStats": [
      { "mediaType": "BOOK", "fileCount": 1200, "totalSize": 50000000000 },
      { "mediaType": "VIDEO", "fileCount": 30, "totalSize": 800000000000 }
    ],
    "attachmentStats": [
      { "role": "COVER", "count": 1200, "totalSize": 500000000 },
      { "role": "BACKDROP", "count": 30, "totalSize": 2000000000 }
    ],
    "trashPendingCount": 5,
    "trashPendingSize": 3000000000
  }
]
```

### 7.2 WS 驻留刷新（零损耗）

**核心机制**：监听 STOMP 的 `SessionSubscribeEvent` / `SessionUnsubscribeEvent`，针对 `/topic/storage/stats` 维护 `AtomicInteger subscriberCount`。

```java
@Component
public class StorageStatsSubscriberCounter {
    private final AtomicInteger subscriberCount = new AtomicInteger(0);
    
    @EventListener
    public void onSubscribe(SessionSubscribeEvent event) {
        String dest = (String) event.getMessage().getHeaders().get("simpDestination");
        if ("/topic/storage/stats".equals(dest)) {
            subscriberCount.incrementAndGet();
        }
    }
    
    @EventListener
    public void onUnsubscribe(SessionUnsubscribeEvent event) {
        String dest = (String) event.getMessage().getHeaders().get("simpDestination");
        if ("/topic/storage/stats".equals(dest)) {
            subscriberCount.decrementAndGet();
        }
    }
    
    public boolean hasSubscribers() {
        return subscriberCount.get() > 0;
    }
}
```

**定时推送**：

```java
@Scheduled(fixedDelay = 10000)  // 10 秒
public void pushStorageStats() {
    if (!subscriberCounter.hasSubscribers()) return;  // 零损耗！连 OS API 都不调
    
    List<StorageNode> nodes = storageNodeRepository.findAll();
    List<Map<String, Object>> stats = new ArrayList<>();
    for (StorageNode node : nodes) {
        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        StorageMetrics metrics = adapter.getStorageMetrics(node);
        stats.add(Map.of(
            "nodeId", node.getId().toString(),
            "metrics", metrics
        ));
    }
    messagingTemplate.convertAndSend("/topic/storage/stats", Map.of(
        "type", "storageStatsRefreshed",
        "data", stats
    ));
}
```

**迁移过程中推送**：每完成一个 task（文件复制完 + DB 切换完），主动推送源节点和目标节点的容量变化。

---

## 八、前端页面设计

### 8.1 基础设施中心 `/settings/storage`

纯粹的"IT 运维视角"，只看硬盘，不看业务。

**节点卡片**：
- 节点名称 + 类型标签（LOCAL / MINIO / S3）
- **物理容量进度条**：Total / Used / Free（WS 实时推流）
- **自动切换阈值**：显示当前值，可编辑
- 节点配置：编辑（名称、连接凭证、阈值）、删除

**无业务数据**：没有迁移按钮、没有分类统计、没有任务列表。

### 8.2 数据与调度中心 `/settings/ops`

"图书管理员/架构师视角"，操控数据的流动。

**顶部 — 数据分布概览**：
- 下拉选择一个存储节点
- 仪表盘：主文件占用 vs 附件占用（饼图）
- 分类分布：BOOK vs VIDEO vs COMIC 等（柱状图）

**中间 — 数据操作台**：
- 【发起迁移】按钮：点击弹出精细化迁移框
  - 源节点（自动填入当前选中的节点）
  - 目标节点（下拉选择其他可用节点）
  - 迁移范围：ALL / FILES_ONLY / ATTACHMENTS_ONLY / SPECIFIC_CATEGORY
  - 容量校验：显示"需要迁移 N 个文件，共 X MB，目标节点可用 Y MB"
  - Y < X 时迁移按钮置灰并提示原因
  - Pipeline 活跃任务检查：源节点有活跃 Pipeline 任务时拦截

**底部 — 任务监控矩阵**：
- Job 列表（进度条、状态、暂停/恢复/取消按钮）
- 展开查看子任务（Tasks）列表
- 子任务显示：文件路径、耗时、状态
- 失败子任务：展示 Error Log + 单个重试按钮

---

## 九、开发实施任务清单

### 阶段一：后端基础设施

- [x] `storage_nodes` 表新增 `auto_switch_threshold` 字段，更新 JPA 实体
- [x] 新建 `trash_files` 表及 JPA 实体、Repository
- [x] `StorageAdapter` 接口新增 `getStorageMetrics()` 方法
- [x] `LocalStorageAdapter` 实现容量探针
- [x] `StorageMetrics` record 类定义（pipeline-core）
- [x] `AssetFileRepository` 新增 `updateStorageNodeId`、`findByStorageNodeId` 方法
- [x] `SysOpsJob` 实体新增 PAUSED / CANCELLED 状态常量

### 阶段二：溢出降级与路由引擎改造

- [x] `StorageRoutingService` 新增 `resolveWithOverflow()` 方法
- [x] 紧急 GC 逻辑实现（查询 trash_files → 限时 15 秒物理删除 → 重新探针）
- [x] 溢出降级逻辑：遍历其他激活节点选最大容量
- [x] `InsufficientStorageException` 异常类
- [x] 定时 GC 任务（凌晨 3 点清理 trash_files）

### 阶段三：运维状态机升级

- [x] `SysOpsService` 新增 pause / resume / cancel 方法
- [x] `SysOpsController` 新增对应 API
- [x] 执行循环中增加 Job 状态检查（暂停/取消拦截）
- [x] 带中断检查的文件拷贝工具方法（`copyWithInterruptCheck`）
- [x] 迁移执行器兼容 `asset_files`（通过 payload.targetTable 区分）
- [x] 迁移范围选项实现（ALL / FILES_ONLY / ATTACHMENTS_ONLY / CATEGORY）
- [x] Pipeline 活跃任务防呆检查（通过 PipelineTaskRepository.countActiveTasksOnStorageNode 关联查询 asset_files/asset_attachments，活跃状态：PENDING/QUEUED/RUNNING/PENDING_ARBITRATION）
- [x] 迁移完成后源文件入 trash_files 而非直接删除
- [x] 任务即时触发（@Async）+ 定时兜底扫描

### 阶段四：监控与 WS 广播

- [x] `StorageStatsSubscriberCounter` 组件（subscriberCount 原子计数器）
- [x] `GET /api/storage-nodes/stats` 聚合统计 API
- [x] WS 定时推送（10 秒，subscriberCount == 0 时跳过）
- [x] 迁移过程中每完成 task 主动推送容量变化

### 阶段五：前端适配

- [x] `/settings/storage` 页面重构（容量进度条 + 阈值配置 + WS 实时更新）
- [x] `/settings/ops` 页面重构（数据分布统计 + 迁移弹框 + 任务监控矩阵）
- [x] WS composable 扩展（支持 `/topic/storage/stats` 订阅）
- [x] API 层扩展（新接口类型定义与方法）
- [x] 路由与侧边栏菜单调整

---

## 十、安全限制与探针校验（已决议落地）

### 10.1 删除限制 — 五条安全检查

删除节点前必须全部通过，否则拒绝并精确提示：

1. `asset_files` 有记录 → 「请先将所有主文件迁移到其他节点」
2. `asset_attachments` 有记录 → 「请先将所有附件迁移到其他节点」
3. `storage_routings` 被引用 → 「请先移除或修改引用此节点的路由规则」
4. `trash_files` 有待清理文件 → 「请等待垃圾文件清理完成」
5. 有活跃迁移 Job → 「请等待迁移任务完成」

### 10.2 编辑限制

- **providerType**：有文件的节点禁止修改（类型变了适配器也变了，文件无法读取）
- **basePath**：走探针校验机制（见 10.3）
- **name / isReadonly / autoSwitchThreshold**：随时可改

### 10.3 basePath 变更 — 探针校验机制

不做 NODE_REPATH，不搞同节点文件搬运器。修改 basePath 只是改数据库字符串。
如果真要搬数据，新建节点 B（配新路径）→ 跨节点迁移 → 删节点 A，复用现有逻辑。

校验流程：

```
用户提交新 basePath
    │
    ▼
① 目录物理探活 — Files.exists() + Files.isReadable()
    │ 不存在/无权限 → 拒绝
    ▼
② 空节点放行 — COUNT(asset_files + asset_attachments) == 0
    │ 空节点 → 直接放行
    ▼
③ 抽样探针 — 按目录前缀分散取样
    │ LOCAL/S3/MINIO → 最多 10 个
    │ WEBDAV → 最多 5 个
    │ 构造临时 StorageNode（克隆原节点，改 basePath，不持久化）
    │ 调用 adapter.batchExists(tempNode, samplePaths)
    │ 任一文件不存在 → 拒绝，精确提示缺失文件
    ▼
④ 全部通过 → 更新 DB
```

### 10.4 `is_maintaining` 字段

新增 `StorageNode.isMaintaining` (BOOLEAN DEFAULT false)。
- 跨节点迁移开始时设 true，路由引擎跳过此节点
- 迁移完成/失败/取消后设回 false
- 与 isReadonly 语义分离：只读是业务属性，维护是临时运维状态
