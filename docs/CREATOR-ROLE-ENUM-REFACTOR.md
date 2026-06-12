# CreatorRole 枚举重构文档

## 一、重构背景与核心目标

创作者角色（如"作者"、"译者"）原本散落在各处，采用中文字符串硬编码。本次重构彻底消灭硬编码，后端实现全链路英文 Enum 流转，前端实现动态数据字典驱动，做到"底层纯粹，边缘映射，前端动态展示"。

## 二、后端改造明细

### 2.1 核心枚举定义 (pipeline-core)

**文件**: `pipeline-core/src/main/java/com/unifiedmedia/cms/pipeline/core/CreatorRole.java`

```java
public enum CreatorRole {
    AUTHOR("作者", "原著", "原作", "writer", "author"),
    TRANSLATOR("译者", "翻译", "translator"),
    ILLUSTRATOR("插画师", "插画", "画师", "illustrator"),
    EDITOR("编者", "编辑", "主编", "editor");
}
```

- `label`: 默认中文标签，用于 Dict API 下发
- `aliases`: 别名列表（小写存储），用于 `fromLabel()` 忽略大小写匹配
- `fromLabel(String)`: 防腐层核心方法，匹配策略：valueOf 精确匹配 → 标签/别名匹配 → 兜底 AUTHOR + warn 日志

### 2.2 Entity 改造

**文件**: `backend/src/main/java/com/unifiedmedia/cms/entity/AssetCreator.java`

```java
@Enumerated(EnumType.STRING)
@Column(name = "role", length = 32, nullable = false)
@Builder.Default
private CreatorRole role = CreatorRole.AUTHOR;
```

- 删除了旧的 `isAuthorRole(String)` 静态方法
- 数据库存储英文枚举名（`AUTHOR`、`TRANSLATOR` 等）

### 2.3 AssetDraft 改造

**文件**: `pipeline-core/src/main/java/com/unifiedmedia/cms/pipeline/core/AssetDraft.java`

```java
// 旧: Map<String, List<String>> pendingCreators = new HashMap<>();
// 新:
private Map<CreatorRole, List<String>> pendingCreators = new EnumMap<>(CreatorRole.class);
private Map<CreatorRole, List<String>> currentCreators = new EnumMap<>(CreatorRole.class);

// 旧: public void addCreator(String role, String name)
// 新:
public void addCreator(CreatorRole role, String name)
```

### 2.4 全量影响文件清单

| 文件 | 改动 |
|------|------|
| `AssetCreator.java` | role 字段类型 String → CreatorRole，删除 isAuthorRole |
| `AssetCreatorRepository.java` | existsByAssetIdAndCreatorIdAndRole 参数 String → CreatorRole |
| `AssetService.java` | `isAuthorRole` → `== CreatorRole.AUTHOR`；`ac.getRole()` 序列化加 `.name()`；Builder `.role()` 改用 `CreatorRole.fromLabel()` |
| `PipelineTaskService.java` | `isAuthorRole` → `== CreatorRole.AUTHOR`；`ac.getRole()` 序列化加 `.name()` |
| `PipelineTaskContextFactory.java` | `isAuthorRole` → `== CreatorRole.AUTHOR` |
| `AssetDraftMapper.java` | `Map<String, List<String>>` → `EnumMap<CreatorRole, List<String>>` |
| `CreatorSynchronizer.java` | 同上，类型适配 |
| `LlmAnalyzerNode.java` | `addCreator("作者", ...)` → `addCreator(CreatorRole.AUTHOR, ...)`；`getOrDefault("作者", ...)` → `getOrDefault(CreatorRole.AUTHOR, ...)` |
| `DoubanScraperNode.java` | `getOrDefault("作者", ...)` → `getOrDefault(CreatorRole.AUTHOR, ...)` |
| `DictionaryController.java` | 新增 Dict API |

## 三、Dict API

**路径**: `GET /api/system/dictionaries`

**响应**:
```json
{
  "CreatorRole": [
    { "value": "AUTHOR", "label": "作者" },
    { "value": "TRANSLATOR", "label": "译者" },
    { "value": "ILLUSTRATOR", "label": "插画师" },
    { "value": "EDITOR", "label": "编者" }
  ]
}
```

Phase 2 预留：读取 `Accept-Language` 请求头，接入 MessageSource 动态翻译 label。

## 四、前端改造明细

### 4.1 新增文件

| 文件 | 用途 |
|------|------|
| `constants/creator-role.ts` | 创作者角色枚举常量（逻辑判断用） |
| `stores/dict.ts` | useDictStore（字典缓存 + getLabel/getOptions） |

### 4.2 前端影响文件

| 文件 | 改动 |
|------|------|
| `App.vue` | onMounted 中调用 `dictStore.fetchAll()` |
| `api/modules.ts` | 新增 `getDictionaries()` |
| `TaskDetailView.vue` | `'作者'` → `CreatorRole.AUTHOR`；`'译者'` → `CreatorRole.TRANSLATOR`（6 处） |
| `AssetDetailView.vue` | 同上（5 处），去掉了 `c.role === 'AUTHOR'` 兼容判断 |

### 4.3 前端使用规范

- **逻辑判断**: `if (creator.role === CreatorRole.AUTHOR)`
- **展示翻译**: `{{ dictStore.getLabel('CreatorRole', creator.role) }}`
- **下拉选项**: `:items="dictStore.getOptions('CreatorRole')"`

## 五、数据迁移

**文件**: `docs/migration/V1.1__CreatorRole_Enum.sql`

**执行顺序**: 必须**先执行 SQL** 再部署代码，否则 JPA 启动时遇到旧中文 role 值无法反序列化为枚举。

```sql
UPDATE asset_creators SET role = 'AUTHOR' WHERE role = '作者' OR role IS NULL;
UPDATE asset_creators SET role = 'TRANSLATOR' WHERE role = '译者';
UPDATE asset_creators SET role = 'ILLUSTRATOR' WHERE role = '插画师';
UPDATE asset_creators SET role = 'EDITOR' WHERE role = '编者';
```

## 六、后续优化需求（已记录到审查文档）

### 6.1 Locale.ROOT 规范

后端 18 处 `toUpperCase()` / `toLowerCase()` 不带 Locale 的问题已全部修复为 `toUpperCase(Locale.ROOT)` / `toLowerCase(Locale.ROOT)`。✅ 已完成

### 6.2 Phase 2 扩展

- AssetRole、PipelineTaskStatus、ScrapeStatus、SourceFileAction、MediaCategory、NodeType、NodeCategory、StorageProviderType 已接入 Dict API ✅
- Dict API 接入 MessageSource，根据 Accept-Language 动态翻译 — Phase 2
- 前端语言切换时清空 dictStore 并重新 fetchAll — Phase 2
