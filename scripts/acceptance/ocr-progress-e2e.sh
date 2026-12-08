#!/usr/bin/env bash
# FIX-01 最终验收·流程二：OCR 页级进度——合成扫描 PDF（纯图无文字层）经
# 实际 format-converter 插件与普通整理入口，运行期 /detail 实时读到页进度，
# 重复读取（刷新）数值不回退，完成后进度清空、终态与登记正常。
# 隔离一次性 PG + fat jar + plugins-dist（含 storage-115 等 26 插件，全程零真实 115）。
set -euo pipefail
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ROOT="$(cd "$(mktemp -d /tmp/cms-ocr-e2e.XXXXXX)" && pwd -P)"
DB="ocr_e2e_$(date +%s)"
DBUSER="${IT_ADMIN_USERNAME:-$(whoami)}"
PORT="${CMS_OCR_E2E_PORT:-18198}"
PLUGINS="${CMS_JAR_E2E_PLUGINS:-$REPO/plugins-dist}"
JAR="$REPO/backend/target/unified-media-cms-1.0.0-SNAPSHOT.jar"
PDFPY="${CMS_PDF_PYTHON:-$REPO/data/book-tools/pdf-venv/bin/python}"
FONT="$REPO/data/book-tools/fonts/NotoSansSC.ttf"
LOG="$ROOT/backend.log"
PROGRESS_LOG="$ROOT/progress-observed.log"
[ -f "$JAR" ] || { echo "缺少 jar：$JAR"; exit 1; }
[ -d "$PLUGINS" ] || { echo "缺少插件目录：$PLUGINS"; exit 1; }
[ -x "$PDFPY" ] || { echo "缺少 OCR python：$PDFPY"; exit 1; }
cleanup(){ [ -n "${PID:-}" ] && { kill "$PID" 2>/dev/null||true; wait "$PID" 2>/dev/null||true; }; \
  PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d postgres -qc "DROP DATABASE IF EXISTS $DB WITH (FORCE)" >/dev/null 2>&1||true; }
trap cleanup EXIT
PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d postgres -qc "CREATE DATABASE $DB"
mkdir -p "$ROOT/input" "$ROOT/output" "$ROOT/managed" "$ROOT/temporary"

# 合成扫描 PDF：6 页纯图（Arial 渲染，无文字层），每页两三行可识别文本。
"$PDFPY" - "$ROOT/input" <<'PYGEN'
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
out = Path(sys.argv[1]); pages = []
font = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial.ttf", 64)
for i in range(6):
    img = Image.new("RGB", (1240, 1754), "white")
    d = ImageDraw.Draw(img)
    y = 300
    for line in (f"Chapter {i + 1}", f"The scanned page {i + 1} of six.", "OCR acceptance fixture line."):
        d.text((150, y), line, fill="black", font=font); y += 130
    pages.append(img)
pages[0].save(out / "scan-acceptance-book.pdf", save_all=True, append_images=pages[1:], resolution=150.0)
print("generated", out / "scan-acceptance-book.pdf")
PYGEN

DB_URL="jdbc:postgresql://localhost:5432/$DB" DB_USERNAME="$DBUSER" DB_PASSWORD="${IT_ADMIN_PASSWORD:-}" \
 CMS_CONTENT_ROOT="$ROOT/managed" CMS_RESOURCE_ROOT="$ROOT/temporary" CMS_SECRET_MASTER_KEY='' \
 CMS_PLUGIN_DIR="$PLUGINS" CMS_PDF_PYTHON="$PDFPY" CMS_PDF_FONT="$FONT" \
 java -jar "$JAR" --server.address=127.0.0.1 --server.port="$PORT" --spring.config.import= \
 --cms.metadata-cache.redis-host= --cms.conversions.refresh.enabled=false --cms.covers.refresh.enabled=false \
 --cms.organizer.automation-enabled=false >"$LOG" 2>&1 &
PID=$!
for i in $(seq 1 90); do curl -fsS "http://127.0.0.1:$PORT/api/storage-nodes" >/dev/null 2>&1 && break; \
  kill -0 "$PID" 2>/dev/null || { echo "后端进程退出"; tail -30 "$LOG"; exit 1; }; sleep 1; done
API="http://127.0.0.1:$PORT"
NODE=$(curl -fsS -X POST "$API/api/storage-nodes" -H 'Content-Type: application/json' \
  -d '{"name":"OCR验证-本地","providerType":"LOCAL","connectionConfig":{},"isReadonly":false}' \
  | python3 -c 'import json,sys;print(json.load(sys.stdin)["id"])')
curl -sS -X PUT "$API/api/products/novel-organizer/settings" -H 'Content-Type: application/json' \
  -d '{"capabilities":{"analysis.ai":false,"metadata.jjwxc":false,"metadata.douban":false,"extension.text-cover.generate":true},"retries":2,"exhausted":"continue"}' >/dev/null
