#!/usr/bin/env bash
# 唯一本机开发启动入口（不打包 JAR、不做预览发行拷贝）：
# - 后端：Spring Boot 直接从 backend/target/classes 类路径运行在 127.0.0.1:18106（接通 DevTools，Java 增量编译即自动重载）
# - 前端：Vite 开发服务运行在 http://127.0.0.1:5297（HMR 热更新，代理 /api 与 /ws 到 18106）
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

DB_NAME="${CMS_DEV_DB:-cms_local_preview_20261018}"
DB_USER="${DB_USERNAME:-$USER}"
BACKEND_PORT="${CMS_BACKEND_PORT:-18106}"
FRONTEND_PORT="${CMS_FRONTEND_PORT:-5297}"
DATA_SUBDIR="$ROOT_DIR/data/local-preview/$DB_NAME"
KEY_FILE="$ROOT_DIR/data/local-secrets/$DB_NAME/master.key"

export DB_URL="jdbc:postgresql://127.0.0.1:${CMS_LOCAL_PG_PORT:-5432}/$DB_NAME"
export DB_USERNAME="$DB_USER"
export CMS_METADATA_REDIS_HOST="${CMS_METADATA_REDIS_HOST-127.0.0.1}"
export CMS_METADATA_REDIS_PORT="${CMS_METADATA_REDIS_PORT:-6379}"
export CMS_AUTH_ENABLED="${CMS_AUTH_ENABLED:-false}"
export CMS_SECRET_MASTER_KEY=""
export CMS_SECRET_KEY_FILE="$KEY_FILE"
export CMS_PLUGIN_DIR="${CMS_PLUGIN_DIR:-$ROOT_DIR/plugins-dist}"
export CMS_DATA_ROOT="$ROOT_DIR/data"
export CMS_CONTENT_ROOT="$DATA_SUBDIR/content"
export CMS_RESOURCE_ROOT="$DATA_SUBDIR/resources"
export CMS_EBOOK_CONVERT="${CMS_EBOOK_CONVERT:-$ROOT_DIR/data/book-tools/calibre.app/Contents/MacOS/ebook-convert}"
export CMS_PDF_PYTHON="${CMS_PDF_PYTHON:-$ROOT_DIR/data/book-tools/pdf-venv/bin/python}"
export CMS_PDF_FONT="${CMS_PDF_FONT:-$ROOT_DIR/data/book-tools/fonts/NotoSansSC.ttf}"

cleanup() {
  kill "${BACKEND_PID:-}" "${FRONTEND_PID:-}" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

echo "==> 启动后端开发进程（classpath + DevTools 自动重载）：http://127.0.0.1:${BACKEND_PORT}（库：${DB_NAME}）"
mvn -pl backend spring-boot:run -Dspring-boot.run.arguments="--server.address=127.0.0.1 --server.port=${BACKEND_PORT}" &
BACKEND_PID=$!

echo "==> 启动前端 Vite 开发服务（HMR 热更新）：http://127.0.0.1:${FRONTEND_PORT}"
GRAPH01C_BACKEND="http://127.0.0.1:${BACKEND_PORT}" \
GRAPH01C_WS="ws://127.0.0.1:${BACKEND_PORT}" \
  npm --prefix frontend run dev -- --host 127.0.0.1 --port "${FRONTEND_PORT}" --strictPort &
FRONTEND_PID=$!

wait "$BACKEND_PID" "$FRONTEND_PID"
