// Type definitions matching backend DTOs & entities

export type MetadataCacheConnection = 'available' | 'unavailable' | 'notConfigured'
export interface MetadataCachePolicy { enabled: boolean; ttlSeconds: number }
export interface MetadataCacheSettings { policy: MetadataCachePolicy; connectionStatus: MetadataCacheConnection }
export interface MetadataCacheRecord { id: string; source: string; kind: 'search' | 'detail'; label: string; byteSize: number; createdAt: number; expiresAt: number }
export interface MetadataCachePage { items: MetadataCacheRecord[]; total: number; page: number; pageSize: number; connectionStatus: MetadataCacheConnection; sources: string[] }
export interface MetadataCacheDiagnosis { id: string; present: boolean; payloadSafe: boolean; ttlSeconds: number; source: string | null; kind: string | null; label: string | null; byteSize: number; createdAt: number; expiresAt: number }

export interface StorageNode {
  id: string
  name: string
  providerType: string
  providerLabel?: string | null
  providerIcon?: string | null
  /** 只包含非敏感连接字段；后端永不返回凭据或 secretRef */
  connectionConfig: Record<string, unknown>
  credentialStates: Record<string, boolean>
  isReadonly: boolean
  isMaintaining: boolean
  providerAvailable?: boolean
  localZeroCopy?: boolean
  cloudStorage?: boolean
  sourceFileOperationsSupported?: boolean
  sourceDirectoryOperationsSupported?: boolean
  autoSwitchThreshold: number
  createdAt: string
}

export type SecretUpdateAction = 'KEEP' | 'REPLACE' | 'CLEAR'
export interface SecretFieldUpdate {
  action: SecretUpdateAction
  value?: string
}

export interface StorageNodeRequest {
  loginTicket?: string
  name: string
  providerType: string
  connectionConfig: Record<string, unknown>
  credentialUpdates?: Record<string, SecretFieldUpdate>
  isReadonly?: boolean
  autoSwitchThreshold?: number
  autoCreateBucket?: boolean
}

export interface StorageMetrics {
  totalCapacity: number
  usedCapacity: number
  availableCapacity: number
  state?: 'READY' | 'UNKNOWN' | 'FAILED' | 'UNSUPPORTED' | 'NO_DIRECTORY' | 'DIRECTORIES'
  directories?: Array<StorageMetrics & {path: string}>
  /** 展示查询的采集时间；stale=true 表示本次刷新失败，仍显示上次成功值。 */
  capturedAt?: number
  stale?: boolean
  refreshFailed?: boolean
}

/** 容量展示缓存条目：描述展示查询的状态与时间，不代表发布前实时探针。 */
export interface CapacityCacheEntry {
  nodeId: string
  nodeName: string
  /** VALID：TTL 内可直接复用；EXPIRED：已过期，仅作为刷新失败时的回退值。 */
  state: 'VALID' | 'EXPIRED'
  attemptedAt: number
  capturedAt: number
  expiresAt: number
  stale: boolean
  refreshFailed: boolean
}

