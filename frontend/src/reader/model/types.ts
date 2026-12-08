// ReaderShell 统一领域模型（Design-1 §3）。
// 本文件只包含类型契约；任何 .vue / 第三方库不得污染 model 层。
// 注意：tsconfig 开启 erasableSyntaxOnly，禁止 enum，全部用联合类型与 as const 对象。

export type ReaderFormat = 'EPUB' | 'PDF' | 'TXT' | 'CBZ'

/** 续读位置（落存储）。kind 同时承担判别标签与格式推导，静态杜绝格式/payload 错配。 */
export type SavedPosition =
  | { kind: 'epub-cfi'; cfi: string }
  | { kind: 'pdf-page'; page: number }
  | { kind: 'cbz-section'; section: number; href: string }
  | { kind: 'txt-offset'; offset: number }

/** 导航目标（目录点击/章节跳转/搜索结果直达，瞬态值，永不写入进度仓库）。 */
export type NavigationTarget =
  | { kind: 'epub-href'; href: string }
  /** C05 书内搜索：搜索命中的 CFI 直达（仅由明确选择结果触发）。 */
  | { kind: 'epub-cfi'; cfi: string }
  | { kind: 'pdf-page'; page: number }
  | { kind: 'cbz-section'; section: number; href: string }
  | { kind: 'txt-offset'; offset: number }

/**
 * 续读定位。fraction 可空：未知即 null，禁止虚构 0%（Design-1 §3.2，决策 5）。
 * chapterTitle 仅显示派生，不参与定位主键。
 */
export interface SavedLocation {
  position: SavedPosition
  fraction?: number | null
  chapterTitle?: string
  chapterHref?: string
  renditionFingerprint: string
  updatedAt: string
}

/** 后端 TXT 章节目录下发形态（对应 Design-1 §7 工单，P1 仅由 Mock 生产）。 */
export interface ReaderCatalogChapter {
  title: string
  charOffset: number
  lineNumber: number
}

/** 外壳 → 适配器的唯一输入。无版本不进入持久化流程，因此不接受 null。 */
export interface ReaderSource {
  url: string
  format: ReaderFormat
  fileName: string
  assetId: string
  contentVersionId: string
  fileId: string
  /** 载体 contentHash；恢复前与 SavedLocation.renditionFingerprint 比对。 */
  renditionFingerprint: string
  initialLocation: SavedLocation | null
  initialChapterTitle?: string
  tocFromCatalog?: ReaderCatalogChapter[]
}

export interface ReaderTocItem {
  id: string
  title: string
  level: number
  target: NavigationTarget
  children?: ReaderTocItem[]
}

export const READER_CAPABILITIES = {
  paginate: 'paginate',
  scroll: 'scroll',
  toc: 'toc',
  chapterNavigation: 'chapterNavigation',
  zoom: 'zoom',
  fontSize: 'fontSize',
  theming: 'theming',
  password: 'password',
  tapZones: 'tapZones',
  nativeToolbar: 'nativeToolbar',
  /** C05 书内搜索：EPUB/TXT 由外壳提供统一搜索入口；PDF 保留原生工具栏搜索。 */
  search: 'search',
} as const

export type ReaderCapability = (typeof READER_CAPABILITIES)[keyof typeof READER_CAPABILITIES]

export const READER_THEMES = {
  paper: 'paper',
  sepia: 'sepia',
  dark: 'dark',
} as const

export type ReaderTheme = (typeof READER_THEMES)[keyof typeof READER_THEMES]

export interface ReaderOptions {
  theme: ReaderTheme
  /** 百分比，100 为基准，步长 10 */
  fontSize: number
  lineHeight: number
  maxContentWidth: number
  zoom?: 'auto' | 'fit-width' | 'fit-page' | number
  imageFit?: 'contain' | 'width' | 'height'
}

export const DEFAULT_READER_OPTIONS: ReaderOptions = {
  theme: READER_THEMES.paper,
  fontSize: 100,
  lineHeight: 1.7,
  maxContentWidth: 760,
}

/**
 * C05 书内搜索：一次命中的可展示信息与直达目标。
 * excerpt 为命中上下文（空白已折叠）；matchStart/matchLength 用于列表内高亮。
 */
export interface ReaderSearchHit {
  id: string
  excerpt: string
  matchStart: number
  matchLength: number
  chapterTitle?: string
  target: NavigationTarget
}

export interface ReaderSearchResult {
  hits: ReaderSearchHit[]
  /** 命中数超过上限被截断时如实标记，外壳提示细化关键词。 */
  capped?: boolean
  /** 个别章节读取失败时如实计数，不冒充全书已检索。 */
  unsearchedSections?: number
}
