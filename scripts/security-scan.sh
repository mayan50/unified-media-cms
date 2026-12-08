#!/usr/bin/env bash
# SEC-01 安全扫描（启发式辅助工具，SEC-01C.4A 修正）
#
# 重要语义：
# - 这是**启发式辅助扫描**，只能发现常见格式的意外泄漏；通过扫描**不能证明**系统绝对安全。
# - 不按整行关键词豁免（fixture/example/< 等）：真实密钥即使出现在含这些词的行上也必须报出。
# - 测试 fixture 应设计为不匹配真实凭证格式（如 sk- 前缀），而不是靠关键词豁免。
# - 只读：不修改任何文件。输出只显示文件与行号 + 规则名（截断内容，避免回显密钥）。
# - Git 历史中的旧凭证不在本脚本范围：发现后仍需服务器端轮换。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

VIOLATIONS=0

# 单条规则：label + egrep 正则。
# 每条命中输出 "文件:行号 [规则]"（不回显行内容，防止把密钥打印出来）。
check() {
  local label="$1"; shift
  local pattern="$1"; shift
  local hits
  local pathspecs=(-- . ':(exclude)*security-scan.sh')
  # 调用方可为某条规则追加精确 pathspec 排除；这不会影响其他安全规则。
  # 仅用于必须包含危险字面量才能验证拒绝逻辑的安全测试。
  if [ "$#" -gt 0 ]; then
    pathspecs+=("$@")
  fi
  # 排除：本脚本自身（正则定义自命中）、.env.example 的空值/固定占位行
  hits=$(git grep -nIE "$pattern" "${pathspecs[@]}" \
    | grep -vE '^\.env\.example:[0-9]+:[A-Z_]+=$' \
    | grep -vE '^\.env\.example:[0-9]+:.*(change-me|<)' \
    || true)
  if [ -n "$hits" ]; then
    echo "❌ [$label]"
    echo "$hits" | cut -d: -f1-2 | sed 's/^/    /' | head -15
    VIOLATIONS=$((VIOLATIONS + 1))
  else
    echo "✅ [$label]"
  fi
}

echo "==> SEC-01 安全扫描（启发式，工作树 Git 跟踪文件）"

# 1. OpenAI 风格 API Key（sk- + 20 位以上）
check "OpenAI 风格 API Key" 'sk-[A-Za-z0-9]{20,}'

# 2. Google 风格 API Key
check "Google 风格 API Key" 'AIza[A-Za-z0-9_-]{30,}'

# 3. URL 内嵌账号密码（user:pass@host）
check "URL 内嵌凭证" 'https?://[^/@\s"'"'"']+:[^/@\s"'"'"']+@'

# 4. 明文 password/passwd/apiKey/token/cookie 赋值（值非空、非 ${...} 注入、非空串）
#    匹配 yml/properties/java/ts/vue 等常见写法；${ENV} 与 ""/'' 视为安全注入
check "明文凭据赋值" '(password|passwd|apiKey|api_key|token|cookie)["'"'"']?[[:space:]]*[:=][[:space:]]*["'"'"'][A-Za-z0-9+/_-]{8,}["'"'"']'

# 5. JWT 字面量（三段 base64url）
check "JWT 字面量" 'eyJ[A-Za-z0-9_-]{20,}\.eyJ[A-Za-z0-9_-]{20,}\.'

# 6. RFC1918 内网地址（排除 127.0.0.1 / 0.0.0.0）
check "内网地址" '(192\.168\.[0-9]+\.[0-9]+|10\.[0-9]+\.[0-9]+\.[0-9]+|172\.(1[6-9]|2[0-9]|3[01])\.[0-9]+\.[0-9]+)' \
  ':(exclude)backend/src/test/java/com/unifiedmedia/cms/pipeline/executor/strategies/HttpTransferStrategyTest.java' \
  ':(exclude)backend/src/test/java/com/unifiedmedia/cms/pipeline/fetch/RemoteArtifactDownloaderTest.java' \
  ':(exclude)backend/src/test/java/com/unifiedmedia/cms/pipeline/fetch/RemoteArtifactFetchPolicyTest.java'

# 7. 个人绝对路径（/Users/任意用户名/，不限大小写字符集）
check "个人绝对路径" '/Users/[^/]+/'

# 8. 针对绝对路径的危险删除命令
check "危险删除命令" 'rm -rf[[:space:]]+/(Users|home|etc|var|usr)'

if [ "$VIOLATIONS" -eq 0 ]; then
  echo "==> 扫描完成：未发现疑似真实格式凭证（启发式，不能证明绝对安全）"
else
  echo "==> 发现 $VIOLATIONS 类疑似问题（仅报告位置，人工复核）"
  exit 1
fi
