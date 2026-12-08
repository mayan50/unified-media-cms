#!/usr/bin/env bash
# Real browser, Spring Boot and PostgreSQL run against generated local samples.
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
work="$(mktemp -d /tmp/umc-library-e2e.XXXXXX)"
db="umc_library_e2e_${work##*.}"
backend_port="${CMS_RL_E2E_BACKEND_PORT:-18107}"
frontend_port="${CMS_RL_E2E_FRONTEND_PORT:-5198}"
jar="$repo/backend/target/unified-media-cms-1.0.0-SNAPSHOT.jar"
dbuser="${IT_ADMIN_USERNAME:-$(whoami)}"
pg=(psql -X -w -h localhost -U "$dbuser")
export PGPASSWORD="${IT_ADMIN_PASSWORD:-}"
backend_pid=
frontend_pid=
db_created=
cleanup() {
  local result=$?
  for pid in "$frontend_pid" "$backend_pid"; do
    if [ -n "$pid" ]; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
  if [ -n "$db_created" ]; then
    "${pg[@]}" -d postgres -qc "DROP DATABASE \"$db\" WITH (FORCE)" || result=1
  fi
  if [ "$result" -eq 0 ]; then
    rm -rf "$work"
  else
    printf '验收未通过，日志与浏览器跟踪在 %s\n' "$work" >&2
  fi
  exit "$result"
}
trap cleanup EXIT

test -f "$jar" || { echo "请先构建后端：mvn -f backend/pom.xml -DskipTests package" >&2; exit 1; }
"${pg[@]}" -d postgres -qc "CREATE DATABASE \"$db\""
db_created=1

export RL_SOURCE_ROOT="$work/source" RL_META_ROOT="$work/library"
mkdir "$work/finished"
export CMS_D01_REAL_ROOT="$work/finished"
python3 - "$RL_SOURCE_ROOT" "$repo/frontend/tests/fixtures" <<'PY'
from pathlib import Path
from zipfile import ZipFile
import sys

source, fixtures = map(Path, sys.argv[1:])
group = source / "星海游侠"
for directory in ("50章TXT", "10卷PDF", "上下册EPUB"):
    (group / directory).mkdir(parents=True)
for chapter in range(1, 51):
    suffix = " 高清" if chapter == 3 else ""
    (group / "50章TXT" / f"第{chapter:02d}章{suffix}.txt").write_text(
        f"星海游侠\n\n第{chapter:02d}章\n星海游侠第{chapter:02d}章正文", encoding="utf-8")
for volume in range(1, 11):
    suffix = " 水印" if volume == 7 else ""
    pdf = (fixtures / "a09-jpx-scanned.pdf").read_bytes()
    (group / "10卷PDF" / f"第{volume}卷{suffix}.pdf").write_bytes(pdf + f"\n% Volume {volume}\n".encode())
for volume in ("上", "下"):
    with ZipFile(fixtures / "p2a-multi-anchor.epub") as original, ZipFile(group / "上下册EPUB" / f"{volume}册.epub", "w") as archive:
        for entry in original.infolist():
            data = original.read(entry)
            if entry.filename.endswith(".opf"):
                data = data.replace("多锚点目录夹具".encode(), "星海游侠".encode())
            archive.writestr(entry, data)
        archive.comment = f"{volume}册".encode()
novel = source / "孤城落日"
novel.mkdir()
(novel / "孤城落日.txt").write_text("孤城落日\n作者：测试作者\n\n第一章 孤城\n孤城落日正文内容。\n", encoding="utf-8")
comic = source / "漫游小册"
comic.mkdir()
with ZipFile(comic / "第01话.zip", "w") as archive:
    archive.writestr("chapter.txt", "漫画筛选样本")
PY

export GRAPH01C_BACKEND="http://127.0.0.1:$backend_port" GRAPH01C_WS="ws://127.0.0.1:$backend_port"
export RL_FRONTEND="http://127.0.0.1:$frontend_port"
export CMS_PDF_PYTHON="${CMS_PDF_PYTHON:-$repo/data/book-tools/pdf-venv/bin/python}"
export CMS_PDF_FONT="${CMS_PDF_FONT:-$repo/data/book-tools/fonts/NotoSansSC.ttf}"
DB_URL="jdbc:postgresql://localhost:5432/$db" DB_USERNAME="$dbuser" DB_PASSWORD="$PGPASSWORD" \
  java -jar "$jar" --server.address=127.0.0.1 --server.port="$backend_port" --spring.config.import= \
  --cms.plugin.dir="$repo/plugins-dist" --cms.security.secrets.master-key="$(openssl rand -base64 32)" \
  --cms.content.root="$work/content" --cms.resources.temporary-root="$work/temporary" \
  --cms.library.cache.root="$work/cache" --cms.metadata-cache.redis-host= \
  --cms.organizer.automation-enabled=false --cms.maintenance.enabled=false \
  --cms.conversions.refresh.enabled=false --cms.covers.refresh.enabled=false >"$work/backend.log" 2>&1 &
backend_pid=$!

wait_for() {
  local pid="$1" url="$2"
  for _ in $(seq 1 90); do
    kill -0 "$pid" 2>/dev/null || return 1
    if curl -fsS "$url" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  return 1
}
wait_for "$backend_pid" "$GRAPH01C_BACKEND/api/storage-nodes"
"${pg[@]}" -d "$db" -qc "UPDATE storage_nodes SET auto_switch_threshold = 0 WHERE provider_type = 'LOCAL'"
cd "$repo/frontend"
node node_modules/vite/bin/vite.js build --outDir "$work/frontend-dist" >"$work/frontend-build.log" 2>&1
node node_modules/vite/bin/vite.js preview --outDir "$work/frontend-dist" --host 127.0.0.1 \
  --strictPort --port "$frontend_port" >"$work/frontend.log" 2>&1 &
frontend_pid=$!
wait_for "$frontend_pid" "$RL_FRONTEND"
node node_modules/@playwright/test/cli.js test -c tests/configs/playwright.rl-library-real.config.ts --output "$work/browser" "$@"
