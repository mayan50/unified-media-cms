// MockAdapter：以最小成本实现完整行为契约，模拟真实引擎的异步/阻塞/失败特征。
// 不依赖 Vue，可在 node:test 与 Playwright 中直接 new。
import type { AdapterContext, ReaderAdapter, ReaderStateSnapshot } from '../adapter.ts'
import type {
  NavigationTarget,
  ReaderCapability,
  ReaderFormat,
  ReaderOptions,
  ReaderTocItem,
  SavedLocation,
} from '../../model/types.ts'
import { findCurrentChapter, flattenToc } from '../../model/locator.ts'
import type { MockScenario } from './mockScenarios.ts'

export class MockAdapter implements ReaderAdapter {
  readonly format: ReaderFormat
  readonly capabilities: ReadonlySet<ReaderCapability>
  private readonly scenario: MockScenario
  private ctx: AdapterContext | null = null
  private readonly locationCallbacks = new Set<(l: SavedLocation) => void>()
  private readonly stateCallbacks = new Set<(s: ReaderStateSnapshot) => void>()
  private readonly timers = new Set<ReturnType<typeof setTimeout>>()
  /** 故意不随 destroy 清理：专门验证迟到事件被闸门丢弃。 */
  private readonly staleTimers = new Set<ReturnType<typeof setTimeout>>()
  private index = 0
  private mounted = false
  private destroyed = false
  private attempt = 0
  private current: SavedLocation | null = null
  private options: ReaderOptions | null = null
  private passwordSolved = false
  /** 观测口径：destroy/世代切换后被闸门丢弃的迟到事件数（测试断言用）。 */
  private droppedStaleEvents = 0

  constructor(scenario: MockScenario) {
    this.scenario = scenario
    this.format = scenario.format
    this.capabilities = new Set(scenario.capabilities)
  }

  async mount(ctx: AdapterContext): Promise<void> {
    this.ctx = ctx
    await this.runMountSequence(ctx)
  }

  /**
   * 故意在 destroy 之后制造迟到回调，验证销毁/世代闸门而不是假装异步总是守时。
   * 定时器挂在独立集合上，不随 destroy 清理，确保回调一定触发并被丢弃。
   */
  private scheduleStaleEvent(ctx: AdapterContext): void {
    if (!this.scenario.staleEventAfterDestroyMs) return
    const timer = setTimeout(() => {
      this.staleTimers.delete(timer)
      if (this.destroyed || !ctx.isCurrentGeneration()) {
        this.droppedStaleEvents += 1
        return
      }
      this.emitLocation(this.buildLocation(this.index))
    }, this.scenario.staleEventAfterDestroyMs)
    this.staleTimers.add(timer)
  }

  get droppedStaleEventCount(): number {
    return this.droppedStaleEvents
  }

  private async runMountSequence(ctx: AdapterContext): Promise<void> {
    const steps = 4
    for (let i = 1; i <= steps; i++) {
      await this.delay(this.scenario.loadingMs / steps, ctx)
      if (!this.alive(ctx)) return
      this.emitState({ phase: 'loading', percent: Math.round((i / steps) * 100) })
    }
    this.attempt += 1
    if (this.scenario.failFirstMount && this.attempt === 1) {
      this.emitState({
        phase: 'error',
        message: '模拟加载失败：文档句柄无效（failFirstMount）',
        retry: () => this.retry(ctx),
      })
      return
    }
    if (this.scenario.password && !this.passwordSolved) {
      this.emitState({
        phase: 'blocked',
        reason: 'password',
        error: false,
        submit: (pw: string) => this.solvePassword(ctx, pw),
      })
      return
    }
    this.mounted = true
    this.renderStage()
    this.current = this.buildLocation(this.index)
    this.emitState({
      phase: 'ready',
      pageCount: this.scenario.format === 'PDF' ? this.scenario.units : undefined,
      sectionTotal: this.scenario.format === 'CBZ' ? this.scenario.units : undefined,
      chapterCount: this.scenario.toc.length,
    })
    this.emitLocation(this.current)
  }

  private retry(ctx: AdapterContext): void {
    if (!this.alive(ctx)) return
    this.emitState({ phase: 'loading', percent: 0 })
    void this.runMountSequence(ctx)
  }

  private solvePassword(ctx: AdapterContext, password: string): void {
    if (!this.alive(ctx)) return
    if (!password) {
      this.emitState({ phase: 'blocked', reason: 'password', error: true, submit: (pw) => this.solvePassword(ctx, pw) })
      return
    }
    this.passwordSolved = true
    this.emitState({ phase: 'loading', percent: 80 })
    void this.runMountSequence(ctx)
  }

