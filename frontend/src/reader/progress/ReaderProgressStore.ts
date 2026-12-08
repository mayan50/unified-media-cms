import type { SavedLocation } from '../model/types.ts'

export interface ProgressKey {
  assetId: string
  versionId: string
  fileId: string
}

export interface ReaderProgressStore {
  load(key: ProgressKey): Promise<SavedLocation | null>
  save(key: ProgressKey, location: SavedLocation): Promise<void>
}

export function isSavedLocation(value: unknown): value is SavedLocation {
  if (!value || typeof value !== 'object') return false
  const { position, renditionFingerprint, updatedAt, fraction, chapterTitle, chapterHref } = value as Partial<SavedLocation>
  if (!position || typeof renditionFingerprint !== 'string' || !renditionFingerprint
    || typeof updatedAt !== 'string' || !Number.isFinite(Date.parse(updatedAt))
    || (fraction != null && (typeof fraction !== 'number' || !Number.isFinite(fraction) || fraction < 0 || fraction > 1))
    || (chapterTitle != null && typeof chapterTitle !== 'string') || (chapterHref != null && typeof chapterHref !== 'string')) return false

  switch (position.kind) {
    case 'epub-cfi': return typeof position.cfi === 'string' && !!position.cfi
    case 'pdf-page': return Number.isSafeInteger(position.page) && position.page >= 1
    case 'txt-offset': return Number.isSafeInteger(position.offset) && position.offset >= 0
    case 'cbz-section': return Number.isSafeInteger(position.section) && position.section >= 0
      && typeof position.href === 'string' && !!position.href
    default: return false
  }
}

export function progressStorageKey(key: ProgressKey): string {
  return `cms.reader.v2.${key.assetId}.${key.versionId}.${key.fileId}`
}
