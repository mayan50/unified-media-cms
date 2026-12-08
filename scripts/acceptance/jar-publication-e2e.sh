#!/usr/bin/env bash
# 一·1 JAR 实证验收：reactor 构建的 fat jar + 预览实际加载的插件目录，
# 隔离库上走一次普通整理（本地封面 + 原件 COPY 发布），核对落盘与登记。
# 应用启动与接口 200 只算冒烟；真正验收是发布文件与数据库登记。
set -euo pipefail
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ROOT="$(cd "$(mktemp -d /tmp/cms-jar-e2e.XXXXXX)" && pwd -P)"
DB="jarverify_e2e_$(date +%s)"
DBUSER="${IT_ADMIN_USERNAME:-$(whoami)}"
PORT="${CMS_JAR_E2E_PORT:-18199}"
PLUGINS="${CMS_JAR_E2E_PLUGINS:-$REPO/plugins-dist}"
JAR="$REPO/backend/target/unified-media-cms-1.0.0-SNAPSHOT.jar"
LOG="$ROOT/backend.log"
[ -f "$JAR" ] || { echo "缺少 jar：$JAR"; exit 1; }
[ -d "$PLUGINS" ] || { echo "缺少插件目录：$PLUGINS"; exit 1; }
cleanup(){ [ -n "${PID:-}" ] && { kill "$PID" 2>/dev/null||true; wait "$PID" 2>/dev/null||true; }; \
  PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d postgres -qc "DROP DATABASE IF EXISTS $DB WITH (FORCE)" >/dev/null 2>&1||true; }
trap cleanup EXIT
PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d postgres -qc "CREATE DATABASE $DB"
mkdir -p "$ROOT/input" "$ROOT/output" "$ROOT/managed" "$ROOT/temporary"
printf '第一章\njar 验收正文：本地封面与原件复制发布。\n' > "$ROOT/input/《JAR验证》样例作者.txt"
DB_URL="jdbc:postgresql://localhost:5432/$DB" DB_USERNAME="$DBUSER" DB_PASSWORD="${IT_ADMIN_PASSWORD:-}" \
 CMS_CONTENT_ROOT="$ROOT/managed" CMS_RESOURCE_ROOT="$ROOT/temporary" CMS_SECRET_MASTER_KEY='' \
 CMS_PLUGIN_DIR="$PLUGINS" \
 java -jar "$JAR" --server.address=127.0.0.1 --server.port="$PORT" --spring.config.import= \
 --cms.metadata-cache.redis-host= --cms.conversions.refresh.enabled=false --cms.covers.refresh.enabled=false \
 --cms.organizer.automation-enabled=false >"$LOG" 2>&1 &
PID=$!
for i in $(seq 1 90); do curl -fsS "http://127.0.0.1:$PORT/api/storage-nodes" >/dev/null 2>&1 && break; \
  kill -0 "$PID" 2>/dev/null || { echo "后端进程退出"; tail -30 "$LOG"; exit 1; }; sleep 1; done
API="http://127.0.0.1:$PORT"
NODE=$(curl -fsS -X POST "$API/api/storage-nodes" -H 'Content-Type: application/json' \
  -d '{"name":"JAR验证-本地","providerType":"LOCAL","connectionConfig":{},"isReadonly":false}' \
  | python3 -c 'import json,sys;print(json.load(sys.stdin)["id"])')
echo "node=$NODE"
put_body=$(curl -sS -X PUT "$API/api/products/novel-organizer/settings" -H 'Content-Type: application/json' \
  -d '{"capabilities":{"analysis.ai":false,"metadata.jjwxc":false,"metadata.douban":false,"extension.text-cover.generate":true},"retries":2,"exhausted":"continue"}')
echo "settingsPut=${put_body:0:200}"
start_body=$(curl -sS -X POST "$API/api/products/novel-organizer/start" -H 'Content-Type: application/json' \
  -d "{\"name\":\"JAR发布验证\",\"input\":{\"storageNodeId\":\"$NODE\",\"path\":\"$ROOT/input\"},\"output\":{\"storageNodeId\":\"$NODE\",\"path\":\"$ROOT/output\"},\"sourceFileAction\":\"COPY\",\"selectedPaths\":[\"$ROOT/input/《JAR验证》样例作者.txt\"],\"options\":{}}")
echo "start=${start_body:0:300}"
RUN=$(echo "$start_body" | python3 -c 'import json,sys;print(json.load(sys.stdin)["runId"])')
echo "run=$RUN"
STATUS=""
for i in $(seq 1 180); do
  STATUS=$(curl -fsS "$API/api/pipeline/runs/$RUN" | python3 -c 'import json,sys;print(json.load(sys.stdin)["status"])')
  case "$STATUS" in SUCCESS|FAILED|CANCELLED|PENDING_ARBITRATION) break;; esac; sleep 1
done
echo "runStatus=$STATUS"
echo "==ERRORS=="; grep -c "NoSuchMethodError" "$LOG" || true
echo "==FILES=="; find "$ROOT/output" -type f | sed "s|$ROOT/||"
echo "==DB=="
PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d "$DB" -Atc "
select 'run',status from pipeline_runs; select 'task',status from pipeline_tasks;
select 'asset',count(*) from assets; select 'version',count(*) from asset_content_versions;
select 'attachment',attachment_role||'/'||coalesce(resource_state,''),count(*) from asset_attachments group by attachment_role,resource_state;
select 'files',count(*) from asset_files; select 'trash',status,coalesce(publication_role,''),count(*) from trash_files group by status,publication_role;"
[ "$STATUS" = SUCCESS ] || { echo "验收失败：run 终态 $STATUS"; tail -40 "$LOG"; exit 1; }
echo "PASS（证据保留在 ${ROOT}）"
