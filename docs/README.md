# 文档导航

按 [工作规约](WORKING_AGREEMENT.md) → 本页 → [活动清单](requirements/ACTIVE-CHANGES.md) 接手；之后只读本次任务相关章节。

## 找当前工作

| 要找什么 | 唯一入口 |
| --- | --- |
| 正在做、暂停、待验收、延期 | [活动清单](requirements/ACTIVE-CHANGES.md) |
| 已确认行为、默认值和验收条件 | [需求导航](requirements/README.md) |
| 仍需业务决定或旧事实核对 | [待定事项](requirements/OPEN-QUESTIONS.md) |
| 运行环境、接续时如何核实 | [环境交接入口](CURRENT-HANDOFF.md) |
| 登录、部署与上线验收 | [部署指南](../deploy/README.md)、[登录上线审查](requirements/ACTIVE-CHANGES.md#2026-12-07-登录与上线审查) |
| 项目定位与模块边界 | [项目说明](PROJECT.md) |

## 按任务找参考

| 任务 | 需求 | 必要技术参考 |
| --- | --- | --- |
| 整理、批量、自动整理、配置 | [产品与配置](requirements/PRODUCT.md)、[用户流程](requirements/USER-EXPERIENCE.md) | [功能指南](reference/FEATURE-GUIDE.md) |
| 书名作者、别名、版本、分类标签、来源采用 | [身份与元数据](requirements/IDENTITY-METADATA.md) | [AI 能力](reference/AI-CAPABILITY.md) |
| 新增插件、来源或网盘 | [产品与配置](requirements/PRODUCT.md)、[存储生命周期](requirements/STORAGE-DATA.md) | [插件接口](reference/PLUGIN-INTEGRATION.md) |
| 多存储资源库、收藏版本、三层伴生与扫描 | [资源库需求](requirements/STORAGE-DATA.md#多存储资源库与资料保存--req-library-01)、[收藏版本需求](requirements/IDENTITY-METADATA.md#收藏版本组与内容组织--req-collection-01) | [多存储库设计参考](plans/MULTI-STORAGE-LIBRARY-DESIGN.md)、[库与伴生规范](reference/LIBRARY-PACKAGE.md) |
| AI 服务、模型、互联网补充 | [AI 配置](requirements/AI-MODELS.md)、[互联网搜索](requirements/WEB-SEARCH.md) | [公共 AI 接口](reference/AI-CAPABILITY.md) |
| 文件、资源、转换、删除、修复 | [存储与数据](requirements/STORAGE-DATA.md) | [插件接口](reference/PLUGIN-INTEGRATION.md) |
| 封面、字体、排版、装饰与配色 | [封面需求](requirements/COVERS.md)、[配置归属](requirements/PRODUCT.md#配置归属继承与提示--req-product-05) | [界面基础](reference/UI-FOUNDATION.md) |
| 页面与交互 | [体验约束](requirements/USER-EXPERIENCE.md) | [界面基础](reference/UI-FOUNDATION.md) |
| 测试与交付 | [质量要求](requirements/CONFIRMED-REQUIREMENTS.md#验证与工作方式--req-quality-01) | [测试规范](reference/TEST-SPECIFICATION.md)、[技术补充](../CLAUDE.md) |

## 延期计划与历史追溯

- [受管内容迁移（延期）](plans/MANAGED-CONTENT-MIGRATION.md)：当前无跨盘迁移需求，仅作未来参考。
- [既有功能基线](requirements/IMPLEMENTED-BASELINE.md)：早期功能快照，当前进度以[活动清单](requirements/ACTIVE-CHANGES.md)为准。
- [历史经验](reference/lessons-learned.md)、[版本变化](../CHANGELOG.md)：按需追溯，不是默认必读（已结项的历史计划、轮次评审与早期归档均已在 Git 历史保留）。

维护方式见[工作规约 §10](WORKING_AGREEMENT.md#10-文档维护与历史收口)。数据库结构由 `backend/src/main/resources/db/migration/` 的 Flyway 迁移管理；归档 SQL 不用于当前环境安装或升级。
