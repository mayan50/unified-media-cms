# REQ-202606-asset-intelligence: 资产智能管理（去重 + 元数据补全 + 合并）

> 需求状态：**A.入库去重 已完成实施，待验收；D.模板/看板重构 进行中**
> 创建日期：2026-06-16
> 最后更新：2026-06-16

---

## 〇、总览

三大功能是一条数据流的三个阶段：

```
文件入库 → [去重] → 是否已有同内容资产？
                              ↓
         [元数据补全] → 三条路互补填充元数据
                              ↓
         [合并] → 发现碎片化资产 → 用户决策合并为完整记录
```

**实施顺序**：A(去重) → B(元数据补全) → C(合并)  
**理由**：A 越早做越值（每拖一天多一批重复），B 独立，C 依赖 A 的 contentHash 信号  
**预估总工期**：8-11 天

D（模板/看板重构+ArchiveNode组件化）独立于 ABC，优先级排最后，需专门讨论后一次性做对。

---

## 一、A. 入库去重 — MD5 内容指纹

### 1.1 核心决策

| 决策 | 结论 |
|------|------|
| 去重依据 | 内容指纹(MD5)，不是路径 |
| 小文件(≤16MB) | 全量 MD5 |
| 大文件(>16MB) | 前4KB + 中间4KB + 后4KB + 文件大小 → 组合 MD5 |
| 超大文件 | 不跳过，所有文件都有指纹 |

### 1.2 数据库变更

```sql
ALTER TABLE asset_files ADD COLUMN content_hash VARCHAR(32);
CREATE INDEX idx_asset_file_content_hash ON asset_files (content_hash);
```

### 1.3 VfsFile 扩展

```java
// pipeline-core VfsFile 新增
private String contentHash;
```

### 1.4 MD5 采样计算

```java
public static String computeContentHash(Path path) throws IOException {
    if (path == null || !Files.exists(path)) return null;
    long fileSize = Files.size(path);
    int sampleSize = 4096; // 4KB
    
    MessageDigest md = MessageDigest.getInstance("MD5");
    
    if (fileSize <= 16 * 1024 * 1024) {
        // 小文件：全量 MD5
        try (InputStream is = Files.newInputStream(path);
             DigestInputStream dis = new DigestInputStream(is, md)) {
            byte[] buf = new byte[8192];
            while (dis.read(buf) != -1) {}
        }
    } else {
        // 大文件：前4KB + 中间4KB + 后4KB + fileSize
        try (InputStream is = Files.newInputStream(path)) {
            byte[] sample = new byte[sampleSize];
            
            // 前 4KB
            is.readNBytes(sample, 0, sampleSize);
            md.update(sample);
            
            // 中间 4KB
            long mid = fileSize / 2;
            is.skip(mid - sampleSize);
            is.readNBytes(sample, 0, sampleSize);
            md.update(sample);
            
            // 后 4KB
            // 重新打开流定位到末尾
        }
        // 文件大小作为额外输入
        md.update(ByteBuffer.allocate(8).putLong(fileSize).array());
    }
    
    return HexFormat.of().formatHex(md.digest());
}
```

### 1.5 计算时机

文件下载到本地沙盒后、写库前。在 `PipelineFileTaskLifecycleManager.ensureFileDownloaded()` 下载完成后计算，挂载到 `VfsFile.contentHash`。

`AssetFileDbHandler.saveRecord()` 中写入 entity：

```java
String hash = savedPhysicalFile.getContentHash(); // 从 VfsFile 传过来
entity.setContentHash(hash);
```

### 1.6 去重逻辑改写

`PipelineTaskContextFactory.findOrCreateAsset()` 改为四级：

```
Level 0: 同Job同路径 → 复用（不变）
Level 1: 跨Job同路径+同存储节点 → 复用（不变）
Level 2: 按 contentHash 查 asset_files → 复用已有资产
Level 3: 新建资产
```

Level 2 查询：

```java
// AssetFileRepository
@Query("SELECT af FROM AssetFile af WHERE af.contentHash = :hash AND af.contentHash IS NOT NULL")
List<AssetFile> findByContentHash(@Param("hash") String contentHash);
```

