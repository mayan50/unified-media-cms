// Type definitions matching backend DTOs & entities

export interface StorageNode {
  id: string
  name: string
  providerType: string
  connectionConfig: Record<string, unknown> | string
  connectionConfigParsed?: Record<string, unknown>
  isReadonly: boolean
  autoSwitchThreshold: number
  createdAt: string
}

export interface StorageNodeRequest {
  name: string
  providerType: string
  connectionConfig: Record<string, unknown>
  isReadonly?: boolean
  autoSwitchThreshold?: number
}

export interface StorageMetrics {
  totalCapacity: number
  usedCapacity: number
  availableCapacity: number
}

export interface StorageNodeStats {
  nodeId: string
  nodeName: string
  providerType: string
  autoSwitchThreshold: number
  isReadonly: boolean
  metrics: StorageMetrics
  categoryStats: Array<{ mediaType: string; fileCount: number; totalSize: number }>
  attachmentStats: Array<{ role: string; count: number; totalSize: number }>
  trashPendingCount: number
  trashPendingSize: number
}

export interface StoragePathSpec {
  storageNodeId: string
  path: string
}

export interface LlmConfig {
  provider: string
  baseUrl: string
  apiKeyMasked: string
  modelName: string
}

export interface LlmConfigRequest {
  provider: string
  baseUrl?: string
  apiKey?: string
  modelName?: string
}

export interface Asset {
  id: string
  title: string
  mediaType: string
  publishYear: number | null
  coverUrl: string | null
  originalTitle: string | null
  tagline: string | null
  summary: string | null
  lockedFields: string[]
  createdAt: string
  updatedAt: string
}

export interface AssetUpdateRequest {
  title?: string
  summary?: string
  publishYear?: number | null
  coverUrl?: string
}

export interface AssetUpdateFullRequest {
  title?: string
  originalTitle?: string
  tagline?: string
  summary?: string
  coverUrl?: string
  mediaType?: string
  publishYear?: number | null
  subtitle?: string
  publisher?: string
  publishedDate?: string
  language?: string
  pages?: number | null
  wordCount?: number | null
  chapterCount?: number | null
  seriesName?: string
  seriesNumber?: number | null
  totalBooks?: number | null
  completionStatus?: string
  rating?: number | null
  tagIds?: string[]
  categoryIds?: string[]
  creators?: Array<{ name: string; role: string }>
  externalIds?: Array<{ source: string; identifier: string }>
  lockedFields?: string
}

export interface FileDetailDto {
  id: string
  fileName: string
  remotePath: string
  fileSize: number | null
  mimeType: string | null
  mediaFormat: string | null
  mediaCategory: string | null
  mediaDetails: unknown
  storageNode: { id: string; name: string; providerType: string } | null
}

export interface AssetDetailResponse {
  asset: Asset
  files: FileDetailDto[]
  bookDetail: BookDetail | null
  creators: Array<{ id: string; name: string; role: string }>
  tags: Array<{ id: string; name: string }>
  categories: Array<{ id: string; name: string; mediaType: string | null }>
  externalIds: Array<{ id: string; source: string; identifier: string; url: string | null }>
  mediaTracks: MediaTrack[]
  mediaReviews: MediaReview[]
  attachments: AssetAttachmentDTO[]
  coverProxyUrl: string | null
}

export interface PipelineJob {
  id: string
  name: string | null
  templateId: string | null
  status: string
  errorMessage: string | null
  executionGraph: Record<string, unknown>
  inputStorageNodeId: string | null
  inputPathText: string | null
  outputStorageNodeId: string | null
  outputPathText: string | null
  createdAt: string
  updatedAt: string
}

export interface JobSubmitRequest {
  name?: string
  templateId?: string
  inputPath?: StoragePathSpec
  outputPath?: StoragePathSpec
}

export interface JobUpdateRequest {
  name?: string
  inputPathText?: string | null
  outputPathText?: string | null
  inputStorageNodeId?: string | null
  outputStorageNodeId?: string | null
}

