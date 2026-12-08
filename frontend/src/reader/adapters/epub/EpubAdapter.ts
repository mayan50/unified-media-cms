// P2a 真实 EPUB 适配器：渲染机制 100% 复用既有 EpubReader.vue（vue-reader/epub.js），
// 本类只负责契约映射：CFI 续读、href 目录、relocated 定位、主题下发、会话闸门。
import type { AppContext } from 'vue'
import { EpubCFI } from 'epubjs'
import type { Location, NavItem, Rendition } from 'epubjs'
import { mountVueHost, type VueHostHandle } from '../shared/mountVueHost.ts'
import EpubAdapterHost from './EpubAdapterHost.vue'
import type { AdapterContext, ReaderAdapter, ReaderStateSnapshot } from '../adapter.ts'
import { READER_CAPABILITIES, type ReaderCapability, type ReaderOptions, type ReaderSearchHit, type ReaderSearchResult, type ReaderTocItem, type NavigationTarget, type SavedLocation } from '../../model/types.ts'
import { READER_THEME_TOKENS } from '../../model/themes.ts'
import { flattenToc } from '../../model/locator.ts'
import { literalReaderSearch, readerSearchExcerpt, READER_SEARCH_LIMIT } from '../../model/search.ts'

interface EpubHostExpose {
  next: () => Promise<void> | undefined
  prev: () => Promise<void> | undefined
  setLocation: (href: string) => Promise<void> | undefined
}

export class EpubAdapter implements ReaderAdapter {
  readonly format = 'EPUB' as const
  readonly capabilities: ReadonlySet<ReaderCapability> = new Set<ReaderCapability>([
    READER_CAPABILITIES.paginate,
    READER_CAPABILITIES.toc,
    READER_CAPABILITIES.chapterNavigation,
    READER_CAPABILITIES.fontSize,
    READER_CAPABILITIES.theming,
    READER_CAPABILITIES.tapZones,
    READER_CAPABILITIES.search,
  ])

  private readonly appContext: AppContext
  private ctx: AdapterContext | null = null
  private handle: VueHostHandle | null = null
  private readonly locationCallbacks = new Set<(l: SavedLocation) => void>()
  private readonly stateCallbacks = new Set<(s: ReaderStateSnapshot) => void>()
  private tocItems: ReaderTocItem[] = []
  private tocResolve: ((items: ReaderTocItem[]) => void) | null = null
  private readonly tocPromise: Promise<ReaderTocItem[]>
  private rendition: Rendition | null = null
  private current: SavedLocation | null = null
  private activeId: string | null = null
  private options: ReaderOptions | null = null
  private destroyed = false
  private readySent = false
  /**
   * 已判定失效的恢复 CFI（同实例记忆）。坏位置只允许把引擎打失败一次：
   * remount 后的再入 restore 直接软失败，避免“重建→再恢复→再失败”的循环。
   * 不删除/覆写存储中的旧记录，实例销毁（切换文件/刷新）后记忆自然消失。
   */
  private failedRestoreCfi: string | null = null
  private readonly cfi = new EpubCFI()

  constructor(appContext: AppContext) {
    this.appContext = appContext
    this.tocPromise = new Promise((resolve) => { this.tocResolve = resolve })
  }

  async mount(ctx: AdapterContext): Promise<void> {
    this.ctx = ctx
    this.destroyed = false
    this.readySent = false
    this.emitState({ phase: 'loading', percent: 12 })

    // 旧 TXT 按目录选首个渲染位置；EPUB 的已存 CFI 仍在 ready 后单独恢复。
    this.handle = mountVueHost(ctx.el, EpubAdapterHost, {
      url: ctx.source.url,
      initialChapterTitle: ctx.source.initialChapterTitle,
      onRendition: (rendition: Rendition) => this.withGeneration(ctx, () => this.handleRendition(rendition)),
      onRelocated: (location: Location) => this.withGeneration(ctx, () => this.handleRelocated(location)),
      onToc: (items: NavItem[]) => this.withGeneration(ctx, () => this.handleToc(items)),
      onLocation: () => { /* relocated 已携带完整定位，update:location 仅 CFI，忽略 */ },
      onError: (message: string) => this.withGeneration(ctx, () => this.emitState({
        phase: 'error',
        message: message || 'EPUB 加载失败',
        retry: () => this.remount(ctx),
      })),
    }, this.appContext)
  }

