#!/usr/bin/env bash
# 只读检查当前 Git 跟踪文件的仓库卫生状态；不扫描 Git 历史或未跟踪本地数据。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT_PATH="$SCRIPT_DIR/$(basename "${BASH_SOURCE[0]}")"
DEFAULT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="${HYGIENE_ROOT:-$DEFAULT_ROOT}"

check_repo() {
  local root="$1"
  local violations=0
  local tracked hits home_hits personal_pattern

  cd "$root"
  if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo "❌ 不是 Git 工作树: $root"
    return 2
  fi

  tracked="$(git ls-files)"

  report_path_hits() {
    local label="$1"
    local value="$2"
    if [ -n "$value" ]; then
      echo "❌ [$label]"
      printf '%s\n' "$value" | sed 's/^/    /'
      violations=$((violations + 1))
    else
      echo "✅ [$label]"
    fi
  }

  hits="$(printf '%s\n' "$tracked" | grep -E '(^|/)(target|dist|node_modules|test-results|playwright-report)/|^plugins-dist/|^backend/plugins/|^plugins/[^/]+/dist/' || true)"
  report_path_hits "生成目录未被跟踪" "$hits"

  hits="$(printf '%s\n' "$tracked" | grep -Ei '\.(jar|class)$' || true)"
  report_path_hits "JAR / class 未被跟踪" "$hits"

  hits="$(printf '%s\n' "$tracked" | grep -Ei '(^|/)(cms\.db|[^/]+\.(db|sqlite|sqlite3))$' || true)"
  report_path_hits "数据库文件未被跟踪" "$hits"

  hits="$(printf '%s\n' "$tracked" | grep -Ei '(^|/)media-storage/|\.(epub|mobi|azw|azw3|cbz|cbr|mp4|mkv|avi|mov|mp3|flac|wav|m4a|pdf)$' | grep -Ev '^frontend/tests/fixtures/(p2a-multi-anchor\.epub|p2a-encrypted\.pdf)$' || true)"
  report_path_hits "媒体 / 电子书运行文件未被跟踪" "$hits"

  hits="$(printf '%s\n' "$tracked" | grep -E '(^|/)\.env($|\.)' | grep -vE '(^|/)\.env\.example$' || true)"
  report_path_hits "真实 .env 未被跟踪" "$hits"

  # 个人绝对路径只输出文件名，不回显命中行。/home/example/ 是安全测试专用虚构路径。
  personal_pattern='/''Users/[^/]+/|[A-Za-z]:\\Users\\[^\\]+\\'
  hits="$(git grep -IlE "$personal_pattern" -- . \
    ':(exclude)scripts/repository-hygiene-check.sh' ':(exclude)scripts/security-scan.sh' 2>/dev/null || true)"
  home_hits="$(git grep -nIE '/home/[^/]+/' -- . \
    ':(exclude)scripts/repository-hygiene-check.sh' ':(exclude)scripts/security-scan.sh' 2>/dev/null \
    | grep -v '/home/example/' | cut -d: -f1 | sort -u || true)"
  if [ -n "$home_hits" ]; then
    hits="$(printf '%s\n%s\n' "$hits" "$home_hits" | sed '/^$/d' | sort -u)"
  fi
  report_path_hits "无明显个人绝对路径" "$hits"

  if [ "$violations" -ne 0 ]; then
    echo "==> 仓库卫生检查失败：$violations 类异常"
    return 1
  fi
  echo "==> 仓库卫生检查通过"
}

self_test() {
  local tmp
  tmp="$(mktemp -d "${TMPDIR:-/tmp}/umc-hygiene.XXXXXX")"
  trap 'rm -rf "$tmp"' EXIT INT TERM

  git -C "$tmp" init -q
  mkdir -p "$tmp/docs/reference/screenshots/graph01c" "$tmp/backend/src/test/fixtures"
  printf 'EXAMPLE_KEY=\n' > "$tmp/.env.example"
  printf 'png-fixture\n' > "$tmp/docs/reference/screenshots/graph01c/example.png"
  printf 'synthetic fixture\n' > "$tmp/backend/src/test/fixtures/example.txt"
  git -C "$tmp" add .

  HYGIENE_ROOT="$tmp" bash "$SCRIPT_PATH" --check-only >/dev/null

  mkdir -p "$tmp/target"
  printf 'x\n' > "$tmp/target/leak.class"
  git -C "$tmp" add -f target/leak.class
  if HYGIENE_ROOT="$tmp" bash "$SCRIPT_PATH" --check-only >/dev/null 2>&1; then
    echo "❌ self-test: 未识别跟踪的 target/class"
    return 1
  fi
  git -C "$tmp" rm -q --cached target/leak.class
  rm -f "$tmp/target/leak.class"

  mkdir -p "$tmp/src"
  printf '/home/private-user/private/file.txt\n' > "$tmp/src/personal-path.txt"
  git -C "$tmp" add src/personal-path.txt
  if HYGIENE_ROOT="$tmp" bash "$SCRIPT_PATH" --check-only >/dev/null 2>&1; then
    echo "❌ self-test: 未识别个人绝对路径"
    return 1
  fi

  rm -rf "$tmp"
  trap - EXIT INT TERM
  echo "✅ repository-hygiene-check self-test passed"
}

case "${1:-}" in
  --self-test)
    self_test
    ;;
  ""|--check-only)
    check_repo "$ROOT_DIR"
    ;;
  *)
    echo "Usage: $0 [--self-test|--check-only]" >&2
    exit 2
    ;;
esac
