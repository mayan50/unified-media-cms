/**
 * 配置快照脱敏（DEV-04 / SEC-01A / SEC-01A.1）— 递归生成脱敏副本，不修改原始响应对象。
 * 前端是第二道保护；权威边界是后端服务端脱敏（SensitiveConfigSanitizer）。
 *
 * 键名大小写不敏感：只要包含 password / passwd / secret / token /
 * apikey / api_key / authorization / credential / cookie / accesstoken /
 * refreshtoken 之一，值统一显示为 ******。
 *
 * 结构化引用 {"$secretRef":"env:..."} 是"整个对象"层面的判定：只有当一个对象恰好一个
 * $secretRef 字段、且其值通过完整校验（scheme 语法 / 非空 reference / 最大长度 / 无控制字符）
 * 才是合法引用，才保留引用外壳。畸形引用、带额外字段的伪引用整体脱敏为 ******（与后端
 * SecretRef.fromMap/isSecretRef 规则一致）。前端不解析环境变量或 managed secret。
 *
 * 注意：$secretRef 键本身含关键字 "secret"，必须先整体判定对象是否为合法 secretRef，
 * 否则会被普通敏感键逻辑误伤。见 isLegalSecretRefObject。
 */
const SENSITIVE_KEYWORDS = [
  'password', 'passwd', 'secret', 'token', 'apikey', 'api_key',
  'authorization', 'credential',
  'cookie', 'accesstoken', 'refreshtoken',
] as const

// 结构化 secretRef 标记键（值形如 {"$secretRef":"env:X"}）
const SECRET_REF_KEY = '$secretRef'
// 与后端 SecretRef.MAX_REF_LENGTH 对齐
const SECRET_REF_MAX_LENGTH = 2048
// scheme 语法与后端一致：[a-zA-Z][a-zA-Z0-9_-]*
const SECRET_REF_SCHEME_RE = /^[a-zA-Z][a-zA-Z0-9_-]*$/
// 控制字符：\u0000-\u001f 与 \u007f（含换行/回车）
const SECRET_REF_CONTROL_RE = /[\u0000-\u001f\u007f]/

function isSensitiveKey(key: string): boolean {
  const lower = key.toLowerCase().replace(/_/g, '').replace(/-/g, '')
  return SENSITIVE_KEYWORDS.some(k => lower.includes(k))
}

/**
 * 判定 value 是否为合法 secretRef 对象（与后端 SecretRef.isSecretRef / fromMap 完全一致）：
 * 恰好一个 $secretRef 字段，且其字符串值通过完整校验。
 */
function isLegalSecretRefObject(value: unknown): value is Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value) || value instanceof Map) return false
  const src = value as Record<string, unknown>
  const keys = Object.keys(src)
  if (keys.length !== 1 || keys[0] !== SECRET_REF_KEY) return false
  const raw = src[SECRET_REF_KEY]
  if (typeof raw !== 'string') return false
  const v = raw
  if (v.length === 0 || v.length > SECRET_REF_MAX_LENGTH) return false
  const colon = v.indexOf(':')
  if (colon <= 0) return false
  const scheme = v.slice(0, colon)
  const reference = v.slice(colon + 1)
  if (!SECRET_REF_SCHEME_RE.test(scheme)) return false
  if (reference.length === 0) return false
  if (SECRET_REF_CONTROL_RE.test(reference)) return false
  return true
}

/**
 * 引用候选对象判定（SEC-01B.1）：任意对象只要含有 $secretRef 键就是候选——
 * 合法精确结构保留完整外壳；畸形/额外字段/类型错误一律整体脱敏为 ******，
 * 绝不只遮盖 $secretRef 后继续暴露其他字段（与后端 SensitiveConfigSanitizer 一致）。
 */
function isSecretRefCandidate(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
    && !(value instanceof Map)
    && Object.prototype.hasOwnProperty.call(value, SECRET_REF_KEY)
}

/** 保留合法 secretRef 的引用外壳；畸形/额外字段候选对象整体脱敏为占位符。 */
function redactSecretRefValue(value: unknown): unknown {
  // 先做"整个对象"的完整判定（先于任何普通敏感键遍历）
  if (isLegalSecretRefObject(value)) {
    const src = value as Record<string, unknown>
    // 只保留引用外壳（值本身是引用标识，不解析、不展示密钥）
    const out: Record<string, unknown> = {
      [SECRET_REF_KEY]: src[SECRET_REF_KEY],
    }
    return out
  }
  return '******'
}

export function sanitizeConfig(value: unknown, depth = 0): unknown {
  if (depth > 12) return '…' // 防御超深嵌套
  if (value === null || value === undefined) return value
  // 顶层候选对象（SEC-01B.1）：含 $secretRef 的对象先整体判定，畸形整体脱敏
  if (isSecretRefCandidate(value)) return redactSecretRefValue(value)
  if (Array.isArray(value)) return value.map(v => sanitizeConfig(v, depth + 1))
  if (value instanceof Map) {
    const out: Record<string, unknown> = {}
    value.forEach((v, k) => {
      const key = String(k)
      // 值是一个整体对象且是合法 secretRef → 保留外壳；否则按普通键处理（含敏感键兜底）
      out[key] = isSecretRefCandidate(v) ? redactSecretRefValue(v) : (isSensitiveKey(key) ? redactSecretRefValue(v) : sanitizeConfig(v, depth + 1))
    })
    return out
  }
  if (typeof value === 'object') {
    const src = value as Record<string, unknown>
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(src)) {
      out[k] = isSecretRefCandidate(v) ? redactSecretRefValue(v) : (isSensitiveKey(k) ? redactSecretRefValue(v) : sanitizeConfig(v, depth + 1))
    }
    return out
  }
  return value
}