# 项目技术补充

先按 [AGENTS.md](AGENTS.md) 找当前任务与需求。本页只保留跨模块技术约束；协作和授权规则在[工作规约](docs/WORKING_AGREEMENT.md)，动态状态在[活动清单](docs/requirements/ACTIVE-CHANGES.md)。

## 架构边界

- 图书整理采用固定阶段与业务插件，契约见 [FIXED-01](docs/requirements/PRODUCT.md#固定阶段整理--fixed-01) 和[插件接口](docs/reference/PLUGIN-INTEGRATION.md)。不为新能力恢复 Graph/端口/节点编排。
- `pipeline-core` 放业务契约和可复用算法，不依赖 Spring/JPA/Controller；`backend` 承担集成、调度、持久化与 HTTP 边界。模块地图见[项目说明](docs/PROJECT.md)。
- 新插件沿既有发现/配置冻结/结果采用/缓存和凭据契约接入，系统不按单一来源硬编码产品流程。
- 沿既有发布与 `VfsSaveCommand` / `VfsSaveExecutor` 边界处理文件；数据库回滚不代表远端写入回滚。实际落盘结果与准备命令分开记录，流式处理大文件。

## 数据与接口

- Flyway 是表结构入口；Hibernate 使用 `ddl-auto=validate`。新增迁移，不改已经应用的迁移，不用启动代码补 DDL 或重建现有业务库。
- 输入边界验证一次，内部使用类型化值；具体代码简洁规则见[工作规约 §8](docs/WORKING_AGREEMENT.md#8-实现复杂度与边界校验2026-10-28用户补充)。
- 对外 DTO 与持久实体分开；复用 Managed Secret 引用和解析，不在公开接口、日志、快照、测试报告中输出密钥、Cookie 或原始模型请求正文。
- 来源恢复、人工采用、文件发布与版本所有权沿既有事务/检查点处理；相关验收包括取消、失败恢复及其他版本资料保护。

## 前端与验证

- Vue 3 / TypeScript，遵循现有组件和主题入口；不以 `any`、忽略类型或绕过权限来消除错误。界面行为先核对 [REQ-UX](docs/requirements/USER-EXPERIENCE.md)。
- 问题定位覆盖页面动作→请求→返回→页面状态；接口通过不能代替真实浏览器体验。模拟外部接口不能证明真实网盘读写。
- 选择能区分本次行为的定向验证；需要真实数据库时用独立测试库，不改用户库或清理用户资料。环境缺失与代码失败分别报告。
- 命令入口见[README](README.md#开发与验证)和[测试规范](docs/reference/TEST-SPECIFICATION.md)。`scripts/check.sh` 会构建/测试并同步运行插件，使用前核对脚本和运行环境，不把它当无副作用的默认检查。

旧技术说明保存在[原文快照](docs/archive/documentation/2026-11-01/CLAUDE.md)，其中退役 Graph 阶段只供追溯。
