# 枚举 API 化需求

> 状态：✅ 已完成  
> 优先级：中等  
> 预估工作量：1-2 天（实际 2 天）

## 目标

所有枚举值由后端 Dictionary API 统一下发，前端展示层（label、下拉选项）从 DictStore 动态获取。
后端加新枚举值时，前端无需改动即可自动展示。同时为后续国际化（i18n）铺路。

## 已完成

### 后端枚举接入 Dictionary API（9 个）

| 枚举 | 包路径 | label | ext | 备注 |
|------|--------|-------|-----|------|
| CreatorRole | pipeline-core | ✅ | — | 标杆实现 |
| AssetRole | pipeline-core | ✅ | isMainFile, tab, icon | 含 THUMBNAIL/TRAILER/ATTACHMENT |
| MediaCategory | pipeline-core | ✅ | icon | 含 COMIC/MUSIC |
| SourceFileAction | pipeline-core | ✅ | desc | — |
| PipelineTaskStatus | pipeline-core | ✅ | isTerminal, isError | 含 QUEUED |
| ScrapeStatus | pipeline-core | ✅ | isTerminal, isError | 含 FAILED |
| NodeType | pipeline-core | ✅ | icon | — |
| NodeCategory | pipeline-core | ✅ | — | — |
| StorageProviderType | pipeline-core | ✅ | icon | 新建枚举 |

### 设计决策（已决议）

1. **AssetRole vs AttachmentRole** → 选项 A：大一统 AssetRole，前端通过 ext.isMainFile 过滤
2. **MediaType vs MediaCategory** → 后端补 COMIC/MUSIC，不新建 MediaType
3. **StorageProviderType** → 新建枚举，走 Dict API
4. **DictItem 扩展** → ext (Record<String, any>) 收敛 icon/desc/isMainFile 等
5. **NodeCategory** → 走 Dict API
6. **颜色** → 不下发，保留在前端（UI 关注点）

### 后端硬编码清洗

- PipelineTaskLogManager/PipelineOrchestrator/PipelineJobController：PipelineTaskStatus.xxx.name()
- LocalStorageAdapter/TikaMediaFormatSniffer/VfsManagerImpl 等：StorageProviderType.LOCAL.name()
- enums 包重复枚举（PipelineTaskStatus/ScrapeStatus/NodeStatus）已删除
- Ops 领域硬编码保留（Phase 2）

### 前端改动

- DictItem 扩展 ext 字段 + getItem() 方法
- mediaTypeOptions/storageProviderTypeOptions/sourceFileActionOptions 改函数（从 DictStore）
- AttachmentRole→AssetRole（@deprecated 别名兼容）
- ScrapeStatus 对齐后端（删 SUCCESS，加 SINGLE_RESULT/ARBITRATION_RESOLVED/FAILED）
- TaskStatus 加 QUEUED
- /attachments/roles 标注 @Deprecated

### 待收尾

1. ~~前端状态标签改用 DictStore~~ ✅ 已完成
2. ~~Ops 状态枚举化~~ ✅ 已完成（OpsJobStatus/OpsTaskStatus 枚举 + Dict API + 硬编码清洗）

---

# BaseEntity 提取（待确认）

> 状态：待确认  
> 优先级：中等

## 当前状态

已迁移 11 个 Entity（4 个 BaseTimedEntity + 7 个 BaseEntity），未迁移 5 个（因 @Builder.Default 或 GenerationType.UUID）。

## 待确认的问题

1. **@Builder.Default 在父类字段上的影响** — BookDetail/Template 的 createdAt/updatedAt 有 @Builder.Default。迁移到父类后子类无法单独声明 @Builder.Default。是否需要给 BaseEntity/BaseTimedEntity 也加 @Builder.Default？加了之后所有子类都会受影响。

2. **GenerationType 不一致** — BaseEntity 用 `@GeneratedValue(strategy = GenerationType.AUTO)`，但 SysOpsJob/SysOpsTask 用 `GenerationType.UUID`。迁移后 id 生成策略会改变。是否需要让 BaseEntity 不指定生成策略，由子类自己指定？

3. **createdAt 无条件 vs 有条件设置** — BaseEntity 的 @PrePersist 无条件 `createdAt = LocalDateTime.now()`，旧代码有条件 `if (createdAt == null)`。实际等价（@PrePersist 时 createdAt 总是 null），但语义不同。是否应该改为有条件设置以更安全？

4. **是否应该继续迁移剩余 5 个 Entity** — BookDetail, Template, SysOpsJob, SysOpsTask, TrashFile

## 已迁移的 Entity

### BaseTimedEntity (id + createdAt + updatedAt)
- Asset, AssetFile, PipelineJob, PipelineTask

### BaseEntity (id + createdAt)
- AssetCharacter, AssetCreator, ExternalId, MediaReview, MediaTrack, PipelineTaskNodeLog, StorageNode

## 未迁移的 Entity

| Entity | 原因 |
|--------|------|
| BookDetail | createdAt/updatedAt 有 @Builder.Default + Smart Setter |
| Template | createdAt/updatedAt 可能需要 @Builder.Default |
| SysOpsJob | createdAt 有 @Builder.Default + GenerationType.UUID |
| SysOpsTask | createdAt 有 @Builder.Default + GenerationType.UUID |
| TrashFile | createdAt 有 @Builder.Default |
