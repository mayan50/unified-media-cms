import api, { csrfHeaders, notifyUnauthorized } from '@/api'
import { formatOfPosition } from '../model/locator'
import type { ReaderFormat, SavedLocation } from '../model/types'
import { LocalProgressStore } from './LocalProgressStore'
import { isSavedLocation, type ProgressKey, type ReaderProgressStore } from './ReaderProgressStore'

export interface RecentReading {
  assetId: string
  fileId: string
  versionId: string | null
  title: string
  format: ReaderFormat
  location: SavedLocation
}

const writes = new Set<Promise<void>>()

export async function getRecentReading(
  params: { library?: string; assetId?: string; versionId?: string }, signal?: AbortSignal,
): Promise<RecentReading[]> {
  await Promise.all(writes)
  const { data } = await api.get<RecentReading[]>('/reader-progress', { params, signal, timeout: 2500 })
  return Array.isArray(data) ? data.filter(item => item && isSavedLocation(item.location)
    && formatOfPosition(item.location.position) === item.format) : []
}

function progressParams(key: ProgressKey) {
  return { assetId: key.assetId, ...(key.versionId === `file-${key.fileId}` ? {} : { versionId: key.versionId }) }
}

export class ServerProgressStore implements ReaderProgressStore {
  private readonly local = new LocalProgressStore()

  async load(key: ProgressKey, signal?: AbortSignal): Promise<SavedLocation | null> {
    await Promise.all(writes)
    const local = await this.local.load(key)
    try {
      const { data } = await api.get<SavedLocation | ''>(`/reader-progress/${key.fileId}`, {
        params: progressParams(key), signal, timeout: 2500,
      })
      if (isSavedLocation(data) && (!local || data.renditionFingerprint !== local.renditionFingerprint
        || Date.parse(data.updatedAt) >= Date.parse(local.updatedAt))) return data
    } catch {
      // Reading can still open while the progress service is unavailable.
    }
    return local
  }

  async save(key: ProgressKey, location: SavedLocation): Promise<void> {
    void this.local.save(key, location)
    const params = new URLSearchParams(progressParams(key))
    const write = fetch(`/api/reader-progress/${key.fileId}?${params}`, {
      method: 'PUT',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', ...csrfHeaders() },
      body: JSON.stringify(location),
      keepalive: true,
      signal: AbortSignal.timeout(4000),
    }).then((response) => {
      if (response.status === 401) notifyUnauthorized()
      else if (!response.ok) console.warn(`[reader-progress] save failed: HTTP ${response.status}`)
    }, () => {})
    writes.add(write)
    await write
    writes.delete(write)
  }
}
