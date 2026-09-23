/**
 * 全局格式化工具函数
 *
 * 统一管理日期、数字、文件大小、时长等格式化逻辑，
 * 避免各组件重复定义。
 */

/**
 * 格式化日期字符串
 * @param d ISO 日期字符串
 * @param mode 'short' = 仅日期, 'full' = 日期+时间, 'datetime' = 日期+时间(含秒)
 */
export function formatDate(d: string | null, mode: 'short' | 'full' | 'datetime' = 'full'): string {
  if (!d) return '-'
  const date = new Date(d)
  switch (mode) {
    case 'short':
      return date.toLocaleDateString('zh-CN')
    case 'datetime':
      return date.toLocaleString('zh-CN', {
        year: 'numeric', month: '2-digit', day: '2-digit',
        hour: '2-digit', minute: '2-digit', second: '2-digit',
      })
    case 'full':
    default:
      return date.toLocaleString('zh-CN')
  }
}

/**
 * 格式化数字（中文习惯：超过万用"万"表示）
 */
export function formatNumber(n: number | null): string {
  if (n == null) return '-'
  if (n > 10000) return (n / 10000).toFixed(1) + '万'
  return n.toLocaleString()
}

/**
 * 格式化字数（更精细：K / 万 / M）
 */
export function formatWordCount(n: number | null): string {
  if (n == null) return ''
  if (n >= 1_000_000) return (n / 1_000_000).toFixed(1).replace(/\.0$/, '') + 'M 字'
  if (n >= 10_000) return (n / 10_000).toFixed(1).replace(/\.0$/, '') + '万 字'
  if (n >= 1000) return (n / 1000).toFixed(1).replace(/\.0$/, '') + 'K 字'
  return n + ' 字'
}

/**
 * 格式化文件大小
 */
export function formatFileSize(bytes: number | null): string {
  if (!bytes) return '-'
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / 1024 / 1024).toFixed(1) + ' MB'
}

/**
 * 格式化时长（毫秒 → 可读时长）
 */
export function formatDuration(ms: number | null): string {
  if (!ms) return '-'
  const s = Math.floor(ms / 1000)
  const m = Math.floor(s / 60)
  const h = Math.floor(m / 60)
  if (h > 0) return `${h}h ${m % 60}m`
  return `${m}m`
}

/** 占位封面用的颜色板 */
const PLACEHOLDER_COLORS = ['#7c5cfc', '#e94560', '#3dd68c', '#f0a840', '#5b8def', '#d946a8', '#14b8a6']

/**
 * 生成占位封面 URL
 * @param title 用于生成颜色和文字
 * @param width 封面宽度
 * @param height 封面高度
 */
export function getPlaceholderCoverUrl(title: string, width = 300, height = 420): string {
  const idx = title ? title.charCodeAt(0) % PLACEHOLDER_COLORS.length : 0
  const color = PLACEHOLDER_COLORS[idx]
  const text = title ? title.substring(0, 2) : '?'
  return `https://placehold.co/${width}x${height}/${color.replace('#', '')}/ffffff?text=${encodeURIComponent(text)}&font=inter`
}
