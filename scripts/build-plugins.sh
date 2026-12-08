#!/usr/bin/env bash
# 构建所有插件并聚合 JAR 到根目录 plugins-dist/
# 注意：不复制 original-*.jar / *-sources.jar / tests JAR；
#       传入 --sync-runtime 可将 backend/plugins/ 严格同步为本次构建结果。
set -euo pipefail

SYNC_RUNTIME=false
case "${1:-}" in
  "") ;;
  --sync-runtime) SYNC_RUNTIME=true ;;
  *) echo "Usage: $0 [--sync-runtime]" >&2; exit 2 ;;
esac

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> [1/3] pipeline-core: clean install"
mvn -f pipeline-core/pom.xml clean install

echo "==> [2/3] book-source-support: clean install"
mvn -f book-source-support/pom.xml clean install

echo "==> [3/3] plugins: clean package（聚合至 plugins-dist/）"
mvn -f plugins/pom.xml clean package

DIST_DIR="$ROOT_DIR/plugins-dist"
mkdir -p "$DIST_DIR"
# 聚合发生在整个 Reactor 打包完成后，确保复制的是 Shade 最终产物而非 package 阶段中间件。
# 该目录只含可再生成的发行物；先清掉旧 JAR，避免已删除/改名插件残留。
find "$DIST_DIR" -maxdepth 1 -type f -name '*.jar' -delete
# Only aggregate declared modules. A removed module can still have an ignored
# target/ directory; recursively collecting it would resurrect obsolete plugins.
plugin_module_count=0
while IFS= read -r plugin_module; do
  plugin_module_count=$((plugin_module_count + 1))
  find "$ROOT_DIR/plugins/$plugin_module/target" -maxdepth 1 -type f -name '*.jar' \
    ! -name 'original-*' ! -name '*-sources.jar' ! -name '*-tests.jar' \
    -exec cp {} "$DIST_DIR/" \;
done < <(sed -nE 's/^[[:space:]]*<module>([A-Za-z0-9_-]+)<\/module>[[:space:]]*$/\1/p' "$ROOT_DIR/plugins/pom.xml")
if [[ "$plugin_module_count" -eq 0 ]]; then
  echo "No declared plugin modules found; refusing an empty distribution." >&2
  exit 1
fi

echo "==> 插件 JAR 已聚合至: $ROOT_DIR/plugins-dist/"

if [[ "$SYNC_RUNTIME" == true ]]; then
  RUNTIME_DIR="$ROOT_DIR/backend/plugins"
  mkdir -p "$RUNTIME_DIR"
  # 运行目录只放可再生成 JAR；先清理可防止已删除/改名插件继续被 PF4J 加载。
  find "$RUNTIME_DIR" -maxdepth 1 -type f -name '*.jar' -delete
  plugin_jars=("$DIST_DIR"/*.jar)
  if [[ -e "${plugin_jars[0]}" ]]; then
    cp "${plugin_jars[@]}" "$RUNTIME_DIR/"
  fi
  echo "==> 运行时插件目录已同步至: $RUNTIME_DIR/"
else
  echo "    需要本地运行时请执行: ./scripts/build-plugins.sh --sync-runtime"
fi
