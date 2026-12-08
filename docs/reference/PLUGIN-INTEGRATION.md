# 插件接入接口：来源、搜索、资料补充与存储

适用：当前 `pipeline-core` / PF4J 插件。产品行为分别见 [互联网补充](../requirements/WEB-SEARCH.md)和 [AI 能力](AI-CAPABILITY.md)。本文是开发接口规范，不要求插件作者依赖 backend、修改整理页面或直接读数据库。

## 1. 先选职责，不按品牌增加主流程分支

| 要接入的能力 | 实现接口 | 系统自动提供 |
|---|---|---|
| 存储连接／云盘协议 | `StorageProviderPlugin` + `StorageAdapter` | 动态类型目录、连接表单、凭据托管、能力／只读保护、整理复用及重载保护 |
| 文件格式读取／章节目录 | `BookReaderPlugin` / `BookChapterPlugin` | 只读输入副本、格式校验、受管工作文件和章节保存 |
| 文件中已有的基础信息 | `BookIdentityPlugin`，内部用 `BasicMetadataExtractor` 按格式分派 | 类型化输入、系统 AI 能力、冻结及字段采用 |
| 起点等结构化图书来源 | `BookMetadataPlugin`；需要手动查询时同时提供 `ScraperSearchProvider` | 来源发现、配置、候选裁决、合并保存 |
| 已选作品的公开作者资料 | 可选`AuthorProfileProvider`，由作品来源提供`authorProfiles`引用 | 独立来源事实复用、身份核对和本地头像；作品保留采用时快照 |
| SearXNG 等网页搜索服务 | `WebSearchProvider` | 配置、启停排序、顺序／全部搜索、本机额度、成本确认、结果规范化 |
| 分类／标签／简介等资料补充 | `BookSupplementPlugin` | 动态开关顺序、依赖预检、显式能力输入、补丁校验及补缺采用 |
| 本地封面图片补充 | `BookImagePlugin` | 同一扩展目录／开关／配置、最终资料输入、已有图片门控、像素校验和统一发布 |
| 已整理正文转换 | `BookConverterPlugin` | 读取受管正文、冻结转换选项、转换成果校验与发布 |

只实现手动搜索不会自动成为整理来源；搜索返回网页不等于结构化元数据；补充插件不负责另写作品或文件。新增图书插件默认不启用，存储提供方加载不自动创建连接或授权；不改变已有字段锁、采用范围和费用规则。

作者引用为`{name,source,sourceId,url,biography?,avatarUrl?,columnName?,announcement?,favoriteCount?,profileVersion?}`列表：仅来自已匹配作品的明确作者关联，姓名和来源身份都要能核对，不猜合著简介归属。自动来源在字段`authorProfiles`返回；手动候选在`BookDetailDraft.extraData.authorProfiles`携带同一结构，不能在搜索候选阶段主动抓每位作者。宿主在最终采用前先读同源/ID/署名已保存资料，缺简介且有对应`AuthorProfileProvider`时调用`lookupAuthor(name,sourceId,cache,cancellation)`；提供方可声明`profileVersion()`，成功核对完整页面后在结果写入同一版本，旧快照升级一次以补新字段，已核对的空字段不再反复抓。HTTP/身份校验失败只返回引用，不能标记版本；新版本补查保留已有非空资料。没有独立提供方但作品页已给简介也可直接保存。头像只取明确作者卡/头像标记，包含该作者卡实际默认图，排除站标、作品图和外来域；可选字段不应包含HTML，收藏数为非负整数字符串。实现不自行访问宿主库，不接收/转发Cookie，不搜索或翻页下载作者作品；遵循取消检查，失败保留明确作者引用而不令作品失败。晋江每次最多一个公开作者页，10秒/1MiB，当前`jjwxc-author-3`也用于缓存契约。

### 作者来源事实与图片生命周期（2026-10-27）

宿主以 `(source, sourceId)` 保存公开来源事实，另存规范化署名用于核对。作品中的 `authorProfiles` 是采用时的历史快照；已有独立来源事实时不再从旧快照补回已被来源清空的简介。复用不更新核对时间，不按同名自动合并不同来源身份。删除单部作品不清除共享来源事实。

头像通过宿主安全下载器读取，最多512KiB、400万像素，解码后缩为最长边320px的PNG，与SHA-256及内容类型一起存入来源事实表。页面只使用本地图片接口及内容哈希缓存；损坏图片不对外返回。自动补图失败24小时内不反复请求；更换图片失败保留上次有效图片。作者页明确刷新可绕过查询缓存重新核对，部分失败有单独反馈，GET页面不发起刷新。目前独立作者页提供方是晋江；豆瓣仍可保存作品页已有的作者资料，不能据此宣称支持独立作者刷新。

### 运行与重载边界（2026-10-27）

宿主以同一个运行门闸保护来源调用、作者刷新、运行提交及实际执行。提交租约保留到事务完成；执行租约保留到成功、失败或取消真正退出，包括裁决后的直接恢复。插件重载需要独占门闸，冲突返回409，不在运行期间替换提供方。作者提供方必须与已启动图书来源声明的ID、插件归属和版本一致。

存储适配器接收core中的 `StorageConnection` 端口，不依赖宿主JPA实体。SDK已移除 `entity.Asset`、`entity.MediaDetail`、`entity.StorageNode` 同名占位类；外部插件应按当前SDK重新编译，不能依赖宿主实体或假定旧占位类仍可用。PF4J仍是可信本地代码边界，不是安全沙箱。插件回滚快照在替换、正常关闭及JVM退出时回收；异常强杀不承诺执行退出钩子。

运行冻结插件声明的显示名称，处理回执沿用该名称；前端不维护品牌到名称的映射。正文分析通过统一 `BookSupplementPlugin` 入口执行，`BookAnalysisPlugin` 仅提供分析实现的类型化适配，不另设宿主发现／执行服务。插件主动取消或中断必须停止本次流程，不能归入“失败后继续”。

## 2. 打包、发现与身份

### 基础信息提取的格式边界

当前 `book-metadata` 是一个插件，内部 TXT／EPUB 分别实现 `BasicMetadataExtractor`，由 `BasicMetadataExtractors` 按精确 `MediaFormat` 分派；EPUB 优先保留读取器已取出的内嵌字段，不重新解析压缩包。宿主直接调用 `BookIdentityPlugin.extract(Input)`，不创建 TaskContext、不路由端口、不编译图；不表示视频整理已经接通。

输入只包含有界逻辑文件名、前言和内嵌字段，不包含数据库、原件写入或供应商凭据。结果沿 `EnrichmentResult` 返回，每个字段须有 `EvidenceSource` 与证据区间；文本位置按输入 UTF-16 下标，内嵌证据对应原字段。未知格式明确拒绝，不能一律按 TXT 猜读。新增格式实现不新增一套主流程或专属配置页面。

系统 AI 能力通过 `BookIdentityPlugin.Input` 显式传入，模型目录、稳定引用、凭据及传输由宿主负责；配置 `aiModel` 为空时不调用。宿主冻结模型和真实插件身份；缺少冻结配置不得旁路读取当前凭据。当前提取实现规则优先、身份缺失才辅助，仅发送逻辑文件名及有界前言，严格校验证据、仅补缺、不自动重试；可选辅助失败保留原资料，并在结构化结果中标记失败，不写节点日志。

### 通用、类型与格式配置

`PluginConfigurationScopes` 是独立的范围声明工具，提供有序 `Scope(id,label,parentId,fields)` 和完整性校验，不继承执行接口。只有一个根，父范围先声明，字段及继承开关归属唯一；不允许环／未知键／遗漏 schema 字段。它不是节点执行兼容层；当前业务插件没有声明的范围不得在界面伪造。

共享配置API的View增加`scopes`，原`fields/values/overriddenFields`及保存接口不变。公共字段直接展示，类型／格式为嵌套紧凑折叠项，默认收起；专属字段按插件声明展示，不在全局页伪造选项。继承逐项解析，保存继承标记而不是把父值复制成子覆盖；模型下拉直接选跟随／不使用／独立型号，恢复继承跟随当前父值，已覆盖项不受父项修改影响，兄弟范围不串值。展开只是编辑视图，所有范围草稿统一显式保存，恢复全部默认参数会重置全部范围。

