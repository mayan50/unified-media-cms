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
export function formatDate(d: string | null, mode: 'short' | 'full' | 'datetime' = 'full', locale = 'zh-CN'): string {
  if (!d) return '-'
  const date = new Date(d)
  if (Number.isNaN(date.getTime())) return '-'
  switch (mode) {
    case 'short':
      return date.toLocaleDateString(locale)
    case 'datetime':
      return date.toLocaleString(locale, {
        year: 'numeric', month: '2-digit', day: '2-digit',
        hour: '2-digit', minute: '2-digit', second: '2-digit',
      })
    case 'full':
    default:
      return date.toLocaleString(locale)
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
 * 格式化字数（按界面语言统一：中文用 万字/字，英文用 M/k/words；小数值直接显示原值）
 */
export function formatWordCount(n: number | null, locale = 'zh'): string {
  if (n == null || !Number.isFinite(n) || n <= 0) return ''
  const isEn = locale.toLowerCase().startsWith('en')
  if (isEn) {
    if (n >= 1_000_000) return (n / 1_000_000).toFixed(1).replace(/\.0$/, '') + 'M words'
    if (n >= 1_000) return (n / 1_000).toFixed(1).replace(/\.0$/, '') + 'k words'
    return Math.round(n).toLocaleString('en-US') + ' words'
  }
  if (n >= 10_000) return (n / 10_000).toFixed(1).replace(/\.0$/, '') + ' 万字'
  return Math.round(n).toLocaleString('zh-CN') + ' 字'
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
/** 持续时间格式化：<60s 显示秒；<1h 显示分秒；≥1h 显示时分；null 显示 - */
export function formatDuration(ms: number | null): string {
  if (ms == null || ms < 0) return '-'
  const s = Math.floor(ms / 1000)
  if (s < 60) return `${s}s`
  const m = Math.floor(s / 60)
  const h = Math.floor(m / 60)
  if (h > 0) return `${h}h ${m % 60}m`
  return `${m}m ${s % 60}s`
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
  // Presentation only: do not let a leading book-title bracket become the cover
  // text or give every Chinese book the same color. Stored identity is untouched.
  const display=(title||'').trim().replace(/^[《「『【“]+|[》」』】”]+$/g,'').trim()
  const idx = Array.from(display).reduce((hash,char)=>(hash*31+char.codePointAt(0)!)%PLACEHOLDER_COLORS.length,0)
  const color = PLACEHOLDER_COLORS[idx]
  const letters=Array.from(display||'?').slice(0,6)
  const lines=letters.length>3?[letters.slice(0,3).join(''),letters.slice(3).join('')]:[letters.join('')]
  const escape=(text:string)=>text.replace(/[&<>"']/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&apos;' }[char]!))
  const safeWidth = Number.isFinite(width) && width > 0 ? Math.round(width) : 300
  const safeHeight = Number.isFinite(height) && height > 0 ? Math.round(height) : 420
  // 无封面时本地生成，不把作品标题发送给外部占位图服务；浏览器使用本机中文字体。
  const fontSize=Math.round(safeWidth/5),startY=safeHeight/2-(lines.length-1)*fontSize*.65
  const text=lines.map((line,index)=>`<tspan x="50%" dy="${index?fontSize*1.3:0}">${escape(line)}</tspan>`).join('')
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${safeWidth}" height="${safeHeight}" viewBox="0 0 ${safeWidth} ${safeHeight}"><rect width="100%" height="100%" fill="${color}"/><text x="50%" y="${startY}" dominant-baseline="central" text-anchor="middle" fill="white" font-family="sans-serif" font-size="${fontSize}">${text}</text></svg>`
  return `data:image/svg+xml;charset=UTF-8,${encodeURIComponent(svg)}`
}
