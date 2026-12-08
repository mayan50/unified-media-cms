import api from './index'

// 多存储资源库（LIBRARY-01 首包 A）前后端契约；视图只依赖这些 DTO，不依赖表结构。
export type RetentionPolicy = 'LONG_TERM' | 'CACHE_ONLY'
export type DirectoryRole = 'SOURCE' | 'TARGET' | 'MEDIA_FORMAL'
export type IngestMode = 'IN_PLACE' | 'COPY' | 'MOVE' | 'RESTORE'
export type ScanScopeMode = 'LIBRARY' | 'CROSS_LIBRARY'
export type SyncState = 'SYNCED' | 'PENDING_SYNC' | 'SYNC_FAILED' | 'CONFLICT'

export interface MediaLibrary {
  id: string
  name: string
  allowedMediaTypes: string[]
  settings: Record<string, unknown>
  metadataRetention: RetentionPolicy
  formalMetadataNodeId: string | null
  formalMetadataRoot: string | null
  localMetadataRoot: string
  contentDirectoryId?: string | null
  contentStorageNodeId?: string | null
  contentRoot?: string | null
  /**
   * 内容目录可读名（2026-11-21 存库定案）：云端目录的 canonical 路径是数字 ID，
   * 面包屑名链随配置落库直出，首屏不闪数字；历史库未回填时为 null，前端解析后经
   * updateLibraryDirectoryDisplayName 写回（目录改名后由前端发现差异时同步更新）。
   */
  contentDisplayPath?: string | null
  /** 持久化优先级顺序（REQ-LIBRARY-01 2026-11-17 定案）：越靠前越优先，管理页与整理弹窗共用。 */
  displayOrder: number
  /** 遗留兼容字段：默认库概念已撤下，后端恒为 false；保留以兼容旧响应，不参与任何预选或展示。 */
  isDefault: boolean
  workCount?: number
  typeCounts?: Record<string, number>
  activeScanJobId?: string | null
  activeScanRunId?: string | null
  createdAt?: string
  updatedAt?: string
}

export interface MediaLibraryDirectory {
  id: string
  libraryId: string
  storageNodeId: string
  rootPath: string
  role: DirectoryRole
  displayName: string
  createdAt?: string
}

export interface GroupSummary {
  id: string
  libraryId: string
  assetId: string | null
  title: string
  workKey: string
  groupKey: string
  mediaType: string
  organizationMode: string
  syncState: SyncState
  status: string
  entryCount: number
  fileCount: number
  revision: number
  versionTraits: Record<string, unknown>
  /** 全部库聚合浏览时标注归属库；单库浏览与 libraryId 一致 */
  libraryName: string
  /** 已采用资料中的作者；缺字段为 null，不堆空位 */
  author: string | null
  /** 是否已登记封面（卡片据此用真实封面代理或统一占位，不伪造） */
  hasCover: boolean
}

export interface FileView {
  supplement?: { kind: 'SOUNDTRACK' | 'TRAILER' | 'INTERVIEW' | 'AFTERWORD' | 'BONUS' | 'OTHER'; title?: string; description?: string }
  collectionFileId: string
  assetFileId: string
  entryId: string | null
  fileName: string
  storageName: string
  remotePath: string
  mediaFormat: string
  mimeType: string
  role: string
  position: number
  contentSha256: string
  fileSize: number | null
  resourceState: string
  coverageNote: string | null
  // 返工 R6：经真实可达性/hash 核验的打开入口；不可达时 openUrl 为 null 且状态如实标注。
  vfsUri: string | null
  openUrl: string | null
  contentAccessible: boolean
  accessState: 'VERIFIED' | 'HASH_MISMATCH' | 'MISSING' | 'NODE_MISSING' | 'REMOTE_PRESENT_UNVERIFIED' | 'UNREADABLE' | string
}

export interface EntryView {
  id: string
  sourceKey: string
  displayName: string
  position: number
  coverage: Record<string, unknown>
  traits: Record<string, unknown>
  publicationMetadata: Record<string, unknown>
  lockedFields: string[]
  files: FileView[]
}

export interface GroupDetail {
  id: string
  libraryId: string
  libraryName: string
  assetId: string | null
  title: string
  workKey: string
  groupKey: string
  mediaType: string
  organizationMode: string
  syncState: SyncState
  status: string
  revision: number
  formalLocator: string | null
  manifestSha256: string | null
  lastSyncError: string | null
  cachePresent: boolean
  versionTraits: Record<string, unknown>
  sourceSnapshot: Record<string, unknown>
  adoptedMetadata: Record<string, unknown>
  lockedFields: string[]
  automationLocked: boolean
  entries: EntryView[]
  looseFiles: FileView[]
  // 返工 R7：资料真实回读来源（CACHE/FORMAL/UNAVAILABLE）及与库内指纹的一致性。
  metadataReadSource: 'CACHE' | 'FORMAL' | 'UNAVAILABLE' | string
  manifestReadSha256: string | null
  manifestReadMatchesDb: boolean
}

