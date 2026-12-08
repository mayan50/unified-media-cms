// P2a 真实 PDF 适配器：vue-pdfz 的搜索/缩放/打印/下载/快捷键/密码遮罩全部保留在
// PdfReader 内部（nativeToolbar/password 能力位），本类只做页码定位与契约映射。
// 决策 6：不向 PDF 页面像素下发主题反转，主题只作用于外壳容器与控件。
import type { AppContext } from 'vue'
import type { PdfDocumentMeta } from 'vue-pdfz'
import { mountVueHost, type VueHostHandle } from '../shared/mountVueHost.ts'
import { pdfjsWasmBaseUrl } from './pdfjsWasm.ts'
import PdfAdapterHost from './PdfAdapterHost.vue'
import type { AdapterContext, ReaderAdapter, ReaderStateSnapshot } from '../adapter.ts'
import { READER_CAPABILITIES, type ReaderCapability, type ReaderOptions, type NavigationTarget, type ReaderTocItem, type SavedLocation } from '../../model/types.ts'

interface PdfHostExpose {
  next: () => void
  prev: () => void
  goToPage: (n: number) => void
}

export class PdfAdapter implements ReaderAdapter {
  readonly format = 'PDF' as const
  readonly capabilities: ReadonlySet<ReaderCapability> = new Set<ReaderCapability>([
    READER_CAPABILITIES.paginate,
    READER_CAPABILITIES.zoom,
    READER_CAPABILITIES.password,
    READER_CAPABILITIES.nativeToolbar,
    READER_CAPABILITIES.theming,
  ])

  private readonly appContext: AppContext
  private ctx: AdapterContext | null = null
  private handle: VueHostHandle | null = null
  private readonly locationCallbacks = new Set<(l: SavedLocation) => void>()
  private readonly stateCallbacks = new Set<(s: ReaderStateSnapshot) => void>()
  private current: SavedLocation | null = null
  private pageTotal = 0
  private initialPage = 1
  private options: ReaderOptions | null = null
  private destroyed = false
  // vue-pdfz 的 loading-progress 在文档 ready 后仍会持续（全文检索/Range 流式拉取），
  // 阶段必须单调：ready/blocked/error 之后不得再被进度事件打回 loading。
  private settled = false
  // 续读恢复守卫：vue-pdfz 1.0.3 在带初始页码 remount 时，loaded 之后虚拟列表会因
  // 估算高度/ spacer 重算连发一串伪 page-change（实测 62→67→239→231），把恢复页码冲掉。
  // 守卫窗口内只接受目标页事件，窗口结束后主动 goToPage 校正一次真实滚动位置。
  // 2026-11-06 包二 P2 收口：ready 延迟到校正窗口结束后才开放——窗口内遮罩仍在、
  // 用户无法操作，从根上消除“界面已可操作却吞页/强制跳回”；用户一旦导航立即解除校正。
  private settlePage: number | null = null
  private settleDeadline = 0
  private settleTimers: ReturnType<typeof setTimeout>[] = []
  private readySent = false
  private userNavigated = false
  private readyMeta: PdfDocumentMeta | null = null

  constructor(appContext: AppContext) {
    this.appContext = appContext
  }

  async mount(ctx: AdapterContext): Promise<void> {
    this.ctx = ctx
    this.destroyed = false
    this.current = null
    this.pageTotal = 0
    this.settled = false
    this.readySent = false
    this.userNavigated = false
    this.readyMeta = null
    this.clearSettleGuard()
    this.emitState({ phase: 'loading', percent: 5 })

    const initialPage = ctx.source.initialLocation
      && ctx.source.initialLocation.position.kind === 'pdf-page'
      && ctx.source.initialLocation.renditionFingerprint === ctx.source.renditionFingerprint
      ? ctx.source.initialLocation.position.page
      : 1
    this.initialPage = initialPage

    this.handle = mountVueHost(ctx.el, PdfAdapterHost, {
      url: ctx.source.url,
      initialPage,
      // 扫描件（JBIG2/OpenJPEG）需要 pdfjs 6.x wasm 资产；MVP 直连 PdfReader 不传此参
      wasmUrl: pdfjsWasmBaseUrl(),
      onReady: (meta: PdfDocumentMeta) => this.alive(ctx) && this.handleReady(meta),
      onPage: (page: number, total: number) => this.alive(ctx) && this.handlePage(page, total),
      onError: (message: string) => this.alive(ctx) && this.failSettleCycle() && this.emitState({
        phase: 'error',
        message: message || 'PDF 加载失败',
        retry: () => void this.remount(ctx),
      }),
      // 原生阻塞与错误同级：校正窗口必须立即作废，否则待发 ready 会覆盖密码遮罩
      onPasswordRequired: () => this.alive(ctx) && this.failSettleCycle() && this.emitState({ phase: 'blocked', reason: 'native' }),
      onLoadingProgress: (progress: { percent: number }) => this.alive(ctx) && !this.settled
        && this.emitState({ phase: 'loading', percent: Math.max(5, Math.min(99, progress.percent)) }),
    }, this.appContext)
  }

  async restore(location: SavedLocation): Promise<void> {
    const ctx = this.ctx
    if (!ctx) throw new Error('adapter 尚未 mount')
    if (location.renditionFingerprint !== ctx.source.renditionFingerprint) {
      throw new Error('恢复点指纹与当前载体不匹配')
    }
    if (location.position.kind !== 'pdf-page') throw new Error('PDF 恢复点类型不匹配')
    this.host()?.goToPage(location.position.page)
  }

