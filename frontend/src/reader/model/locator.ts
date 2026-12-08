// locator 纯函数：格式推导、指纹校验、统一中文文案（Design-1 §3.2/§3.7）。
import type { NavigationTarget, ReaderFormat, ReaderTocItem, SavedLocation, SavedPosition } from './types.ts'

export function formatOfPosition(position: SavedPosition): ReaderFormat {
  switch (position.kind) {
    case 'epub-cfi':
      return 'EPUB'
    case 'pdf-page':
      return 'PDF'
    case 'cbz-section':
      return 'CBZ'
    case 'txt-offset':
      return 'TXT'
  }
}

export function formatOfTarget(target: NavigationTarget): ReaderFormat {
  switch (target.kind) {
    case 'epub-href':
    case 'epub-cfi':
      return 'EPUB'
    case 'pdf-page':
      return 'PDF'
    case 'cbz-section':
      return 'CBZ'
    case 'txt-offset':
      return 'TXT'
  }
}

/** 指纹不匹配视为无恢复点；旧转换产物的定位不得复用到新产物。 */
export function fingerprintMatches(location: SavedLocation, fingerprint: string): boolean {
  return location.renditionFingerprint === fingerprint
}

/** fraction=null 时绝不能显示 0%；返回 null 让 UI 走章节名或"位置未知"。 */
export function percentText(fraction: number | null | undefined): string | null {
  if (fraction === null || fraction === undefined || Number.isNaN(fraction)) return null
  const clamped = Math.min(1, Math.max(0, fraction))
  return `${Math.round(clamped * 100)}%`
}

export interface LocationLabelMeta {
  pageCount?: number
  sectionTotal?: number
}

/**
 * 统一进度文案。
 * 决策细节 3：EPUB fraction=null 只代表百分比未知；有章节名时正常显示章节名，
 * 只有两者皆无才显示"位置未知"。
 */
export function describeLocation(location: SavedLocation | null, meta: LocationLabelMeta = {}): string {
  if (!location) return '位置未知'
  const percent = percentText(location.fraction)
  switch (location.position.kind) {
    case 'epub-cfi': {
      if (location.chapterTitle) return percent ? `${location.chapterTitle} · ${percent}` : location.chapterTitle
      return percent ?? '位置未知'
    }
    case 'pdf-page': {
      const total = meta.pageCount ? ` / ${meta.pageCount}` : ''
      const pageText = `第 ${location.position.page}${total} 页`
      return percent ? `${pageText} · ${percent}` : pageText
    }
    case 'cbz-section': {
      const total = meta.sectionTotal ? ` / ${meta.sectionTotal}` : ''
      const sectionText = `第 ${location.position.section}${total} 图`
      return percent ? `${sectionText} · ${percent}` : sectionText
    }
    case 'txt-offset': {
      if (location.chapterTitle) return percent ? `${location.chapterTitle} · ${percent}` : location.chapterTitle
      return percent ?? '位置未知'
    }
  }
}

export function positionEquals(a: SavedPosition, b: SavedPosition): boolean {
  if (a.kind !== b.kind) return false
  switch (a.kind) {
    case 'epub-cfi':
      return a.cfi === (b as { cfi: string }).cfi
    case 'pdf-page':
      return a.page === (b as { page: number }).page
    case 'cbz-section':
      return a.section === (b as { section: number; href: string }).section
        && a.href === (b as { section: number; href: string }).href
    case 'txt-offset':
      return a.offset === (b as { offset: number }).offset
  }
}

/** 在目录中定位当前应高亮的章节（取最后一个起点不晚于当前位置的条目）。 */
export function findCurrentChapter(items: ReaderTocItem[], location: SavedLocation | null): ReaderTocItem | null {
  if (!location) return null
  const flat = flattenToc(items)
  let match: ReaderTocItem | null = null
  for (const item of flat) {
    if (!targetPrecedesOrEquals(item.target, location)) break
    match = item
  }
  return match
}

export function flattenToc(items: ReaderTocItem[]): ReaderTocItem[] {
  const out: ReaderTocItem[] = []
  const walk = (list: ReaderTocItem[]): void => {
    for (const item of list) {
      out.push(item)
      if (item.children?.length) walk(item.children)
    }
  }
  walk(items)
  return out
}

function targetPrecedesOrEquals(target: NavigationTarget, location: SavedLocation): boolean {
  const p = location.position
  if (target.kind === 'txt-offset' && p.kind === 'txt-offset') return target.offset <= p.offset
  if (target.kind === 'pdf-page' && p.kind === 'pdf-page') return target.page <= p.page
  if (target.kind === 'cbz-section' && p.kind === 'cbz-section') return target.section <= p.section
  if (target.kind === 'epub-href' && p.kind === 'epub-cfi') {
    // Mock 阶段用 chapterHref 比较；真实适配器在 P2 用 rendition 当前 href 判定。
    return Boolean(location.chapterHref) && target.href <= (location.chapterHref ?? '')
  }
  return false
}