Level 2 命中时，复用已有资产，但为此文件新增一条 AssetFile 记录（路径/存储节点不同）。

### 1.7 前端

- 资产详情页文件信息区域显示 `MD5: abc123...def456`
- 重复资产标记"疑似重复"（同 contentHash 的不同资产）

### 1.8 历史数据补算

渐进式：每次 `AssetFileDbHandler.saveRecord()` 执行时，如果 contentHash 为 null 且 localPath 可访问，补算写入。

### 1.9 工期：2-3 天

### 1.10 实施记录（2026-06-16）

**已完成的改动：**

| 文件 | 改动 |
|------|------|
| `pipeline-core/VfsFile.java` | +1 字段 `contentHash` |
| `pipeline-core/DigestUtil.java` | 新建，采样式 MD5 计算（小文件全量，大文件前4K+中间4K+后4K+size） |
| `backend/AssetFile.java` | +1 字段 `contentHash`（VARCHAR(32)，Hibernate ddl-auto=update 自动加列） |
| `backend/AssetFileRepository.java` | +1 方法 `findByContentHash()` |
| `backend/PipelineFileTaskLifecycleManager.java` | +1 方法 `computeContentHash()`，在 `ensureFileDownloaded()` 后调用；恢复路径也调用 |
| `backend/AssetFileDbHandler.java` | `saveRecord()` 写入 `contentHash`，含渐进补算逻辑 |
| `backend/PipelineTaskContextFactory.java` | 去重逻辑从三级改为四级，新增 Level 2 `findByContentHash()` |
| `backend/AssetDetailResponse.java` | `FileDetailDTO` +1 字段 `contentHash` |
| `backend/AssetService.java` | 构建 FileDetailDTO 时传入 contentHash |
| `frontend/types.ts` | `FileDetailDTO` +1 字段 `contentHash` |
| `frontend/AssetDetailView.vue` | 文件信息行显示 `MD5: xxx` |
| `frontend/asset-detail-styles.css` | +`.hash-tag` 样式 |
| `backend/DigestUtilTest.java` | 9 个单元测试（null/不存在/空文件/小文件/同内容/不同内容/大文件采样/大文件不同/同大小不同内容） |

**测试结果：**
- DigestUtil 单元测试：9/9 ✅
- 后端集成测试：全部 ✅
- 前端回归测试：56/56 ✅

---

## 二、B. 元数据补全 — 三条路

### 2.1 三条路总览

```
路径1：标准元数据站点直接刮削
  DoubanScraperNode / 晋江 / Goodreads / TMDB / Apple iTunes …
  特点：网站有结构化数据，写专门组件直接拿，精准可靠
  状态：豆瓣已有，晋江已有，后续按需扩展

路径2：资产自身文本 + LLM 分析
  BookTextAnalyzerNode（已有）
  特点：标准站点找不到的书，靠读文件内容让 LLM 提取
  状态：已实现

路径3：搜索引擎聚合 + 非标准站点 + LLM 提取  ← 新增
  特点：标准站点没有，但盗版站/百度百科/资源分享站上有
  做法：SearXNG 聚合搜索 → Jina Reader 拿正文（降级 Jsoup）→ LLM 交叉验证+结构化提取
  状态：待实现
```

### 2.2 核心决策

| 决策 | 结论 |
|------|------|
| 三条路的编排 | **用户在 DAG 模板里自己连线**，系统不干预，底层遵循"有值不覆盖" |
| WebSearchEnrichmentNode 粒度 | **一个节点一站式闭环**（搜索→抓取→LLM合并），不拆分 |
| SearXNG | 外部基础设施，设置页配 URL，跟 Ollama 一样 |
| 网页正文提取 | 优先 Jina Reader，失败降级 Jsoup 纯文本提取 |
| 搜索关键词 | 书名+作者，不拼太多 |
| 结果合并 | LLM 聚合，**不走仲裁机制** |
| 与路径1/2的关系 | 互补共存，不替代 |

### 2.3 WebSearchEnrichmentNode 设计

