# 内部插件 AI 能力接口 v1

状态：2026-10-16 公共底座、互联网证据抽取／人工处理／普通整理采用，以及独立图书正文分析已接入。两个消费方使用本接口，不使用管理页测试接口，不下放凭据。验证及预览版本见ACTIVE顶部，不等于外部模型质量验收。正式产品边界见 [AI-MODELS](../requirements/AI-MODELS.md)，搜索扩展见 [WEB-SEARCH](../requirements/WEB-SEARCH.md)。不对公网开放推理HTTP接口，不恢复旧 `/api/llm`。

## 依赖与职责

跨来源／搜索／补充的通用配置、可选多凭据及 `WebSearchCapability` 开发规范见 [插件接入接口](PLUGIN-INTEGRATION.md)。整理扩展现支持声明 `AI`、`WEB_SEARCH` 或无系统依赖；按声明注入，不让插件直接找另一插件实现或复制系统凭据／策略。

### 分层接口约定（2026-10-17 复核）

- 统一的是声明、宿主发现／校验、托管凭据、冻结、类型化结果／错误及原唯一采用边界，不要求所有功能继承同一接口或拥有相同参数。
- `BookMetadataPlugin`负责自动整理的结构化资料及可选封面，`ScraperSearchProvider`负责人工搜索，二者可由同一个来源插件分别实现。`WebSearchProvider`只负责网页检索；互联网资料补充是系统组合功能，负责搜索调度、证据抽取及裁决，不强行伪装成正文分析插件。`BookSupplementPlugin`负责来源之后的可选资料补充。
- 所有业务AI消费者通过`AiCapability`调用；互联网由`system.internet-metadata`取得宿主绑定入口，图书分析由PF4J注入插件归属入口。配置页的连接／目录／草稿测试不是业务能力接口，允许测试尚未保存的地址／Key，但仅使用宿主`AiHttp`，业务不得借用管理测试API或自行读取凭据。实际使用点为互联网证据抽取和图书正文分析；TXT／EPUB读取和普通来源检索仍是规则／网络解析，不因此强加AI。
- 杂乱网页输入的兼容放在搜索结果入口，见WEB-SEARCH；模型输出仍严格验证JSON、字段及证据，不通过宽松补括号、去掉任意尾随内容等方式把无效回答变成可采用资料。不同作品／页面不能只靠拼接已有书名引文通过身份核对；一项属性引用的每个页面都必须同时提供该候选书名的有效证据。
- 执行器识别`AiCapabilityException`，包括被普通异常包装的情况；即使来源配置允许重试，也不自动重复模型请求。旧`LlmCallException`及无消费者的Spring AI配置修补已移除，不保留两套活跃的AI异常／传输约定。显式重新处理仍走新运行与最新配置，已有运行记录不删除。

插件只依赖 `pipeline-core` 的 `AiCapability`、`AiCapabilityAware`、`AiCapabilityException`，不依赖 backend、Spring、提供商SDK或管理页测试接口。不将 backend 或另一份 pipeline-core 打进插件JAR。PF4J由宿主提供契约类型，避免不同类加载器的同名接口不兼容。

固定流程的身份提取／资料补充插件通过类型化 Input 接收绑定归属的 AI 能力；独立搜索消费者仍可通过 `AiCapabilityAware` 注入。系统内置功能取得自身消费方入口。插件不得伪造归属。注册与重载不调用模型、拉目录或发送正文；预加载验证不执行推理。

这些是受信任的进程内Java插件，不是恶意代码沙箱；接口不下放Key，不等于能阻止拥有本机代码执行权限的恶意插件读文件或自行联网。未来外部API、权限审批、Agent工具权限另行设计。

## 契约

