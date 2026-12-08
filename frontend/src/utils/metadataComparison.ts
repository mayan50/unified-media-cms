import type { AssetDetailResponse, ScrapeSearchResult } from '@/api/types'

/**
 * 元数据候选对照行：当前值取自明确版本的有效资料（/assets/{id}/detail?contentVersionId=…
 * 的 effective 与 display 投影），候选值取自搜索结果；两者都为空的行不展示，避免噪声。
 * 字段键与后端按字段采用（BookMetadataAdoptionService.FIELD_KEYS）一致。
 *
 * 列表字段（别名/标签/分类）在人工采用时是“替换”而非合并：写入器 manual 模式只用候选列表
 * 覆盖旧值（BookDraftMetadataWriter），外部 ID 才是合并。界面说明须与此一致。
 */
export interface MetadataCompareRow {
  key: string
  current: string
  candidate: string
  locked: boolean
  changed: boolean
}

function text(value: unknown): string {
  if (value == null) return ''
  if (Array.isArray(value)) return value.filter(v => v != null && v !== '').join('、')
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  return String(value).trim()
}

function currentRow(creators: Array<{ name: string; role: string }>, role: string): string {
  return text(creators.filter(c => !c.role || c.role === role).map(c => c.name))
}

/** detailDraft 是宽松 Record（各来源字段命名不一），只做保守读取 */
function detailValue(detail: Record<string, unknown> | null | undefined, key: string): string {
  if (!detail) return ''
  return text(detail[key])
}

/** 候选的 isbn/translator 等存放在 detailDraft.extraData（BookDetailDraft 的 JSONB 扩展）。 */
function nestedExtraValue(detail: Record<string, unknown> | null | undefined, key: string): string {
  const nested = detail?.extraData
  if (nested && typeof nested === 'object') return text((nested as Record<string, unknown>)[key])
  return ''
}

function extraValue(detail: Record<string, unknown> | null | undefined, extra: Record<string, unknown> | null | undefined, key: string): string {
  return detailValue(detail, key) || nestedExtraValue(detail, key) || (extra ? text(extra[key]) : '')
}

export function buildMetadataCompareRows(
  current: AssetDetailResponse,
  candidate: ScrapeSearchResult,
  t: (key: string) => string,
): Array<MetadataCompareRow & { label: string }> {
  const a = current.asset
  const bd = current.bookDetail ?? null
  const bdExtra = bd?.extraData ?? null
  const draft = candidate.assetDraft ?? null
  const detail = candidate.detailDraft ?? null
  const extra = candidate.extraData ?? null
  // 锁在 detail 响应中是字符串数组（Asset/BookDetail 实体均为 Set<String>）。
  const locks = new Set<string>([...(a.lockedFields ?? []), ...(bd?.lockedFields ?? [])])
  const creators = current.displayCreators ?? current.creators ?? []
  const tags = current.displayTags ?? current.tags ?? []
  const categories = current.displayCategories ?? current.categories ?? []
  const pendingCreators = draft?.pendingCreators ?? {}
  const pendingExternalIds: Array<{ source: string; identifier: string }> = [
    ...(draft?.pendingExternalIds ?? []),
    ...(candidate.source && candidate.externalId ? [{ source: candidate.source, identifier: candidate.externalId }] : []),
  ]
  const pendingIdsText = text(pendingExternalIds.map(x => `${x.source}:${x.identifier}`))

  const rows: Array<{ key: string; current: string; candidate: string }> = [
    { key: 'title', current: text(current.effectiveTitle ?? a.title), candidate: text(draft?.title ?? candidate.title) },
    { key: 'author', current: currentRow(creators, 'AUTHOR'), candidate: text(pendingCreators.AUTHOR) },
    { key: 'summary', current: text(current.effectiveSummary ?? a.summary), candidate: text(draft?.summary) },
    { key: 'originalTitle', current: text(a.originalTitle), candidate: text(draft?.originalTitle) },
    { key: 'aliases', current: text(a.aliases), candidate: text(draft?.aliases) },
    { key: 'tagline', current: text(a.tagline), candidate: text(draft?.tagline) },
    { key: 'publishYear', current: text(current.effectivePublishYear ?? a.publishYear), candidate: text(draft?.publishYear ?? candidate.year) },
    { key: 'coverUrl', current: current.coverProxyUrl ? t('metadataCompare.coverPresent') : '', candidate: text(draft?.coverUrl) },
    { key: 'tags', current: text(tags.map(x => x.name)), candidate: text(draft?.pendingTagNames) },
    { key: 'categories', current: text(categories.map(x => x.name)), candidate: text(draft?.pendingCategoryNames) },
    { key: 'subtitle', current: text(bd?.subtitle), candidate: detailValue(detail, 'subtitle') },
    { key: 'publisher', current: text(bd?.publisher), candidate: detailValue(detail, 'publisher') },
    { key: 'publishedDate', current: text(bdExtra?.publishedDateText) || text(bd?.publishedDate), candidate: extraValue(detail, extra, 'publishedDate') },
    { key: 'language', current: text(bd?.language), candidate: detailValue(detail, 'language') },
    { key: 'pages', current: text(bd?.pages), candidate: detailValue(detail, 'pages') },
    { key: 'isbn', current: text(bdExtra?.isbn), candidate: extraValue(detail, extra, 'isbn') },
    { key: 'translator', current: currentRow(creators, 'TRANSLATOR') || text(bdExtra?.translator), candidate: text(pendingCreators.TRANSLATOR) || extraValue(detail, extra, 'translator') },
    { key: 'seriesName', current: text(bd?.seriesName), candidate: detailValue(detail, 'seriesName') },
    { key: 'seriesNumber', current: text(bd?.seriesNumber), candidate: detailValue(detail, 'seriesNumber') },
    { key: 'totalBooks', current: text(bd?.totalBooks), candidate: detailValue(detail, 'totalBooks') },
    { key: 'completionStatus', current: text(bd?.completionStatus), candidate: detailValue(detail, 'completionStatus') },
    { key: 'rating', current: text(bd?.rating), candidate: text(candidate.rating) || detailValue(detail, 'rating') },
    { key: 'externalIds', current: text(current.externalIds?.map(x => `${x.source}:${x.identifier}`)), candidate: pendingIdsText },
  ]
  return rows
    .filter(row => row.candidate !== '' || row.current !== '')
    .map(row => ({ ...row, label: t(`metadataCompare.fields.${row.key}`), locked: locks.has(row.key), changed: row.candidate !== row.current }))
}