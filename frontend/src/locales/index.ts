import { createI18n } from 'vue-i18n'
import zh from './zh'
import en from './en'

/**
 * i18n 配置 — 支持中文/英文切换。
 * 语言偏好存储在 localStorage，默认中文。
 * DictStore 在语言切换时需要刷新（重新带 Accept-Language 请求字典）。
 */
const savedLocale = localStorage.getItem('locale') || 'zh'

const i18n = createI18n({
  legacy: false,        // 使用 Composition API 模式
  locale: savedLocale,
  fallbackLocale: 'zh',
  messages: { zh, en },
})

export default i18n

/** 切换语言 — 同时更新 localStorage、DictStore 和 axios Accept-Language */
export async function setLocale(locale: 'zh' | 'en') {
  i18n.global.locale.value = locale
  localStorage.setItem('locale', locale)
  // 动态 import DictStore（避免循环依赖）
  const { useDictStore } = await import('@/stores/dict')
  await useDictStore().refresh()
}

/** 获取当前 Accept-Language 值 — 用于 axios 请求头 */
export function getAcceptLanguage(): string {
  const locale = i18n.global.locale.value
  return locale === 'zh' ? 'zh-CN' : 'en-US'
}