  async restore(location: SavedLocation): Promise<void> {
    const ctx = this.ctx
    if (!ctx) throw new Error('adapter 尚未 mount')
    if (location.renditionFingerprint !== ctx.source.renditionFingerprint) {
      throw new Error('恢复点指纹与当前载体不匹配')
    }
    if (this.scenario.restoreInvalid) throw new Error('模拟恢复失效（定位越界）')
    const targetIndex = this.indexOfLocation(location)
    if (targetIndex === null) throw new Error('恢复点无法映射到当前文档单元')
    this.index = targetIndex
    this.current = this.buildLocation(this.index)
    this.renderStage()
    this.emitLocation(this.current)
  }

  async goTo(target: NavigationTarget): Promise<void> {
    const idx = this.indexOfTarget(target)
    if (idx === null || !this.mounted) return
    this.index = idx
    this.afterNavigation()
  }

  async nextPage(): Promise<void> {
    if (!this.mounted || this.index >= this.scenario.units - 1) return
    this.index += 1
    this.afterNavigation()
  }

  async prevPage(): Promise<void> {
    if (!this.mounted || this.index <= 0) return
    this.index -= 1
    this.afterNavigation()
  }

  async nextChapter(): Promise<void> {
    const root = this.currentRootChapter()
    const roots = this.scenario.toc
    const at = roots.findIndex((item) => item.id === root?.id)
    const next = roots[at + 1]
    if (next) await this.goTo(next.target)
  }

  async prevChapter(): Promise<void> {
    const root = this.currentRootChapter()
    const roots = this.scenario.toc
    const at = roots.findIndex((item) => item.id === root?.id)
    const prev = at <= 0 ? roots[0] : roots[at - 1]
    if (prev && root?.id !== prev.id) await this.goTo(prev.target)
  }

  /** 章节按钮只在顶层章节间移动；嵌套小节由目录点击直达。 */
  private currentRootChapter(): ReaderTocItem | null {
    const current = findCurrentChapter(this.scenario.toc, this.current)
    if (!current) return this.scenario.toc[0] ?? null
    const findRoot = (items: ReaderTocItem[]): ReaderTocItem | null => {
      for (const item of items) {
        if (item.id === current.id) return item
        const child = item.children ? findRoot(item.children) : null
        if (child) return item
      }
      return null
    }
    return findRoot(this.scenario.toc)
  }

  async getToc(): Promise<ReaderTocItem[]> {
    return this.scenario.toc
  }

  getCurrent(): SavedLocation | null {
    return this.current
  }

  applyOptions(next: ReaderOptions): void {
    this.options = next
    this.renderStage()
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
    const ctx = this.ctx
    this.destroyed = true
    this.mounted = false
    if (ctx) this.scheduleStaleEvent(ctx)
    for (const timer of this.timers) clearTimeout(timer)
    this.timers.clear()
    this.locationCallbacks.clear()
    this.stateCallbacks.clear()
    if (this.ctx?.el) this.ctx.el.innerHTML = ''
    this.ctx = null
  }

  // ---- 内部实现 -----------------------------------------------------------

  private afterNavigation(): void {
    this.current = this.buildLocation(this.index)
    this.renderStage()
    this.emitLocation(this.current)
  }

  private alive(ctx: AdapterContext): boolean {
    return !this.destroyed && !ctx.signal.aborted && ctx.isCurrentGeneration()
  }

