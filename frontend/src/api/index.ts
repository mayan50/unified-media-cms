import axios from 'axios'
import { getAcceptLanguage } from '../locales'
import i18n from '../locales'
import { safeApiMessage } from '../utils/apiError'

export function readCsrfToken(): string | null {
  if (typeof document === 'undefined' || !document.cookie) return null
  const prefix = 'CMS_CSRF='
  for (const part of document.cookie.split(';')) {
    const trimmed = part.trim()
    if (trimmed.startsWith(prefix)) {
      return decodeURIComponent(trimmed.slice(prefix.length))
    }
  }
  return null
}

/** 供原生 fetch（如 keepalive 进度保存）复用与 Axios 一致的 CSRF 请求头。 */
export function csrfHeaders(): Record<string, string> {
  const token = readCsrfToken()
  return token ? { 'X-CSRF-Token': token } : {}
}

let unauthorizedHandler: (() => void) | null = null
export function registerUnauthorizedHandler(handler: () => void) {
  unauthorizedHandler = handler
}
export function notifyUnauthorized() {
  unauthorizedHandler?.()
}

const api = axios.create({
  baseURL: '/api',
  timeout: 30000,
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json',
  },
})

// Request interceptor — 自动带 Accept-Language 与非只读请求的 CSRF Header
api.interceptors.request.use((config) => {
  config.headers['Accept-Language'] = getAcceptLanguage()
  const method = (config.method ?? 'get').toUpperCase()
  if (!['GET', 'HEAD', 'OPTIONS'].includes(method)) {
    const csrf = readCsrfToken()
    if (csrf) {
      config.headers['X-CSRF-Token'] = csrf
    }
  }
  return config
})

// Response interceptor — 统一错误格式提取与 401 登录失效处理
api.interceptors.response.use(
  (response) => response,
  (error) => {
    const data = error.response?.data
    const status = error.response?.status
    const fallback = i18n.global.t('toast.operationFailed')
    const message = safeApiMessage(data?.message, status ?? null, fallback)
    if (status === 401 && data?.code === 'AUTH_REQUIRED' && unauthorizedHandler) {
      unauthorizedHandler()
    }
    if (import.meta.env.DEV) {
      if (!status || status >= 500) {
        console.error('API Error:', status ?? 'network')
      } else {
        console.warn('API Client Error:', status)
      }
    }
    error.userMessage = message
    return Promise.reject(error)
  }
)

export default api
