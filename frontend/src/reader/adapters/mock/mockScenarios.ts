// P1 Mock 数据：四种格式的目录/能力/进度差异，以及失败、密码、版本切换场景。
// P2 真实适配器迁回后本文件仅保留给测试与文档演示使用。
import type { ReaderCapability, ReaderFormat, ReaderTocItem } from '../../model/types.ts'

export interface MockScenario {
  id: string
  label: string
  format: ReaderFormat
  capabilities: ReaderCapability[]
  toc: ReaderTocItem[]
  /** 可导航单元总数：PDF=页数，CBZ=图数，EPUB=页位，TXT=滚动档位 */
  units: number
  loadingMs: number
  failFirstMount?: boolean
  password?: boolean
  /** 模拟恢复点在当前载体上失效（如 CFI 越界） */
  restoreInvalid?: boolean
  /** destroy 后仍有迟到事件，用于验证世代/销毁闸门 */
  staleEventAfterDestroyMs?: number
  textLength?: number
  fileName: string
}

const epubToc: ReaderTocItem[] = [
  {
    id: 'c1', title: '第一章 初春', level: 0,
    target: { kind: 'epub-href', href: 'chapter1.xhtml' },
    children: [
      { id: 'c1-1', title: '1.1 来信', level: 1, target: { kind: 'epub-href', href: 'chapter1.xhtml#sec1' } },
      { id: 'c1-2', title: '1.2 启程', level: 1, target: { kind: 'epub-href', href: 'chapter1.xhtml#sec2' } },
    ],
  },
  {
    id: 'c2', title: '第二章 山城', level: 0,
    target: { kind: 'epub-href', href: 'chapter2.xhtml' },
    children: [
      { id: 'c2-1', title: '2.1 雨夜', level: 1, target: { kind: 'epub-href', href: 'chapter2.xhtml#sec1' } },
    ],
  },
  { id: 'c3', title: '第三章 归途', level: 0, target: { kind: 'epub-href', href: 'chapter3.xhtml' } },
]

const cbzToc: ReaderTocItem[] = Array.from({ length: 10 }, (_, i) => ({
  id: `cbz-${i + 1}`,
  title: `图 ${i + 1}`,
  level: 0,
  target: { kind: 'cbz-section', section: i + 1, href: `section-${i + 1}.xhtml` },
}))

const txtToc: ReaderTocItem[] = [
  { id: 't1', title: '楔子', level: 0, target: { kind: 'txt-offset', offset: 0 } },
  { id: 't2', title: '第一章 风起', level: 0, target: { kind: 'txt-offset', offset: 12000 } },
  { id: 't3', title: '第二章 云涌', level: 0, target: { kind: 'txt-offset', offset: 38000 } },
  { id: 't4', title: '第三章 日落', level: 0, target: { kind: 'txt-offset', offset: 71000 } },
]

export const MOCK_SCENARIOS: MockScenario[] = [
  {
    id: 'epub', label: 'EPUB（目录/续读 CFI，无百分比）', format: 'EPUB', fileName: '梦里花开.epub',
    capabilities: ['paginate', 'toc', 'chapterNavigation', 'fontSize', 'theming', 'tapZones'],
    toc: epubToc, units: 12, loadingMs: 500,
  },
  {
    id: 'pdf', label: 'PDF（无目录，原生工具栏）', format: 'PDF', fileName: '图谱.pdf',
    capabilities: ['paginate', 'zoom', 'password', 'nativeToolbar', 'theming'],
    toc: [], units: 24, loadingMs: 600,
  },
  {
    id: 'pdf-pw', label: 'PDF（加密，密码阻塞态）', format: 'PDF', fileName: '机密图谱.pdf',
    capabilities: ['paginate', 'zoom', 'password', 'nativeToolbar', 'theming'],
    toc: [], units: 8, loadingMs: 300, password: true,
  },
  {
    id: 'cbz', label: 'CBZ（实验性，图册目录）', format: 'CBZ', fileName: '短篇集.cbz',
    capabilities: ['paginate', 'toc', 'chapterNavigation', 'zoom', 'tapZones', 'theming'],
    toc: cbzToc, units: 10, loadingMs: 400,
  },
  {
    id: 'txt', label: 'TXT（章节目录 + 滚动百分比）', format: 'TXT', fileName: '长河.txt.gz',
    capabilities: ['scroll', 'toc', 'chapterNavigation', 'fontSize', 'theming'],
    toc: txtToc, units: 20, loadingMs: 350, textLength: 100000,
  },
  {
    id: 'fail', label: '故障注入（首次加载失败 + 重试）', format: 'EPUB', fileName: 'broken.epub',
    capabilities: ['paginate', 'toc', 'chapterNavigation', 'theming'],
    toc: epubToc, units: 6, loadingMs: 300, failFirstMount: true,
  },
]

/** 同一资产的两个转换产物：指纹不同，进度不得互串。 */
export const MOCK_VERSION_SCENARIOS: Record<'v1' | 'v2', MockScenario> = {
  v1: {
    id: 'epub-v1', label: '版本 v1（指纹 A）', format: 'EPUB', fileName: '作品-v1.epub',
    capabilities: ['paginate', 'toc', 'chapterNavigation', 'fontSize', 'theming', 'tapZones'],
    toc: epubToc, units: 12, loadingMs: 300, staleEventAfterDestroyMs: 150,
  },
  v2: {
    id: 'epub-v2', label: '版本 v2（指纹 B，重转产物）', format: 'EPUB', fileName: '作品-v2.epub',
    capabilities: ['paginate', 'toc', 'chapterNavigation', 'fontSize', 'theming', 'tapZones'],
    toc: epubToc, units: 12, loadingMs: 300, staleEventAfterDestroyMs: 150,
  },
}