| 接口 | 约定 |
|---|---|
| `models()` | 返回缓存完整目录与已有型号并集，不请求供应商、不生成模型记录、不受AI页测试型号限制。`ModelRef(serviceId,modelKey)`稳定引用型号；未知规格保留null，不提供地址、Key或凭据引用 |
| `open(ref, context)` | Context包括runId、taskId及稳定purpose编码。真实任务校验归属，必须使用该运行中已冻结且归属于当前消费方／型号的快照，不能临时换配置；无任务的显式测试两项均空，单次一致读取连接及型号参数建立会话。随机或只填一项的任务身份不允许调用 |
| `Session.complete(request,cancellation)` | 接收有角色的文本消息、明确输出上限、TEXT或JSON_OBJECT。同步有界单次请求，不静默重试／换服务；同会话不允许并发重入 |
| `Session.close()` | 禁止继续调用，并中止正在等待的请求；调用方须try-with-resources，不长期存放会话 |
| `Result` | 文本、提供方实际报告的Token用量、结束原因、耗时。未知用量为null，不计算虚假费用；`length`不能被业务当成完整抽取成功 |
| `AiCapabilityException.Code` | CONFIGURATION／AUTHENTICATION／UNSUPPORTED／RATE_LIMITED／UNAVAILABLE／REJECTED／INVALID_RESPONSE／CANCELLED／TIMEOUT／CONNECTION／INPUT_LIMIT／CLOSED；不携带上游正文、请求地址、输入或原始异常cause |

消息／请求／回答的toString隐藏内容，但业务仍不得主动打印text、正文、提示词或完整模型响应。凭据只在宿主调用边界借用，字节用后擦除，不对插件返回；Java String的清理是best effort，不能宣称内存绝无明文。

## 容量、结构与取消

- 请求最多64条消息、UTF-8内容及开销总计最多1MB，输出不能超过明确模型上限。已知窗口时使用UTF-8字节加消息开销的保守规划上界，与输出预算合计校验；这是资源保护，不是精确tokenizer或计费统计。业务应结合文档／证据规划输入，不靠底座截断正文。
- 模型声明structured_output时发送兼容JSON响应格式；未声明不擅自试探参数，业务提示词须要求JSON。两种路径都本地验证单个JSON对象并拒绝尾随数据／重复属性，不能用最后一个同名属性静默覆盖前值；返回对象的业务字段及来源证据仍由业务层校验，不能把“能解析JSON”当资料可信。
- HTTP不跟随重定向、响应最多2MiB，沿型号超时；取消信号至少每100ms检查并取消等待的Future。取消／中断不自动重试，不将调用取消宣称成供应商未收费。
- SPI会话不序列化。普通整理的宿主边界在Run快照保存连接／型号参数及托管凭据引用，模型／搜索配置后续改变不影响该轮；仍使用宿主解析凭据，不向插件任务变量返回连接快照。V53／V54保存互联网规范化结果及人工选择，V55保存独立插件规范化元数据；完成后恢复复用，不确定调用不自动重发。不是逐个付费步骤恢复接口，消费方不得把session存进任务JSON。

## 插件配置与结果复用

### 固定阶段的整理扩展契约（2026-10-24）

