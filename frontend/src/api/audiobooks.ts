import api, { csrfHeaders, notifyUnauthorized } from './index'

export type AudiobookCollectionMode = 'ORDERED' | 'INDEPENDENT'

export interface AudiobookSelection {
  sourceNodeId: string
  paths: string[]
  directory: boolean
}

export interface AudiobookChapter {
  title: string
  startMillis: number
  endMillis?: number | null
}

export interface AudiobookTrack {
  name: string
  durationMillis?: number | null
  chapters: AudiobookChapter[]
  metadata?: {
    artist?: string | null
    albumArtist?: string | null
    album?: string | null
    author?: string | null
    narrator?: string | null
    description?: string | null
  } | null
}

export interface AudiobookPreview {
  title: string
  author?: string | null
  narrator?: string | null
  tracks: (AudiobookTrack & { sourcePath: string })[]
}

export interface AudiobookMetadataCandidate {
  source: string
  externalId: string
  title: string
  author?: string | null
  narrator?: string | null
  description?: string | null
  publishedDate?: string | null
  durationMillis?: number | null
  url?: string | null
}

interface AudiobookImport extends AudiobookSelection {
  collectionMode: AudiobookCollectionMode
  targetLibraryId: string
  title: string
  author?: string
  narrator?: string
  description?: string | null
  source?: string
  externalId?: string
  sourceUrl?: string | null
  publishedDate?: string | null
}

export interface AudiobookProgress {
  fileId: string
  positionMillis: number
}

export interface AudiobookDetail {
  title: string
  author?: string | null
  narrator?: string | null
  collectionMode?: AudiobookCollectionMode | null
  tracks: (AudiobookTrack & { fileId: string; url: string })[]
  progress?: AudiobookProgress | null
}

export const previewAudiobook = (selection: AudiobookSelection, collectionMode: AudiobookCollectionMode, signal: AbortSignal) =>
  api.post<AudiobookPreview>('/audiobooks/preview', { ...selection, collectionMode }, { signal })

export const searchAudiobookMetadata = (title: string, author: string, region: string, signal: AbortSignal) =>
  api.get<AudiobookMetadataCandidate[]>('/audiobooks/metadata', { params: { title, author, region }, signal })

export const importAudiobook = (request: AudiobookImport) =>
  api.post<{ jobId: string; runId: string; status: string }>('/audiobooks/import', request)

export const getAudiobook = (assetId: string, signal: AbortSignal) =>
  api.get<AudiobookDetail>(`/audiobooks/${encodeURIComponent(assetId)}`, { signal })

export async function saveAudiobookProgress(assetId: string, progress: AudiobookProgress) {
  const response = await fetch(`/api/audiobooks/${encodeURIComponent(assetId)}/progress`, {
    method: 'PUT',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', ...csrfHeaders() },
    body: JSON.stringify(progress),
    keepalive: true,
    signal: AbortSignal.timeout(5000),
  })
  if (response.status === 401) notifyUnauthorized()
  if (!response.ok) throw new Error(`HTTP ${response.status}`)
}
