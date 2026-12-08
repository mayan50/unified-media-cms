# 需求导航

本目录定义已确认行为和真正未定的事项；实施进度只在[活动清单](ACTIVE-CHANGES.md)。[工作规约](../WORKING_AGREEMENT.md)是唯一协作流程。

## 按功能域查找

| 正式正文 | 包含要求 |
| --- | --- |
| [产品、配置与批量](PRODUCT.md) | REQ-PRODUCT-01/02/04/05、REQ-BATCH-01、FIXED-01；整理与后续转换解耦、可选能力、重试、配置冻结、固定阶段 |
| [身份、版本与元数据](IDENTITY-METADATA.md) | REQ-COLLECTION-01、REQ-PRODUCT-03、REQ-METADATA-01/02、REQ-LOCK-01；收藏版本组、章卷合订、身份、归属、来源、人工锁 |
| [存储与数据生命周期](STORAGE-DATA.md) | REQ-LIBRARY-01、REQ-STORAGE-01、REQ-DATA-01～04；多库、资料长期／缓存策略、跨存储整理、扫描、文件处置、修复、备份 |
| [封面与图片](COVERS.md) | REQ-IMAGE-01；图片身份和质量、选择与生成 |
| [界面与用户流程](USER-EXPERIENCE.md) | REQ-UX-01～04；自动整理、搜索、处理结果、页面返回、必要人工介入 |
| [AI 服务与模型](AI-MODELS.md) | 服务、模型目录与手动型号、配置与调用边界 |
| [互联网搜索与补充](WEB-SEARCH.md) | 来源、检索、AI 提取、字段采用、缓存与费用边界 |
| [质量要求及旧编号索引](CONFIRMED-REQUIREMENTS.md#验证与工作方式--req-quality-01) | REQ-QUALITY-01；验收、真实证据与交付 |

有具体任务时先查对应 REQ 及涉及的待定事项，不要求读完全部正文。分类是检索分组，不把跨域规则复制到多个文件。

## 状态和证据

- [待定事项](OPEN-QUESTIONS.md)：保留未确定的业务选择；已明确的决定转到正式需求，不再要求用户批准同一件事。
- [活动清单](ACTIVE-CHANGES.md)：实施、待验收、暂停及下一步。需求已确认不等于实现或验收已完成。
- [功能基线](IMPLEMENTED-BASELINE.md)：2026-10-02 历史记录。旧编号的原文与早期实施证据见[历史原文定位](#历史原文定位)。

正式需求与代码不符时记录为差距；正式需求之间冲突时指出具体行为和确认日期，不能用旧计划或实现现状覆盖用户决定。记录粒度和收口流程见[工作规约](../WORKING_AGREEMENT.md#10-文档维护与历史收口)。

## 历史原文定位

旧归档可从本地 Git 对象读取。以下命令在项目根目录执行。待定问题的原答复按 Q 编号查找。当前行为和验收分别见正式需求和活动清单。

```sh
git show 457db8863695388fd2b016d2e3b65bf59bc77a19:docs/archive/documentation/2026-11-01/docs/requirements/CONFIRMED-REQUIREMENTS.md
git show 457db8863695388fd2b016d2e3b65bf59bc77a19:docs/archive/documentation/2026-11-01/docs/requirements/OPEN-QUESTIONS.md
git show 457db8863695388fd2b016d2e3b65bf59bc77a19:docs/archive/test-reports/PRODUCT-IMPLEMENTATION-2026-10-08.md
```
