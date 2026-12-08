#!/usr/bin/env bash
# 统一构建检查入口：pipeline-core + plugins 构建/测试 → backend 测试 → 前端 check
# 不修改任何用户配置，不启动 PostgreSQL/WebDAV/MinIO/Ollama 等外部服务。
#
# ⚠️ 依赖说明：backend 测试包含真实 PostgreSQL 集成测试（PipelineRunIntegrationTest、
#    DatabaseMigrationIntegrationTest 等），需要本机运行 PostgreSQL 且测试用户有 CREATE/DROP DATABASE
#    权限。连接可通过 IT_ADMIN_URL / IT_ADMIN_USERNAME / IT_ADMIN_PASSWORD 配置
#    （见 .env.example）；不满足时集成测试会失败并给出明确提示。
#    元数据缓存集成测试需要 Redis（默认 127.0.0.1:6379，可用 IT_REDIS_HOST/PORT 覆盖）。
#    本地启动：复用本机 Redis 6379；测试只清理随机测试命名空间。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> [1/3] pipeline-core + plugins: clean package and sync runtime"
# backend 的完整上下文测试会加载真实插件节点。先构建并同步当前
# Reactor 插件集，避免检查结果依赖 backend/plugins 中的本机旧 JAR。
"$ROOT_DIR/scripts/build-plugins.sh" --sync-runtime

echo "==> [2/3] backend: clean test"
mvn -f backend/pom.xml clean test

echo "==> [3/3] frontend: typecheck + build (npm run check)"
npm --prefix frontend run check

echo "==> ALL CHECKS PASSED"