  async restore(location: SavedLocation): Promise<void> {
    const ctx = this.ctx
    if (!ctx) throw new Error('adapter 尚未 mount')
    if (location.renditionFingerprint !== ctx.source.renditionFingerprint) {
      throw new Error('恢复点指纹与当前载体不匹配')
    }
    if (location.position.kind !== 'epub-cfi') throw new Error('EPUB 恢复点类型不匹配')
    // 同实例已判定失效的坏值：不再次送入引擎，直接软失败，由 Shell 保留软提示并维持从头打开
    if (location.position.cfi === this.failedRestoreCfi) {
      throw new Error('EPUB 恢复点已判定失效，从头打开')
    }
    const host = this.host()
    if (!host) throw new Error('EPUB 渲染实例不存在')
    try {
      await host.setLocation(location.position.cfi)
    } catch (error) {
      // 等待期间用户可能已切换/关闭：destroy 或代际失效后，迟到拒绝只能原样抛出，
      // 不得写失效记忆、不得 remount 复活旧会话（复用既有 gate 生命周期判断）。
      if (!this.gate(ctx)) {
        throw error instanceof Error ? error : new Error('EPUB 恢复点失效')
      }
      // CFI 越界等位置失效（实测引擎 reject “No Section Found”）：记住坏值，
      // 重建无位置初值的干净会话（只可能是文件级失败才会再报错），然后抛出由 Shell 软提示
      this.failedRestoreCfi = location.position.cfi
      await this.remount(ctx)
      throw error instanceof Error ? error : new Error('EPUB 恢复点失效')
    }
  }

  async goTo(target: NavigationTarget): Promise<void> {
    if (target.kind === 'epub-href') await this.host()?.setLocation(target.href)
    // C05：搜索命中直达（CFI），仅由用户明确选择结果时到达这里。
    else if (target.kind === 'epub-cfi') await this.host()?.setLocation(target.cfi)
  }

  async nextPage(): Promise<void> { await this.host()?.next() }
  async prevPage(): Promise<void> { await this.host()?.prev() }

  async nextChapter(): Promise<void> {
    const roots = this.tocItems
    if (!roots.length) return
    const at = this.rootIndex(this.activeId)
    const next = roots[at + 1]
    if (next) await this.goTo(next.target)
  }

  async prevChapter(): Promise<void> {
    const roots = this.tocItems
    if (!roots.length) return
    const at = this.rootIndex(this.activeId)
    const prev = at <= 0 ? roots[0] : roots[at - 1]
    if (prev && this.activeId !== this.idOfRoot(prev)) await this.goTo(prev.target)
  }

  async getToc(): Promise<ReaderTocItem[]> {
    return this.tocPromise
  }

  /**
   * C05 书内搜索：按 spine 逐节检索正文，只读不导航。
   * 命中定位取首个受影响文本节点的最近公共祖先元素 CFI（通常即命中所在段落），
   * 跨内联标签的查询同样可命中；单节加载失败不中断全书检索，计数如实上报。
   * 500 条命中封顶；节间检查取消信号，关面板/换词即停。
   */
  async search(query: string, signal: AbortSignal): Promise<ReaderSearchResult> {
    const book = this.rendition?.book as BookLike | undefined
    if (!book?.spine) throw new Error('EPUB 尚未加载完成')
    const needle = query.trim()
    if (!needle) return { hits: [] }
    const sections = (book.spine as unknown as { spineItems?: SpineSection[] }).spineItems ?? []
    if (!sections.length) return { hits: [] }
    const chapterTitles = this.chapterTitlesBySpine()
    const hits: ReaderSearchHit[] = []
    let unsearched = 0
    for (const section of sections) {
      if (signal.aborted) break
      const previouslyLoaded = !!section.contents
      try {
        const contents = (await section.load(book.load.bind(book))) as Element | null
        if (signal.aborted) break
        if (!contents?.ownerDocument) { unsearched += 1; continue }
        hits.push(...searchDocument(contents.ownerDocument, section, needle,
          chapterTitles.get(normalizeSpineHref(section.href)), READER_SEARCH_LIMIT + 1 - hits.length))
      } catch {
        // 单节读取失败不冒充“全书未命中”：跳过并计数，由外壳如实提示未检索节数。
        unsearched += 1
      } finally {
        // 只卸载本次检索加载的节；当前渲染中的节保持原状。
        if (!previouslyLoaded) section.unload()
      }
      if (hits.length > READER_SEARCH_LIMIT) {
        return { hits: hits.slice(0, READER_SEARCH_LIMIT), capped: true, unsearchedSections: unsearched }
      }
    }
    return { hits, unsearchedSections: unsearched }
  }

