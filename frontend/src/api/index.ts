import axios from 'axios'
import { getAcceptLanguage } from '../locales'
import i18n from '../locales'

const api = axios.create({
  baseURL: '/api',
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json',
  },
})

// Request interceptor — 自动带 Accept-Language
api.interceptors.request.use((config) => {
  config.headers['Accept-Language'] = getAcceptLanguage()
  return config
})

// Response interceptor — 统一错误格式提取
api.interceptors.response.use(
  (response) => response,
  (error) => {
    // 后端统一返回 { error, message }，提取可读错误消息
    const data = error.response?.data
    const status = error.response?.status
    const message = data?.message || data?.error || error.message || i18n.global.t('toast.operationFailed')
    if (import.meta.env.DEV) {
      // 4xx 客户端错误（如 404、409）通常是业务逻辑的一部分，
      // 组件的 catch 块会自行处理，不需要在控制台打印红色 error。
      // 只对 5xx 服务端错误或网络错误打印 console.error。
      if (!status || status >= 500) {
        console.error('API Error:', message, data)
      } else {
        console.warn('API Client Error:', status, message)
      }
    }
    // 将提取的错误消息挂到 error 对象上，方便组件直接使用
    error.userMessage = message
    return Promise.reject(error)
  }
)

export default api