  private delay(ms: number, ctx: AdapterContext): Promise<void> {
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        this.timers.delete(timer)
        resolve()
      }, ms)
      this.timers.add(timer)
      ctx.signal.addEventListener('abort', () => {
        clearTimeout(timer)
        this.timers.delete(timer)
        resolve()
      }, { once: true })
    })
  }

  private emitState(state: ReaderStateSnapshot): void {
    if (this.destroyed) return
    const ctx = this.ctx
    if (ctx && !ctx.isCurrentGeneration()) return
    for (const cb of this.stateCallbacks) cb(state)
  }

  private emitLocation(location: SavedLocation): void {
    if (this.destroyed) return
    const ctx = this.ctx
    if (ctx && !ctx.isCurrentGeneration()) return
    for (const cb of this.locationCallbacks) cb(location)
  }

  private renderStage(): void {
    const el = this.ctx?.el
    if (!el) return
    const theme = this.options?.theme ?? 'paper'
    const fontSize = this.options ? `${this.options.fontSize}%` : '100%'
    const total = this.scenario.units
    el.setAttribute('data-theme', theme)
    el.innerHTML = `
      <div class="rs-mock-page" role="document" data-testid="mock-stage-page"
           data-mock-format="${this.scenario.format}" data-theme="${theme}"
           style="font-size:${fontSize}">
        <p class="rs-mock-kicker">${this.scenario.format} · Mock 渲染单元 ${this.index + 1} / ${total}</p>
        <h2>${this.escape(this.scenario.label)}</h2>
        <p>这是 ${this.escape(this.scenario.fileName)} 的模拟正文区域，用于验证统一外壳的信息架构、
           能力位显隐、定位模型与会话闸门；不调用任何第三方阅读引擎。</p>
        <p>章节目录、页/章导航、进度恢复与主题下发均经由 ReaderAdapter 行为契约流转。</p>
      </div>`
  }

  private escape(raw: string): string {
    return raw.replace(/[&<>"']/g, (ch) => (
      { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch] ?? ch
    ))
  }

  private buildLocation(i: number): SavedLocation {
    const fingerprint = this.ctx?.source.renditionFingerprint ?? 'mock-fingerprint'
    const base = { fraction: null as number | null, renditionFingerprint: fingerprint, updatedAt: new Date().toISOString() }
    switch (this.scenario.format) {
      case 'EPUB':
        return {
          ...base,
          position: { kind: 'epub-cfi', cfi: `epubcfi(/6/4!/4/2/${i + 2}:0)` },
          chapterTitle: this.guessChapterTitle(i),
          chapterHref: this.guessChapterHref(i),
        }
      case 'PDF':
        return {
          ...base,
          position: { kind: 'pdf-page', page: i + 1 },
          fraction: (i + 1) / this.scenario.units,
        }
      case 'CBZ':
        return {
          ...base,
          position: { kind: 'cbz-section', section: i + 1, href: `section-${i + 1}.xhtml` },
          fraction: (i + 1) / this.scenario.units,
          chapterTitle: `图 ${i + 1}`,
        }
      case 'TXT': {
        const offset = Math.round(((i + 1) / this.scenario.units) * (this.scenario.textLength ?? 100000))
        return {
          ...base,
          position: { kind: 'txt-offset', offset },
          fraction: (i + 1) / this.scenario.units,
          chapterTitle: this.guessChapterTitle(i),
        }
      }
    }
  }

  private guessChapterTitle(i: number): string {
    const flat = flattenToc(this.scenario.toc)
    let picked = flat[0]?.title ?? '正文'
    for (const item of flat) {
      if (this.indexOfTarget(item.target) !== null && (this.indexOfTarget(item.target) ?? 0) <= i) picked = item.title
    }
    return picked
  }

  private guessChapterHref(i: number): string {
    const flat = flattenToc(this.scenario.toc)
    let href = flat[0] && flat[0].target.kind === 'epub-href' ? flat[0].target.href : ''
    for (const item of flat) {
      const idx = this.indexOfTarget(item.target)
      if (idx !== null && idx <= i && item.target.kind === 'epub-href') href = item.target.href
    }
    return href
  }

  private indexOfLocation(location: SavedLocation): number | null {
    const p = location.position
    if (p.kind === 'pdf-page') return Math.min(this.scenario.units, Math.max(1, p.page)) - 1
    if (p.kind === 'cbz-section') return Math.min(this.scenario.units, Math.max(1, p.section)) - 1
    if (p.kind === 'txt-offset') {
      const length = this.scenario.textLength ?? 100000
      return Math.min(this.scenario.units - 1, Math.max(0, Math.round((p.offset / length) * this.scenario.units)))
    }
    if (p.kind === 'epub-cfi') {
      const match = /\/4\/2\/(\d+):0$/.exec(p.cfi)
      if (!match) return null
      return Math.min(this.scenario.units - 1, Math.max(0, Number(match[1]) - 2))
    }
    return null
  }

  private indexOfTarget(target: NavigationTarget): number | null {
    switch (target.kind) {
      case 'epub-cfi':
        // Mock 不产 CFI 目标；EPUB 模拟仍走 href 定位。
        return null
      case 'pdf-page':
        return Math.min(this.scenario.units, Math.max(1, target.page)) - 1
      case 'cbz-section':
        return Math.min(this.scenario.units, Math.max(1, target.section)) - 1
      case 'txt-offset': {
        const length = this.scenario.textLength ?? 100000
        return Math.min(this.scenario.units - 1, Math.max(0, Math.round((target.offset / length) * this.scenario.units)))
      }
      case 'epub-href': {
        const flat = flattenToc(this.scenario.toc)
        const idx = flat.findIndex((item) => item.target.kind === 'epub-href' && item.target.href === target.href)
        if (idx < 0) return null
        // 目录条目映射到均匀分布的单元位（Mock 近似；P2 由 epub.js 真实 display 决定）
        return Math.round((idx / Math.max(1, flat.length - 1)) * (this.scenario.units - 1))
      }
    }
  }
}