export interface ScrapeSource {
  source: string
  label: string
  requiresCookie: boolean
  supportedMediaTypes: string[]
  searchFields: Array<{ key: string; label: string; type: string; required: boolean }>
}

export interface ScrapeSearchResult {
  source: string
  externalId: string
  externalUrl: string | null
  warnings: string[]
  assetDraft: {
    title?: string
    summary?: string
    author?: string
    tagline?: string
    publishYear?: number
    pendingTagNames?: string[]
    pendingExternalIds?: Array<Record<string, string>>
  } | null
  detailDraft?: unknown
  extraData?: Record<string, string>
}

export interface RestoreReport {
  jobId: string
  manifests: number
  restored: number
  skipped: number
  missingFiles: number
  missing: string[]
  errors: string[]
}

export interface CreateLibraryRequest {
  name: string
  allowedMediaTypes: string[]
  settings?: Record<string, unknown>
  /** 普通建库不再要求选择保存策略或缓存目录；不传时后端按系统默认长期保存安排。 */
  retention?: RetentionPolicy
  formalMetadataNodeId?: string | null
  formalMetadataRoot?: string | null
  /** 兼容字段：旧客户端显式指定本地资料根时仍可提交；新界面不填写。 */
  localMetadataRoot?: string
  contentStorageNodeId: string
  contentRoot: string
  /** 目录选择器解析出的可读路径（云端面包屑名链）；不传时后端以 contentRoot 原文入库。 */
  contentDisplayPath?: string
}

export const listLibraries = () => api.get<MediaLibrary[]>('/libraries')
/** U4：服务器侧生成的每库唯一本地资料根建议（只读，不在磁盘预建目录）。 */
export const getDefaultLocalRoot = (name?: string) =>
  api.get<{ storageNodeId: string; path: string; baseRoot: string }>('/libraries/default-local-root',
    { params: name ? { name } : {} })
export const createLibrary = (body: CreateLibraryRequest) => api.post<MediaLibrary>('/libraries', body)
/**
 * 内容目录可读名回填（2026-11-21 定案）：前端浏览解析出云端面包屑名链后写回——
 * 历史库存量补齐与目录改名同步共用；只认路径形态，库名冒充会被后端拒绝。
 */
export const updateLibraryDirectoryDisplayName =
  (libraryId: string, directoryId: string, displayPath: string) =>
    api.put<MediaLibraryDirectory>(`/libraries/${libraryId}/directories/${directoryId}/display-name`, { displayPath })
export const getLibrary = (id: string) =>
  api.get<{ library: MediaLibrary; directories: MediaLibraryDirectory[] }>(`/libraries/${id}`)
/** 删除空资源库：库内仍有版本组时后端拒绝（400 带明确原因）；物理文件从不被系统删除。 */
export const deleteLibrary = (id: string) => api.delete<void>(`/libraries/${id}`)
export const addLibraryDirectory = (id: string, body: {
  storageNodeId: string; rootPath: string; role: DirectoryRole; displayName?: string
}) => api.post<MediaLibraryDirectory>(`/libraries/${id}/directories`, body)
export const updateLibrarySettings = (id: string, settings: Record<string, unknown>) =>
  api.put<MediaLibrary>(`/libraries/${id}/settings`, { settings })
export const switchRetentionPolicy = (id: string, body: {
  retention: RetentionPolicy; formalMetadataNodeId: string; formalMetadataRoot: string
}) => api.post<MediaLibrary>(`/libraries/${id}/policy-switch`, body)
/**
 * 更改正式资料位置：只影响后续写入；既有资料继续在原位置读写。
 * 不传位置表示后续写入回到系统默认安排。
 */
export const updateFormalLocation = (id: string, body: {
  formalMetadataNodeId?: string | null; formalMetadataRoot?: string | null
}) => api.post<MediaLibrary>(`/libraries/${id}/formal-location`, body)

/** 资源库可重建副本的系统缓存策略（系统级设置，不在单个资源库上配置）。 */
export interface LibraryCachePolicy {
  enabled: boolean
  maxBytes: number
  retentionDays: number
  autoCleanupEnabled: boolean
}
export interface LibraryCacheSweep {
  libraries: number
  evictedGroups: number
  evictedBytes: number
  evictedFiles: number
  protectedGroups: number
  state: string
  detail: string | null
  /** 统一预算：全部资源库副本合计共用一个上限，不是逐库各给一份。 */
  budgetBytes?: number
  remainingBytes?: number
  overBudget?: boolean
  overBudgetBytes?: number
}
export interface LibraryCacheUsage {
  libraryId: string
  name: string
  cachePath: string | null
  legacyCachePath: string | null
  /** null 表示统计不完整，不能按 0 展示。 */
  bytes: number | null
  files: number
  protectedBytes: number | null
  protectedFiles: number
  reclaimableBytes: number | null
  pendingGroups: number
  state: 'COMPLETE' | 'INCOMPLETE'
  detail: string | null
}
export const getLibraryCachePolicy = () =>
  api.get<LibraryCachePolicy>('/settings/cache/libraries')
