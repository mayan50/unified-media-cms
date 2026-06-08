# 资产详情页改版评估报告

## 一、示例页面结构拆解

示例 "《活着》" 详情页包含以下模块：

1. **顶栏** — 面包屑导航（资产库 > 现代文学 > 书名）
2. **左侧书封区** — 3D 书封卡片 + 豆瓣评分角标 + 格式/大小标签
3. **右侧标题区** — 标题/英文名/年份/推荐标签 + 著者/出版日期/语言 + 标签列表 + 操作按钮 + 存储同步状态 + 经典名句
4. **Tab 区** — 作品概述 / 目录章节(8) / 技术元数据 / 精选书评(2)
5. **概述 Tab** — 内容简介 + 创作者卡片 + 阅读价值 + 资产快照
6. **章节 Tab** — 章节列表含状态（试读/上次读到/已同步）
7. **元数据 Tab** — 文件格式/媒体库ID/OCR状态/同步源
8. **书评 Tab** — 豆瓣高赞长评
9. **推荐区** — 相似经典著作海报卡片
10. **电子书阅读器 Modal** — 字体大小/主题切换 + 正文渲染

---

## 二、字段级对比

| 示例字段 | 现有字段 | 状态 |
|---|---|---|
| 标题 "活着" | `Asset.title` | 已有 |
| 英文名 "To Live" | 无 | 缺失 |
| 作者 "余华" | `AssetCreator` + `Creator` (role=作者) | 已有 |
| 年份 "1993" | `Asset.publishYear` | 已有 |
| 评分 "9.4" | `BookDetail.rating` | 已有 |
| 评分来源 "豆瓣评分" | 无 | 缺失 |
| 评分人数 "1.4w+" | 无 | 缺失 |
| 封面图 | `Asset.coverUrl` | 已有（但未实际使用） |
| 出版社 "作家出版社" | `BookDetail.publisher` | 已有 |
| 字数 "12 万字" | `BookDetail.wordCount` | 已有 |
| 页数 "191 页" | `BookDetail.pages` | 已有 |
| ISBN | `ExternalId` (source=isbn13) | 已有 |
| 格式 "EPUB (V3.2精排版)" | `AssetFile.fileFormat` | 已有（仅基础值） |
| 文件大小 "4.8 MB" | `AssetFile.fileSize` | 已有 |
| 存储路径 | `AssetFile.relativePath` + `StorageNode` | 已有 |
| 同步时间 | `AssetFile.createdAt` | 已有 |
| 标签 | `Asset.tags` (ManyToMany) | 已有 |
| 经典名句 | 无 | 缺失 |
| 内容简介 | `Asset.summary` | 已有 |
| 语言 "简体中文" | `BookDetail.language` (code: zh-CN) | 半有（需映射） |
| 章节列表 | 无 | **缺失** |
| 阅读价值 | 无 | 缺失（编辑内容） |
| 技术元数据详情 | 无 | 缺失（现只有空 JSONB） |
| 书评 | 无 | **缺失** |
| 推荐书籍 | 无 | **缺失** |
| 阅读器 | 无 | **缺失** |
| 创作团队详情 | `AssetCreator` (仅 name+role) | 半有（缺 bio/avatar） |
| 想读/已读状态 | 无 | **缺失**（需用户系统） |
| 系列名/册号 | `BookDetail.seriesName` / `seriesNumber` | 已有 |
| 总册数 | `BookDetail.totalBooks` | 已有 |
| 完结状态 | `BookDetail.completionStatus` | 已有 |

---

## 三、缺失评估

### 3.1 需要新增的数据库字段（`BookDetail` 实体）

| 字段 | 类型 | 说明 |
|---|---|---|
| `english_title` | VARCHAR(500) | 外文名/英文名 |
| `rating_source` | VARCHAR(50) | 评分来源：douban/goodreads |
| `rating_count` | INTEGER | 评分人数 |
| `quote` | TEXT | 经典名句/摘录 |
| `format_detail` | VARCHAR(200) | 格式详细描述，如 "EPUB (V3.2精排版)" |

### 3.2 需要新增的实体/表