```java
@NodeDef(name = "WebSearchEnrichmentNode", label = "网页搜索补全", icon = "🔍",
         type = NodeType.PROCESSING, description = "通过搜索引擎聚合非标准站点元数据",
         category = NodeCategory.SCRAPER)
public class WebSearchEnrichmentNode extends BaseProcessingNode implements EntityDataOperator {
    
    // config: { maxResults: 5, snippetOnly: false }
    
    @Override
    public void execute(TaskContext context) {
        AssetDraft draft = context.getAssetDraft();
        String query = buildQuery(draft); // 书名+作者
        
        // Step 1: SearXNG 搜索
        List<SearchResult> results = searxngSearch(query);
        
        // Step 2: 抓取网页正文
        List<WebPageContent> pages = new ArrayList<>();
        for (SearchResult r : results) {
            String content = extractContent(r.url);
            // 优先 Jina Reader: https://r.jina.ai/{url}
            // 降级: Jsoup.connect(url).get().text()
            pages.add(new WebPageContent(r.url, r.snippet, content, r.source));
        }
        
        // Step 3: LLM 交叉验证 + 结构化提取
        Map<String, Object> metadata = llmExtract(draft, pages);
        
        // Step 4: 应用到 draft（有值不覆盖）
        applyToDraft(draft, metadata);
    }
}
```

### 2.4 SearXNG 搜索

```java
// GET {searxngUrl}/search?q={query}&format=json&categories=general
// 返回: [{ url, title, snippet, engine }, ...]
List<SearchResult> searxngSearch(String query) {
    String searxngUrl = settingsService.getSearxngUrl(); // 从设置读
    // HTTP GET → 解析 JSON
}
```

设置页新增：SearXNG URL 配置项（跟 Ollama 地址同级）。

### 2.5 网页正文提取

```java
String extractContent(String url) {
    // 优先 Jina Reader
    try {
        String jinaUrl = "https://r.jina.ai/" + url;
        return httpClient.get(jinaUrl).body(); // 返回清洗后的 Markdown
    } catch (Exception e) {
        log.warn("[WebSearchEnrichmentNode] Jina Reader failed for {}, falling back to Jsoup", url);
    }
    
    // 降级: Jsoup 纯文本
    try {
        Document doc = Jsoup.connect(url)
            .userAgent(DEFAULT_UA)
            .timeout(10000)
            .get();
        return doc.select("article, .content, #content, main").text();
    } catch (Exception e) {
        return ""; // 拿不到就跳过，不阻塞
    }
}
```

### 2.6 LLM 交叉验证 Prompt

```
你是一个精准的图书/影视元数据提取引擎。
我将提供同一作品的多个网页检索片段。请交叉比对这些信息，提取最准确的元数据。

规则：
1. 去伪存真：优先采信来自豆瓣、维基百科、百度百科等高质量源的数据。冲突时选择提及次数最多的结果。
2. 宁缺毋滥：未提及的字段保持 null，绝对不要自行编造。
3. 严格只返回 JSON，不要解释性文字。

已知资产信息：
- 标题: {title}
- 作者: {author}

搜索结果：

[来源: 百度百科]
{snippet1}
{正文1截取前2000字}

[来源: 某书评站]
{snippet2}
{正文2截取前2000字}

...

返回格式：
{
  "title": "string | null",
  "author": "string | null",
  "summary": "string | null (300字以内)",
  "categories": ["string"] | null,
  "tags": ["string"] | null,
  "rating": number | null,
  "publisher": "string | null",
  "publishYear": number | null,
  "coverUrl": "string | null"
}
```

### 2.7 前端

- 设置页：AI 设置区域新增 SearXNG URL 配置
- 模板编辑器：节点面板搜索类新增 WebSearchEnrichmentNode
- Task 详情页：节点日志展示搜索了哪些源、提取了哪些字段

### 2.8 工期：3-4 天

---

## 三、C. 资产合并

### 3.1 核心决策

| 决策 | 结论 |
|------|------|
| 谁做决定 | **用户做决定，系统只提供信息和推荐** |
| 不冲突数据 | 自动合并（取并集） |
| 冲突数据 | 用户指定以谁为主，或指定"以 A 为主"全盘采用 A 的值 |
| 文件 | 默认保留所有版本（多版本），用户可选删某些 |
| 高置信度自动合并 | 同外部ID（豆瓣ID+TMDB ID都一样）→ **系统自动合并，不需确认**。元数据取并集/以信息更全的为主，文件全部保留 |
| 合并后源资产 | 数据删除，文件看用户决策（保留/删除） |