  /** spine 基础 href → 章节标题（取该 spine 的第一个目录项）。 */
  private chapterTitlesBySpine(): Map<string, string> {
    const titles = new Map<string, string>()
    for (const item of flattenToc(this.tocItems)) {
      if (item.target.kind !== 'epub-href') continue
      const base = normalizeSpineHref(item.target.href)
      if (base && !titles.has(base)) titles.set(base, item.title)
    }
    return titles
  }

  getCurrent(): SavedLocation | null {
    return this.current
  }

  getActiveChapterId(): string | null {
    return this.activeId
  }

  applyOptions(next: ReaderOptions): void {
    this.options = next
    if (this.rendition) this.applyTheme(next)
  }

  onLocationChange(cb: (location: SavedLocation) => void): () => void {
    this.locationCallbacks.add(cb)
    return () => this.locationCallbacks.delete(cb)
  }

  onStateChange(cb: (state: ReaderStateSnapshot) => void): () => void {
    this.stateCallbacks.add(cb)
    return () => this.stateCallbacks.delete(cb)
  }

  async destroy(): Promise<void> {
    this.destroyed = true
    this.rendition = null
    this.handle?.unmountHost() // EpubView onUnmounted 内部 book.destroy()
    this.handle = null
    this.locationCallbacks.clear()
    this.stateCallbacks.clear()
    this.ctx = null
  }

  // ---- 内部 ---------------------------------------------------------------

  private host(): EpubHostExpose | undefined {
    return this.handle?.vnode?.component?.exposed as EpubHostExpose | undefined
  }

  private gate(ctx: AdapterContext): boolean {
    return !this.destroyed && ctx.isCurrentGeneration()
  }

  private withGeneration(ctx: AdapterContext, fn: () => void): void {
    if (!this.gate(ctx)) return
    fn()
  }

  private async remount(ctx: AdapterContext): Promise<void> {
    this.handle?.unmountHost()
    this.handle = null
    this.rendition = null
    this.readySent = false
    this.current = null
    this.activeId = null
    await this.mount(ctx)
  }

  private handleRendition(rendition: Rendition): void {
    this.rendition = rendition
    this.emitState({ phase: 'loading', percent: 65 })
    if (this.options) this.applyTheme(this.options)
  }

  private handleToc(items: NavItem[]): void {
    this.tocItems = items.map((item, index) => this.mapToc(item, index, 0))
    this.tocResolve?.(this.tocItems)
  }

  private mapToc(item: NavItem, index: number, level: number): ReaderTocItem {
    return {
      id: item.id || `toc-${level}-${index}-${item.href}`,
      title: item.label?.trim() || item.href || `章节 ${index + 1}`,
      level,
      target: { kind: 'epub-href', href: item.href },
      children: item.subitems?.map((child, childIndex) => this.mapToc(child, childIndex, level + 1)),
    }
  }

  private handleRelocated(location: Location): void {
    const ctx = this.ctx
    if (!ctx) return
    const start = location.start
    const fraction = typeof start.percentage === 'number' && Number.isFinite(start.percentage)
      ? start.percentage
      : null
    const chapter = this.matchChapter(start.href, start.cfi, location.end?.cfi)
    this.activeId = chapter?.id ?? null
    this.current = {
      position: { kind: 'epub-cfi', cfi: start.cfi },
      fraction,
      chapterTitle: chapter?.title,
      chapterHref: chapter ? this.hrefOf(chapter) : undefined,
      renditionFingerprint: ctx.source.renditionFingerprint,
      updatedAt: new Date().toISOString(),
    }
    for (const cb of this.locationCallbacks) cb(this.current)
    if (!this.readySent) {
      this.readySent = true
      this.emitState({ phase: 'ready', chapterCount: flattenToc(this.tocItems).length })
    }
  }

