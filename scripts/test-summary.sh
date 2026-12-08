#!/usr/bin/env bash
# Surefire 测试统计（SEC-01C.4A.2 / WEB-02A.1）
#
# 用途：从各模块 target/surefire-reports/TEST-*.xml 汇总 tests/failures/errors/skipped。
#
# ⚠️ 统计口径：
#   1. 只读取 Surefire XML（testsuite 根元素属性），与控制台输出互为印证；
#   2. XML 是"最近一次该模块测试执行"的产物——应在 clean/全量 check 后立刻使用；
#      定向测试会用单类结果覆盖模块报告，此时统计不代表完整构建；
#   3. @Nested 嵌套测试类：Surefire 顶层类 XML 计 0、每个嵌套类各出一份 XML，
#      按文件求和即为真实总数（不重复、不遗漏）；
#   4. 无报告的 Reactor 模块显式显示"无报告"，不计入总数；
#   5. XML 损坏或统计到 failure/error 时非零退出，不允许静默少算。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

MODULES=(
  pipeline-core
  backend
)

# plugins 是聚合目录：以子模块 pom.xml 为清单，即使无测试也要显示。
for pom in plugins/*/pom.xml; do
  [[ -f "$pom" ]] || continue
  dir="${pom%/pom.xml}"
  MODULES+=("$dir")
done

GRAND_TESTS=0; GRAND_FAIL=0; GRAND_ERR=0; GRAND_SKIP=0
REPORTED=0

printf '%-28s %8s %9s %7s %8s\n' "MODULE" "TESTS" "FAILURES" "ERRORS" "SKIPPED"
printf '%s\n' "$(printf '%.0s-' {1..70})"

for mod in "${MODULES[@]}"; do
  reports="$ROOT_DIR/$mod/target/surefire-reports"
  tests=0; fail=0; err=0; skip=0
  if compgen -G "$reports/TEST-*.xml" > /dev/null; then
    # 用 python 精确解析 XML 属性（避免 grep/awk 对属性顺序的脆弱性）
    summary="$(python3 - "$reports" <<'PYEOF'
import glob, sys
import xml.etree.ElementTree as ET
t = f = e = s = 0
files = glob.glob(sys.argv[1] + "/TEST-*.xml")
for fp in files:
    root = ET.parse(fp).getroot()
    if root.tag.rsplit("}", 1)[-1] != "testsuite":
        raise ValueError(f"unexpected XML root in {fp}")
    attrs = ("tests", "failures", "errors", "skipped")
    if any(root.get(name) is None for name in attrs):
        raise ValueError(f"missing Surefire counters in {fp}")
    t += int(root.get("tests"))
    f += int(root.get("failures"))
    e += int(root.get("errors"))
    s += int(root.get("skipped"))
print(t, f, e, s)
PYEOF
)"
    read -r tests fail err skip <<< "$summary"
    REPORTED=$((REPORTED + 1))
    GRAND_TESTS=$((GRAND_TESTS + tests))
    GRAND_FAIL=$((GRAND_FAIL + fail))
    GRAND_ERR=$((GRAND_ERR + err))
    GRAND_SKIP=$((GRAND_SKIP + skip))
    printf '%-28s %8s %9s %7s %8s\n' "$mod" "$tests" "$fail" "$err" "$skip"
  else
    printf '%-28s %8s\n' "$mod" "无报告"
  fi
done

printf '%s\n' "$(printf '%.0s-' {1..70})"
if [[ "$REPORTED" -eq 0 ]]; then
  echo "TOTAL: 无任何 Surefire 报告（先执行 mvn test 或 ./scripts/check.sh）"
  exit 0
fi
printf '%-28s %8s %9s %7s %8s\n' "TOTAL（$REPORTED 个有报告模块）" "$GRAND_TESTS" "$GRAND_FAIL" "$GRAND_ERR" "$GRAND_SKIP"

if [[ "$GRAND_FAIL" -ne 0 || "$GRAND_ERR" -ne 0 ]]; then
  exit 1
fi