`book-metadata` 当前只有一个 `aiModel` 配置字段，不展示空的类型／格式范围。旧 SavedNodeConfiguration 投影接口已退役，不为旧插件二进制保留执行或配置兼容层。保存不推理；运行使用被冻结的模型参数，版本变化须重新发起运行。历史记录仅保留查看。

- Maven 依赖 `com.unifiedmedia.cms:pipeline-core`，作用域 `provided`；PF4J 也由宿主提供。不要把另一份 core/PF4J 打进插件造成类型不一致。第三方依赖遵循仓库现有插件的隔离打包方式。
- 入口实现标记 `@Extension`，使用 PF4J 注解处理器生成扩展索引；提供 `plugin.properties` 的 `plugin.id`、`plugin.version`、`plugin.class` 等清单。参考 `plugins/brave-search`、`plugins/serpapi-search`、`plugins/jjwxc-scraper` 及 `plugins/book-content-analysis`。
- 搜索扩展的 `id()` 必须等于所属插件 ID。图书插件配置身份须稳定、唯一且属于实际插件，不再使用 `@NodeDef`。扩展 ID 使用 `extension.<pluginId>.<localId>`；历史 `analysis.ai` 为现有产品选项，不供新插件占用。
- 发现、schema、依赖、归属校验在注册表发布前完成；失败不发布半套注册表。声明方法不得联网、写库或检查账户。
- 改变处理语义应升级插件清单版本。运行冻结插件版本／配置，恢复时不静默换新实现；不支持用同版本偷换 JAR 规避版本校验。需要新版本处理时重新发起运行，历史不删。

开发时先 `mvn -f pipeline-core/pom.xml install`，插件模块加入 `plugins/pom.xml` 后用 `mvn -f plugins/pom.xml -pl <模块目录名> -am package` 构建。把最终插件 JAR（不是 `original-*.jar`、sources 或测试 JAR）放入部署配置的 `CMS_PLUGIN_DIR`，通过现有“扫描并重新加载”入口重载。没有运行时只替换已核实的插件文件；不要从旧 target 目录把已退役模块一起拷入发行目录。主页面、整理服务、数据库不为单个新品牌增加分支或专用表。

## 3. 通用配置（不再假定所有服务都有 API Key）

### 3.1 声明

搜索提供方覆盖 `configuration()` 返回 `PluginConfigurationSpec`；图书插件通过 `BookPluginSettings` 或来源 `Declaration` 提供稳定配置身份和 schema。来源的 `taskOnlyKeys` 与普通全局参数分开，不能把本次任务输入当作全局连接参数。

```java
public PluginConfigurationSpec configuration() {
    return new PluginConfigurationSpec(List.of(
        ConfigFieldDef.url("endpoint", "实例地址", ""),
        ConfigFieldDef.select("language", "语言", "zh-CN", List.of("zh-CN", "en")),
        ConfigFieldDef.secret("token", "访问令牌")
    ), Set.of("endpoint")); // token 可选；私有服务需要时加入 required
}
```

- 字段不超过 64 个，key 为 `[A-Za-z][A-Za-z0-9_-]{0,63}`，不可重复；required 必须是已声明字段的子集。字段有用户可读名称，不展示实现类或技术节点数量。
- 普通字段支持 `text`、`textarea`、`url`、`number`、`toggle`、`select`、`multi_select`、`storage_path`、`ai_model`。选择项是声明的有限集合。普通数字当前为正整数，`sourcePriority` 为 -1000～1000；不要把不支持的数值语义伪装成现有控件。
- `secret` 是敏感字段，不能有默认值；可以零个、一个或多个，不因名叫 token 而降级为普通文本。默认的 WebSearchProvider 声明仍是必填 `apiKey`，无 Key 服务须明确覆盖。
- `url` 仅接受不带账号、查询参数、fragment 的 HTTP(S) 基础地址；允许管理员明确配置本地／内网实例。鉴权通过独立 secret，不放 URL。插件不得接受网页内容指示它改用新地址；动态抓取第三方 URL 还需独立的网络安全约束。
- 普通值校验、必填预检、模型引用保护由宿主完成；插件的配置交叉校验使用对应业务 SPI 的校验方法，不调用供应商。
- 改变 URL 配置且存在凭据时，必须明确重新填写或清除凭据，禁止默认把原凭据发送到新地址。

### 3.2 管理 HTTP 接口（管理页面使用，不是业务插件依赖）

| 操作 | 路径 |
|---|---|
| 读取／保存插件配置 | `GET / PUT /api/plugins/{pluginId}/nodes/{typeId}/configuration` |
| 读取／保存搜索服务配置 | `GET / PUT /api/web-search/providers/{id}/settings` |
| 检查当前搜索草稿 | `POST /api/web-search/providers/{id}/check` |
| 当前草稿试搜 | `POST /api/web-search/providers/{id}/search` |

配置读取返回 `fields`、普通 `values`、`required` 以及 `secrets` 状态（key、label、configured、error、required）；不返回密钥明文或存储引用。来源 Cookie 沿既有 `cookie` 专用状态／操作保留，不在通用 secrets 中重复。搜索还返回 engines、engineLabels、用量、能力声明和 configured；**configured 与启用是两件事**，无 Key 服务也可以 configured=true。

配置声明关联唯一手动来源时返回 `connectionCheckSupported`，不再要求必须声明 Cookie 才显示检查入口。`POST /api/plugins/{pluginId}/nodes/{typeId}/configuration/check` 可接收与配置保存相同的 `values`、`cookieUpdate`、`secretUpdates` 草稿；省略请求体时检查已保存配置。草稿检查只借用凭据，不保存配置或密钥；结束时释放临时凭据。字段所有权、必需凭据及地址变更保护与保存接口一致，不能把旧凭据随新地址转发。前端检查当前输入，编辑后清除旧检查结果；保存失败保留当前输入供重试，成功或关闭弹窗后清理临时输入。来源检查与搜索提供方检查是不同职责，不强制同一响应形式。

插件配置保存示例：

```json
{"values":{"endpoint":"http://searxng:8080","language":"zh-CN"},
 "secretUpdates":{"token":{"action":"REPLACE","value":"本次新输入"}}}
```

动作 `KEEP` 或省略 = 保留；`REPLACE` = 新密钥；`CLEAR` = 保存后清除。普通 values 不接受敏感字段、未知字段或凭据引用。来源 Cookie 既可用既有 `cookieUpdate`，也可用 `secretUpdates.cookie`，不能重复指定。清除配置不是删除历史或密钥审计记录。

搜索 `/check` body 为 `{values, secretUpdates, confirmUsage}`，成功返回 `status=CONNECTED`、可空 account、verificationToken。保存 body 加上 `engine`、`monthlyRequestLimit`、`verificationToken`。普通配置变化或替换凭据须先检查，回执绑定同一配置／凭据并在 10 分钟后过期；单改上限／引擎或清除凭据不强制联网。必填未完成的服务不能检查／启用；清除必填凭据后保存为待配置是允许的。

`/search` body 加上 `query`、`engine`、`confirmUsage=true`；试搜不保存配置、不写作品，成功不替代连接检查。请求中的临时凭据仅用于本次调用。用量读取失败不假装有余额，系统本机计数也不是供应商余额。

### 3.3 运行时配置与凭据

搜索及手动来源调用接收 `PluginCallConfiguration`：`values()` 为普通参数，`secret(key)` 为本次借用字节；调用结束宿主关闭并擦除，不得缓存、记录、另线程持有或序列化。`toString()` 脱敏。不要关闭宿主管理的配置或擦除后继续使用。

自动来源直接通过 `BookMetadataPlugin.lookupConfigured(Input, PluginCallConfiguration)` 消费冻结配置，补充插件通过其类型化 Input 接收配置和能力。敏感参数按次借用并释放，不能把引用当普通字符串发出去。手动来源 `getConfigurationNodeTypeId()` 指向同插件的配置身份，与自动整理共用全局配置。路径中的 `nodes`、持久配置键中的 `node` 是配置身份命名，不会实例化节点或启用旧执行器。