  /**
   * 目录命中判定。注意实测 epub.js 的 relocated.start.href 不保留 fragment（锚点跳转后
   * 仍是裸 spine href），因此同 spine 多锚点不能靠去 fragment 覆盖——那会固定命中最后一项。
   * 判定顺序：①含 hash 的精确命中（部分引擎形态/受控调用）；②同 spine 仅一项直接命中；
   * ③同 spine 多锚点用真实渲染文档的锚点元素 CFI 与当前可见页 [start,end] 做范围判定；
   * 锚点元素缺失等无法判定的情形一律返回 null，绝不默认宣称最后一项。
   */
  private matchChapter(href: string, cfi?: string, endCfi?: string): ReaderTocItem | null {
    const currentBase = normalizeSpineHref(href)
    if (!currentBase) return null
    const full = normalizeFullHref(href)
    if (full.includes('#')) {
      const exact = flattenToc(this.tocItems).find((item) =>
        item.target.kind === 'epub-href' && normalizeFullHref(item.target.href) === full)
      if (exact) return exact
    }
    const sameSpine = flattenToc(this.tocItems).filter((item) =>
      item.target.kind === 'epub-href' && normalizeSpineHref(item.target.href) === currentBase)
    if (sameSpine.length === 0) return null
    if (sameSpine.length === 1) return sameSpine[0]
    return this.rangeMatchChapter(sameSpine, currentBase, cfi, endCfi)
  }

  private rangeMatchChapter(
    items: ReaderTocItem[],
    spineBase: string,
    cfi: string | undefined,
    endCfi: string | undefined,
  ): ReaderTocItem | null {
    const rendition = this.rendition
    if (!rendition || !cfi) return null
    const rawContents = rendition.getContents() as unknown
    const contents = (Array.isArray(rawContents) ? rawContents : [rawContents]) as Array<{
      document?: Document
      content?: Element
    }>
    const doc = contents[0]?.document
    const section = rendition.book.spine.get(spineBase)
    if (!doc || !section) return null
    let head: ReaderTocItem | null = null
    let passed: ReaderTocItem | null = null
    let visible: ReaderTocItem | null = null
    // flattenToc 按文档序输出；一旦锚点已位于当前页之后，后续锚点无需再比较
    for (const item of items) {
      if (item.target.kind !== 'epub-href') continue
      const hash = fragmentOf(item.target.href)
      if (!hash) {
        head = item
        continue
      }
      const el = doc.getElementById(hash)
      if (!el) return null // 锚点在当前渲染文档中不存在：无法判定，拒绝猜最后一项
      const anchorCfi = section.cfiFromElement(el)
      const vsStart = this.cfi.compare(anchorCfi, cfi)
      if (endCfi && vsStart >= 0 && this.cfi.compare(anchorCfi, endCfi) <= 0) {
        visible = item // 锚点落在当前可见页 [start,end] 内；同页多锚点取最后一个可见项
      } else if (vsStart <= 0) {
        passed = item
      } else {
        break
      }
    }
    return visible ?? passed ?? head
  }

  private rootIndex(activeId: string | null): number {
    const roots = this.tocItems
    if (!activeId) return 0
    const contains = (root: ReaderTocItem): boolean => root.id === activeId
      || Boolean(root.children?.some((child) => this.subtreeIds(child).includes(activeId)))
    const idx = roots.findIndex(contains)
    return idx < 0 ? 0 : idx
  }

  private subtreeIds(item: ReaderTocItem): string[] {
    return [item.id, ...(item.children?.flatMap((child) => this.subtreeIds(child)) ?? [])]
  }

  private idOfRoot(root: ReaderTocItem): string {
    return root.id
  }

  private hrefOf(item: ReaderTocItem): string | undefined {
    return item.target.kind === 'epub-href' ? item.target.href : undefined
  }

