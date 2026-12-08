# Unified Media CMS

以图书整理与资料库为主的媒体管理项目。支持通过插件扩展来源、AI 补充、存储和格式处理；具体可用范围及未验收项见[活动清单](docs/requirements/ACTIVE-CHANGES.md)。

开始协作先读 [AGENTS.md](AGENTS.md)；查文档从[项目索引](docs/README.md)进入。当前技术边界见 [CLAUDE.md](CLAUDE.md)，环境定位见[交接入口](docs/CURRENT-HANDOFF.md)。

NAS 和容器部署使用仓库根目录的 `compose.yaml`。配置和首次上线步骤见 [Dagu 部署指南](deploy/README.md)。

## 环境与本地配置

- 后端：Java 17、Maven、PostgreSQL；前端：Node.js / npm，Vue 3 / TypeScript。具体依赖版本以各模块 POM、`frontend/package.json` 和锁文件为准。
- `.env.example` 是配置示例。按目标环境注入数据库、端口及插件目录，不能复制历史报告里的凭据或把示例覆盖到现有 `.env`。
- 本机依赖检查入口：`./scripts/start-local-dependencies.sh`，默认复用本机 PostgreSQL（5432）和 Redis（6379）。Docker 数据库仅显式加 `--docker-db` 时使用；脚本不是数据库迁移或清理入口。
- Redis 元数据缓存通过 `CMS_METADATA_REDIS_HOST` / `CMS_METADATA_REDIS_PORT` / `CMS_METADATA_REDIS_DATABASE` 配置。缓存规则见[元数据需求](docs/requirements/IDENTITY-METADATA.md#元数据检索缓存--req-metadata-02)；不要把旧测试端口或缓存数据当业务库。
- AI 服务在系统设置中配置；可选能力关闭或不可用不等于基础整理不能运行。完整约定见[AI 服务与模型](docs/requirements/AI-MODELS.md)。

## 开发与验证

在已准备好的独立开发环境中：

```bash
# 前端
cd frontend
npm ci
npm run dev
```

```bash
# 后端，在项目根目录运行；先准备独立数据库及必要模块依赖
mvn -f backend/pom.xml spring-boot:run
```

前端默认开发端口及后端代理以 `frontend/vite.config.ts` 为准；运行中的本机预览以 `data/local-preview/current.json` 为准。启动现有环境前确认是否会占用端口或触发数据库迁移。

| 目的 | 入口 |
| --- | --- |
| 前端类型检查 | `npm --prefix frontend run typecheck` |
| 前端构建 | `npm --prefix frontend run build` |
| 前端/后端定向测试、真实流程 | [测试规范](docs/reference/TEST-SPECIFICATION.md) |
| 插件构建及接入 | `scripts/build-plugins.sh`、[插件规范](docs/reference/PLUGIN-INTEGRATION.md) |
| 聚合构建与检查 | `scripts/check.sh`，会构建/测试并同步插件；先读脚本确认对运行环境的影响 |

按改动选择验证范围；不把一次构建、模拟接口测试或历史报告当作真实用户流程验收。

## 数据与仓库

- 数据库结构入口为 `backend/src/main/resources/db/migration/`，Hibernate 使用 `ddl-auto=validate`。新增迁移，不改已执行的迁移；升级现有环境需核对授权、备份及兼容性。
- 媒体目录、`data/local-preview/` 和 `data/book-tools/` 含原书、正文、工具、配置或测试证据，不可整体按缓存删除。
- `.env`、本地数据库配置、Cookie 和主密钥不提交到仓库。主密钥丢失不能通过自动换钥修复已有密文；数据库与对应密钥要配套保留。
- 构建产物如 `target/`、`frontend/dist/`、`node_modules/`、`plugins-dist/` 与运行插件目录要区分；运行中的发行包和插件不能仅因“可重建”就删除。

模块地图见[项目说明](docs/PROJECT.md)，当前磁盘整理边界见[活动清单](docs/requirements/ACTIVE-CHANGES.md#disk-01-测试结束后的环境与磁盘整理)。

旧阶段技术说明、命令及验证记录保留在[整理前 README](docs/archive/documentation/2026-11-01/README.md)，只供核对当时实现，不作当前部署说明。
