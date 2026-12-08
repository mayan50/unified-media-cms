// W2 reader MVP: reading position persistence in localStorage.
// Keyed by asset + content version (falls back to file id for unversioned files).
// V87 backend table will replace this behind the same interface.
export type ReaderPosition =
  | { kind: 'epub-cfi'; cfi: string; updatedAt: number }
  | { kind: 'pdf-page'; page: number; updatedAt: number }
  | { kind: 'cbz-section'; href: string; section: number; updatedAt: number }
  | { kind: 'txt-scroll'; scrollTop: number; fraction: number; updatedAt: number }

const PREFIX = 'cms.reader.v1.'

function storageKey(assetId: string, versionId: string | null | undefined, fileId: string): string {
  return `${PREFIX}${assetId}.${versionId || 'noversion'}.${fileId}`
}

export function loadPosition(
  assetId: string,
  versionId: string | null | undefined,
  fileId: string,
): ReaderPosition | null {
  try {
    const raw = localStorage.getItem(storageKey(assetId, versionId, fileId))
    if (!raw) return null
    const parsed = JSON.parse(raw) as ReaderPosition
    return typeof parsed?.kind === 'string' ? parsed : null
  } catch {
    return null
  }
}

export function savePosition(
  assetId: string,
  versionId: string | null | undefined,
  fileId: string,
  position: ReaderPosition,
): void {
  try {
    localStorage.setItem(storageKey(assetId, versionId, fileId), JSON.stringify(position))
  } catch {
    // storage full or disabled: reading must never break because progress could not be saved
  }
}

export function clearPosition(
  assetId: string,
  versionId: string | null | undefined,
  fileId: string,
): void {
  try {
    localStorage.removeItem(storageKey(assetId, versionId, fileId))
  } catch {
    // ignore
  }
}
