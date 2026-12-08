# 已确认需求与约束

本页保留 REQ 编号和旧链接入口；各功能域文件是需求正文。[按任务查找](README.md) · [当前活动](ACTIVE-CHANGES.md) · [待定事项](OPEN-QUESTIONS.md)。实现状态不在本页重复维护。

## 多存储资源库与资料保存 / REQ-LIBRARY-01

[需求正文](STORAGE-DATA.md#多存储资源库与资料保存--req-library-01)

## 收藏版本组与内容组织 / REQ-COLLECTION-01

[需求正文](IDENTITY-METADATA.md#收藏版本组与内容组织--req-collection-01)

## 产品范围 / REQ-PRODUCT-01

[需求正文](PRODUCT.md#产品范围--req-product-01)

## 可选能力默认行为 / REQ-PRODUCT-02

[需求正文](PRODUCT.md#可选能力默认行为--req-product-02)

## 可选能力重试与耗尽策略 / REQ-PRODUCT-04

[需求正文](PRODUCT.md#可选能力重试与耗尽策略--req-product-04)

## 配置归属、继承与提示 / REQ-PRODUCT-05

[需求正文](PRODUCT.md#配置归属继承与提示--req-product-05)

## 重复处理、作品识别与内容版本 / REQ-PRODUCT-03

[需求正文](IDENTITY-METADATA.md#重复处理作品识别与内容版本--req-product-03)

## 输入输出 / REQ-STORAGE-01

[需求正文](STORAGE-DATA.md#输入输出--req-storage-01)

## 批量处理 / REQ-BATCH-01

[需求正文](PRODUCT.md#批量处理--req-batch-01)

## 元数据与来源 / REQ-METADATA-01

[需求正文](IDENTITY-METADATA.md#元数据与来源--req-metadata-01)

## 元数据检索缓存 / REQ-METADATA-02

[需求正文](IDENTITY-METADATA.md#元数据检索缓存--req-metadata-02)

## 人工与自动化锁 / REQ-LOCK-01

[需求正文](IDENTITY-METADATA.md#人工与自动化锁--req-lock-01)

## 封面与图片 / REQ-IMAGE-01

[需求正文](COVERS.md#封面与图片--req-image-01)

## 用户体验 / REQ-UX-01

[需求正文](USER-EXPERIENCE.md#用户体验--req-ux-01)

## 全局页面一致性与持续改进 / REQ-UX-04

[需求正文](USER-EXPERIENCE.md#全局页面一致性与持续改进--req-ux-04)

## 页面返回 / REQ-UX-02

[需求正文](USER-EXPERIENCE.md#页面返回--req-ux-02)

## 系统承担工作与人工介入 / REQ-UX-03

[需求正文](USER-EXPERIENCE.md#系统承担工作与人工介入--req-ux-03)

## 数据与仓库 / REQ-DATA-01

[需求正文](STORAGE-DATA.md#数据与仓库--req-data-01)

## 文件处置与清理 / REQ-DATA-02

[需求正文](STORAGE-DATA.md#文件处置与清理--req-data-02)

## 资源缺失与修复 / REQ-DATA-03

[需求正文](STORAGE-DATA.md#资源缺失与修复--req-data-03)

## 可选备份与恢复 / REQ-DATA-04

[需求正文](STORAGE-DATA.md#可选备份与恢复--req-data-04)

## 验证与工作方式 / REQ-QUALITY-01


目标：防止忘记、误解、静默改变需求，区分安全实现与真实可用。

- 无论大小先核对已有需求并报告理解；不懂、有冲突或重大取舍必须提问，禁止瞎猜。
- 小阶段按风险做定向验证，大阶段细审查与全量验收；不每次固定跑全仓，也不省略关键安全检查。
- 真实流程和用户试用不能由单测或模拟 API 浏览器测试替代；已实现、已验证、未验证与用户验收分别说明。
- 阶段交付须验证承诺范围内的完整用户任务，并检查是否把系统应承担的步骤留给用户补做；「尽快能看」不意味着接受缺少基本能力的可用性声明。责任边界见工作规约 §3.1，自动化与人工介入验收见 REQ-UX-03。

具体协作流程仅在 [工作规约](../WORKING_AGREEMENT.md) 维护，本节记录用户的项目质量要求，不复制完整 SOP。

### 2026-10-27 全系统审查与收口

[原需求位置](USER-EXPERIENCE.md#2026-10-27-全系统审查与收口)。

## 维护规则

协作与维护只在[工作规约](../WORKING_AGREEMENT.md#10-文档维护与历史收口)定义。更改需求须记录用户决定；整理不改变行为、例子、默认值或未定边界。
