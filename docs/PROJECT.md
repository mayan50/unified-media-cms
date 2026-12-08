# Unified Media CMS 项目说明

项目以图书整理与资料库为主要用户流程：从本地或网盘读取文件，提取与补充资料，保存正文、章节及资源，再按需要转换、下载和维护资料。新增格式、来源和存储通过插件/适配器接入。

本页只维护稳定定位与模块边界。[需求导航](requirements/README.md)定义应有行为，[活动清单](requirements/ACTIVE-CHANGES.md)记录实施与验收；没有“项目尚未投入使用即可重建数据”的默认授权。

## 模块地图

| 模块 | 职责 |
| --- | --- |
| `frontend/` | Vue 3 / TypeScript 用户界面与页面测试 |
| `backend/` | Spring Boot，业务编排、持久化、HTTP、存储与凭据集成 |
| `pipeline-core/` | 业务契约及复用逻辑；目录名保留，不代表继续使用旧图执行器 |
| `epub-document/`、`pdf-document/` | 对应格式的文档处理能力 |
| `book-source-support/` | 书籍来源插件共享能力 |
| `plugins/` | 读取、提取、来源、补充、图片、转换、存储及工具扩展 |
| `scripts/` | 构建、预览和验收入口，使用前核对适用环境及副作用 |
| `data/`、媒体存储目录 | 本机运行数据、证据、转换工具与原书，不整体视作可丢弃缓存 |

## 稳定边界

- 固定阶段与显式业务输入/输出是整理主线；退役 Graph 的节点、端口及编译计划仅用于理解历史，见 [FIXED-01](requirements/PRODUCT.md#固定阶段整理--fixed-01)。
- 整理、资料维护和独立转换各有边界；EPUB 是一种产物，不是所有输入/输出的唯一格式或整理必经终点。
- 作品/版本身份、人工资料、正文、来源与派生资源分别管理；提取和 AI 候选须经统一采用，不以名称相似或模型断言自动覆盖身份。
- 存储提供方隔离接口，按声明能力接入。读写能力与用户配置分开，不以网盘类型擅自锁死功能。现有连接不表示所有读写和大文件边界均已验收。
- 数据库由 Flyway 管理；远端文件动作、发布回执与数据库事务不能混为一个原子动作。实现约束见[技术补充](../CLAUDE.md)。

## 深入参考

[插件开发](reference/PLUGIN-INTEGRATION.md) · [公共 AI 能力](reference/AI-CAPABILITY.md) · [界面基础](reference/UI-FOUNDATION.md) · [测试规范](reference/TEST-SPECIFICATION.md) · [环境交接](CURRENT-HANDOFF.md)

此前本页的旧阶段、分支、实现过程和故障记录保存在[原文快照](archive/documentation/2026-11-01/docs/PROJECT.md)；需要追溯时按日期查阅，不作当前运行或删除数据的依据。