export interface CapacityCacheSummary {
  ttlSeconds: number
  entries: number
  validEntries: number
  expiredEntries: number
  items: CapacityCacheEntry[]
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

export interface Asset {
  readingStatus?: 'none'|'want'|'reading'|'done'
  id: string
  title: string
  mediaType: string
  publishYear: number | null
  coverUrl: string | null
  aliases?: string[]
  originalTitle: string | null
  tagline: string | null
  summary: string | null
  lockedFields: string[]
  /** PLUGIN-03C：全本自动化锁（true = 流水线自动修改被阻止；人工不受限） */
  automationLocked?: boolean
  createdAt: string
  updatedAt: string
}

/** PLUGIN-03C：元数据完整性裁决（后端权威 DTO） */
export interface MissingMetadataFieldDto {
  field: string
  label: string
  /** true 表示该字段必须通过资产上传/候选裁决处理，不能把 URL 当普通文本补充 */
  coverSlot?: boolean
}

export interface MetadataDecisionDto {
  decisionId?: string
  taskId: string
  runId: string
  status: 'PENDING' | 'RESOLVED' | 'WAIVED'
  missingFields: MissingMetadataFieldDto[]
  createdAt: string
  resolvedAt: string
}

/** 后端权威必需字段定义（前端多选用；不让用户猜字段名） */
export interface MetadataFieldDefDto {
  key: string
  label: string
  coverSlot: boolean
}

export interface AssetSummaryDTO {
  createdAt?: string | null
  readingStatus?: 'none'|'want'|'reading'|'done'
  id: string
  title: string
  coverUrl: string | null
  mediaType: string
  publishYear: number | null
  /** 作者姓名，逗号分隔 */
  authors: string | null
  authorNames?: string[] | null
  seriesName?: string | null
  /** 字数 */
  wordCount: number | null
  /** 连载状态：ongoing / completed */
  completionStatus: string | null
  /** 题材分类标签 */
  categoryNames: string[]
  /** 标签 */
  tagNames: string[]
  /** 封面代理 URL（优先于 coverUrl） */
  coverProxyUrl: string | null
  /** 书卡直达阅读所需的首选可读文件；无可读文件时为 null */
  readableFile?: { fileId: string; format: string } | null
}

export interface AssetUpdateRequest {
  title?: string
  summary?: string
  publishYear?: number | null
  coverUrl?: string
}

export interface AssetUpdateFullRequest {
  taskId?: string
  contentVersionId?: string
  expectedRowVersion?: number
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
  translator?: string
  isbn?: string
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
  tagNames?: string[]
  categoryNames?: string[]
  creators?: Array<{ name: string; role: string }>
  externalIds?: Array<{ source: string; identifier: string }>
  lockedFields?: string
}

export interface FileDetailDTO {
  contentVersionId?: string | null
  publicationPurpose?: string | null
  id: string
  fileName: string
  remotePath: string
  fileSize: number | null
  mimeType: string | null
  mediaFormat: string | null
  mediaCategory: string | null
  mediaDetails: unknown
  contentHash: string | null
  storageNode: { id: string; name: string; providerType: string } | null
}

export interface AssetDetailResponse {
  contentVersionId?: string | null
  contentVersionRevision?: number | null
  effectiveTitle?: string | null
  effectiveSummary?: string | null
  effectivePublishYear?: number | null
  /** 展示投影：组采用资料补接结果；creators/tags/categories 为拥有者可编辑原值（ER-2） */
  displayCreators?: Array<{ id: string; name: string; role: string }>
  displayTags?: Array<{ id: string; name: string }>
  displayCategories?: Array<{ id: string; name: string; mediaType: string | null }>
  /** RF-2/RF-4：展示来源状态——字段→决定落位的收藏组 id。键存在＝组已表态（含明确清除，
   *  effective/display 即最终值，不得回退拥有者旧值）；键不存在＝组未提供，展示按拥有者链回退。 */
  displaySources?: Record<string, string> | null
  asset: Asset
  files: FileDetailDTO[]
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

export interface BookContentVersion {
  sourceFormat?: string
  bodyState?: 'UNKNOWN'|'AVAILABLE'|'MISSING'|'CORRUPT'|'UNAVAILABLE'
  generatedCover?: {layout:string|null;palette:string|null;options?:CoverStyleOptions|null;refresh:{status:'PENDING'|'PAUSED'|'FAILED'|'UPDATED';failureCode:string|null;jobId:string|null;runId:string|null}|null}|null
  id: string
  logicalName: string
  title: string | null
  publisher: string | null
  language: string | null
  translator: string | null
  isbn: string | null
  characterCount: number
  chapterCount: number
  selected: boolean
  createdAt: string
  titleOverride: string | null
  summaryOverride: string | null
  coverAttachmentId: string | null
  rowVersion: number
  conversionRefresh?: {
    status: 'PENDING' | 'FAILED' | 'UPDATED'
    failureCode: string | null
    jobId: string | null
    runId: string | null
  } | null
}

export interface BookContentVersionMetadataUpdate {
  expectedRowVersion: number
  titleOverride: string | null
  summaryOverride: string | null
  coverAttachmentId: string | null
}

export interface PipelineJob {
  id: string
  name: string | null
  templateId: string | null
  status: string
  errorMessage: string | null
  inputStorageNodeId: string | null
  inputPathText: string | null
  sourceFileAction: string | null
  triggerMode: string
  triggerEnabled: boolean
  cronExpression: string | null
  intervalSeconds: number | null
  triggerConfig: Record<string, unknown> | null
  /** ★ I-6：作业级配置覆盖（引擎配置、执行模式等） */
  jobConfigs: Record<string, unknown> | null
  lastTriggeredAt: string | null
  nextTriggeredAt: string | null
  createdAt: string
  updatedAt: string
}

export interface JobUpdateRequest {
  name?: string
}

/** Run 状态（DEV-03；DEV-06A 补充取消状态契约） */
export type PipelineRunStatus =
  | 'QUEUED' | 'RUNNING' | 'CANCELLING' | 'SUCCESS' | 'WARN' | 'FAILED' | 'PENDING_ARBITRATION' | 'SKIPPED' | 'CANCELLED'

/** Task 取消状态（DEV-06A，Task 级无 CANCELLING） */
export type PipelineTaskCancelStatus = 'CANCELLED'

/** Run 触发来源 */
export type RunTriggerType = 'MANUAL' | 'CRON' | 'INTERVAL' | 'WATCH' | 'RECOVERY' | 'LEGACY'

/** PipelineJob 的一次具体执行；配置快照不可变 */
export interface PipelineRun {
  displayStatus?:PipelineRunStatus
  id: string
  jobId: string
  status: PipelineRunStatus
  triggerType: RunTriggerType
  inputPathSnapshot: string | null
  sourceFileActionSnapshot: string | null
  startedAt: string | null
  finishedAt: string | null
  /** 取消请求时间（DEV-06A）：进入 CANCELLING 的时间点；无取消请求时为 null */
  cancelRequestedAt: string | null
  errorMessage: string | null
  statusMessage: string | null
  taskCount: number
  /** 计划输入总数（FIX-01 复核六轮）：只读自冻结清单（显式选择/目录扫描固化）；
   *  无计划快照的历史记录与尚未冻结的进行中批次为 null＝未知。 */
  plannedTotal?: number | null
  /** Whole-run status counts; absent on older servers and summary responses. */
  taskCounts?: Record<string,number> | null
  createdAt: string
  updatedAt: string
}

/** WS 事件中的 status 字符串收窄为合法 Run 状态 */
export function isRunStatus(status: string | null | undefined): status is PipelineRunStatus {
  return status === 'QUEUED' || status === 'RUNNING' || status === 'CANCELLING' || status === 'SUCCESS'
      || status === 'WARN' || status === 'FAILED' || status === 'PENDING_ARBITRATION'
      || status === 'SKIPPED' || status === 'CANCELLED'
}

/** Run 详情（用户配置已脱敏；不包含私有执行计划或退役编排字段） */
export interface PipelineRunDetail extends PipelineRun {
  inputStorageNodeIdSnapshot: string | null
  jobConfigsSnapshot: Record<string, unknown> | null
}

/** POST /pipeline/jobs/{jobId}/start 的响应 */
export interface StartRunResponse {
  jobId: string
  runId: string
  status: PipelineRunStatus
}

/** POST /pipeline/runs/{runId}/cancel 请求体（DEV-06D.2）；可省略或空对象 */
export interface CancelRunRequest {
  /** 取消原因（可选，≤500 字符） */
  reason?: string
}

/** POST /pipeline/runs/{runId}/cancel 成功响应（含幂等重复取消） */
export interface CancelRunResponse {
  runId: string
  jobId: string
  /** QUEUED→CANCELLED（finishedAt 非空）；RUNNING→CANCELLING（finishedAt 为 null） */
  status: PipelineRunStatus
  cancelRequestedAt: string | null
  finishedAt: string | null
  message: string | null
  transitioned: boolean
  cancelledTaskCount: number
  cancelledAttemptCount: number
}

/** 取消 Run 失败响应（400 reason 超长 / 404 Run 不存在 / 409 Run 已结束） */
export interface CancelRunErrorResponse {
  code: string
  message: string
  runId: string
}

export interface OutcomeFinding {
  level: 'WARN' | 'INFO'
  category: 'METADATA' | 'CONTENT' | 'COVER' | 'ARCHIVE' | 'SOURCE' | string
  code: string
  stage: 'READ' | 'LOOKUP' | 'ARCHIVE' | string
  summary: string
}

export interface PipelineTask {
  warning?:{fingerprint:string;acknowledgedAt:string|null}|null
  organizationOutcome?: {
    version:number; current?:string; status?:string; operation?:'CONVERSION'|'COVER_REFRESH'
    findings?: OutcomeFinding[]
    result?: {scanned?:number;manifests?:number;restored?:number;skipped?:number;missing?:number;failed?:number;unclassified?:number;types?:Record<string,number>;errors?:string[]}
    startedAt?:string;finishedAt?:string
    readingProgress?:{stage:string;completedPages:number;totalPages:number;updatedAt?:string}
    information?:{format:string;bytes:number;chapters:number;fields:string[];assistance?:string;assistanceFailed?:boolean;identityReview?:Record<string,string>;readWarnings?:string[];finishedAt?:string}
    metadata?:{selected:boolean;sources?:{source:string;name?:string;status:string;fields:string[];partial?:boolean;summary?:string}[];internet?:string;internetFailure?:string;internetFields?:string[];searches?:{provider:string;status:string;count:number}[];details?:{attempted:number;failed:number;covers:number;unavailable?:boolean};finishedAt?:string;partialSearchFailure?:boolean;supplements:{extension:string;name?:string;status:string;fields:string[]}[];missing?:string[]}
    covers?:{unreadable:number;available:number;rejectedQuality?:number;failures?:Record<string,number>}
    content?:{versionId:string;chapters:number}
    images?:Record<string,'GENERATED'|'KEPT_EXISTING'|'FAILED'>
    publication?:{saved:string[];failed:number;files?:{role:string;path:string}[];failures?:{role:string;reason?:string}[];skipped?:{role:string;path?:string;reason?:string}[]}
    /** 归档各阶段的实际结果；键为 originalTransfer／localIndex／workMetadata，后端逐段写入。 */
    archiveStages?:Record<string,{status:string;error?:string|null;targetPath?:string;targetNodeId?:string;updatedAt?:string}>
    textAnalysis?:{fragments?:string;comparison?:string}
    purposeReview?:{inputHash:string;kind:string;reasons:string[];decision:string}
    targetConflictReview?:{storageNodeId:string;plannedDestination:string;canonicalDestination:string;fileName:string;inputHash:string;incomingSize:number;incomingModifiedAt?:string|null;existingSize:number;existingModifiedAt?:string|null;contentMatches?:boolean|null;decision:string}
    oldOriginalCleanupReview?:{inputHash?:string|null;keepOldAvailable:boolean;decision:'PENDING'|'KEEP_OLD'|string;decidedAt?:string|null;items:Array<{assetFileId:string;storageNodeId:string;remotePath:string;reason:string;kind:string;keepOldRecommended:boolean}>}
    /** reason 为后端匹配器已判定的原因（如 AUTHOR_CONFLICT）；缺省时界面只用数量与通用文案。 */
    waiting?:{kind:string;source?:string;candidates?:number;fields?:string[];reason?:string}
    dispatchFailed?:boolean
    reused?:boolean
  } | null
  resultSummary?: {
    attempt:number; title?:string; authors?:string[]; summary?:string; mediaType?:string
    fileName?:string; format?:string; fileSize?:number; savedContentVersionId?:string
    wordCount?:number; chapterCount?:number; language?:string; publisher?:string
    publishedDate?:string; completionStatus?:string; subtitle?:string; seriesName?:string
    pages?:number; rating?:number; seriesNumber?:number; totalBooks?:number
  } | null
  displayFileName?:string|null
  currentAttemptNo?: number | null
  contentVersionSnapshot?: Record<string,unknown>|null
  contentVersionId?: string|null
  id: string
  jobId: string
  /** 所属 Run（DEV-03，执行归属的权威字段） */
  runId: string | null
  filePath: string | null
  assetId: string | null
  status: string
  /** 裁决已保存并持有续跑凭据，正等待同 Run 在途任务结束后自动续跑 */
  resumeQueued?: boolean
  /** 刮削状态，后端 PipelineTask 实体字段 */
  scrapeStatus: string | null
  lastCompletedNode: string | null
  pendingNodeLabel?:string|null
  errorMessage: string | null
  assetSummary?: {
    title: string | null
    coverUrl: string | null
    mediaType: string | null
    authors: string | null
    rating: number | null
    completionStatus: string | null
    wordCount: number | null
    language: string | null
    coverProxyUrl: string | null
  }
  createdAt: string
  updatedAt: string
}

/** /pipeline/tasks 列表项（DAG 分支已把 assetSummary 内联进 PipelineTask） */
export type PipelineTaskListItem = PipelineTask

export interface PipelineTaskNodeLog {
  id: string
  taskId: string
  nodeName: string
  nodeLabel: string | null
  status: string
  scrapeStatus?: string | null
  startTime: string | null
  endTime: string | null
  durationMs: number | null
  logOutput: string | null
  errorMessage: string | null
  createdAt: string
}

/** NodeAttempt（DEV-05）：每次节点执行（含 SKIPPED）一条，旧数据 nodeId 可为 null */
export interface NodeAttempt {
  id: string
  runId: string | null
  taskId: string
  taskAttemptNo: number
  nodeId: string | null
  nodeName: string
  nodeLabel: string | null
  nodeAttemptNo: number
  sequenceNo: number | null
  triggerType: string
  status: string
  scrapeStatus?: string | null
  startTime: string | null
  endTime: string | null
  durationMs: number | null
  logOutput: string | null
  errorMessage: string | null
  /** 静态重试前提满足（动态前提由 retry 端点二次校验） */
  retryable: boolean
  retryBlockedReason: string | null
  /** PLUGIN-03A：本次尝试的失败策略（REQUIRED / BEST_EFFORT） */
  failureMode: string
  /** PLUGIN-03A：本次真实执行的尝试序号（1..executionTryLimit） */
  executionTryNo: number
  /** 本节点本轮次配置的总尝试上限（包含首次执行）。 */
  executionTryLimit: number
  createdAt: string
}

export interface NodeAttemptPage {
  items: NodeAttempt[]
  total: number
  page: number
  size: number
}

/** /pipeline/tasks/{id}/detail：后端手工拼装的嵌套 Map，子键条件性存在 */
export interface TaskDetailResponse {

