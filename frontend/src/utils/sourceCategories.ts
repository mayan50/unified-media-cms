/**
 * 元数据来源的真实用途分类（CC/Gemini 共用）。
 *
 * 来源能力 ID 来自 OrganizerSourceRegistry.Source#capabilityId：默认启用的两个来源为
 * `metadata.<declarationId>`（如 metadata.JjwxcScraperNode），其余为
 * `metadata.<pluginId>.<declarationId>`（如 metadata.qidian-scraper.QidianMetadataSource）。
 * 因此只匹配 ID/nodeType/名称里的来源标识片段，不假定固定 ID 形态；未知来源归入“其他来源”，
 * 不会被静默隐藏。分类只影响展示与筛选，不改变来源顺序、勾选或优先级计算。
 */
export interface SourceCategoryDefinition {
  id: string
  /** 中文兜底文案（公共词条由 Gemini 合入后优先使用词条）。 */
  label: string
  labelEn: string
  i18nKey: string
}

export const SOURCE_CATEGORIES: SourceCategoryDefinition[] = [
  { id: 'webnovel', label: '网络文学', labelEn: 'Web novels', i18nKey: 'organizer.sourceCategoryWebNovel' },
  { id: 'published', label: '出版图书', labelEn: 'Published books', i18nKey: 'organizer.sourceCategoryPublished' },
  { id: 'bibliography', label: '综合书目', labelEn: 'General bibliographies', i18nKey: 'organizer.sourceCategoryBibliography' },
  { id: 'other', label: '其他来源', labelEn: 'Other sources', i18nKey: 'organizer.sourceCategoryOther' },
]
export const ENRICHMENT_CATEGORY: SourceCategoryDefinition = {
  id: 'enrichment', label: '补充能力', labelEn: 'Enrichment', i18nKey: 'organizer.sourceCategoryEnrichment',
}

/** 按插件声明的实际来源标识归类；标记只在来源标识中出现，不会按中文显示名猜测。 */
const SOURCE_MARKERS: Record<string, string[]> = {
  webnovel: ['jjwxc', 'qidian', 'changpei', 'qqreading', 'qimao', 'fanqie', 'seventeen-k', 'zongheng'],
  published: ['douban', 'bookwalker', 'weread', 'commercialpress'],
  bibliography: ['nlc', 'openlibrary'],
}
export interface SourceLike { id: string; nodeType?: string | null; name?: string | null; category?: string | null }

export function sourceCategoryFor(source: SourceLike): string {
  const declared = source.category?.trim().toLowerCase()
  if (declared && SOURCE_CATEGORIES.some(item => item.id === declared)) return declared
  const tokens = [source.id, source.nodeType ?? '', source.name ?? ''].join(' ').toLowerCase()
  for (const [category, markers] of Object.entries(SOURCE_MARKERS))
    if (markers.some(marker => tokens.includes(marker))) return category
  return 'other'
}

export function categoryDefinition(id: string): SourceCategoryDefinition {
  return SOURCE_CATEGORIES.find(item => item.id === id) ?? SOURCE_CATEGORIES[SOURCE_CATEGORIES.length - 1]
}

/** 只返回当前真实存在的分类，顺序固定；没有其他来源时不显示“其他来源”。 */
export function sourceCategoriesFor(sources: SourceLike[]): SourceCategoryDefinition[] {
  const present = new Set(sources.map(sourceCategoryFor))
  return SOURCE_CATEGORIES.filter(item => present.has(item.id))
}