### 3.4 配置界面复用

资料编辑的外部标识来源从`GET /api/scrape/sources?mediaType=BOOK`读取`source`／`label`，对应插件的`ScraperSearchProvider.getSource()`／`getLabel()`；每次打开刷新，不内置晋江／豆瓣可选枚举。新增可手动查询的来源按本规范注册后即可出现在编辑下拉中，不需修改编辑页。历史已保存但当前未注册的标识保留，ISBN／ASIN是通用标识而非插件；接口失败可重试，不因失败丢弃旧标识。只提供自动来源能力而未提供手动来源接口的插件，不因此成为手动来源候选。

“查找资料”同样在每次打开时重新读取目录；原选来源仍存在则保留，否则回到当前有效来源。关闭后迟到响应不得写回新会话，重开不得继承上次查询的忙碌状态。来源若只能返回联想或部分版本，必须明确限制，不把可用的部分结果冒称完整搜索；来源验证、限流与真实无结果应区分。

整理设置、单次整理的扩展配置及插件管理共用 `PluginConfigurationDialog`，以 `pluginId` 和可选 `nodeType` 定位原配置，不复制保存接口或配置副本。普通插件按既有字段声明自动生成表单，新增插件无需修改整理页面。保存配置不等于启用能力；关闭后只刷新能力就绪状态，保留整理页未保存的选择、排序和失败策略。

单次整理参数窗口中的“全局设置”也复用此入口；参数控件接收通用 `configurationTarget`，不根据来源优先级猜测跳转、不把旧格式转换插件当封面配置归属。关闭全局编辑器后重读继承值及能力状态，本次显式覆盖、目录及文件选择保持不变；不自动启动整理。

复杂配置编辑器在前端 `pluginConfigurationEditors.ts` 按宿主支持的编辑能力统一注册（当前`cover-style`），插件通过声明选择，不在业务页面判断插件 ID。普通插件仍走声明式字段；不加载第三方任意脚本，不表示安装JAR即可注入任意自定义界面。配置归属、字段校验、敏感信息及执行冻结约定不变。

元数据配置弹窗的“试搜”复用此入口：配置视图返回唯一归属Provider的`searchFields`；`POST /api/plugins/{plugin}/nodes/{type}/configuration/search`接收`query`和可选`configuration`草稿。宿主统一验证声明的查询条件、归属、必填项和长度，再经原运行门控临时借用配置／凭据，调用`SourceSearchService`与`searchConfigured`。不调用检查访问来增加额外请求，不保存草稿或采用结果；省略configuration时借用当前保存值。前端配置或条件变化后旧结果清除，迟到响应不能冒充新草稿；查询中阻止保存／关闭。无可编辑参数的匿名来源不显示空保存栏。

## 4. 图书来源

`BookMetadataPlugin` 声明 `sourceId()` 和 `Declaration`（配置身份、名称、封面能力及 schema）。`lookupConfigured` 接收书名、作者、ISBN／外部标识、缓存、取消检查及按次配置租约，返回 `FOUND / NOT_FOUND / NEEDS_SELECTION / ERROR`、字段、封面 URL 和可选候选请求。查询成功不等于找到资料；插件只返回结果，人工裁决、下载校验、字段采用与持久化由固定阶段处理。没有端口或节点上下文。

起点实现见`plugins/qidian-scraper/`，同时提供上述自动来源及`ScraperSearchProvider`，配置身份为`QidianMetadataSource`。采用官方手机站公开作品搜索和详情，Cookie可选；结构化结果进入宿主缓存，不缓存凭据或小说正文。同名及作者冲突沿共用匹配器交给裁决，未知页面或挑战按来源错误处理，不推断为零结果。返回作品级书名、作者、简介、分类、完结状态、封面和外部标识，不把平台更新时间、平台字数当出版日期或本地正文统计。

BOOK☆WALKER实现见`plugins/bookwalker-scraper/`，`sourceId=bookwalker`、配置身份`BookwalkerMetadataSource`，自动来源和手动查询共享宿主结构化缓存。搜索解析公开书目列表，详情解析Inertia的公开`productData`，不以OG摘要替代完整简介。简繁转换仅用于匹配，保存来源原文；未知结构／202挑战作为来源错误，明确无结果页才返回空。首屏还有下一页时不声称已检索全部版本。

- 作者、译者、插画、分类、标签各用对应字段；纸书与电子ISBN分别保留，上架日期只记为销售日期，不填出版日期。作者介绍仅归于明确匹配的作者。
- 未提供ISBN／明确版本标识时仅补作品级字段及来源说明，不绑定来源版本ID，不补版本的ISBN、出版社、译者或页数。ISBN在候选详情核对，或人工选择版本后，才能补上述版本字段；单卷不冒充全集，有声版不冒充图书。
- 匿名查询仅缓存结构化搜索及详情，不缓存原HTML、Cookie或正文；两家插件的Cookie查询均绕过公共缓存。BOOK☆WALKER网络请求使用JDK客户端，有限响应体／超时和安全错误转换；客户端遵循JVM默认代理。宿主封面下载仍独立执行既有地址、DNS、重定向、大小及证书校验，返回封面URL不代表已下载。
- 2026-10-29预览已加载两家插件。元数据缓存原策略已开启但未配置Redis，本轮恢复本机16379连接，启动器保留`metadataRedisHost`／`metadataRedisPort`；不修改业务设置。实站查询、接口、跨类加载器缓存及UI已验；起点封面180×240可由宿主下载，BOOK☆WALKER280×413源图经本机代理可读，宿主直连握手失败，封面保存未通过。证据见`data/local-preview/evidence/bookwalker-plugin-20261029/`。

需要手动查询则另一个 `@Extension` 实现 `ScraperSearchProvider`：

```java
public String getSource() { return "example-books"; }
public String getConfigurationNodeTypeId() { return "ExampleBookSource"; }
public List<ScraperSearchResult> searchConfigured(
        ScraperSearchRequest request, PluginCallConfiguration configuration) {
    // 用 configuration.values()/secret("token") 请求来源，返回结构化候选。
    return client.search(request, configuration);
}
public void checkConfiguredConnectivity(PluginCallConfiguration configuration) {
    client.check(configuration); // 显式检查；不抓整本详情
}
```

同时实现接口原有必需方法：`getSupportedMediaTypes()`、`getSearchFields()`、`search(request)`；不需无配置搜索的实现可明确拒绝该入口。旧 Cookie 插件可继续实现旧的 `search(request, byte[])` / `checkConnectivity(byte[])`，新方法默认适配；新来源不应为了通用 token 声称 `requiresCookie=true`。

### 4.1 中文网文公共书目来源

`qimao-scraper`、`fanqie-scraper`、`seventeen-k-scraper`、`zongheng-scraper`、`changpei-scraper`、`qqreading-scraper`各自拥有配置身份、来源ID和自动／手动扩展。它们匿名读取公开书目，不声明Cookie或访问正文能力。作品级字段包括书名、作者、简介、来源明确的分类／标签、连载状态和封面；各家字段丰度不同，不生成不存在的标签、ISBN、出版社、出版日期或本地字数。

| 来源ID | 搜索／详情依据 | 解析要点 |
|---|---|---|
| `qimao` | 官网公开搜索接口＋`/shuku/{id}/` | 同名不同作者分别核对；完结与连载使用不同状态标签 |
| `fanqie` | 官方公开移动书目接口＋`/page/{id}` | 只读初始状态中的JSON，主分类和其他标签分开；封面采用详情页未签名的公开图 |
| `seventeen-k` | 搜索站公开页面＋`/book/{id}.html` | 排除作者检索条目；作者、简介、标签分别限定到作品区域 |
| `zongheng` | 官网搜索接口＋`/detail/{id}` | Nuxt公开数据文字解码，不执行脚本；简介保留换行 |
| `changpei` | `/webapi/search/novels`＋`/webapi/novel/novelInfo` | 详情取完整`novel_info`，不以搜索短摘要代替；类型与标签分开 |
| `qqreading` | 官网`/api/booksearch/query`＋`/book-detail/{id}` | 查询参数为`keyWord`；详情用原生Book JSON-LD，并核对作品标识和URL |

