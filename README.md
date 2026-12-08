# 墨卷 · Unified Media CMS

以**图书与有声书整理、多存储资料库管理与在线阅读/收听**为核心的自托管个人媒体管理中心。支持通过插件扩展元数据书源、AI 辅助补充、网盘/对象存储与格式转换能力；具体已验收范围及进行中事项见 [活动清单](docs/requirements/ACTIVE-CHANGES.md)。

> 协作开发先读 [AGENTS.md](AGENTS.md) → [文档导航](docs/README.md) → [活动清单](docs/requirements/ACTIVE-CHANGES.md)；技术边界见 [CLAUDE.md](CLAUDE.md)，环境定位见 [交接入口](docs/CURRENT-HANDOFF.md)。

---

## 核心能力

- **统一整理流水线**：支持电子书（TXT / EPUB / PDF / AZW3 等）与有声书统一入口整理，涵盖目录预演、同名策略核对、原件复制/移动、扫描 PDF OCR 识别、多书源元数据抓取与人工裁决。
- **多存储资源库与在线阅读**：按资源库独立管理本地目录、WebDAV、S3/MinIO、115 网盘与夸克网盘；支持 TXT 按需转 EPUB 在线阅读、有声书分轨播放与服务端跨设备进度同步。
- **插件化扩展**：基于 PF4J 隔离接口按能力声明接入存储驱动（含节点独立请求限频与账号级风控共享冷却）、书源插件（豆瓣、番茄、晋江、起点、微信读书、Google Books 等）、AI 辅助与格式转换工具。
- **上线安全与单容器部署**：内置单管理员初始化（环回限制 / `CMS_AUTH_SETUP_TOKEN`）、PBKDF2 密码哈希、RFC 6238 TOTP 两步验证（2FA + 8 个一次性恢复码）、HttpOnly 会话管理、CSRF 双重校验与 WebSocket 同源鉴权；主密钥加密保护云盘 Cookie、LLM Key 与 2FA 密钥。

---

## 容器与 NAS 部署（Docker Compose / Dagu V5）

NAS 与线上容器部署使用仓库根目录的 [compose.yaml](compose.yaml) 与 [Dockerfile](Dockerfile)（单镜像内置前端、Spring Boot、全部插件，以及可选的 Calibre 与 Python PDF/OCR 工具链）。

- **Dagu V5 平台部署**：以 [deploy/.env.example](deploy/.env.example) 为业务变量模板，完整步骤见 [Docker Compose 与 Dagu 部署指南](deploy/README.md)。
- **独立 Docker Compose 部署**：以根目录 [.env.example](.env.example) 配置已有 PostgreSQL 独立库、Redis（可选）、可写 `RUNTIME_DIR` 与首次初始化令牌 `CMS_AUTH_SETUP_TOKEN`，然后执行：

```bash
docker compose --env-file .env config --quiet
docker compose --env-file .env up -d --build --wait
```

反代 HTTPS（Nginx / Caddy）及首次管理员初始化与 2FA 开启步骤详见 [deploy/README.md](deploy/README.md)。

---

## 本地开发与验证

### 环境依赖

- **后端**：Java 17（或 21 运行时）、Maven、PostgreSQL；可选 Redis 元数据缓存（通过 `CMS_METADATA_REDIS_HOST` / `PORT` / `DATABASE` / `PASSWORD` 配置，详见 [元数据需求](docs/requirements/IDENTITY-METADATA.md#元数据检索缓存--req-metadata-02)）。
- **前端**：Node.js 22+ / npm，Vue 3 + TypeScript + Vuetify。具体版本以各模块 `pom.xml`、`frontend/package.json` 及锁文件为准。
- **本机依赖检查**：`./scripts/start-local-dependencies.sh` 默认复用本机 PostgreSQL（5432）与 Redis（6379）；仅显式传 `--docker-db` 时使用 Docker 数据库。
- **AI 服务**：在系统设置中按需配置，关闭或不可用不影响基础整理，详见 [AI 服务与模型](docs/requirements/AI-MODELS.md)。

### 启动开发环境

```bash
# 推荐：一键启动本机后端（127.0.0.1:18106，默认 CMS_AUTH_ENABLED=false）+ Vite 前端（127.0.0.1:5297）
./scripts/dev.sh
```

或分开启动：

```bash
# 前端
cd frontend
npm ci
npm run dev

# 后端（在项目根目录运行，需先准备好独立数据库与模块依赖）
mvn -f backend/pom.xml spring-boot:run
```

前端代理与端口以 [frontend/vite.config.ts](frontend/vite.config.ts) 为准；运行中的本机预览以 `data/local-preview/current.json` 为准。

### 常用验证入口

| 目的 | 入口 |
| --- | --- |
| 前端类型检查与构建 | `npm --prefix frontend run check` |
| 前端单元测试 | `npm --prefix frontend run test:results && npm --prefix frontend run test:resources` |
| 后端/前端定向测试与真实流程 | [测试规范](docs/reference/TEST-SPECIFICATION.md) |
| 插件构建及接入 | `scripts/build-plugins.sh` · [插件规范](docs/reference/PLUGIN-INTEGRATION.md) |
| 聚合构建与检查 | `scripts/check.sh`（会构建/测试并同步插件，执行前先确认对运行环境影响） |

---

## 仓库结构与数据边界

| 目录 | 说明 |
| --- | --- |
| `frontend/` | Vue 3 / TypeScript 用户界面、阅读器/播放器与前端测试 |
| `backend/` | Spring Boot 核心服务、认证与 2FA、整理编排、资源库、持久化与 HTTP/WS 接口 |
| `pipeline-core/` | 业务契约、存储/来源 SPI 及公共模型 |
| `epub-document/`、`pdf-document/` | EPUB / PDF 文档解析与处理模块 |
| `book-source-support/`、`plugins/` | 书源、存储（115/夸克等）、AI 与格式转换插件 |
| `deploy/`、`compose.yaml`、`Dockerfile` | 生产容器构建、Dagu V5 / Docker Compose 与反代模板 |
| `scripts/` | 本机开发、插件打包与验收脚本 |

**重要数据约定**：
- 数据库结构由 `backend/src/main/resources/db/migration/` 下的 Flyway 迁移管理，Hibernate 使用 `ddl-auto=validate`；只新增迁移，不修改已执行的迁移。
- 媒体目录、`data/local-preview/` 与 `data/book-tools/` 含原书、正文、工具、配置或测试证据，不可整体按缓存删除。
- `.env`、本地数据库凭据、Cookie 与主密钥绝不提交到仓库；主密钥丢失不能靠自动换钥恢复已有密文（含 2FA TOTP 密文），数据库与对应主密钥须配套备份。
- 构建产物（`target/`、`frontend/dist/`、`node_modules/`、`plugins-dist/`）与运行中发行目录须区分，不随意清理运行中插件。

完整模块边界见 [项目说明](docs/PROJECT.md)，磁盘整理边界见 [活动清单](docs/requirements/ACTIVE-CHANGES.md#disk-01-测试结束后的环境与磁盘整理)。早期版本说明保存在 [整理前 README](docs/archive/documentation/2026-11-01/README.md)。