start_body=$(curl -sS -X POST "$API/api/products/novel-organizer/start" -H 'Content-Type: application/json' \
  -d "{\"name\":\"OCR进度验证\",\"input\":{\"storageNodeId\":\"$NODE\",\"path\":\"$ROOT/input\"},\"output\":{\"storageNodeId\":\"$NODE\",\"path\":\"$ROOT/output\"},\"sourceFileAction\":\"COPY\",\"selectedPaths\":[\"$ROOT/input/scan-acceptance-book.pdf\"],\"options\":{}}")
RUN=$(echo "$start_body" | python3 -c 'import json,sys;print(json.load(sys.stdin)["runId"])')
echo "run=$RUN"

TASK=""
for i in $(seq 1 60); do
  TASK=$(PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d "$DB" -Atc "select id from pipeline_tasks where run_id='$RUN' limit 1")
  [ -n "$TASK" ] && break; sleep 0.5
done
[ -n "$TASK" ] || { echo "任务行未创建"; tail -30 "$LOG"; exit 1; }
echo "task=$TASK"

# 运行期轮询 /detail：记录每次读到的 readingProgress（页数推进），
# 并在同一时刻连续二次读取核对「刷新读回」不回退。
saw_mid=0; saw_clear=0; refresh_readback=0
last=""
for i in $(seq 1 240); do
  snap(){ curl -fsS "$API/api/pipeline/tasks/$TASK/detail" | python3 -c '
import json,sys
d=json.load(sys.stdin)["task"]; o=d.get("organizationOutcome") or {}
p=o.get("readingProgress")
print(json.dumps({"status":d.get("status"),"progress":p}))'; }
  row=$(snap)
  if [ "$i" -lt 240 ] && [ "$row" != "$last" ]; then echo "$(date +%H:%M:%S.%N | cut -c1-12) $row" >>"$PROGRESS_LOG"; fi
  last="$row"
  p=$(echo "$row" | python3 -c 'import json,sys;print((json.load(sys.stdin)["progress"] or {}).get("completedPages",""))')
  st=$(echo "$row" | python3 -c 'import json,sys;print(json.load(sys.stdin)["status"])')
  if [ -n "$p" ] && [ "$p" != "" ]; then
    saw_mid=1
    second=$(snap)
    p2=$(echo "$second" | python3 -c 'import json,sys;q=(json.load(sys.stdin)["progress"] or {}).get("completedPages");print(q if q is not None else -1)')
    p2=${p2:--1}
    if [ "$p2" -ge "$p" ] 2>/dev/null; then refresh_readback=1; fi
  fi
  case "$st" in SUCCESS|FAILED|CANCELLED|PENDING_ARBITRATION) break;; esac
  sleep 0.3
done
echo "==progress-observed=="; cat "$PROGRESS_LOG" 2>/dev/null || echo "(无中间观测)"
STATUS=$(curl -fsS "$API/api/pipeline/runs/$RUN" | python3 -c 'import json,sys;print(json.load(sys.stdin)["status"])')
FINAL=$(curl -fsS "$API/api/pipeline/tasks/$TASK/detail" | python3 -c '
import json,sys
d=json.load(sys.stdin)["task"]; o=d.get("organizationOutcome") or {}
print(d.get("status"), "progress=" + ("present" if o.get("readingProgress") else "cleared"), "information=" + ("yes" if o.get("information") else "no"))')
echo "runStatus=$STATUS taskFinal=$FINAL"
echo "==ERRORS=="; grep -c "NoSuchMethodError\|ERROR" "$LOG" || true
echo "==FILES=="; find "$ROOT/output" -type f | sed "s|$ROOT/||"
echo "==DB=="
PGPASSWORD="${IT_ADMIN_PASSWORD:-}" psql -h localhost -U "$DBUSER" -d "$DB" -Atc "
select 'run',status from pipeline_runs; select 'task',status from pipeline_tasks;
select 'asset',count(*) from assets; select 'version',count(*) from asset_content_versions;
select 'attachment',attachment_role||'/'||coalesce(resource_state,''),count(*) from asset_attachments group by attachment_role,resource_state;
select 'files',count(*) from asset_files; select 'trash',status,coalesce(publication_role,''),count(*) from trash_files group by status,publication_role;"
[ "$STATUS" = SUCCESS ] || { echo "验收失败：run 终态 $STATUS"; tail -40 "$LOG"; exit 1; }
[ "$saw_mid" = 1 ] || { echo "验收失败：运行期未读到任何页进度"; exit 1; }
[ "$refresh_readback" = 1 ] || { echo "验收失败：刷新未读回已保存进度"; exit 1; }
echo "$FINAL" | grep -q "progress=cleared" || { echo "验收失败：完成后进度未清空"; exit 1; }
echo "$FINAL" | grep -q "information=yes" || { echo "验收失败：完成后无正常结果展示"; exit 1; }
echo "PASS（证据保留在 ${ROOT}）"