  private applyTheme(options: ReaderOptions): void {
    const rendition = this.rendition
    if (!rendition) return
    for (const theme of ['paper', 'sepia', 'dark'] as const) {
      const tokens = READER_THEME_TOKENS[theme]
      rendition.themes.register(theme, {
        body: {
          'background-color': tokens.bg,
          color: tokens.text,
        },
        'a:link, a:visited': { color: tokens.accent },
        'p, li, blockquote, h1, h2, h3, h4, h5, h6, span, div': { color: tokens.text },
      })
    }
    rendition.themes.select(options.theme)
    rendition.themes.override('font-size', `${options.fontSize}%`)
    rendition.themes.override('line-height', String(options.lineHeight))
  }

  private emitState(state: ReaderStateSnapshot): void {
    if (this.destroyed) return
    if (this.ctx && !this.ctx.isCurrentGeneration()) return
    for (const cb of this.stateCallbacks) cb(state)
  }
}

function normalizeSpineHref(href: string | undefined): string {
  if (!href) return ''
  const noHash = href.split('#')[0]
  return noHash.replace(/^\//, '').trim()
}

/** 保留 fragment 的归一化（仅去前导斜杠/空白），用于锚点精确匹配。 */
function normalizeFullHref(href: string | undefined): string {
  return (href ?? '').replace(/^\//, '').trim()
}

function fragmentOf(href: string | undefined): string {
  const hash = (href ?? '').split('#')[1]
  return hash ? decodeURIComponent(hash) : ''
}

// ---- C05 书内搜索（模块内纯函数，不触状态、不触渲染） ------------------------------

/** epubjs Section 的最小结构类型：官方 .d.ts 未公开 spineItems，按运行时形状收窄。 */
interface SpineSection {
  href: string
  index: number
  contents: Element | undefined
  load(request?: unknown): Promise<unknown>
  unload(): void
  cfiFromElement(el: Element): string
}

/** Book 的最小结构类型（检索只用到 spine 与资源加载）。 */
interface BookLike {
  spine: unknown
  load(url: string): Promise<unknown>
}

/** 单节检索：拼接全部文本节点（跨内联标签可命中），命中映射到公共祖先元素 CFI。 */
function searchDocument(
  document: Document,
  section: SpineSection,
  needle: string,
  chapterTitle: string | undefined,
  limit: number,
): ReaderSearchHit[] {
  const body = document.querySelector('body')
  if (!body) return []
  const walker = document.createTreeWalker(body, NodeFilter.SHOW_TEXT)
  const nodes: Array<{ node: Text; start: number; length: number }> = []
  let full = ''
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const text = node as Text
    const value = text.nodeValue ?? ''
    if (value && !text.parentElement?.closest('script, style, template, [hidden]')) {
      nodes.push({ node: text, start: full.length, length: value.length })
      full += value
    }
  }
  if (!full) return []
  const hits: ReaderSearchHit[] = []
  for (const match of full.matchAll(literalReaderSearch(needle))) {
    if (hits.length === limit) break
    const anchor = anchorElementOf(nodes, match.index, match[0].length)
    if (anchor) {
      hits.push({
        id: `epub:${section.index}:${match.index}`,
        ...readerSearchExcerpt(full, match.index, match[0].length),
        chapterTitle,
        target: { kind: 'epub-cfi', cfi: section.cfiFromElement(anchor) },
      })
    }
  }
  return hits
}

/** 命中首尾受影响文本节点的最近公共祖先元素；取不到时退回文档根，绝不伪造定位。 */
function anchorElementOf(
  nodes: Array<{ node: Text; start: number; length: number }>,
  matchStart: number,
  matchLength: number,
): Element | null {
  let first: Text | null = null
  let last: Text | null = null
  for (const entry of nodes) {
    if (entry.start + entry.length <= matchStart) continue
    if (entry.start > matchStart + matchLength - 1) break
    first ??= entry.node
    last = entry.node
  }
  const start = first ?? nodes[0]?.node ?? null
  const end = last ?? start
  if (!start || !end) return null
  const ancestors = new Set<Node>()
  for (let node: Node | null = start; node; node = node.parentNode) ancestors.add(node)
  for (let node: Node | null = end; node; node = node.parentNode) {
    if (ancestors.has(node)) {
      if (node.nodeType === Node.ELEMENT_NODE) return node as Element
      return node.parentElement
    }
  }
  return start.ownerDocument?.documentElement ?? null
}