六家复用根目录的**非插件库**`book-source-support`：有界HTTP读取、结构化缓存、身份匹配和手动候选映射共用；站点字段适配留在各插件。构建顺序为`pipeline-core`→`book-source-support`→`plugins`；共享库通过Shade打入各来源JAR，不作为独立插件分发，不增加宿主品牌分支。Nuxt解码器只支持受控的字面量／绑定替换，拒绝语句和可执行表达式，不引入JavaScript运行环境。

- 自动整理和手动查找共享宿主缓存，搜索和详情分别缓存。通常契约`public-v1`；七猫状态、17K分类解析修复使用`public-v2`。解析契约变化可在对应客户端覆写`cacheContract()`，避免旧结果继续生效，不需要清空其他来源。
- 有后续页而缺作者时，不把首屏唯一标题直接当确定身份；明确书名＋作者匹配后核对详情，再补作品资料。来源接口附带的无关推荐不会触发自动裁决或自动采用。手动候选保留来源链接，部分结果明确提示。
- 2026-10-29已完成六家真实查询、自动与手动缓存、PF4J宿主加载、页面入口和正式封面下载验证。封面样例分别为360×480、200×260、189×272、600×800、300×400、214×285；属于元数据站点原图，不声称均为高清。没有应用到用户现有作品，也未新建业务整理任务。
- 刺猬猫首页和部分详情可读，但其首页声明的搜索路径在本机实测404，暂未接入。证据与剩余边界见活动变更和`data/local-preview/evidence/mainstream-sources-20261029/`。

### 4.2 出版物补充来源

`openlibrary-scraper`同时提供自动`BookMetadataPlugin`和手动`ScraperSearchProvider`，来源`openlibrary`、配置`OpenLibraryMetadataSource`。公开Search API支持书名／ISBN／作者（作者可单查），每次最多10条，每个作品当前只有一个相关版本；有更多结果时明确提示，不声称检索全部版本。中文优先查询提示不保证中文命中，可与豆瓣及4.3新增的中文出版物来源互补。

- 搜索、具体版本、作品和作者只读取公开JSON；1.1秒请求间隔，有界响应与超时。自动／手动共享宿主结构化缓存，契约`publication-v1`，不存HTML、凭据或小说正文；缓存命中无需再向来源请求。
- 以具体版本的作者为准，作品页聚合作者可能混有译者／插画者，不能整组采用；无版本作者时仅允许明确唯一的作品作者回退。保留作者别名作身份匹配，简介只归给对应作者。实查另发现两部外文版的edition.authors本身混列译者且无角色说明；当前候选保留来源原署名供核对，不能据此声称署名已全量校正，不按已知人名硬编码改角色。
- 自动未核验版本时只补作品级信息；ISBN校验匹配或明确版本ID后才补出版社、ISBN、出版时间、译者、页数与版本外部标识。手动候选展示选中版本的出版事实。出版日期保留原文，合法ISO精度及英文月名日期可归一，不从作品首次发表时间猜测版本日期。
- 封面仅取该版本显式cover ID的官方大图URL，不把作品其他版本的封面硬配过来；URL可返回不表示宿主下载已通过。本机两张Open Library封面正式直连下载超时，未放宽下载边界；资料查询、缓存和日期字段已实网通过。不是完整采用入库验收。
- 豆瓣手动查询支持书名／ISBN＋可选作者，ISBN须核对详情；作者与译者介绍混段时保留`creatorIntroduction`原文，避免归到单个作者。解析缓存契约升为`douban-detail-3`；认证查询继续绕过公共缓存。BOOK☆WALKER增加可选作者字段，原版本规则不变。

### 4.3 中文出版物独立来源（2026-10-29）

新增nlc-scraper／NlcMetadataSource、weread-scraper／WereadMetadataSource、commercialpress-scraper／CommercialPressMetadataSource，来源ID分别nlc、weread、commercialpress。每个JAR独立提供自动BookMetadataPlugin和手动ScraperSearchProvider；共享非插件库book-source-support中的PublicationClient、PublicationMetadataSource、PublicationSearchProvider。品牌请求／解析留在各适配器，不向整理主流程增加品牌分支。

- 国图用meta.nlc.cn公开联合目录POST查询和条目详情，书名、ISBN、作者对应TIT／ISB／AUT；MARC200／701／702／010／210／215／330／606分别读取书名、署名角色、ISBN、出版社和出版日期、页数、简介及主题，690分类号单独保留。详情UID须与候选一致，不从混合作者介绍猜简介归属；无官方封面不猜封面。
- 微信读书只保留公开搜索ispub=1的出版文本条目，以readerLink取得详情infoId；只解析对应route的window.__INITIAL_STATE__字面JSON中的reader.bookInfo，不执行页面脚本、不读取正文或登录内容。公开搜索不支持ISBN直搜，使用书名／作者检索后核对详情ISBN；没有页数不以平台字数代填。明确“著／译”和独立translator字段分角色，国别前缀、中文列举分隔及间隔点只做有依据的格式清理。
- 商务印书馆使用官方书目search.dhtml的书名／人物查询和book详情；内容简介来自nrjj_jianjie，ISBN、出版日期、页数来自版本栏，印刷时间另存。署名脚本仅解析声明字面量，不执行脚本；该来源限出版社自家目录，不当作通用电商书目源。
- 自动查到唯一作品但未核实版本时，仅补作品级资料。核对ISBN或明确版本ID后才给ISBN、出版社、译者、出版时间、页数及版本外部标识；候选展示来源版本事实，不跨来源抹平差异。日期按实际年／月／日精度归一，保留原文；普通无结果与异常响应分开。
- 自动和手动复用宿主MetadataLookupCache的结构化Page／Book缓存。国图及商务契约publication-v1，微信读书publication-v2（显式署名角色解析修正）；不缓存原HTML、凭据、正文，不改变既有Redis24h配置。封面仅取对应详情明确URL，经过宿主正式图片下载校验；真实微信读书图250×360、商务图268×268可解码。
- **国图TLS授权边界**：本次用户明确批准后，NlcCertificateTrust从JVM默认信任副本加CFCA EV ROOT构造私有SSLContext；fetchNlc仅允许https://meta.nlc.cn（默认或443端口、无重定向），仍执行主机名、链签名及有效期校验。内置根SHA256为5cc3d78e4e1d5e45547a04e6873e64f90cf9536d1ccc2ef800f355c4c5fd70fd，核对Mozilla NSS官方certdata.txt及国图服务端链；不使用CFCA旧Certs.zip里的另一枚历史根，不调用SSLContext.setDefault或修改系统信任库。测试覆盖固定主机、根指纹和全局默认工厂不变。
- 元数据配置的试搜结果为独立嵌套弹窗，封面左、资料右，简介限高后可展开；不在配置内部堆长折叠内容。保留配置草稿，结果重开不查询，访问失败／空结果各自显示；不触发保存或采用。

实网、解析、缓存、TLS、PF4J加载、封面及交互证据见data/local-preview/evidence/publication-sources-expansion-20261029/。国图同ISBN页数408与豆瓣424有来源差异；微信读书字段不齐、商务覆盖有限是当前资料边界。未据只读查询宣称已完成采用／入库终验。

## 5. 网页搜索提供方

```java
@Extension
public final class ExampleSearch implements WebSearchProvider {
    public String id() { return "example-search"; }
    public List<String> engines() { return List.of("web"); }
    public Map<String,String> engineLabels() { return Map.of("web", "网页搜索"); }
    public PluginConfigurationSpec configuration() { /* 按第 3 节声明 */ }
    public boolean supportsConnectionCheck() { return true; }
    public boolean connectionCheckConsumesSearch() { return false; }
    public AccountInfo checkConfiguredConnection(PluginCallConfiguration c) {
        client.check(c); return null; // 无账户用量接口不影响检查成功
    }
    public List<Result> searchConfigured(Query q, PluginCallConfiguration c) {
        return client.search(q.text(), q.engine(), q.count(), c);
    }
}
```