- 可选资料补充实现 `BookSupplementPlugin`；它继承 `BookExtension` 的声明和配置契约，不继承节点，不定义端口或可执行图。`declaration()` 返回稳定 ID、名称、用途与依赖集合；`settings()` 返回配置声明。新扩展默认关闭，`analysis.ai` 保留为正文分析的稳定业务标识。
- 宿主在来源／互联网资料之后按所选顺序调用 `supplement(Input)`。输入明确包含正文、有效资料及字段锁、配置、归属绑定的 AI／memo／搜索能力、运行身份和取消信号。未声明的系统能力不提供给插件；不再从 TaskContext 或端口取值。
- 插件通过 `Requirement.AI` 声明依赖、通过 `ConfigFieldDef.aiModel` 声明模型字段。宿主校验配置、冻结型号及连接；插件不读凭据或管理页接口。`validateConfiguration` 只做本地校验，不能发请求或写业务数据。
- 插件返回类型化状态及 `EnrichmentResult`；已锁定、资料完整、正文为空、没有补充均有明确状态。宿主仍统一验证白名单字段、结构、置信度，只补缺失且未锁定字段，不接受插件自提优先级或主动锁定。通过校验后才进入后续补充和唯一入库链路。
- 每个插件读取原始资料及前序已验证补充；前序无输出或允许继续的失败不丢原资料。取消和人工选择不能被继续策略吞掉。AI 请求最多一次尝试，不自动重发付费请求。
- 运行持久化 `BookRunConfiguration.Plan`，保存固定阶段选择、插件归属／版本及配置。独立转换／封面操作使用 `BookOperationPlan`；不编译节点图。恢复校验原版本，不静默换插件；旧节点计划不能继续执行，重新处理建立新运行。
- 模型字段保存时校验目录并建立引用保护，注册只描述配置、不拉供应商目录。模型值为 `serviceUUID/modelKey`，型号可含斜杠。配置及运行冻结均验证多选类型、选项及重复值。
- `AiMetadataMemo.once(context,documentHash,requestFingerprint,computation)` 由宿主通过类型化输入提供。执行标识使用稳定的 `Context.purpose`；指纹覆盖文档、实际请求与型号。完成结果只保存有界白名单元数据，同指纹恢复复用；未完成／失败请求不得自动重发，不保存正文或原始模型回答。
- memo 不是通用 Agent 状态或任意 JSON 缓存。插件必须校验模型结束原因、字段结构、身份依据和人工锁；这些仍是受信任的进程内 Java 插件，不是恶意代码沙箱。

示例实现参照 `plugins/book-content-analysis`，新扩展不需修改整理页面或 ProductService。处理语义变化须升级插件版本，不以同版本替换 JAR 绕过冻结校验。

## 插件使用示例

可选模型策略可实现 `ConditionalAiModelUsage.activeAiModelFields(effectiveConfiguration)`。返回值只能包含自身声明的 `ai_model` 字段；宿主据此保存校验及运行冻结。禁用策略返回空集，记住的旧型号不会变成运行依赖；启用时缺少型号必须拒绝，不能临时猜默认型号。基础信息提取插件以此保持规则／内嵌信息离线可用，同时显式启用后复用系统模型目录、凭据、取消、上下文限制及元数据 memo；不另建供应商配置。格式提取边界见 [插件规范](PLUGIN-INTEGRATION.md#基础信息提取的格式边界)。

```java
// 固定阶段插件中，selection 来自已冻结配置；归属和执行身份由宿主提供。
try (var session = input.ai().open(selection, input.execution())) {
    var result = session.complete(new AiCapability.Request(
        List.of(new AiCapability.Message(AiCapability.Role.USER, prompt)),
        outputBudget, AiCapability.Output.JSON_OBJECT), cancellation);
    // 核对结束原因、结构、证据与人工字段保护后，交回业务采用入口。
}
```

动态模型控件、引用保护、运行快照及元数据memo由宿主提供，不让插件各自发明SQL或读取Key。Agent／Skill将位于模型能力之上，暂不把工具执行、文件权限或多步循环塞进文本调用契约。

## 验收入口

- `AiCapabilityIntegrationTest`：隔离Flyway/真实PG/托管凭据/回环HTTP，完整目录零外呼、会话冻结、一次调用、输出和用量、取消／关闭／容量、错误脱敏与JSON校验。
- `AiHttpTest`：类型化失败、大小限制、实际在途取消与不重试。
- `PluginCapabilityContractTest`：动态编译独立测试JAR，PF4J发现第三方搜索扩展、注入归属绑定AI能力，重载后仍可用。测试JAR不加入发行清单。
- `InternetMetadataIntegrationTest`、`WebSearchProviderRegistryTest`：第三方提供方声明默认值／连接检查成本，进入配置和搜索调度；非法声明和重复ID不替换原注册表。

- `BookContentLifecycleIntegrationTest` 正文分析场景：真实隔离PG／LOCAL文件／受控模型，保存完整目录未选型号、引用保护、运行冻结、缺失字段入库、新分类标签去重、原件不改、关闭零调用、完成复用及失败禁止重发；实际浏览器场景通过环境变量单独运行，进度见ACTIVE。

以上受控模型证明系统调用与采用行为，不证明外部真实账号或模型质量。
