# Docker Compose 与 Dagu 部署

## 1. 平台资源与持久化目录

Dagu V5 项目名使用 `unified-media-cms`，与 Redis 前缀一致。仓库根目录的 `compose.yaml` 声明以下资源。生产 Compose 只运行应用服务。

| 资源 | 配置 |
| --- | --- |
| PostgreSQL | 独立数据库 `unified_media_cms` 及应用账号。Compose 组装 JDBC 地址，账号和密码独立传入。 |
| Redis | 共享 DB 0，项目键前缀 `unified-media-cms:`。应用元数据缓存及其清理均在此前缀下。 |

本项目无需 MinIO。需要使用 S3 兼容存储时，可以在应用中单独配置存储节点。

平台注入的 `RUNTIME_DIR` 挂载到容器 `/data`。该目录须已存在，容器内 UID/GID `10001:10001` 须可读写。宿主机可用目录所有权或 ACL 授权。容器会使用以下子目录：

- `content/` 放本地受管正文，`resources/` 放暂存及工作文件，`library-cache/` 放资源库缓存。
- `local-secrets/` 存放自动生成的主密钥。备份数据库时一并备份受管内容和主密钥，并限制备份的访问权限。
- 若要从宿主机提供导入原件，可以在 `RUNTIME_DIR` 下准备 `media/`，在应用中按 `/data/media` 配置本地目录并给容器相应权限。

## 2. 配置 `.env`
```bash
# 生成并填写主密钥（强烈建议独立备份，丢失将无法解密库内 115 Cookie、LLM Key 与 2FA 密钥）
openssl rand -base64 32
# 空库首次初始化所需的部署令牌，生成后填入 CMS_AUTH_SETUP_TOKEN
openssl rand -hex 32
```
以 [Dagu 业务变量示例](.env.example) 为模板。数据库、Redis、运行根目录和 `TZ` 由平台注入。`CMS_AUTH_SETUP_TOKEN` 在空库首次初始化前必填。`CMS_PORT` 默认 `8090`，`CMS_BIND_IP` 默认 `127.0.0.1`，端口由管理员分配。公网域名确定后，填写 `CMS_AUTH_ALLOWED_ORIGINS`。

## 3. Dagu 首次部署

- Dagu 从 Gitee 上指定的发布分支读取仓库根目录 `compose.yaml`，负责平台资源分配、启动和更新。生产目标为 Linux amd64、Docker Engine 24、Compose 2.29.1。
- 根目录 `Dockerfile` 构建唯一业务镜像 `unified-media-cms:latest`。前端、Spring Boot 和内置插件装在同一镜像，容器内监听 `8090`。Calibre 与 PDF OCR 默认安装，可分别用 `INSTALL_CALIBRE=false` 或 `INSTALL_PDF_OCR=false` 关闭。
- 镜像内的 `curl` 请求 `/api/auth/status`，线上默认开启登录时会查询 PostgreSQL。首次部署后验证管理员初始化、登录、书库，以及一次实际阅读或播放。
- Flyway 在应用启动时用项目数据库账号校验历史并应用待执行迁移，通过数据库锁串行化迁移，成功后应用开始提供服务。迁移前备份 PostgreSQL、受管数据及主密钥；需要回滚时配套恢复数据库和对应的应用版本。已有生产库或 Bucket 需先由管理员制定迁移方案。

独立运行 Docker Compose 时，用[根目录环境示例](../.env.example)配置已有 PostgreSQL 中的独立库和应用账号，填写可写的 `RUNTIME_DIR` 及初始化令牌。无需 Redis 时保持 `REDIS_HOST` 为空。然后从仓库根目录执行：
```bash
docker compose --env-file .env config --quiet
docker compose --env-file .env up -d --build --wait
```

## 4. 配置 HTTPS 反向代理
先按下一节完成管理员初始化。宿主机上的反向代理可参考 [Nginx 配置](nginx.conf.example) 或 [Caddy 配置](Caddyfile.example)，上游指向 `127.0.0.1:8090`。若 Nginx-UI 在独立容器中，将代理接入 UMC 的 Docker 网络，上游使用 `unified-media-cms:8090`。保留 `/ws` WebSocket 转发、大文件上传上限和 HTTPS 转发头。公网开放前核对[登录上线审查](../docs/requirements/ACTIVE-CHANGES.md#2026-12-07-登录与上线审查)。

## 5. 首次访问初始化管理员与 2FA
1. 在容器宿主机浏览器打开本地回环入口 `http://127.0.0.1:8090`（如已修改 `CMS_PORT`，使用实际端口），进入 `/setup`，填写 `CMS_AUTH_SETUP_TOKEN` 和管理员账号密码（≥ 10 位含字母与数字）。初始化后可清空令牌，下次容器重建时生效。
2. 进入「管理后台 → 设置 → 账号与安全」，开启 **两步验证（TOTP 2FA）** 并离线保存 8 个备用恢复码。
3. 若极端情况下丢失手机与恢复码，可临时在 `.env` 填入 `CMS_AUTH_RESET_2FA_USER=你的用户名` 并重启容器一次，重置完成后务必清除该变量。