示例 `client` 是插件自己的适配器，不能引用宿主实现类。注册及 schema 不联网。需要编辑配置／新凭据的插件必须实现检查，不能声明不支持又期待绕过“检查后保存”。无独立健康／账户接口时，可显式声明检查消耗一次真实搜索，由宿主确认和计数；不能把 HTTP 200 但正文错误当连接正常。

- 引擎 ID 稳定，标签由插件声明；一个引擎不显示无意义下拉。`defaultMonthlyRequestLimit()` 是可空本机建议上限，不是免费额度探测，已保存值不被升级覆盖。
- Query 限 1～500 字符且无控制字符，count 为 1～10。Result 返回 title、HTTP(S) url、description、snippets；description/snippets 可空。不要传供应商整份 JSON、正文或任意 Object；供应商字段别名由插件适配。
- 宿主共用规范化器处理 HTML 高亮、实体、脚本／样式剔除和空白；最多请求条数、标题 500 字符、每条片段总量 64Ki 字符、32 个额外摘要，链接 4096 字符。空列表是正常无结果；畸形结构／超限／全部无效链接是无效响应，不冒充无结果继续花下一家额度。
- 失败抛 `WebSearchException` 稳定 Code：AUTH、QUOTA、RATE_LIMIT、NETWORK、TIMEOUT、SERVICE、INVALID_REQUEST、INVALID_RESPONSE。不把原响应、带密钥 URL、查询内容拼入异常／日志。HTTP 传输可复用 core `WebSearchHttp`，自行实现也必须等价限制连接／响应时间、体积和错误信息；不自动重试收费调用。
- 账户只返回 AccountInfo 白名单字段，未知为 null；不返回 email、Key 或原始账户 JSON。不要求提供官方没有的用量能力。
- 旧的单 apiKey 插件可继续实现 `search(Query,byte[])` / `checkConnection(byte[])`；新配置方法默认适配，不需要品牌分支。

## 6. 补充插件依赖系统能力，而不是直接依赖另一个插件

`BookSupplementPlugin` 继承 `BookExtension`，声明稳定 ID、名称、用途和 requirements。`supplement(Input)` 直接接收正文、宿主汇集的 `OrganizerMetadataView`（当前有效资料和锁）、冻结参数、所声明的 AI／搜索能力及取消检查。返回明确状态及可选 `EnrichmentResult`。条件、正文抽样及是否补充由插件决定；宿主先校验整个结果再保存检查点，仅补缺失未锁定字段。恢复读取已持久化的业务结果，不执行节点重放。

| 依赖声明 | 注入接口 | 配置 |
|---|---|---|
| `Requirement.AI` | `Input.ai()` / `Input.memo()` | schema 声明 `ConfigFieldDef.aiModel`，完整目录选择／引用保护由宿主提供 |
| `Requirement.WEB_SEARCH` | `Input.search()` | 复用系统已启用搜索服务、顺序／全部模式和本机额度，不复制 Key／策略 |
| 空集合 | 无 | 纯规则插件，不要求 AI 或搜索配置 |

宿主只传入已声明的能力，并按 PF4J 真实插件归属绑定 consumer，不能自报另一个插件身份。未启用插件不冻结、不调用；已启用但依赖未就绪拒绝启动，不能假装成功。

### 6.1 AI

通过 `Input.ai()` 获取能力，`open(ModelRef, Context)` 创建会话，再 `session.complete(Request,Cancellation)`；详细容量、结束原因和 JSON 边界见 [AI-CAPABILITY](AI-CAPABILITY.md)。只传模型引用，不传 Base URL／Key。`Input.memo()` 提供规范化元数据的 once 缓存，不持久化正文／原回答；执行身份使用宿主冻结的 `Input.execution()`，不能另造 purpose 绕过恢复保护。AI 输出须证据和身份校验，不直接写作品。

### 6.2 系统搜索

```java
// 在 supplement(Input input) 中，身份由宿主提供；purpose 在同一用途内保持稳定。
var execution = input.execution();
var result = input.search().search(query,
    new WebSearchCapability.Context(execution.runId(), execution.taskId(), "metadata-evidence-v1"),
    input.cancelled());
// result.results(): 标题／链接／描述／摘要／提供方；attempts(): 各家安全状态。
// 验证并按需调用注入的 AI，最后只输出元数据补丁。
```

- `providers()` 给出已安装服务 ID／可用状态，不提供凭据；业务调用不允许插件指定绕过系统策略的供应商名单。
- 新 Run 按选定业务插件和真实归属冻结搜索模式、顺序、普通配置、凭据引用及插件版本；没有启用搜索服务时依赖预检失败。仅使用搜索的插件不要求抽取模型。
- 调用身份必须是该运行的真实 task；purpose 区分同插件不同用途，1～80 个安全字符。同任务／同输入／同 purpose 的完成结果耐久复用，指纹包含查询与冻结计划；同 purpose 换查询或上次在途／失败／状态不确定，报 UNCERTAIN 而非重复消耗。更换 purpose 不是重试按钮，不可用随机 ID 绕过保护。
- V57 保存规范化网页及各家状态，不保存原查询或明文凭据。结果有大小上限。数据库迁移是增量，不清原历史。
- 搜索中及家间检查取消和 Run 状态；已发出的网络请求受传输超时／中断约束，不承诺远端立即取消。取消不触发下一家；不确定调用不自动重发。完成结果恢复先复用，不要求旧供应商仍在线；未完成请求先核对版本。
- `WebSearchCapabilityException` 为 CONFIGURATION、CANCELLED、UNCERTAIN、INVALID_RESPONSE。来源的有限重试策略不能把收费搜索的不确定结果自动重发；需要用户明确重新发起处理。
- 当前是进程内任务能力接口，不是匿名公网搜索／推理代理。手动预览使用系统管理接口，不伪造 taskId。Agent／Skill／任意工具执行和权限沙箱不在本契约内。受信任插件仍可执行 Java 代码，接口约定不是恶意插件隔离沙箱。

系统内置互联网抽取仍受用户明确选择及费用授权控制；仅在允许联网且未匹配来源时查找、抽取／核对和人工确认，继续原任务时复用已完成结果。它不通过编排图或新增通用工具执行器工作；搜索插件负责检索适配，补充插件直接消费授权能力。

### 6.3 图片补充插件

- `BookExtension` 是补充能力的共同声明，`BookSupplementPlugin` 返回文字补丁，`BookImagePlugin` 返回本地生成图片。共用动态目录／开关／配置，固定阶段决定次序：图片在最终资料保存和来源图校验后执行，同类插件按选定顺序补缺。旧 Organizer* 节点扩展接口已删除。
- 插件实现 `render(Request)` 和可选 `effectiveParameters(seed,values)`，返回 PNG 与实际宽高，不读数据库或发布图片。宿主直接校验已有封面、读取受管背景、登记工作文件和候选，再通过统一发布服务落盘。不存在节点 Execution 桥；当前本地图片契约不声明 AI／搜索或敏感参数。
- PNG最多12MiB／2400万像素，宿主验证格式、尺寸与可解码性。图片字节防御复制，日志不含正文／图片／原参数。`coverBackgroundId`为可选受管背景标识：宿主校验／锁定／读取，插件仅接收规范化图片，不接受路径或URL。
- 默认使用公共插件配置API与声明式表单。采用现有文字封面参数词汇的插件可声明`configurationEditor=cover-style`，通过动态`/api/plugins/{pluginId}/configuration`及`/cover-preview`复用宿主样式／背景／预览编辑器（该入口要求唯一图片生成器），不得注入脚本。普通配置存`plugin.node.<type>`，EPUB覆盖存`plugin.node.<type>.epub-cover`，保存不启用；其他样式词汇走普通声明式配置，不强塞进旧枚举。
- 文字封面模块 `plugins/text-cover`，ID `text-cover`，扩展 `extension.text-cover.generate`。绘图仅在独立 JAR 内，宿主通过配方身份和类型化输入调用，不链接具体绘图实现。已有配置键的名称不代表保留节点执行语义。
- `GeneratedImageRecipe`记录真实插件ID／版本／节点及实际参数；随机样式稳定解析后记录。附件V60新增`generated_cover_recipe`，不重写原图／旧样式列。文字刷新用原配方和背景，不按当前优先顺序换插件；旧已知文字封面缺配方时，可按原已存样式在新更新计划中绑定迁移插件，缺样式不猜。版本不符／插件缺失拒绝生成，现图仍可使用。
- 新整理冻结 `BookRunConfiguration.Plan` 中的插件身份及参数；刷新和转换使用 `BookOperationPlan`。恢复校验版本，不回退图编译或旧内置生成器。历史缺少有效生成身份时要求重新发起，不静默绑定当前插件。整理开关控制新整理和默认转换补图；已有图刷新及明确人工操作保留既定语义。没有生成器时转换只嵌入已有封面。
- 已卸载且原已选用的补充插件，继承提交提示恢复或自定义本次选择；默认转换据上次图片目录识别缺失，不悄悄换一家。主动保存当前整理选择后停用已移除项，配置和图片不删。实际插件停用／卸载不能刷新旧图，不影响现图读取。