export const saveLibraryCachePolicy = (body: LibraryCachePolicy) =>
  api.put<{ policy: LibraryCachePolicy; sweep: LibraryCacheSweep }>('/settings/cache/libraries', body)
export const listLibraryCacheUsage = () =>
  api.get<LibraryCacheUsage[]>('/libraries/cache-usage')
/** 持久化优先级顺序；order 必须恰好包含当前全部库 ID；后端只写 display_order 一列。 */
export const reorderLibraries = (order: string[]) =>
  api.post<MediaLibrary[]>('/libraries/reorder', { order })
export const evictLibraryCache = (id: string) =>
  api.post<LibraryScanSubmission>(`/libraries/${id}/evict`)
export const listLibraryGroups = (id: string, type?: string) =>
  api.get<GroupSummary[]>(`/libraries/${id}/groups`, { params: type ? { type } : {} })
export const listAllGroups = (type?: string) =>
  api.get<GroupSummary[]>('/libraries/groups/all', { params: type ? { type } : {} })

export const browseCollections = (libraryId?: string, type?: string) =>
  api.get<GroupSummary[]>('/collections', { params: { libraryId, type } })
export const getCollectionGroup = (id: string) => api.get<GroupDetail>(`/collections/${id}`)
/** 统一资产详情 → 所属收藏版本组入口（同作品不同库/多版本各自独立，不合并）。 */
export const listGroupsByAsset = (assetId: string) =>
  api.get<GroupSummary[]>(`/collections/by-asset/${assetId}`)
export const manualAdopt = (id: string, patch: Record<string, unknown>, addLocks: string[] = []) =>
  api.post<Record<string, unknown>>(`/collections/${id}/adopt`, { patch, addLocks })
export const setGroupLocks = (id: string, fields: string[], automationLocked: boolean) =>
  api.post<Record<string, unknown>>(`/collections/${id}/locks`, { fields, automationLocked })
export const reorderGroupEntries = (id: string, order: string[]) =>
  api.post<Record<string, unknown>>(`/collections/${id}/reorder`, { order })
export const syncGroupManifest = (id: string) => api.post<Record<string, unknown>>(`/collections/${id}/sync`)
export const getGroupManifest = (id: string) => api.get<Record<string, unknown>>(`/collections/${id}/manifest`)
export const uploadGroupCover = (id: string, file: File) => {
  const form = new FormData()
  form.append('file', file)
  return api.post<Record<string, unknown>>(`/collections/${id}/cover`, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
}
export const groupCoverUrl = (id: string) => `/api/collections/${id}/cover`

// LIBRARY-01 作业整合：扫描提交挂到原任务承载（PipelineJob.libraryScanRequest），
// 后端返回 202 {jobId, libraryId, name}；进度/取消/重试/分项结果在原处理记录与任务记录操作。
export interface LibraryScanSubmission {
  jobId: string
  runId: string
  libraryId: string
  name: string
}
export const startLibraryScan = (body: {
  libraryId: string
  name?: string
  sourceDirectoryId: string
  targetDirectoryId?: string | null
  ingestMode: IngestMode
  triggerKind?: 'MANUAL' | 'RESCAN'
  scopeMode?: ScanScopeMode
  sourceLibraryId?: string | null
}) => api.post<LibraryScanSubmission>('/library-scans', body)

// 返工 R1：资源库刮削走真实 SPI（受控模拟来源在页面中显式标注，无外部网络）。
export const listScrapeSources = (groupId: string) =>
  api.get<ScrapeSource[]>(`/collections/${groupId}/scrape-sources`)
export const searchScrape = (groupId: string, source: string, query?: string) =>
  api.post<ScrapeSearchResult[]>(`/collections/${groupId}/scrape-search`, { source, query })
export const adoptScrape = (groupId: string, source: string, result: ScrapeSearchResult) =>
  api.post<Record<string, unknown>>(`/collections/${groupId}/scrape-adopt`, { source, result })
export const restoreFromFormalMetadata = (libraryId: string, anchors: { storageName: string; rootPath: string }[]) =>
  api.post<LibraryScanSubmission>('/library-scans/restore', { libraryId, anchors })

export const scanLibraryDirectory = (libraryId: string) => api.post<LibraryScanSubmission>(`/libraries/${libraryId}/scan`)
