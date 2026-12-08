# 环境与接续入口

本页只帮助找到运行现场，不维护第二份进度。当前任务、暂停项和下一步见[活动清单](requirements/ACTIVE-CHANGES.md)；协作规则见[工作规约](WORKING_AGREEMENT.md)。

## 接手核对

1. 检查当前分支和工作区，保留已有未提交内容；旧报告中的分支名、版本和 PID 不是实时状态。
2. 定位本次活动项、关联 REQ、原始样本及最后证据；按本次任务读取必要章节。
3. 如需操作环境，先核对运行清单、监听端口、进程工作目录和数据库归属。读取配置只取必要非敏感字段，不回显密钥、Cookie、连接密码或整份环境变量。
4. 只有本轮验证过的范围才能报通过。历史测试、当前源码、实际运行包及用户验收分别说明。

## 本机运行方式（单一开发直跑入口）

去掉预览发行包装与 JAR 复制，统一使用**唯一入口** `bash scripts/dev.sh` 直接运行项目模块：

| 服务 | 访问地址 / 端口 | 运行方式与重载机制 |
| --- | --- | --- |
| 前端（Vite Dev） | `http://127.0.0.1:5297` | 直接跑 Vite 开发服务（HMR 热更新），代理 `/api` 与 `/ws` 到 `127.0.0.1:18106` |
| 后端（Spring Boot） | `http://127.0.0.1:18106` | `mvn -pl backend spring-boot:run` 从 `backend/target/classes` 类路径直接加载 + `spring-boot-devtools`；Java 改完执行 `mvn -pl backend compile`（或 IDE 增量编译）即自动重载，**无需 `mvn package`、复制 JAR 或手工重启前后端** |
| 插件更新 | `plugins-dist/` | 仅修改插件代码时单独构建目标插件并同步至 `plugins-dist/`（无需重启宿主，由 `PluginWatcherService` 监听） |
| 密钥 / 库 / 工具 | `cms_local_preview_20261018` | `scripts/dev.sh` 自动注入 `CMS_SECRET_KEY_FILE=data/local-secrets/cms_local_preview_20261018/master.key`、`CMS_CONTENT_ROOT`、`CMS_RESOURCE_ROOT` 及 `data/book-tools/` 的 OCR／Calibre 环境变量 |

### 触发后端 DevTools 自动重载的范围
- **会触发自动重载**：`backend/target/classes` 内任意编译产物更新（Java 类、`application.yml`、`db/migration/*.sql`、Spring 配置类）——增量执行 `mvn -pl backend compile` 或 IDE Build 后数秒内自动完成 `[restartedMain]` 重载。
- **不触发后端重载**：`frontend/` 文件变更（仅触发 Vite HMR）、`plugins-dist/` 插件变更（走插件目录监听）、`docs/` 与测试源码变更。

测试见[测试规范](reference/TEST-SPECIFICATION.md)。数据库升级使用 `backend/src/main/resources/db/migration/` 新增 Flyway 迁移；前端构建用 `npm --prefix frontend run check`。

## 文档维护任务

2026-11-01 已在 Codex 创建「UMC 文档每周维护」（ID：`umc`），每周一 10:00（Asia/Shanghai）执行轻量检查。只维护文档及引用，不操作业务服务或数据；无实质变化不发空报告。实际启停状态以应用中的自动任务为准，修改计划时更新该任务，不重复创建。维护范围见[工作规约 §10](WORKING_AGREEMENT.md#10-文档维护与历史收口)。

## 历史交接

早期交接记录已收口至 Git 历史；当前状态与下一步统一以 [活动清单](requirements/ACTIVE-CHANGES.md) 为准。