| 实体 | 表名 | 说明 | 工作量 |
|---|---|---|---|
| `Chapter` | `chapters` | 章节列表 (asset_id, index, title, type, length, status) | 中 |
| `Review` | `reviews` | 书评 (asset_id, author, rating, content, likes, source) | 低 |
| `AssetRecommendation` | `asset_recommendations` | 推荐关联 (asset_id, recommended_asset_id, reason) | 低 |

### 3.3 不需要/暂缓的功能

| 功能 | 原因 |
|---|---|
| 电子书阅读器 | 完整 EPUB 渲染引擎，独立大项目 |
| 想读/已读 | 需要用户系统，当前无 |
| 3D 书封动效 | 前端炫技，可 CSS 近似实现 |
| 推荐算法 | 先用手动推荐关联表即可 |

---

## 四、现有数据的填充情况

当前 pipeline 处理后的数据能覆盖的字段：

```
能覆盖：title, author(creators), publisher, publishYear, 
        wordCount, pages, summary, fileFormat, fileSize, 
        storagePath, tags, isbn(externalId), language,
        seriesName, seriesNumber, completionStatus, rating

不能覆盖：englishTitle, subtitle, coverUrl, quote, 
         chapterCount(虽有字段但 pipeline 可能没填),
         章节列表, 书评, 推荐, ratingSource, ratingCount
```

**关键问题**：`coverUrl` 字段存在但 pipeline 没有填充逻辑（豆瓣刮削节点可能没写封面 URL）。`subtitle` 字段存在但可能为空。`chapterCount` 虽有字段但章节解析节点已迁移到插件，状态未知。

---

## 五、后端 API 变更

### 5.1 需要新增的 API

| API | 说明 |
|---|---|
| `GET /api/assets/{id}/detail-v2` | 聚合返回 asset + bookDetail + creators + chapters + reviews + recommendations + externalIds + tags |
| `GET /api/assets/{id}/chapters` | 章节列表 |
| `GET /api/assets/{id}/reviews` | 书评列表 |

### 5.2 需要修改的 API

| API | 说明 |
|---|---|
| `PUT /api/assets/{id}/full` | DTO 新增 englishTitle, quote, ratingSource, ratingCount 字段 |

---

## 六、前端改造

### 6.1 当前 AssetDetailView.vue

现有页面只有基础展示：标题、标签、文件列表、简单编辑框。需要整体重写。

### 6.2 需要的组件

| 组件 | 说明 |
|---|---|
| `AssetHero.vue` | 顶部封面+标题+元信息区 |
| `AssetTabs.vue` | Tab 导航（概述/章节/元数据/书评） |
| `OverviewTab.vue` | 内容简介+创作者列表+资产快照 |
| `ChapterList.vue` | 章节表格/列表 |
| `MetadataTable.vue` | 技术元数据表 |
| `ReviewList.vue` | 书评列表 |
| `RecommendationStrip.vue` | 推荐海报横滑 |
| `AssetEditDialog.vue` | 全字段编辑对话框（需扩展） |

---

## 七、可行性结论

### 可立即实现（1-2天）

- 新增 `englishTitle`、`ratingSource`、`ratingCount`、`quote`、`formatDetail` 到 `BookDetail`
- 后端新增 `GET /api/assets/{id}/detail-v2` 聚合接口
- 前端 AssetDetailView 重写，实现：封面区、标题区、标签、概述 Tab（简介+创作者+快照）
- 推荐改为基于同作者手动关联

### 需额外 1-2 天

- 新增 `Chapter` 实体 + API
- 新增 `Review` 实体 + API
- 元数据 Tab、章节 Tab、书评 Tab 前端组件
- 扩展编辑对话框支持所有新字段

### 暂不实现

- 电子书阅读器（独立项目级别）
- 想读/已读（需用户系统）
- 自动推荐算法（先手动）
- 3D 书封 CSS 特效（纯前端美化，随时可加）

---

## 八、建议执行顺序

1. **数据层**：BookDetail 加 5 个字段，新建 Chapter + Review 实体
2. **API 层**：新建聚合详情接口 + 编辑接口扩展
3. **前端**：重写 AssetDetailView，分 Tab 组件实现
4. **数据填充**：修复 pipeline 节点，确保 coverUrl、chapterCount 等被正确写入