## 7. 接入验收与边界

最低验收：独立 JAR 只依赖 core 能被发现；新增 ID 不修改 backend／frontend；页面能根据 schema 配置；无 Key、可选／多个 secret 均可用；手动／自动来源共用配置；修改地址不泄漏旧凭据；第三方引擎标签可显示；关闭零调用；额度／无结果／错误语义正确；补充顺序及人工锁有效；完成恢复不重复花费；卸载／重载／版本变化不冒充完成。

回归入口：

- `PluginCapabilityContractTest`：运行时编译独立 JAR、PF4J 发现、配置声明、AI／搜索归属注入及重载；测试 JAR 不进入发行目录。
- `PluginConfigurationIntegrationTest`：独立 PG／Flyway／托管密钥／受控 HTTP，任意服务 ID、无 Key、多凭据、地址保护、来源同源配置、搜索冻结／持久复用／取消／不确定保护。
- `WebSearchSettingsServiceTest`、`SourceSearchServiceTest`、`NodeDefaultSettingsServiceTest`：已有凭据、认证、配置和错误边界。
- `BookContentLifecycleIntegrationTest`：真实普通整理、扩展顺序、补缺入库、分类标签及互联网裁决恢复；受控服务不证明外部模型质量。
- 前端 `web-search-settings.spec.ts` 等：配置草稿、检查后保存、取消清除、可选字段及窄屏交互（模拟 API，只证明前端契约）。

该通用接口批次未额外发行起点或SearXNG插件；起点已在2026-10-29以独立插件补齐，接入说明见第4节。开发上述插件应只增加插件模块／发行清单，不需要改宿主业务链路；实际网站认证、反爬、HTML 解析、搜索质量仍由新适配器实现并单独验收。OAuth 跳转、任意自定义页面、分布式进程插件、Agent 多步骤持久状态等不在当前 schema／任务能力范围，需另定契约，不能宣称已经覆盖。

### 整理中的互联网失败记录

固定流程把已知的模型错误保存为受限错误类别（如 `BILLING`、`OUTPUT_LIMIT`），在公开处理时间线中解释原因。失败的持久调用记录恢复时保留该类别，仍不自动重发搜索或模型请求。不会把服务错误正文、提示词或推理内容写入该公开记录；未知异常只展示通用失败。V82为失败记录增加独立、受约束的错误类别列，保留原有“只有完成才有结果”的约束；公开时间线沿用结构化 JSON。



## 存储提供方扩展（2026-10-27）

### 接入契约

实现`com.unifiedmedia.cms.storage.spi.StorageProviderPlugin`并标记`@Extension`。独立JAR依赖当前SDK（provided），声明方式和清单／部署入口与上文一致，不把backend或另一份SDK打进插件。宿主加载后自动将提供方放入插件目录、系统字典及存储设置，不需要添加核心`StorageProviderType`值。

- `definition()`返回不可变`StorageProviderDefinition`：稳定的大写类型码（2～50字符，字母／数字／下划线）、名称、图标、`PluginConfigurationSpec`、身份字段及能力集合。类型与其他插件／内置类型冲突会拒绝整次更新。
- 存储配置支持text、textarea、url、number、toggle、select、multi_select及secret。令牌、密码等必须用`ConfigFieldDef.secret()`，不得设置默认值；配置请求仍走现有普通字段与`credentialUpdates`协议。插件只拿到普通值和“已配置敏感字段名”进行纯校验，不拿到明文或引用。
- 外部提供方必须声明至少一个必填的普通身份字段，例如服务地址或已核实的账号ID；它们共同标识远端命名空间，不应使用显示名称或临时下载地址。连接已有引用后不能静默修改这些字段。不要把可轮换令牌作为身份字段。跨连接地址保护使用该声明；驱动须确保声明能区分实际服务、账号及空间。
- `createAdapter(StoragePluginServices)`返回`supports()`与类型码一致的`StorageAdapter`。工厂应轻量、无账号探测，不创建宿主长期缓存；插件可管理自身客户端，按PF4J生命周期释放。不得缓存借到的密钥或返回过期配置。
- 宿主提供`PipelineSecretResolver`、`TemporaryFileService`及`FileContentCache`窄端口。密钥使用try-with-resources借用，字节副本用后清零；远端下载使用受管暂存，失败归还，不能自行选临时根目录或删除本地原件。缓存须先确认访问权限和有效版本，不能仅凭URL跳过校验。
- 驱动暴露稳定的逻辑文件地址，HTTP、分页和云盘ID映射留在驱动内；不把签名下载链接作为资源地址。地址不得含URL、控制字符、反斜线或`.`／`..`跳转段，目录子项可通过统一join规则定位。已有LOCAL绝对路径、WebDAV入口相对路径及S3完整key约定不变。ID型网盘的文件名与逻辑地址分开；115首版采用云盘ID链，改名／移动需重新核对，不按重名文件猜测定位。
- `listFiles`条目必须属于当前连接与提供方，有单段文件名和合法远端地址，不能附带本地路径。宿主复制标准字段，不接收插件子类的额外属性，也不把列表声明的contentHash当成已验证输入指纹。
- 必须支持LIST、READ，其余能力显式声明。未声明的WRITE、DELETE、RENAME、COPY、容量、目录事件、创建容器及安全原件操作不会因方法存在而自动开放；只读／维护状态由宿主检查。声明SOURCE_MUTATION后还须实现可靠版本核对，普通覆盖上传不能替代原件操作。
- 远端请求必须有超时、分页与取消／失败收尾，不在声明或配置校验中联网。错误抛`StorageProviderException`固定代码：AUTH_REQUIRED、NOT_FOUND、RATE_LIMITED、CONFLICT、INVALID_RESPONSE、UNAVAILABLE；不要携带请求头、令牌、签名链接或外站响应正文。未结构化异常由宿主投影为通用不可用错误，连接测试消息也由宿主规范化。

### 最小声明示意

```java
@Extension
public final class ExampleDrive implements StorageProviderPlugin {
    public StorageProviderDefinition definition() {
        return new StorageProviderDefinition("EXAMPLE_DRIVE", "示例存储", "mdi-cloud-outline",
            new PluginConfigurationSpec(List.of(
                ConfigFieldDef.url("endpoint", "服务地址", ""),
                ConfigFieldDef.secret("token", "访问令牌")
            ), Set.of("endpoint", "token")),
            Set.of("endpoint"), Set.of(Capability.LIST, Capability.READ));
    }
    public StorageAdapter createAdapter(StoragePluginServices services) {
        return new ExampleAdapter(services); // 在插件内实现具体协议
    }
}
```