### 3.2 数据分类：并集 vs 冲突

| 数据类型 | 合并性质 | 规则 |
|---------|---------|------|
| 分类 | 并集 | A 有"科幻"，B 有"小说" → 两个都保留 |
| 标签 | 并集 | 同上 |
| 创作者 | 并集 | A 有作者，B 有译者 → 都保留 |
| 外部 ID | 并集 | A 有豆瓣ID，B 有 TMDB ID → 都保留 |
| AssetFile 列表 | 多版本 | 默认全部迁移到目标资产，用户可选删 |
| AssetAttachment 列表 | 多版本 | 同上 |
| title | 冲突 | 用户选 |
| summary | 冲突 | 用户选 |
| coverUrl | 冲突 | 用户选 |
| originalTitle | 冲突 | 用户选 |
| publishYear | 冲突 | 用户选 |
| BookDetail 各字段 | 冲突 | 用户选（wordCount/rating/publisher 等） |
| mediaType | **必须一致** | 不一致 → 报错拒绝合并 |

### 3.3 疑似重复检测信号

| 信号 | 匹配方式 | 重复强度 | 依赖 |
|------|---------|---------|------|
| contentHash 相同 | asset_files.contentHash 精确匹配 | 🔴 强 | A.去重 |
| 外部 ID 相同 | external_ids (source + identifier) | 🔴 强 | B.补全 |
| 标题完全相同 | 标题标准化后精确匹配 | 🟡 中 | B.补全 |
| 标题近似 + 同作者 | Levenshtein < 30% + 同 creator | 🟢 弱 | B.补全 |

**自动合并条件**：两个或以上外部 ID 相同（如豆瓣ID+TMDB ID 都对上）→ 系统自动执行合并。

### 3.4 合并 API

```java
// 手动合并（用户在 UI 指定决策）
@PostMapping("/merge")
public ResponseEntity<?> mergeAssets(@RequestBody MergeRequest request) { ... }

@Data
public static class MergeRequest {
    private UUID targetAssetId;                    // 保留的资产
    private List<UUID> sourceAssetIds;             // 被吸收的资产
    private Map<String, UUID> conflictResolutions; // 冲突字段 → 以哪个资产为准
    private Set<UUID> filesToDelete;               // 要删除的文件 ID
}

// 自动合并（高置信度，系统执行）
@PostMapping("/auto-merge")
public ResponseEntity<?> autoMerge(@RequestBody AutoMergeRequest request) { ... }

@Data
public static class AutoMergeRequest {
    private List<UUID> assetIds; // 检查这些资产是否可自动合并
}
```

### 3.5 自动合并逻辑

```java
// 条件：两个资产有 2+ 个相同外部 ID
void autoMerge(UUID targetId, UUID sourceId) {
    // 元数据：不冲突取并集，冲突以信息更全的为主
    // 文件：全部保留（迁移到目标资产）
    // Task 关联：迁移 assetId
    // 源资产：数据删除（文件已迁移，不删物理文件）
}
```

### 3.6 手动合并 UI 交互

```
┌──────────────────────────────────────────────────────┐
│ 资产合并                                              │
│                                                      │
│ ── 自动合并（不冲突，取并集）──                        │
│ 分类: 科幻、小说 (+2 新增)  ✅                         │
│ 标签: 刘慈欣、中国文学 (+1 新增)  ✅                   │
│ 外部ID: 豆瓣 1234, TMDB 5678 (+1 新增)  ✅            │
│                                                      │
│ ── 冲突数据（请指定以谁为主）──                        │
│ 标题:  A="三体"        B="三体（全集）" → [A] [B]    │
│ 简介:  A="..."         B="..."        → [A] [B]    │
│ 封面:  A=[封面图]      B=[封面图]      → [A] [B]    │
│                                                      │
│ ── 文件（多版本，默认全部保留）──                      │
│ A 的文件:                                            │
│   📄 三体.txt (1.2MB)     [保留 ✅] [删除 ❌]         │
│ B 的文件:                                            │
│   📄 三体.epub (3.4MB)    [保留 ✅] [删除 ❌]         │
│                                                      │
│                    [取消]  [确认合并]                  │
└──────────────────────────────────────────────────────┘
```