  async goTo(target: NavigationTarget): Promise<void> {
    if (target.kind !== 'pdf-page') return
    this.markUserNavigation()
    this.host()?.goToPage(target.page)
  }

  async nextPage(): Promise<void> { this.markUserNavigation(); this.host()?.next() }
  async prevPage(): Promise<void> { this.markUserNavigation(); this.host()?.prev() }

  async getToc(): Promise<ReaderTocItem[]> {
    // 决策 1：不另建 pdfjs 实例做大纲；首版 vue-pdfz 原生能力之外不提供目录
    return []
  }

  getCurrent(): SavedLocation | null {
    return this.current
  }

  applyOptions(next: ReaderOptions): void {
    // PDF 仅容器级主题；字号/行距不下发画布，像素不反转（决策 6）
    this.options = next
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
    this.clearSettleGuard()
    this.handle?.unmountHost() // vue-pdf-embed onBeforeUnmount 内部销毁 document/loadingTask
    this.handle = null
    this.locationCallbacks.clear()
    this.stateCallbacks.clear()
    this.ctx = null
  }

  // ---- 内部 ---------------------------------------------------------------

  private host(): PdfHostExpose | undefined {
    return this.handle?.vnode?.component?.exposed as PdfHostExpose | undefined
  }

  private alive(ctx: AdapterContext): boolean {
    return !this.destroyed && ctx.isCurrentGeneration()
  }

  private async remount(ctx: AdapterContext): Promise<void> {
    this.handle?.unmountHost()
    this.handle = null
    await this.mount(ctx)
  }

  private handleReady(meta: PdfDocumentMeta): void {
    this.pageTotal = meta.pageCount
    this.settled = true
    this.readyMeta = meta
    // vue-pdfz 首屏不发 page-change；就绪时主动上报首页定位，避免底栏长期“位置未知”
    if (!this.current) {
      this.handlePage(this.initialPage, meta.pageCount)
    }
    // 仅续读（initialPage>1）需要守卫：首开场景 settleDocument 天然落在顶部，实测无抖动。
    // 先让虚拟列表的布局抖动跑完，再用 vue-pdfz 自带 goToPage 校正真实滚动位置；
    // ready 延迟到窗口结束才发出，遮罩在此之前一直拦截交互，用户导航不可能被守卫吞掉。
    if (this.initialPage > 1 && !this.userNavigated) {
      const ctx = this.ctx
      this.settlePage = this.initialPage
      this.settleDeadline = Date.now() + 700
      const enforce = setTimeout(() => {
        if (this.destroyed || !ctx?.isCurrentGeneration() || this.userNavigated) return
        this.host()?.goToPage(this.initialPage)
      }, 220)
      const open = setTimeout(() => {
        if (this.destroyed || !ctx?.isCurrentGeneration()) return
        this.settlePage = null
        this.emitReadyOnce()
      }, 700)
      this.settleTimers.push(enforce, open)
    } else {
      this.emitReadyOnce()
    }
  }

  private emitReadyOnce(): void {
    if (this.readySent || !this.readyMeta) return
    this.readySent = true
    this.emitState({ phase: 'ready', pageCount: this.readyMeta.pageCount })
  }

  /**
   * 用户主动导航（底栏按钮/键盘/目录）：立即结束恢复校正——之后的 page-change 全部采信，
   * 待发的强制跳转作废；若校正尚未开放 ready，则立刻开放，避免用户操作被遮罩后的守卫纠正。
   */
  private markUserNavigation(): void {
    if (this.userNavigated) return
    this.userNavigated = true
    this.settlePage = null
    if (!this.readySent) this.emitReadyOnce()
  }

  private handlePage(page: number, total: number): void {
    const ctx = this.ctx
    if (!ctx) return
    // 恢复守卫窗口内的伪 page-change 直接丢弃；目标页事件照常放行
    if (this.settlePage !== null && Date.now() <= this.settleDeadline && page !== this.settlePage) return
    if (total > 0) this.pageTotal = total
    this.current = {
      position: { kind: 'pdf-page', page },
      fraction: total > 0 ? page / total : null,
      renditionFingerprint: ctx.source.renditionFingerprint,
      updatedAt: new Date().toISOString(),
    }
    for (const cb of this.locationCallbacks) cb(this.current)
  }

  private emitState(state: ReaderStateSnapshot): void {
    if (this.destroyed) return
    if (this.ctx && !this.ctx.isCurrentGeneration()) return
    for (const cb of this.stateCallbacks) cb(state)
  }

  private clearSettleGuard(): void {
    while (this.settleTimers.length) clearTimeout(this.settleTimers.pop())
    this.settlePage = null
    this.settleDeadline = 0
  }

  /**
   * 错误/阻塞终结本轮校正：清掉 220ms 强制跳页与 700ms 待发 ready，
   * 保证终态（error/blocked）不会被迟到定时器覆盖；settled 同时阻断后续进度回退。
   * 重试走 remount→mount，mount 开头即 clearSettleGuard 并复位全部周期字段，新周期不受影响。
   */
  private failSettleCycle(): boolean {
    this.settled = true
    this.clearSettleGuard()
    return true
  }
}