示意未实现网络读写。可运行的隔离验证见`StoragePluginFixture`及测试资源`storage-plugin/FixtureStorageDriver.java`：独立编译为PF4J JAR，经真实Spring／PG及浏览器创建连接、保存并保留托管令牌、浏览文件和普通整理入库。该夹具不会被部署为生产插件，不代表真实115或OpenList联调。

### 加载、移除与升级

存储声明和提供方目录随现有插件加载／重载验证；整套候选不合法时保留当前目录。重载需独占同一运行门闸，驱动调用期间不能卸载其代码；旧调用对象在目录切换后不能继续操作新实现。宿主不长期缓存退役驱动实例。

插件缺失时，存储设置保留连接并显示不可用，隐藏配置内容且不允许编辑／连接测试，不自动删除或迁移引用。恢复同一兼容驱动后可继续读取；改变类型、身份、资源地址或配置含义不属于普通兼容升级，须另做迁移方案。已加载同类型重载不能减少敏感字段、将其改为普通字段或改变身份字段；预加载会拒绝这类变化。重启／重新安装后读取旧配置时，也不把secretRef或不符合普通字段类型的旧值作为公开配置返回。具体网盘OAuth授权、刷新令牌轮换、上传返回ID及限流策略属于具体驱动接入工作，本批不伪造这些能力。


### 短期登录流程与115首版（2026-10-28）

提供方可选声明 `StorageLoginDefinition(methods, managedFields, scanHint)`，并实现 `beginLogin`。未声明登录流程的既有插件继续使用原表单；旧六参数 `StorageProviderDefinition` 构造器保留。具体115协议只在 `plugins/storage-115`，宿主和通用登录弹框不维护品牌分支。

- `StorageLoginFlow.Snapshot`仅含状态、公开账号标识及二维码可用状态；`credentials()`只供宿主私下消费，普通／敏感字段必须与声明一致。敏感数组用后清零，禁止把Cookie、下载签名或原始外站错误写入快照、日志、数据库普通列或公开响应。
- 宿主 `/api/storage-login` 创建短期流程，轮询、图片和取消使用随机票据；最多16个在途流程，每类型每分钟6次开始，轮询至少间隔2秒。票据绑定提供方、当前连接及插件实例，3分钟过期；插件更新后旧票据不能保存。取消、到期和退出释放内存，响应和图片均 `no-store`。
- 存储创建／更新可携带 `loginTicket`，宿主将已授权结果交给原事务保存。成功后票据只消费一次；保存失败可在有效期内重试，不能跨连接或跨提供方使用。Cookie仍进入原托管密钥表，无新增登录／存储业务表。
- `StorageAdapter.refreshDirectory`是可选缓存失效端口。文件管理“刷新”显式调用它；普通读取可使用有效缓存，未知／失败响应不能作为空目录缓存。

115使用“存储节点 → 创建 → 115云盘 → 扫码登录／填写Cookie → 创建”，然后在文件管理选择连接并整理选中的小说。扫码使用115小程序会话，可能替换同类型的已有登录。提供方声明LIST／READ／WRITE／DELETE／RENAME／SOURCE_MUTATION／CAPACITY，支持流式上传、文件改名及移至115回收站；只读由用户选择并由宿主拦截写入。未声明目录事件或COPY。容量从`https://webapi.115.com/files/index_info`的`data.space_info.all_total／all_use／all_remain.size`读取，按账号／会话缓存60秒；写入和显式目录刷新使其失效，缺失或非法配额不缓存为0。普通整理遵守用户路由配置。

目录缓存120秒、相同在途读取合并；下载校验票据仅内存短存30秒。文件副本复用系统 `FileContentCache`，按提供方／账号／文件ID／SHA1／大小识别，复用前重新核对远端身份和当前授权；账号不同不能复用。目录刷新使同账号元数据缓存失效，不绕过限流。每账号元数据请求串行且至少间隔2秒；限流默认冷却60秒并逐级延长，尊重服务端更长的 `Retry-After`，不在驱动内自动重试或循环登录。文件读取验证大小和SHA1，JSON及下载均有限制、时限和取消收尾；签名地址只允许已知115域名；账号Cookie仅保留在115.com域名范围，115cdn.com／115cdn.net仅携带短期下载凭证。

存储故障继续使用原 `StorageProviderException.Code`；`UNAVAILABLE`可另带 `ConnectionFailure`，仅区分DNS失败、无法建连及建连超时。普通读取超时、连接中断或未知传输错误仍为`NONE`，不凭错误文案提升为全局故障。宿主工具遇到明确建连失败时保留未确认项并暂停；新驱动须与含此接口的宿主配套安装，旧插件的原构造器默认`NONE`。115加密秒传响应的`statuscode`与普通上传`status`分别判断，0／701不是错误；只映射有协议依据的认证／限流码，其余未知响应保留单条待核对。

普通文件管理删除先在本地展示确认框，确认后通过`POST /api/files/operations/submit`一次提交；后端组合既有预检计划及执行，逐项返回结果。不会在打开／取消弹框时查询文件。原`preview`／`execute`接口保留重命名与兼容调用，其一次性令牌、版本和引用保护不变。

源文件预检复用已缓存目录，不在正常检查前清空账号缓存；每次仍从`files/get_info`核对最新文件身份，发现冲突或鉴权失效继续使相关缓存失效。实际删除／改名仍重新读取并校验预检版本，写入后的缓存失效不变。

不超过200MiB沿用已验证的GET票据；更大文件走115 Web加密POST票据，Java实现附MIT协议参考许可。上传先取得一次性OSS策略，流式传输不向OSS发送账号Cookie；上传后核对新对象、文件名、大小及SHA1，再处理原目标。真实账号验证已包含新建测试目录、上传回读、文件管理改名／删除、只读拦截、正式发布替换保持同一文件记录，以及201MiB上传和完整下载逐字节比对；测试目录已移至回收站。旧136B TXT及约108MiB下载、缓存和Range验证继续有效。真实小说从115整理入库、大目录多页和实际风控恢复仍未验收。

`StorageAdapter.publishFromSandbox`返回实际发布地址；普通路径驱动默认沿用输入地址。ID型驱动实现`canonicalPath`，覆盖前将唯一名称路径解析为已有ID，重名歧义拒绝写入。宿主回读、文件关联及清理记录使用实际返回地址，文件名另存。恢复缺失对象可另传原文件名，新编号不冒充旧编号。元数据请求按账号串行、至少间隔2秒；写入流程另按账号串行，上传／下载领取限流许可后流式传输，不占住元数据请求锁。


115 Web下载须保留本次响应签发的临时Cookie：除acw_tc外，还包括名称和值均为32位十六进制的下载凭证，仅从固定下载接口提取；随30秒内存票据使用，不持久化或返回前端。VFS解析先核对URI类型与连接类型，再把连接的规范类型传给插件；文件缓存与代理保留SDK的明确存储错误，复用统一HTTP错误及Retry-After契约。

### 夸克原生存储（2026-10-31）

独立`storage-quark`声明QUARK及LIST／READ／WRITE／DELETE／RENAME／SOURCE_MUTATION／CAPACITY，通过既有通用表单扫码或Cookie登录，不增加宿主品牌分支。Passport与网盘响应分别解析；当前资料结合会话`__uid`识别账号，空匿名资料不能算授权。正常Cookie轮换通过`StorageCredentialUpdater`受控更新当前提供方的声明敏感字段，保留账号／引用／旧值核对及旧三参数服务构造兼容；插件无数据库端口。

同账号请求串行、间隔2秒，目录120秒、身份／容量60秒缓存；已验证续期成功后迁移会话缓存键但不续TTL。下载复用宿主文件副本并核对当前授权及版本。写入兼容固定PDS与OSS端点，PDS只发临时上传授权，不带账号Cookie，保持HTTPS验证；PUT签名保留空Content-MD5行。新对象按上传回执FID识别，缺远端校验值时完整回读验证；同名自动改名后，核对新对象再暂存旧名称／放置新名称，放置失败先观察结果再恢复旧名称，确认新文件后才回收旧对象。只读与维护由宿主执行；大文件／大型目录实网验收范围单独声明。

