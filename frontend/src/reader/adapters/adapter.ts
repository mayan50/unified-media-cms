// 适配器行为契约（Design-1 §4）。实现可以是 .vue 视图 + composable，也可以是纯 TS 类；
// Shell 只依赖本接口，永远不 import 具体适配器或第三方阅读库。
import type {
  NavigationTarget,
  ReaderCapability,
  ReaderFormat,
  ReaderOptions,
  ReaderSearchResult,
  ReaderSource,
  ReaderTocItem,
  SavedLocation,
} from '../model/types.ts'

export interface AdapterContext {
  el: HTMLElement
  source: ReaderSource
  options: ReaderOptions
  /** 会话取消信号；TXT fetch 等异步操作必须接入。 */
  signal: AbortSignal
  /** 世代校验：过期会话的回调一律丢弃。 */
  isCurrentGeneration: () => boolean
}

export type ReaderStateSnapshot =
  | { phase: 'loading'; percent: number }
  | { phase: 'blocked'; reason: 'password'; submit: (pw: string) => void; error: boolean }
  /**
   * P2a 增量：阻塞由真实引擎自身的 UI 处理（如 vue-pdfz 原生密码遮罩）。
   * 外壳进入 blocked 相位（底栏/键盘禁用）但不绘制自己的遮罩卡片。
   */
  | { phase: 'blocked'; reason: 'native' }
  | { phase: 'restoring' }
  | { phase: 'ready'; pageCount?: number; sectionTotal?: number; chapterCount?: number }
  | { phase: 'error'; message: string; retry: () => void }

export interface ReaderAdapter {
  readonly format: ReaderFormat
  readonly capabilities: ReadonlySet<ReaderCapability>

  mount(ctx: AdapterContext): Promise<void>
  restore(location: SavedLocation): Promise<void>
  goTo(target: NavigationTarget): Promise<void>

  nextPage(): Promise<void>
  prevPage(): Promise<void>
  nextChapter?(): Promise<void>
  prevChapter?(): Promise<void>

  getToc(): Promise<ReaderTocItem[]>
  /**
   * C05 书内搜索：只读检索，不移动视图、不产生 location 事件、不改续读位置；
   * 跳转仅发生在 Shell 拿到命中后由用户明确选择。可取消（关闭面板/换词即中止）。
   */
  search?(query: string, signal: AbortSignal): Promise<ReaderSearchResult>
  getCurrent(): SavedLocation | null
  /**
   * P2a 增量：真实引擎自行判定当前章（如 epub.js relocated href 精确匹配），
   * 比模型层的字典序兜底更可靠；未实现时 Shell 回退 findCurrentChapter。
   */
  getActiveChapterId?(): string | null
  applyOptions(next: ReaderOptions): void

  onLocationChange(cb: (location: SavedLocation) => void): () => void
  onStateChange(cb: (state: ReaderStateSnapshot) => void): () => void
  destroy(): Promise<void>
}
