#!/usr/bin/env bash
set -euo pipefail

task_project_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$task_project_dir"
task_mode="${1:-native}"
if [[ "$task_mode" != "native" && "$task_mode" != "--docker-db" ]]; then
  echo "用法：$0 [--docker-db]；默认复用本机 PostgreSQL，不创建、迁移或删除数据库。" >&2
  exit 1
fi

if [[ "$task_mode" == "--docker-db" ]]; then
  docker info >/dev/null 2>&1 || { echo "请先启动 Docker Desktop。" >&2; exit 1; }
  if docker container inspect unified-media-cms-db >/dev/null 2>&1; then
    task_db_password="$(docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' unified-media-cms-db | sed -n 's/^POSTGRES_PASSWORD=//p')"
  elif [[ -n "${CMS_DEV_DB_PASSWORD:-}" ]]; then
    task_db_password="$CMS_DEV_DB_PASSWORD"
  elif docker volume inspect unified-media-cms-postgres-data >/dev/null 2>&1; then
    echo "数据库卷仍在但容器不在；请提供原 CMS_DEV_DB_PASSWORD，数据卷不会被清空。" >&2
    exit 1
  else
    task_db_password="$(openssl rand -hex 24)"
  fi
  [[ -n "$task_db_password" ]] || { echo "数据库凭据不可用；数据未改动。" >&2; exit 1; }
  export CMS_DEV_DB_PASSWORD="$task_db_password"
  docker compose -p unified-media-cms-local -f compose.database.yml up -d
  unset CMS_DEV_DB_PASSWORD task_db_password
  echo "可选 Docker 数据库：127.0.0.1:56543（持久卷）。"
else
  task_pg_ready="$(command -v pg_isready || true)"
  if [[ -z "$task_pg_ready" && -x /opt/homebrew/opt/postgresql@18/bin/pg_isready ]]; then
    task_pg_ready=/opt/homebrew/opt/postgresql@18/bin/pg_isready
  fi
  [[ -n "$task_pg_ready" ]] || { echo "找不到 PostgreSQL 检查工具，请先启动本机数据库。" >&2; exit 1; }
  "$task_pg_ready" -h 127.0.0.1 -p "${CMS_LOCAL_PG_PORT:-5432}" >/dev/null ||
    { echo "本机 PostgreSQL 尚未就绪，请先启动；不会自动改用 Docker 数据库。" >&2; exit 1; }
  echo "复用本机 PostgreSQL：127.0.0.1:${CMS_LOCAL_PG_PORT:-5432}；数据库内容未改动。"
fi

# Local projects share the native Redis instance; never auto-create a Docker cache.
task_redis_cli="$(command -v redis-cli || true)"
task_redis_host="${CMS_METADATA_REDIS_HOST-127.0.0.1}"
task_redis_port="${CMS_METADATA_REDIS_PORT:-6379}"
if [[ -z "$task_redis_host" ]]; then
  echo "元数据缓存未配置，整理和搜索将直接读取来源。"
elif [[ -n "$task_redis_cli" ]] && [[ "$("$task_redis_cli" -h "$task_redis_host" -p "$task_redis_port" ping 2>/dev/null)" == PONG ]]; then
  echo "元数据缓存 Redis 可用：${task_redis_host}:${task_redis_port}。"
else
  echo "元数据缓存 Redis ${task_redis_host}:${task_redis_port} 暂不可用，整理和搜索将直接读取来源。"
fi
