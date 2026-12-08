export const READER_SEARCH_LIMIT = 500

export function literalReaderSearch(query: string): RegExp {
  return new RegExp(query.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'giu')
}

export function readerSearchExcerpt(text: string, offset: number, length: number) {
  const collapseSpace = (value: string) => value.replace(/\s+/g, ' ')
  const before = collapseSpace(text.slice(Math.max(0, offset - 48), offset))
  const match = collapseSpace(text.slice(offset, offset + length))
  const after = collapseSpace(text.slice(offset + length, offset + length + 48))
  const excerpt = `${before}${match}${after}`
  const lead = excerpt.length - excerpt.trimStart().length
  return { excerpt: excerpt.trim(), matchStart: before.length - lead, matchLength: match.length }
}