export interface PipelineTask {
  id: string
  jobId: string
  filePath: string | null
  assetId: string | null
  assetTitle: string | null
  status: string
  lastCompletedNode: string | null
  errorMessage: string | null
  createdAt: string
  updatedAt: string
}

export interface PipelineTaskNodeLog {
  id: string
  taskId: string
  nodeName: string
  nodeLabel: string | null
  status: string
  startTime: string | null
  endTime: string | null
  durationMs: number | null
  logOutput: string | null
  errorMessage: string | null
  createdAt: string
}

export interface TaskDetailResponse {
  task: PipelineTask
  asset: { id: string; title: string } | null
  bookDetail: BookDetail | null
  creators: Array<{ id: string; name: string; role: string }>
  tags: Array<{ id: string; name: string }>
  categories: Array<{ id: string; name: string; mediaType: string }>
  externalIds: Array<{ id: string; source: string; identifier: string }>
  nodeLogs: PipelineTaskNodeLog[]
}

export interface BookDetail {
  id: string
  assetId: string
  subtitle: string | null
  publisher: string | null
  publishedDate: string | null
  language: string | null
  pages: number | null
  wordCount: number | null
  chapterCount: number | null
  seriesName: string | null
  seriesNumber: number | null
  totalBooks: number | null
  completionStatus: string | null
  rating: number | null
}

export interface Template {
  id: string
  name: string
  description: string | null
  graphPayload: Record<string, unknown> | null
  isDefault: boolean
  createdAt: string
  updatedAt: string
}

export interface TemplateRequest {
  name: string
  description?: string
  graphPayload?: Record<string, unknown>
  isDefault?: boolean
}

export interface Category {
  id: string
  name: string
  mediaType: string | null
}

export interface CategoryRequest {
  name: string
  mediaType?: string
}

export interface Tag {
  id: string
  name: string
}

export interface TagRequest {
  name: string
}

export interface PluginInfo {
  pluginId: string
  nodeCount: number
  nodeNames: string[]
  running: boolean
  name: string | null
  description: string | null
  version: string | null
}

export interface MediaTrack {
  id: string
  assetId: string
  trackIndex: number
  title: string
  startTimeMs: number | null
  durationMs: number | null
  streamSize: number | null
}

export interface MediaReview {
  id: string
  assetId: string
  userId: string | null
  author: string
  avatarUrl: string | null
  rating: number | null
  content: string
  likesCount: number
  sourcePlatform: string
}

export interface AssetRecommendation {
  id: string
  title: string
  coverUrl: string | null
  mediaType: string
}

export interface PageResponse<T> {
  items: T[]
  total: number
  page?: number
  size?: number
  nodeLabels?: Record<string, string>
}
// === Storage Routing ===
export interface StorageRouting {
  id: string
  mediaCategory: string
  attachmentRole: string
  primaryNodeId: string
  primaryNodeName: string
  pathTemplate: string
  priority: number
}

export interface StorageRoutingRequest {
  mediaCategory: string
  attachmentRole: string
  primaryNodeId: string
  pathTemplate: string
  priority: number
}

// === Asset Attachment ===
export interface AssetAttachmentDTO {
  id: string
  assetId: string
  storageNodeId: string
  attachmentRole: string
  fileName: string
  relativePath: string
  isPrimary: boolean
  mimeType: string | null
  fileSize: number | null
  sourceUrl: string | null
  language: string | null
  vfsUri: string | null
  proxyUrl: string | null
}

// === Attachment Role ===
export interface AttachmentRoleDTO {
  role: string
  label: string
  tab: string
  icon: string
}

// === SysOps Job ===
export interface SysOpsJobDTO {
  id: string
  jobType: string
  status: string
  totalCount: number
  successCount: number
  failedCount: number
  payload: Record<string, unknown> | null
  createdAt: string
  finishedAt: string | null
}

// === SysOps Task ===
export interface SysOpsTaskDTO {
  id: string
  job: { id: string }
  taskKey: string
  payload: Record<string, unknown> | null
  status: string
  errorMessage: string | null
  retryCount: number
  createdAt: string
  finishedAt: string | null
}