  historicalSummary?: {title?:string;authors?:string[];mediaType?:string}
  contentVersionId?: string | null
  contentVersionRevision?: number | null
  contentVersionPending?: boolean
  contentVersionUnavailable?: boolean
  versionFiles?: FileDetailDTO[]
  task: PipelineTask
  /** 后端返回完整 Asset 实体，无资产时缺失 */
  asset?: Asset
  bookDetail?: BookDetail | null
  creators?: Array<{ id: string; name: string; role: string }>
  tags?: Array<{ id: string; name: string }>
  categories?: Array<{ id: string; name: string; mediaType: string }>
  externalIds?: Array<{ id: string; source: string; identifier: string }>
  nodeLogs: PipelineTaskNodeLog[]
}



export interface BookDetail {
  id: string
  assetId: string
  subtitle: string | null
  publisher: string | null
  publishedDate: string | null
  extraData?: Record<string, unknown>
  language: string | null
  pages: number | null
  wordCount: number | null
  chapterCount: number | null
  seriesName: string | null
  seriesNumber: number | null
  totalBooks: number | null
  completionStatus: string | null
  rating: number | null
  lockedFields: string[]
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

export interface PluginCapability {
  configurationEditor?:string|null
  configurable: boolean
  configurationId: string | null
  label: string
  category: 'extraction' | 'metadata' | 'reading' | 'analysis' | 'conversion' | 'webSearch' | 'storage' | 'other' | 'tool'
}

export interface PluginInfo {
  webSearch?: boolean
  pluginId: string
  capabilities: PluginCapability[]
  running: boolean
  state: string
  name: string | null
  description: string | null
  version: string | null
  provider: string | null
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
  authors?: string | null
  coverProxyUrl?: string | null
  reasons?: {kind:'SERIES'|'AUTHOR'|'TAG'|'CATEGORY';value:string}[]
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
  libraryId?: string | null
  mediaCategory: string
  attachmentRole: string
  primaryNodeId: string | null
  primaryNodeName: string | null
  pathTemplate: string
  outputDirectory: string | null
  priority: number
}

export interface StorageRoutingRequest {
  libraryId?: string | null
  mediaCategory: string
  attachmentRole: string
  primaryNodeId?: string
  pathTemplate: string
  outputDirectory?: string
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

// === Language ===
export interface Language {
  id: string
  code: string
  name: string
  nativeName: string | null
  shortName: string | null
}

// === Creator ===
export interface Creator {
  id: string
  name: string
  role: string
}

// === Job Pending Count ===
export interface JobPendingCountResponse {
  failed: number
  pending: number
  total: number
}


// === PLUGIN-01C：通用资产裁决 DTO（后端 AssetDecisionService.AssetDecisionDto） ===
export interface AssetDecisionCandidateSummary {
  candidateId: string
  source: string
  role: string
  slot: string
  mediaFormat: string
  logicalName: string
  baseScore: number
  adjustedScore: number
  /** 脱敏形态（如 "https://img.example.com/…"）—— 绝不含 query/token */
  sourceReferenceDisplay: string
}

export interface AssetDecisionDto {
  id: string
  taskId: string
  runId: string
  decisionId: string
  slotKey: string
  roleName: string
  roleKind: string
  /** 顶层槽位基数（单选/多选的权威来源，不从摘要推断） */
  slotCardinality: string
  status: 'PENDING' | 'RESOLVED' | 'DISMISSED'
  /** 后端推荐候选（adjustedScore 排序第一；预选唯一权威来源，可空） */
  recommendedCandidateId: string | null
  candidateSummaries: AssetDecisionCandidateSummary[]
  selectedCandidateIds: string[]
  resolutionType: string | null
  requiredSlot: boolean
  createdAt: string
  resolvedAt: string | null
}

// === Storage Browse Entry ===
export interface StorageBreadcrumb { path:string; name:string }
export interface DirectoryBrowse { entries:BrowseEntry[]; breadcrumbs:StorageBreadcrumb[]; notice?:string|null }
export interface SourceFileOperationPreview {
  token:string|null
  action:'RENAME'|'DELETE'
  items:Array<{path:string;name:string;destination?:string|null;allowed:boolean;reason?:string|null;directory?:boolean;fileCount?:number;directoryCount?:number;entries?:Array<{path:string;name:string;directory:boolean;size?:number}>}>
}
export interface SourceFileOperationOutcome {
  path: string
  completed: boolean
  reason: string | null
  destination: string | null
  name: string | null
}
export interface SourceFileOperationEvent {
  directoryPaths?:string[]
  nodeId: string
  directory: string
  action: 'RENAME' | 'DELETE'
  items: SourceFileOperationOutcome[]
  uncertain: boolean
}

export interface BrowseEntry {
  hidden?: boolean
  /** Exact displayed entry; unlike a read locator this does not resolve a symbolic link. */
  sourcePath?: string
  name: string
  path: string
  is_dir: boolean
  size?: number | null
  modifiedAt?: number | null
  lastModified?: string | null
}

// === Scrape Search ===
/** 后端 ScraperSearchResult（pipeline-core） */
export interface ScrapeSearchResult {
  warnings?: string[]
  source: string
  externalId: string
  externalUrl: string | null
  assetDraft: ScrapeAssetDraft | null
  detailDraft: Record<string, unknown> | null
  extraData: Record<string, unknown> | null
  // Legacy flat fields (may be present in some results)
  title?: string
  authors?: string[]
  rating?: number | null
  year?: number | null
}

/** 后端 AssetDraft 中前端关注的字段 */
export interface ScrapeAssetDraft {
  title?: string | null
  summary?: string | null
  coverUrl?: string | null
  tagline?: string | null
  publishYear?: number | null
  originalTitle?: string | null
  aliases?: string[] | null
  mediaType?: string | null
  pendingTagNames?: string[]
  pendingCategoryNames?: string[]
  pendingCreators?: Record<string, string[]>
  pendingExternalIds?: Array<{ source: string; identifier: string; url: string }>
}

// === Scrape Source ===
export interface ScrapeSource {
  source: string
  label: string
  supportedMediaTypes: string[]
  searchFields: ScrapeSearchField[]
  enabledByDefault?: boolean
}

export interface HybridSearchSourceOutcome {
  source: string
  label: string
  status: 'FOUND' | 'EMPTY' | 'ERROR'
  count: number
  error?: string | null
}

export interface HybridSearchResponse {
  defaultSources: string[]
  queriedSources: string[]
  sourceOutcomes: HybridSearchSourceOutcome[]
  results: ScrapeSearchResult[]
}

export interface CheckedSourceSummary {
  source: string
  name?: string
  status: string
  fields?: string[]
  partial?: boolean
  matchedTitle?: string
  matchedAuthor?: string
  candidateCount?: number
  recommendations?: string[]
  matchReason?: string
  matchReasonText?: string
  summary?: string
}

export interface ArbitrationContextResponse {
  taskId: string
  pendingSource: string | null
  pendingDecisionId: string | null
  safeSummary: string | null
  checkedSources: CheckedSourceSummary[]
  candidates?: ScrapeSearchResult[]
  defaultSources: string[]
}

/** 后端 SearchFieldDef（pipeline-core） */
export interface ScrapeSearchField {
  key: string
  label: string
  type: string
  required: boolean
  placeholder?: string | null
  options?: Array<{ value: string; label: string }>
}

export interface ConnectionTestResult {
  success: boolean
  message: string
  bucketExists: boolean
}
// 文件缓存只返回安全管理摘要，不暴露来源键或物理路径。
export interface FileCachePolicy {
  enabled: boolean
  maxBytes: number
  weeklyCleanupEnabled: boolean
}
export interface FileCacheRecord {
  id: string
  displayName: string
  byteSize: number
  lastUsedAt: number
  inUse: boolean
  invalidated: boolean
}
export type FileCacheStatus = 'all' | 'available' | 'inUse' | 'pending'
export type FileCacheSort = 'recent' | 'oldest' | 'name' | 'size'
export interface FileCachePage {
  items: FileCacheRecord[]
  total: number
  page: number
  pageSize: number
  summary: { count: number; byteSize: number; inUse: number; pending: number }
}
export interface CacheCleanupResult { deleted: number; failed: number; ignored: number }
export interface CoverStyleOptions {
  backgroundId?: string | null
  titleFont?: 'AUTO' | 'SANS' | 'SERIF' | 'WENKAI' | 'MASHAN' | 'XIAOWEI' | 'HUANGYOU' | 'SMILEY' | 'KUAILE' | 'BUBBLES' | 'GLITCH' | 'PIXEL' | 'BUNGEE' | 'MAIYUAN' | 'YOZAI' | null
  authorFont?: 'AUTO' | 'SANS' | 'SERIF' | 'WENKAI' | 'MASHAN' | 'XIAOWEI' | 'HUANGYOU' | 'SMILEY' | 'KUAILE' | 'BUBBLES' | 'GLITCH' | 'PIXEL' | 'BUNGEE' | 'MAIYUAN' | 'YOZAI' | null
  composition?: 'PLAIN' | 'SPLIT' | 'SIDE' | 'DIAGONAL' | 'CIRCLES' | 'ARCH' | 'WINDOW' | 'HORIZON' | 'QUIET_CIRCLES' | 'WAVES' | 'ORBIT' | 'STEPS' | 'DIAMOND' | 'GRID' | 'RANDOM' | null
  decoration?: 'NONE' | 'FRAME' | 'RULES' | 'BOOKMARK' | 'CORNERS' | 'DOTS' | 'SINGLE' | 'ROUNDED' | 'BROKEN' | 'ORNAMENT' | 'SEAL' | 'RANDOM' | null
  layout: 'CLASSIC' | 'MINIMAL' | 'FRAME' | 'TOP_CENTER' | 'EDITORIAL' | 'SPLIT' | 'GEOMETRIC' | 'VERTICAL' | 'BOOKMARK' | 'LABEL' | 'STACKED' | 'PICTURE' | 'TITLE_LEFT' | 'TITLE_RIGHT' | 'COLUMNS' | 'VERTICAL_RIGHT' | 'VERTICAL_LEFT' | 'RANDOM'
  palette: 'INK' | 'FOREST' | 'SAND' | 'PLUM' | 'PAPER' | 'TERRACOTTA' | 'CHARCOAL' | 'MIST' | 'CELADON' | 'WINE' | 'DUSK' | 'WARM_GREY' | 'CORAL' | 'PURPLE_GOLD' | 'NAVY_CYAN' | 'GRAPHITE_YELLOW' | 'NAVY_COPPER' | 'GREEN_GOLD' | 'IVORY_RED' | 'BURGUNDY_GOLD' | 'DUST_BLUE' | 'SAGE_CLAY' | 'MIDNIGHT_BLUE' | 'CLAY_SAND' | 'ROSE_CREAM' | 'LILAC_PLUM' | 'RANDOM'
}