协议核对参考[OpenList共享驱动](https://github.com/OpenListTeam/OpenList/tree/main/drivers/quark_uc)及[Quark CLI](https://github.com/imeiming/quark-drive/blob/main/scripts/quark_cli.py)，未引入这两项运行依赖。真实扫码、目录／容量、下载／缓存、普通整理／EPUB及小文件读写已在独立预览验证；当前环境、剩余事项及证据只看活动变更。

### 目录显示名称与定位地址（2026-10-28）

ID型提供方可实现 `StorageAdapter.directoryBreadcrumbs`，返回 `DirectoryBreadcrumb(path, name)`；普通命名路径沿用默认空列表。`path`仍是稳定定位地址，`name`仅用于显示，宿主在插件返回边界核对地址。115从已有父级目录缓存构造完整名称链，不调用单独的名称查询接口。

`GET /api/storage-nodes/{id}/browse?path=...&location=true` 返回 `{entries, breadcrumbs}`，不带该参数仍返回原条目数组。前端在API边界兼容两种响应，内部传递已确定类型；路径栏、折叠上级和选择弹框显示名称，导航／保存继续提交地址。数据读取期间显示加载状态，避免先闪现数字ID。用户显式编辑地址时仍能看到原地址。


## 独立工具插件（2026-10-30）

独立工具实现 `pipeline-core` 的 `ToolPlugin`，与图书整理、存储提供方并列发现；工具标识须等于所属插件ID。清单和JAR沿既有PF4J构建／加载机制，新增模块加入 `plugins/pom.xml`。宿主通用入口是工作台“插件工具”（`/workshop/tools/:toolId`），插件管理中有“打开工具”。文件管理不承载工具的专属按钮。

- `definition()`：声明名称、描述、输入标题／示例和所需存储能力；首版支持 `HASH_IMPORT`。
- `parse(text)`：纯解析，无网络／数据库／凭据访问，返回逐行输入及问题，供同一个通用页面预览和执行。
- `execute(item, storage)`：通过受控 `ToolPlugin.Storage` 调用类型化 `HashImport.Request`；只接收结果状态和地址，不接收Cookie、宿主实体或配置引用。
- 存储适配器显式声明 `HASH_IMPORT`、实现 `supportsHashImport/importByHash`。宿主仍校验插件生命周期、连接类型、只读和维护状态；115实现与普通存储共用账号限流、登录解析和目录缓存。工具按连接身份字段绑定账号，不把凭据写入任务记录。

通用接口：`GET /api/tools`、`POST /api/tools/{id}/preview`、`POST /api/tools/{id}/jobs`、`GET /api/tools/jobs[/{id}]`、`POST /api/tools/jobs/{id}/pause|resume`、`GET /api/tools/jobs/{id}/remaining`。创建请求含UUID `requestId`、`nodeId`、`directory` 和 `text`；同请求标识重交返回原任务，不另起执行。进度分页 `offset/limit`（最多200行），历史列表不返回输入或完整结果。

相同工具版本、连接账号、目标地址及同序解析内容的未完成批次，即使换了提交UUID，也打开原任务（响应 `reused=true`），不另建重复任务、不自动恢复已暂停任务。比较保留名称、目录、内容标识及无效原因，忽略输入行号；目标或内容改变不合并。已完成批次的新提交仍重新核对云盘，不能仅凭旧成功记录认定文件仍存在。界面当前进度与历史当前行共用轮询快照；执行期间文本只读，可滚动、选择和复制。

任务输入／连接身份／版本及逐项结果保存在 `cms.tools.root`（默认当前运行目录的 `./data/plugin-tools`）。结果采用追加日志；启动时将中断任务标为暂停，保留已记录项，修复未完整写入的末条记录。不会自动继续远端写入。暂停在当前请求结束后生效；导入期间持有插件运行租约，重载须等待请求结束。已记录项（含待核对）不自动重复执行；未记录条目仍先由存储核对同名、大小和SHA1。账号变化或插件版本不匹配停止继续，不静默改投。日志属于任务记录，不能当可淘汰缓存清理。

首个独立插件 `sha1-import`：接受每行一条 `115://名称|大小|SHA1|前128KB SHA1|目录…`，也可选UTF-8 TXT（16MiB／50000条内）。保留目录；非法行和空文件不调用云盘，同名同内容跳过，同名不同内容不覆盖。有效链接不等于可秒传；服务端未命中或需要额外区间校验分别反馈，不能从旧哈希伪造校验数据。不会自动转入图书整理。实现及验证见活动变更2026-10-30条目。

115秒传复用原120秒目录缓存和账号／登录会话隔离的5分钟上传身份缓存（仅内存，日志不输出）。导入前仍读取最新目录同名查重；成功回执有文件ID或可识别提取码时，改用`get_info`核对ID、目录、名称、大小和SHA1，不再为确认单个文件全目录扫描；无法解析或核对回执时回退最新目录核对。目录分页1150条，仍遍历所有页，不截断目录。

只读请求遇到`UNAVAILABLE`最多重试一次，沿原账号间隔，不重试风控、登录失效或冲突。秒传写请求不盲目重试：响应丢失／不可解析时先只读核对目标，唯一同名同内容才确认成功，否则记为结果待核对。2026-10-31用户确认：单条超时、冲突、未找到或响应异常留结果后继续；登录失效、账号变化、限流、只读／维护、插件不可用，以及无法建立目标目录索引等全局故障才暂停。进度日志无法保存时停止执行。已记录项（含待核对）在原任务继续／重启后不自动重跑；明确导出重试时仍先核对远端，不把不确定结果算成功。日志只记录阶段、固定错误码、HTTP状态或异常类型，不输出Cookie、文件名、链接、响应正文。协议核对参考[p115client目录接口说明](https://p115client.readthedocs.io/en/latest/_modules/p115client/client.html#P115Client.fs_files)与[p115pickcode格式说明](https://github.com/ChenyangGao/p115client/tree/main/modules/p115pickcode)，未引入Python运行依赖。

创建目录、成功或不明确写入仅失效受影响目录和容量缓存，明确未命中／需原文件不清空全账号缓存；其他写操作、显式刷新及失效登录仍沿原完整失效规则。保留账号2秒请求间隔和限流冷却，不以并发扩大请求量。

### 可选批量加速（2026-10-30用户确认，默认关闭）

- `Start.batchAcceleration`缺省为false，`Saved`及任务视图保留该选择；旧JSON记录缺字段按关闭恢复，已有任务不自动开启。只有存储适配器显式支持`supportsHashImportBatch/openHashImportBatch`的连接显示开关；宿主不按品牌分支。暂停后可手动修改，点击继续时应用；`POST /jobs/{id}/resume`可选请求体`{"batchAcceleration":true|false}`，无请求体保持原模式。执行中不能切换，重新打开／重启不重置选择。同内容未完成任务仍复用原记录，不因新提交勾选加速而另建重复任务或暗改原任务模式。
- 开启后每批最多10条：同目录批内复用快照，成功回执加入批内索引，防止输入内重复链接再次写入；跨目录或全局缓存失效重新读取。存储`HashImport.Batch`返回的是临时结果，宿主先缓冲；`verify`按目录一次核对本批回执ID、名称、大小和SHA1，通过后才追加结果日志／更新成功计数。无可识别回执时仍逐项核对，不把未验证路径算成功。
- 批次核对失败，缓冲中的已导入／已存在结果记为待核对，明确无效／未命中等结果保留；单条故障后继续下一批，原任务继续／重启不自动重传待核对项。明确导出重试时以新快照核对远端，不能盲目重传。暂停不再添加新条目，完成当前请求并核对已经发出的部分后暂停。`close`只释放本批索引，不写云盘；账号、只读、维护、插件生命周期、限流及不覆盖约束仍保留。
- 提速取舍已向用户说明：导入期间避免其他客户端向同一目标目录写入，否则两次核对之间可能出现同名副本；读取、下载不受影响。开关开启时显示此提示。关闭时沿用逐条最新查重及确认，批量加速不修改账号请求间隔。真实验证及发布边界见活动变更。
