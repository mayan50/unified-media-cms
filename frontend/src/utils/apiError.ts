/**
 * 统一的 Axios 错误信息提取（DEV-04.1）— 用 unknown + 类型守卫替代 catch (e: any)。
 */
import { isAxiosError } from 'axios'

export interface ApiErrorInfo {
  status: number | null
  message: string
  runId: string | null
  /** 服务端已创建的作业；派发失败（503）时用它给出「查看这次运行」的入口。 */
  jobId: string | null
  code: string | null
}

/** Shared allowlisted AI extraction failures; never render an upstream error body. */
export function internetExtractionErrorKey(code: string | null): string | null {
  const name = code?.replace(/^AI_CAPABILITY_/, '')
  const known = ['CONFIGURATION', 'AUTHENTICATION', 'BILLING', 'UNSUPPORTED', 'RATE_LIMITED',
    'UNAVAILABLE', 'REJECTED', 'INVALID_RESPONSE', 'OUTPUT_LIMIT', 'EMPTY_RESPONSE',
    'CANCELLED', 'TIMEOUT', 'CONNECTION', 'INPUT_LIMIT', 'CLOSED']
  return name && known.includes(name) ? 'internetExtraction.errors.' + name : null
}

const SENSITIVE_MESSAGE_PATTERN =
  /\$secretRef|managed:[0-9a-f-]{36}|\benv:[A-Za-z_][A-Za-z0-9_]*|\bBearer\s+\S+|\bAuthorization\b|\b(api[ _-]?key|password|access[ _-]?key|secret[ _-]?key)\s*[:=]\s*\S+/i

/** Credential failures use an allowlisted code, never the raw server message. */
export function pluginCredentialErrorKey(e: unknown): string | null {
  if (!isAxiosError(e) || e.response?.status !== 503) return null
  const code = (e.response.data as { code?: unknown } | undefined)?.code
  switch (code) {
    case 'MASTER_KEY_UNAVAILABLE': return 'nodeDefaults.masterKeyUnavailable'
    case 'PERSISTENCE_FAILURE':
    case 'MISSING_MANAGED_SECRET': return 'nodeDefaults.secretStoreUnavailable'
    default: return null
  }
}

/** Only map recognized codes to local copy. Never display an upstream 5xx message. */
export function metadataSourceErrorKey(e: unknown): string | null {
  if (!isAxiosError(e) || e.response?.status !== 502) return null
  const code = (e.response.data as { code?: unknown } | undefined)?.code
  return metadataSourceCodeKey(code)
}

/** Shared allowlist for safe error responses and explicit connectivity observations. */
export function metadataSourceCodeKey(code: unknown): string | null {
  switch (code) {
    case 'REMOTE_ARTIFACT_FETCH_FAILED': return 'scrape.sourceFileFailed'
    case 'METADATA_SOURCE_REQUEST_FAILED': return 'scrape.sourceRequestFailed'
    case 'METADATA_SOURCE_TIMEOUT': return 'scrape.sourceTimeout'
    case 'METADATA_SOURCE_INVALID_RESPONSE': return 'scrape.sourceInvalidResponse'
    case 'METADATA_SOURCE_AUTHENTICATION': return 'scrape.sourceAuthentication'
    case 'METADATA_SOURCE_ACCESS_DENIED': return 'scrape.sourceAccessDenied'
    case 'METADATA_SOURCE_RATE_LIMITED': return 'scrape.sourceRateLimited'
    case 'METADATA_SOURCE_COOLDOWN': return 'scrape.sourceCooldown'
    case 'METADATA_SOURCE_UPSTREAM_UNAVAILABLE': return 'scrape.sourceServerUnavailable'
    case 'METADATA_SOURCE_INTERRUPTED': return 'scrape.sourceInterrupted'
    default: return null
  }
}

export function safeApiMessage(value: unknown, status: number | null, fallback: string): string {
  // 5xx / network errors are not a trusted display channel: upstream bodies may contain credentials.
  if (status === null || status >= 500) return fallback
  if (typeof value !== 'string' || !value.trim()) return fallback
  if (SENSITIVE_MESSAGE_PATTERN.test(value)) return fallback
  return value
}

export function extractApiError(e: unknown, fallback: string): ApiErrorInfo {
  if (isAxiosError(e)) {
    const status = e.response?.status ?? null
    const data = e.response?.data as { message?: unknown; runId?: unknown; jobId?: unknown; error?: unknown; code?: unknown } | undefined
    const message = safeApiMessage(data?.message, status, fallback)
    const runId = typeof data?.runId === 'string' ? data.runId : null
    const jobId = typeof data?.jobId === 'string' ? data.jobId : null
    // 业务错误码：旧契约用 error，稳定 DTO（如 CancelRunErrorResponse）用 code
    const code =
      typeof data?.error === 'string' && data.error ? data.error
        : typeof data?.code === 'string' && data.code ? data.code : null
    return { status, message, runId, jobId, code }
  }
  if (e instanceof Error) {
    return { status: null, message: safeApiMessage(e.message, null, fallback), runId: null, jobId: null, code: null }
  }
  return { status: null, message: fallback, runId: null, jobId: null, code: null }
}

export interface ReadFailureInfo {
  status: number | null
  notFound: boolean
  message: string
}

/**
 * 仅在服务端明确返回 404（不存在）或归属校验不符（跨批次）时才允许回退，
 * 鉴权（401/403）、限流（429）、服务异常（5xx）与网络超时均保留当前选择并给出具体原因。
 */
export function isRunMissingOrWrongJob(status: number | null, wrongJob: boolean): boolean {
  return wrongJob || status === 404
}

/**
 * 统一读取失败原因分类（B03）：区分不存在（404）、鉴权（401/403）、限流（429）、
 * 服务异常（5xx）与网络连接失败，不泄漏敏感响应体。
 */
export function classifyReadFailure(
  e: unknown,
  t: (key: string, params?: Record<string, unknown>) => string,
  fallbackKey = 'processing.loadFailed',
): ReadFailureInfo {
  const info = extractApiError(e, '')
  const status = info.status
  if (status === 404) {
    return { status: 404, notFound: true, message: info.message || t('workshop.notFound') }
  }
  if (status === 401 || status === 403) {
    return { status, notFound: false, message: info.message || t('readFailure.auth') }
  }
  if (status === 429) {
    return { status: 429, notFound: false, message: info.message || t('readFailure.rateLimited') }
  }
  if (status !== null && status >= 500) {
    return { status, notFound: false, message: t('readFailure.serviceUnavailable', { status }) }
  }
  if (status === null) {
    return { status: null, notFound: false, message: t('readFailure.network') }
  }
  return { status, notFound: false, message: info.message || t(fallbackKey) }
}