### 3.7 合并执行逻辑

```java
@Transactional
public void mergeAssets(UUID targetId, List<UUID> sourceIds, 
                        Map<String, UUID> conflictResolutions,
                        Set<UUID> filesToDelete) {
    Asset target = assetRepository.findById(targetId) ...;
    
    // 校验 mediaType 一致
    for (UUID sourceId : sourceIds) {
        Asset source = assetRepository.findById(sourceId) ...;
        if (!target.getMediaType().equals(source.getMediaType()))
            throw new IllegalArgumentException("Cannot merge different mediaType");
    }
    
    for (UUID sourceId : sourceIds) {
        // 1. 不冲突数据：自动取并集（分类、标签、创作者、外部ID）
        mergeCollections(target, source);
        
        // 2. 冲突数据：按 conflictResolutions 决策
        resolveConflicts(target, source, conflictResolutions);
        
        // 3. BookDetail 冲突：按 conflictResolutions 决策
        mergeBookDetail(targetId, sourceId, conflictResolutions);
        
        // 4. 文件迁移：全部迁移到 target
        migrateFiles(targetId, sourceId, filesToDelete);
        
        // 5. PipelineTask.assetId 迁移
        taskRepository.updateAssetId(sourceId, targetId);
        
        // 6. 删除源资产数据（物理文件已在步骤4迁移/按用户决策删除）
        deleteAssetInternal(sourceId);
    }
    
    assetRepository.save(target);
}
```

### 3.8 前端

- **LibraryView**：选择 2+ 资产 → 批量操作"合并" → 弹出 MergeDialog
- **AssetDetailView**：顶部横幅"发现 N 个疑似重复" → 展示重复列表 → 合并按钮
- **MergeDialog**：如 3.6 所示

### 3.9 工期：3-4 天

---

## 四、D. 模板/看板重构 + ArchiveNode 组件化

> **状态：待专门讨论，优先级最低，改动面最大。要么不做，要么一次做对。**

### 4.1 已识别的痛点

| 问题 | 说明 |
|------|------|
| TemplateBuilder 700+ 行单文件 | 列表+编辑器耦合 |
| 验证逻辑重复 | checkFlow 和 saveAndDeploy 各实现一遍环检测 |
| 配置对话框硬编码 | storage_path 特判写死，新类型必须改此处 |
| 节点类型硬编码 | REQUIRES_INPUT / TERMINATOR_NODES 前端硬编码 Set |
| ArchiveNode 硬编码产出 | ORIGINAL_SOURCE + EPUB_CONVERTED 写死，不能配置输出格式 |
| Job 创建硬编码路径检测 | templateNeeds 硬编码 FileSnifferNode/ArchiveNode 名字 |
| inputPath/outputPath 在 PipelineJob 上 | 与"模板表达自身需求"理念冲突 |

### 4.2 待讨论问题

1. **ArchiveNode 拆法**：路由器模式（内部插拔 OutputProducer）vs FileSinkNode 替换模式？
2. **PipelineJob 表的 inputPath/outputPath**：保留还是移到节点 config？
3. **FileSourceNode 是否需要**：输入路径移到节点上的前提
4. **模板页面拆分**：列表/编辑器分路由？
5. **Job 创建 UI 重设计**：选择模板 → 自动检测路径参数 → 动态渲染？

### 4.3 与 ABC 的交叉影响

**ABC 改的全是资产层（Asset/AssetFile/BookDetail/前端Library），D 改的全是管线层（节点/引擎/前端Workshop），代码几乎不交叉。**

先做 ABC 不增加 D 的复杂度。

---

## 五、实施路线图

| 阶段 | 内容 | 天数 | 累计 |
|------|------|------|------|
| Phase 1 | A. 入库去重 | 2-3 | 3 |
| Phase 2 | B. WebSearchEnrichmentNode | 3-4 | 6-7 |
| Phase 3 | C. 资产合并 | 3-4 | 9-11 |
| Phase 4 | D. 模板/看板重构（待讨论） | TBD | TBD |
