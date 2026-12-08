import api from './index'
import {notifyRecordChange} from '../utils/recordChanges'
export interface FileRecognition {path:string;format:string;title:string|null;author:string|null;contentHash:string|null;steps:string[];size:number|null;mediaType:string;summary:string|null;publisher:string|null;publishedDate:string|null}
export interface MetadataLookup {candidates:import('./types').ScrapeSearchResult[];warnings:string[]}
export interface RecognitionPreview {file:FileRecognition;metadata:MetadataLookup}
export const recognizeFile=(storageNodeId:string,path:string)=>api.post<RecognitionPreview>('/files/recognition',{storageNodeId,path},{timeout:120000})
export const lookupFileMetadata=(query:{mediaType:string;title:string;author:string;source?:string;year?:number})=>api.post<MetadataLookup>('/files/recognition/search',query,{timeout:120000})
export interface OrganizerMetadataChoice {id:string;metadata:import('./types').ScrapeSearchResult}
export const searchOrganizerMetadata=async(query:{storageNodeId:string;path:string;mediaType:string;title:string;author:string;source?:string;year?:number;confirmUsage?:boolean;internetPlan?:unknown})=>{
 const timeout=query.source==='internet'?await (await import('./internetMetadata')).executionTimeout(true):120000
 return api.post<{candidates:OrganizerMetadataChoice[];warnings:string[]}>('/organizer/metadata/search',query,{timeout})
}
export interface OrganizerInputPreview {
  id:string;input:{storageNodeId:string;path:string};recursive:boolean;directoryCount:number;fileCount:number
  files:Array<{path:string;name:string;size?:number;format?:string}>
  skipped:Array<{path:string;name?:string;reason:string}>;expiresAt?:string
  /** 采样预览：true 表示范围内还有未列出的内容；规模按"免费才报"原则给出准数或下限。 */
  truncated:boolean;rootExactCount?:number|null;rootAtLeast?:number|null
  /** 真实跳过项总数（明细行另有展示上限），计数行用它而不是明细行数。旧后端不带时回退明细行数。 */
  skippedCount?:number
}
export const previewOrganizerInput=(input:{storageNodeId:string;path:string})=>api.post<OrganizerInputPreview>('/products/novel-organizer/input-preview',{input,recursive:true},{timeout:120000})
export interface OrganizerSubmission { jobId: string; runId: string; status: string; warnings: string[] }
export interface InternetSupplementPolicy {enabled:boolean;requiredFields:string[]}
export interface InternetReviewFinding {value:string|string[];evidence:{sourceId:string;url:string;quote:string}[]}
export interface InternetReview {decisionId:string;fingerprint:string;reason:string;conflictingFields:string[];existing:Record<string,unknown>;candidates:{fields:Record<string,InternetReviewFinding>}[]}
export type TargetConflictPolicy = 'ASK' | 'SKIP' | 'OVERWRITE' | 'LARGER' | 'NEWER' | 'LATEST'
export type TargetConflictChoice = 'REUSE_EXISTING' | 'OVERWRITE' | 'KEEP_BOTH' | 'SKIP'
export const decideDocumentPurpose=(taskId:string,decision:{inputHash:string;include:boolean})=>api.post<{dispatchAccepted:boolean;queued?:boolean;decision?:string;message?:string}>(`/pipeline/tasks/${taskId}/purpose`,decision)
export const decideTargetConflict=(taskId:string,decision:{inputHash:string;choice:TargetConflictChoice})=>api.post<{dispatchAccepted:boolean;queued?:boolean;choice?:string;message?:string}>(`/pipeline/tasks/${taskId}/target-conflict`,decision)
export const keepOldOriginalAndFinish=(taskId:string)=>api.post<{dispatchAccepted:boolean;queued?:boolean;decision?:string;taskId?:string;runId?:string;message?:string}>(`/pipeline/tasks/${taskId}/old-original-cleanup/keep-and-finish`)
export const getInternetReview=(taskId:string)=>api.get<InternetReview>(`/scrape/tasks/${taskId}/internet-review`)
export const decideInternetReview=(taskId:string,decision:{decisionId:string;fingerprint:string;candidateIndex:number|null;skip:boolean})=>api.post<{dispatchAccepted:boolean;queued?:boolean;message?:string}>(`/scrape/tasks/${taskId}/internet-review`,decision)
export interface OrganizerDefaults { retries: number; exhausted: 'continue' | 'stop'; targetConflictPolicy?: TargetConflictPolicy; identityAi?:boolean;recognizeFragments?:boolean;compareTexts?:boolean;capabilities?:Record<string,boolean>;inputFormats?:string[];sourcePriorities?:Record<string,number>;extensionOrder?:string[];internetSupplement?:InternetSupplementPolicy;internetConfiguration?:import('./internetMetadata').InternetConfiguration }
export const getOrganizerDefaultPolicy = () => api.get<OrganizerDefaults>('/products/novel-organizer/default-policy')
export const saveOrganizerDefaults = (defaults:OrganizerDefaults)=>api.put<OrganizerDefaults>('/products/novel-organizer/settings',defaults)
export interface ProcessingRecord {id:string;jobId:string;name:string;status:string;displayStatus?:string;inputPath?:string|null;storageName?:string|null;storageProviderType?:string|null;triggerType?:string;createdAt:string;finishedAt:string|null;errorMessage:string|null;counts:Record<string,number>}
export const getProcessingRecords=(params?:{status?:string;q?:string;page?:number;size?:number})=>api.get<{items:ProcessingRecord[];total:number;page:number;size:number}>('/processing-records',{params})
export const deleteRunHistory=(runId:string)=>api.delete(`/processing-records/${runId}`)
export interface OrganizerCapability {
  id: string; installed: boolean; configured: boolean;
  state: 'NOT_INSTALLED' | 'NOT_CONFIGURED' | 'CONFIGURATION_ERROR' | 'READY_UNCHECKED'; reason: string
  name: string; pluginId: string; nodeType: string; enabledByDefault: boolean
  group?:'metadata'|'enrichment'|'extraction';description?:string;requirements?:string[];configurationEditor?:string|null;category?:string|null
}
export const getOrganizerCapabilities = () => api.get<OrganizerCapability[]>('/products/novel-organizer/capabilities')
export interface ConfirmedFragmentGroup {key:string;title:string;files:Array<{path:string;sha256:string;ordinal:number;kind:string}>}
export const startOrganizer = (body: { input: { storageNodeId: string; path: string }; output?:{storageNodeId:string;path:string};sourceFileAction?:'COPY'|'MOVE'; selectedPaths?:string[];directoryPreviewId?:string;confirmedFragments?:ConfirmedFragmentGroup[];identity?:Record<string,string>;metadataChoiceId?:string;internetPlan?:{model:import('./internetMetadata').ModelSelection|null;mode:import('./internetMetadata').SearchMode;providers:import('./internetMetadata').SearchChoice[]}; options: Record<string, unknown>;capabilityOverrides?:Record<string,Record<string,string|number|boolean>> }) =>
  api.post<OrganizerSubmission>('/products/novel-organizer/start', body)
import type { MetadataCachePolicy, MetadataCacheSettings, MetadataCachePage, MetadataCacheDiagnosis, BookContentVersion, BookContentVersionMetadataUpdate } from './types'
export const getBookContentVersions = (assetId: string, signal?: AbortSignal) => api.get<BookContentVersion[]>(`/assets/${assetId}/content-versions`, { signal })
export interface MetadataAdoptionResult { assetId: string; versionId: string; rowVersion: number; sourceDeleted: boolean }
/** selectedFields 缺省 = 整体采用；传入 = 按字段采用（后端只写入选定字段） */
export const adoptBookMetadata = (assetId: string, versionId: string, expectedRowVersion: number, result: ScrapeSearchResult, selectedFields?: string[]) =>
  api.post<MetadataAdoptionResult>(`/assets/${assetId}/content-versions/${versionId}/metadata-adoption`, { expectedRowVersion, mode: 'UPDATE', selectedFields: selectedFields ?? null, result })
export interface VersionCorrectionTarget { id: string; title: string; authors: string | null; versionCount: number }
export const getVersionCorrectionTargets = (assetId: string, search: string, page: number, signal?: AbortSignal) =>
  api.get<{ items: VersionCorrectionTarget[]; hasMore: boolean; page: number }>(`/assets/${assetId}/content-versions/correction-targets`, { params: { search, page }, signal })
export const correctBookContentVersion = (assetId: string, versionId: string, targetAssetId: string, expectedRowVersion: number) =>
  api.post<{ assetId: string; versionId: string; sourceHasNoVersions: boolean; sourceDeleted: boolean }>(`/assets/${assetId}/content-versions/${versionId}/correction`, { targetAssetId, expectedRowVersion })
export interface ResourceLocationSelection { storageNodeId: string; path: string; overridden: boolean }
export interface ResourceLocationSettings { current: ResourceLocationSelection; deploymentDefault: ResourceLocationSelection }
export const getResourceLocationSettings = () => api.get<ResourceLocationSettings>('/settings/resource-location')
export const saveResourceLocationSettings = (value: { useDefault: boolean; storageNodeId: string | null; path: string | null }) =>
  api.put<ResourceLocationSettings>('/settings/resource-location', value)
export const convertBookContentVersion = (assetId: string, versionId: string, format: string) =>
  api.post<{ success: boolean; jobId: string | null; runId: string | null; status: string }>(`/assets/${assetId}/content-versions/${versionId}/convert`, { format })
export interface FormatDownloadPreparation { status: 'READY' | 'WAITING' | 'FAILED' | 'CANCELLED' | 'OUTDATED'; jobId: string | null; runId: string | null; fileId?: string | null }
export const prepareBookFormatDownload = (assetId: string, versionId: string, format: string, signal?: AbortSignal, coverOptions?: import('./types').CoverStyleOptions) =>
  api.post<FormatDownloadPreparation>(`/assets/${assetId}/content-versions/${versionId}/formats/${format}/prepare`, { coverOptions }, { signal })
export const getBookFormatDownloadStatus = (assetId: string, versionId: string, format: string, runId: string, signal?: AbortSignal, coverOptions?: import('./types').CoverStyleOptions) =>
  api.get<FormatDownloadPreparation>(`/assets/${assetId}/content-versions/${versionId}/formats/${format}/status`, { params: { runId, coverLayout: coverOptions?.layout, coverPalette: coverOptions?.palette, coverBackgroundId: coverOptions?.backgroundId ?? undefined, coverComposition: coverOptions?.composition ?? undefined, coverDecoration: coverOptions?.decoration ?? undefined, coverTitleFont: coverOptions?.titleFont ?? undefined, coverAuthorFont: coverOptions?.authorFont ?? undefined }, signal })
export const getBookFormatDownloadUrl = (assetId: string, versionId: string, format: string, coverOptions?: import('./types').CoverStyleOptions) =>
  api.getUri({ url: `/assets/${assetId}/content-versions/${versionId}/formats/${format}/download`, params: { coverLayout: coverOptions?.layout, coverPalette: coverOptions?.palette, coverBackgroundId: coverOptions?.backgroundId ?? undefined, coverComposition: coverOptions?.composition ?? undefined, coverDecoration: coverOptions?.decoration ?? undefined, coverTitleFont: coverOptions?.titleFont ?? undefined, coverAuthorFont: coverOptions?.authorFont ?? undefined } })
export const selectBookContentVersion = (assetId: string, versionId: string) => api.put<BookContentVersion[]>(`/assets/${assetId}/content-versions/${versionId}/selection`)
export const updateBookContentVersionMetadata = (assetId: string, versionId: string, body: BookContentVersionMetadataUpdate) =>
  api.put<BookContentVersion[]>(`/assets/${assetId}/content-versions/${versionId}/metadata`, body)
export const getInternetCacheSummary=()=>api.get<{enabled:boolean;ttlSeconds:number;count:number}>('/settings/cache/internet')
export const getMetadataCacheSettings = () => api.get<MetadataCacheSettings>('/settings/cache/metadata')
export const saveMetadataCacheSettings = (policy: MetadataCachePolicy) => api.put<MetadataCacheSettings>('/settings/cache/metadata', policy)
export const getMetadataCaches = (params: { search: string; kind: string; source: string; sort: string; page: number; pageSize: number }) => api.get<MetadataCachePage>('/cache/metadata', { params })
export const clearMetadataCaches = (scope: { all: true; source?: string } | { all: false; ids: string[] }) => api.post<CacheCleanupResult>('/cache/metadata/clear', scope)
export const getMetadataCacheDiagnosis = (id: string) => api.get<MetadataCacheDiagnosis>(`/cache/metadata/${id}/diagnosis`)
import type { FileCachePolicy, FileCachePage, FileCacheStatus, FileCacheSort, CacheCleanupResult } from './types'
import { AttachmentRole } from '@/constants/media'
import type {
  StorageNode, StorageNodeRequest, StorageNodeStats, CapacityCacheSummary,
  AssetSummaryDTO, Asset, AssetDetailResponse, AssetUpdateFullRequest, AssetRecommendation,
  PipelineJob, JobUpdateRequest, JobPendingCountResponse,
  PipelineTask, PipelineTaskListItem, TaskDetailResponse,

  PipelineRun, PipelineRunDetail, StartRunResponse, CancelRunRequest, CancelRunResponse,
  NodeAttemptPage,
  AssetDecisionDto,
  Category, CategoryRequest, Tag, TagRequest,
  Language, Creator,
  StorageRouting, StorageRoutingRequest,
  AssetAttachmentDTO, AttachmentRoleDTO,
  SysOpsJobDTO, SysOpsTaskDTO,
  BrowseEntry,
  DirectoryBrowse,
  ScrapeSearchResult, ScrapeSource,
  ConnectionTestResult,
  PageResponse,
  MetadataDecisionDto, MetadataFieldDefDto,
} from './types'

// === Asset File Reprocess ===
export const reprocessFile = (assetId: string, fileId: string) =>
  api.post<{ success: boolean; message: string; producerNode: string; jobId: string; runId: string; status: string }>(`/assets/${assetId}/files/${fileId}/reprocess`)

// === Storage Nodes ===
export const getStorageNodes = () => api.get<StorageNode[]>('/storage-nodes')
export const getStorageNode = (id: string) => api.get<StorageNode>(`/storage-nodes/${id}`)
export const getStorageNodeStats = (refresh = false) =>
  api.get<StorageNodeStats[]>('/storage-nodes/stats', refresh ? { params: { refresh: true } } : undefined)
export const createStorageNode = (data: StorageNodeRequest) => api.post<StorageNode>('/storage-nodes', data)
export const updateStorageNode = (id: string, data: StorageNodeRequest) => api.put<StorageNode>(`/storage-nodes/${id}`, data)
export const updateStorageNodeThreshold = (id: string, threshold: number) => api.put<StorageNode>(`/storage-nodes/${id}/threshold`, { autoSwitchThreshold: threshold })
export const deleteStorageNode = (id: string) => api.delete(`/storage-nodes/${id}`)
/** 容量展示缓存：只描述展示查询，不含发布前实时探针，也不报告内存字节。 */
export const getCapacityCacheSummary = () => api.get<CapacityCacheSummary>('/storage-nodes/capacity-cache')
export const clearCapacityCache = (nodeId?: string) =>
  api.delete<CapacityCacheSummary>('/storage-nodes/capacity-cache', nodeId ? { params: { nodeId } } : undefined)
export const testStorageConnection = (id: string) => api.post<ConnectionTestResult>(`/storage-nodes/${id}/test-connection`)
export const browseStorageNode = async(id:string,path='/',refresh=false)=>{
  // Remote providers may need several paced pages to return a complete directory.
  const response=await api.get<DirectoryBrowse|BrowseEntry[]>(`/storage-nodes/${id}/browse`,{params:{path,location:true,...(refresh?{refresh:true}:{})},timeout:300000})
  // Older servers return the original entry array; resolve the two API shapes here only.
  if(Array.isArray(response.data))return {...response,breadcrumbs:[],notice:null,data:response.data}
  return {...response,breadcrumbs:response.data.breadcrumbs,notice:response.data.notice??null,data:response.data.entries}
}
/** 目录浏览器「新建文件夹」：用户显式创建（幂等）；云盘未接入建目录 API 时后端 501 如实回错。 */
export const createStorageDirectory=(id:string,path:string)=>
  api.post<{path:string}>(`/storage-nodes/${id}/directory`,{path})

// === Settings / LLM ===
// 设置与独立管理页复用同一文件缓存后台，不触发外部检索。
export const getFileCachePolicy = () => api.get<FileCachePolicy>('/settings/cache/files')
export const saveFileCachePolicy = (data: FileCachePolicy) => api.put<FileCachePolicy>('/settings/cache/files', data)
export const getFileCaches = (params: { search: string; page: number; pageSize: number; status: FileCacheStatus; sort: FileCacheSort }) =>
  api.get<FileCachePage>('/cache/files', { params })
export const clearFileCaches = (data: { all: true } | { all: false; ids: string[] }) =>
  api.post<CacheCleanupResult>('/cache/files/clear', data)

// === Assets ===
export const getAssetSummaries = () => api.get<AssetSummaryDTO[]>('/assets/summaries')
export interface LibraryPage {items:AssetSummaryDTO[];total:number;page:number;size:number}
export interface LibraryFacets {categories:string[];tags:string[];completionStatuses:string[];mediaTypes:string[];formats:string[]}
export const queryLibrary=(params:Record<string,unknown>)=>api.get<LibraryPage>('/assets/query',{params,paramsSerializer:{indexes:null}})
export const getLibraryFacets=(type?:string,library?:string)=>api.get<LibraryFacets>('/assets/facets',{params:{type,library}})
export const getAssetOverview=(id:string,signal?:AbortSignal)=>api.get<Pick<Asset,'id'|'summary'|'tagline'>>(`/assets/${id}`,{signal})
export const getAssetDetail = (id: string, contentVersionId?: string) => api.get<AssetDetailResponse>(`/assets/${id}/detail`, { params: contentVersionId ? { contentVersionId } : undefined })
export const getAssetRecommendations = (id: string, limit = 10) => api.get<AssetRecommendation[]>(`/assets/${id}/recommendations`, { params: { limit } })
export const updateAssetFull = (id: string, data: AssetUpdateFullRequest) => api.put<Asset>(`/assets/${id}/full`, data)
export const deleteAsset = (id: string) => api.delete(`/assets/${id}`)

export interface FormalArchiveDeletionPreview {
  token: string
  entries: { storageName: string; path: string; kind: 'ARCHIVE' | 'COMPANION' | 'DIRECTORY' }[]
  preserved: string[]
}
export interface FormalArchiveDeletionResult {
  deletedFiles: number
  pendingFiles: number
  retainedFiles: number
  pendingDirectories: number
  retainedDirectories: number
  problems: string[]
}
export const previewFormalArchiveDeletion = (id: string) =>
  api.get<FormalArchiveDeletionPreview>(`/assets/${id}/archive-deletion`, { timeout: 120000 })
export const executeFormalArchiveDeletion = (id: string, token: string) =>
  api.post<FormalArchiveDeletionResult>(`/assets/${id}/archive-deletion`, { token }, { timeout: 120000 })
export const batchDeleteAssets = (ids: string[]) => api.post<{deleted:number}>('/assets/batch-delete', { ids })
export interface BatchFailedItem {
  assetId: string
  title: string | null
  reason: string
  jobId: string | null
  runId: string | null
  /**
   * 后端已经建出运行、只是没能派发。这类条目不能"再点一次转换"，
   * 否则会为同一部作品再建一个运行，应当引导到那个已存在的运行。
   */
  runCreated?: boolean
}
export interface BatchTagResponse {
  total: number
  succeededCount: number
  failedCount: number
  succeeded: { assetId: string; title: string; added: number; removed: number }[]
  failed: BatchFailedItem[]
}
export const batchUpdateAssetTags = (body: { ids: string[]; addTagIds?: string[]; addTagNames?: string[]; removeTagIds?: string[] }) =>
  api.post<BatchTagResponse>('/assets/batch-tags', body)
export interface BatchConvertResponse {
  total: number
  succeededCount: number
  failedCount: number
  format: string
  succeeded: { assetId: string; title: string; versionId: string; jobId: string | null; runId: string | null; status: string }[]
  failed: BatchFailedItem[]
}
export const batchConvertAssets = (ids: string[], format: 'EPUB' = 'EPUB') =>
  api.post<BatchConvertResponse>('/assets/batch-convert', { ids, format })
export interface StagedUploadResponse {
  storageNodeId: string
  directoryPath: string
  files: { fileName: string; path: string; size: number }[]
}
export const stageOrganizerDropFiles = (files: File[]) => {
  const form = new FormData()
  for (const file of files) form.append('files', file)
  return api.post<StagedUploadResponse>('/products/novel-organizer/staged-upload', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
  })
}
export const abandonOrganizerDropFiles = (directoryPath: string) =>
  api.delete<{ deleted: boolean }>('/products/novel-organizer/staged-upload', { params: { directoryPath } })

// === Jobs ===
export const getJobs = (params?: Record<string, unknown>) => api.get<PageResponse<PipelineJob>>('/pipeline/jobs', { params })
export const getJob = (id: string) => api.get<PipelineJob>(`/pipeline/jobs/${id}`)
export const startJob = (id: string) => api.post<StartRunResponse>(`/pipeline/jobs/${id}/start`)
export interface ReprocessOptions {
  reuseAvailable: boolean
  reuseReason: string
  /** 单文件记录可把本次归档纠正在同一运行里完成；批次恒为 false。 */
  replaceAvailable?: boolean
  /** 不可纠正时的可读原因，直接来自后端判定，不在前端猜。 */
  replaceReason?: string
}
export interface ReprocessIdentity { title: string; author?: string }
export interface ReprocessRequestBody {
  output?: { storageNodeId: string; path: string } | null
  reuseMetadata?: boolean
  /** 纠正归档：新成果登记完成后清理这一版的旧成果；与 reuseMetadata 互斥。 */
  replacePreviousResult?: boolean
  /** 纠正后的书名（必填）与作者（可选），只在 replacePreviousResult 为 true 时提交。 */
  identity?: ReprocessIdentity
}
export const getReprocessOptions=(kind:'task'|'run',id:string)=>api.get<ReprocessOptions>(`/reprocessing/${kind}/${id}/options`)
export const reprocessRecord=(kind:'task'|'run',id:string,body?:ReprocessRequestBody)=>api.post<{jobId:string;runId:string;status:string;warnings:string[]}>(`/reprocessing/${kind}/${id}`,body??{})
export const updateReadingStatus=(id:string,status:string,expectedStatus:string)=>api.put<{status:'none'|'want'|'reading'|'done'}>(`/assets/${id}/reading-status`,{status,expectedStatus})
export interface TaskNeighborItem { id: string; filePath: string | null; status: string; displayFileName?: string | null }
export interface TaskNeighborsResponse {
  previous: TaskNeighborItem | null
  next: TaskNeighborItem | null
  previousPending?: TaskNeighborItem | null
  nextPending?: TaskNeighborItem | null
  remainingPendingCount?: number
}
export const getTaskNeighbors=(id:string)=>api.get<TaskNeighborsResponse>(`/pipeline/tasks/${id}/neighbors`)
export const continueJob = (id: string) => api.post<StartRunResponse>(`/pipeline/jobs/${id}/continue`)
export const stopJob = (id: string) => api.post(`/pipeline/jobs/${id}/stop`)
export const resetJob = (id: string) => api.post(`/pipeline/jobs/${id}/reset`)
export const updateJob = (id: string, data: JobUpdateRequest) => api.put<PipelineJob>(`/pipeline/jobs/${id}`, data)
export const deleteJob = (id: string, params?: Record<string, unknown>) => api.delete(`/pipeline/jobs/${id}`, { params }).then(response=>{notifyRecordChange();return response})
export const getJobPendingCount = () => api.get<JobPendingCountResponse>('/pipeline/jobs/count')

// === Tasks ===
export const getJobTasks = (jobId: string, page = 1, size = 50) => api.get<PageResponse<PipelineTaskListItem>>(`/pipeline/jobs/${jobId}/tasks`, { params: { page, size } })
export const getTasks = (params?: Record<string, unknown>) => api.get<PageResponse<PipelineTaskListItem>>('/pipeline/tasks', { params })
export const getTask = (id: string) => api.get<PipelineTask>(`/pipeline/tasks/${id}`)
export const getTaskDetail = (id: string) => api.get<TaskDetailResponse>(`/pipeline/tasks/${id}/detail`)
export const retryTask = (id: string) => api.post(`/pipeline/tasks/${id}/retry`)
export const deleteTask = (taskId: string, deleteAsset = false, deleteSourceFiles = false) =>
  api.delete(`/pipeline/tasks/${taskId}`, { params: { deleteAsset, deleteSourceFiles } }).then(response=>{notifyRecordChange();return response})

export interface RecordDeletionPreview {token:string;taskCount:number;workCount:number;versionCount:number;currentVersionAvailable:boolean;currentVersionName:string|null;workNames:string[];originalNames:string[];runId:string;runStatus:string|null;runActive:boolean;unstartedTaskCount:number;runningTaskCount:number;arbitrationTaskCount:number}
export const getRecordDeletionPreview=(kind:'task'|'run',id:string)=>api.get<RecordDeletionPreview>(`/record-deletion/${kind}/${id}`)
export const deleteRecordSelection=(kind:'task'|'run',id:string,selection:{token:string;history:boolean;content:string;originals:boolean})=>api.post<{completed:boolean;originalFailures:string[];originalsDeleted:number}>(`/record-deletion/${kind}/${id}`,selection).then(response=>{if(response.data.completed)notifyRecordChange();return response})
export interface TaskTerminationResult {runId:string;runStatus:string;cancelledTaskCount:number;transitioned:boolean;message:string}
export const terminateUnstartedTask=(taskId:string,reason?:string)=>api.post<TaskTerminationResult>(`/pipeline/tasks/${taskId}/terminate`,{reason:reason??null}).then(response=>{notifyRecordChange();return response})
export const terminateRunUnstarted=(runId:string,reason?:string)=>api.post<TaskTerminationResult>(`/pipeline/runs/${runId}/terminate-unstarted`,{reason:reason??null}).then(response=>{notifyRecordChange();return response})

// === NodeAttempts（DEV-05） ===

export const getNodeAttempts = (taskId: string, page = 1, size = 100) =>
  api.get<NodeAttemptPage>(`/pipeline/tasks/${taskId}/node-attempts`, { params: { page, size } })
export const retryNodeAttempt = (taskId: string, attemptId: string) =>
  api.post(`/pipeline/tasks/${taskId}/node-attempts/${attemptId}/retry`)

// === Runs（DEV-03） ===
export const acknowledgeTaskWarnings=(items:{taskId:string;fingerprint:string}[])=>api.post<{acknowledged:number}>('/pipeline/warnings/acknowledge',{items})
export const getRunWarnings=(runId:string)=>api.get<{token:string;count:number}>(`/pipeline/runs/${runId}/warnings`)
export const acknowledgeRunWarnings=(runId:string,token:string)=>api.post<{acknowledged:number}>(`/pipeline/runs/${runId}/warnings/acknowledge`,{token})
export const getJobRuns = (jobId: string, page = 1, size = 20) =>
  api.get<PageResponse<PipelineRun>>(`/pipeline/jobs/${jobId}/runs`, { params: { page, size } })
export const getRun = (runId: string) => api.get<PipelineRunDetail>(`/pipeline/runs/${runId}`)
export const getRunTasks = (runId: string, page = 1, size = 50, filters: {search?:string;status?:string} = {}) =>
  api.get<PageResponse<PipelineTask>>(`/pipeline/runs/${runId}/tasks`, { params: { page, size, ...filters } })
export const cancelRun = (runId: string, request?: CancelRunRequest) =>
  api.post<CancelRunResponse>(`/pipeline/runs/${runId}/cancel`, request ?? {})

// === Nodes ===

// === Categories & Tags ===
export const getCategories = () => api.get<Category[]>('/categories')
export const getTags = () => api.get<Tag[]>('/tags')
export const createCategory = (data: CategoryRequest) => api.post<Category>('/categories', data)
export const updateCategory = (id: string, data: CategoryRequest) => api.put<Category>(`/categories/${id}`, data)
export const deleteCategory = (id: string) => api.delete(`/categories/${id}`)
export const createTag = (data: TagRequest) => api.post<Tag>('/tags', data)
export const updateTag = (id: string, data: TagRequest) => api.put<Tag>(`/tags/${id}`, data)
export const deleteTag = (id: string) => api.delete(`/tags/${id}`)

// === Languages & Creators ===
export const getLanguages = () => api.get<Language[]>('/languages')
export const getCreators = (params?: Record<string, unknown>) => api.get<Creator[]>('/creators', { params })
export interface AuthorProfile {name:string;source:string;sourceId?:string;url:string;biography?:string;avatarUrl?:string;columnName?:string;announcement?:string;favoriteCount?:string}
export interface AuthorDetail {name:string;profiles:AuthorProfile[];works:import('./types').AssetSummaryDTO[];total?:number;page?:number;size?:number}
export const getAuthorDetail=(name:string,page=0)=>api.get<AuthorDetail>('/authors',{params:{name,page,size:30}})
export const refreshAuthorDetail=(name:string,page=0)=>api.post<{detail:AuthorDetail;updated:number;failed:number}>('/authors/refresh',undefined,{params:{name,page,size:30},timeout:120000})

// === Scrape ===
// Manual lookup also reads the publication details of distinct editions.
export const scrapeSearch = (body: Record<string, unknown>) => api.post<ScrapeSearchResult[]>('/scrape/search', body, { timeout: 90000 })
export interface ArchivePreviewRequest {
  inputStorageNodeId?: string
  outputStorageNodeId: string
  outputPath: string
  fileName?: string
  sourceFileAction?: 'COPY' | 'MOVE'
  manualTitle?: string
  manualAuthor?: string
  hasMetadataSources?: boolean
}
export interface ArchivePreviewResponse {
  pathRule: string
  targetSubdir: string
  targetFileName: string
  relativePath: string
  estimated: boolean
  pendingFields: string[]
  sameNameConflict: boolean
  conflictCheckStatus?: 'CHECKED_CLEAR' | 'CONFLICT' | 'UNCHECKED_CLOUD' | 'UNCHECKED_LOCAL' | 'PENDING_SCRAPE' | 'UNSUPPORTED'
  conflictCheckNote?: string | null
  supported: boolean
  unsupportedReason: string | null
}
export const previewOrganizerArchive = (body: ArchivePreviewRequest) =>
  api.post<ArchivePreviewResponse>('/products/novel-organizer/archive-preview', body)
export interface ArchiveFilePreview {
  relativePath: string
  estimated: boolean
  conflictCheckStatus: NonNullable<ArchivePreviewResponse['conflictCheckStatus']>
  sameBatchConflict: boolean
}
export const previewOrganizerArchiveBatch = (body: Pick<ArchivePreviewRequest,
  'inputStorageNodeId' | 'outputStorageNodeId' | 'outputPath' | 'sourceFileAction'> & {fileNames: string[]}, signal: AbortSignal) =>
  api.post<{files: ArchiveFilePreview[]; unavailableReason: string | null}>('/products/novel-organizer/archive-preview/batch', body, {signal})
export const scrapeHybridSearch = (body: { sources?: string[]; mediaType?: string; title?: string; author?: string; query?: string; year?: number; externalId?: string }) =>
  api.post<import('./types').HybridSearchResponse>('/scrape/hybrid-search', body, { timeout: 90000 })
export const scrapeArbitrationContext = (taskId: string) =>
  api.get<import('./types').ArbitrationContextResponse>(`/scrape/tasks/${taskId}/arbitration-context`)
export const scrapeSources = (mediaType: string = 'Book') => api.get<ScrapeSource[]>('/scrape/sources', { params: { mediaType } })
export const scrapeApply = (
  assetId: string,
  taskId: string | undefined,
  result: ScrapeSearchResult | Record<string, unknown>,
  source?: string,
  expectedDecisionId?: string,
) => {
  // PLUGIN-03B 五：apply 必须显式声明 result 来源（fail closed，无默认猜测）
  const body: Record<string, unknown> = { assetId, result, source, expectedDecisionId }
  if (taskId) body.taskId = taskId
  return api.post('/scrape/apply', body)
}
export const scrapeSkipSource = (taskId: string, body: { source?: string; skipAll?: boolean; dispatchMode?: 'skip' | 'ai'; expectedDecisionId?: string }) =>
  api.post(`/scrape/tasks/${taskId}/skip`, body)
export const scrapeResume = (taskId: string, mode: 'skip' | 'ai' = 'skip') => api.post(`/scrape/tasks/${taskId}/resume`, null, { params: { mode } })
/** PLUGIN-03B.1 五.6：来源级裁决状态行（唯一端点 /source-arbitrations；/candidates 已删除） */
export interface SourceArbitrationRowDto {
  decisionId?: string
  source: string
  status: 'PENDING' | 'RESOLVED' | 'SKIPPED'
  safeSummary: string | null
}
export const scrapeSourceArbitrations = (taskId: string) =>
  api.get<SourceArbitrationRowDto[]>(`/scrape/tasks/${taskId}/source-arbitrations`)

// === PLUGIN-03C：元数据完整性裁决 + 全本自动化锁 ===
export const getMetadataDecision = (taskId: string) =>
  api.get<MetadataDecisionDto>(`/scrape/tasks/${taskId}/metadata-decision`)
export const supplyMetadataFields = (taskId: string, fieldValues: Record<string, string>, expectedDecisionId?: string) =>
  api.post<{ success: boolean; resumed: boolean; dispatchAccepted: boolean; queued?: boolean; suppliedFields: string[] }>(
    `/scrape/tasks/${taskId}/metadata-decision/supply`, { fieldValues, expectedDecisionId })
export const waiveMetadataFields = (taskId: string, expectedDecisionId?: string) =>
  api.post<{ success: boolean; resumed: boolean; dispatchAccepted: boolean; queued?: boolean; waived: boolean }>(
    `/scrape/tasks/${taskId}/metadata-decision/waive`, { expectedDecisionId })
export const getMetadataFieldDefinitions = () =>
  api.get<MetadataFieldDefDto[]>(`/scrape/tasks/00000000-0000-0000-0000-000000000000/metadata-decision/field-definitions`)
export const setAutomationLock = (assetId: string, enabled: boolean) =>
  api.put<{ assetId: string; automationLocked: boolean; message: string }>(
    `/assets/${assetId}/automation-lock`, { enabled })

// === PLUGIN-01C：通用资产裁决 ===
export const getAssetDecisions = (taskId: string) =>
  api.get<AssetDecisionDto[]>(`/pipeline/tasks/${taskId}/asset-decisions`)
export const resolveAssetDecisions = (taskId: string, body: { requests: Array<{ decisionId: string; expectedDecisionId?: string; selectedCandidateIds: string[]; dismiss: boolean }> }) =>
  api.post<{ resolved: number; remainingPending: number; allResolved: boolean }>(
    `/pipeline/tasks/${taskId}/asset-decisions/resolve`, body)

// === Storage Routings ===
export const getStorageRoutings = () => api.get<StorageRouting[]>('/storage-routings')
export const createStorageRouting = (data: StorageRoutingRequest) => api.post<StorageRouting>('/storage-routings', data)
export const updateStorageRouting = (id: string, data: StorageRoutingRequest) => api.put<StorageRouting>(`/storage-routings/${id}`, data)
export const deleteStorageRouting = (id: string) => api.delete(`/storage-routings/${id}`)

// === Attachments ===
export const previewAttachment=(id:string)=>api.get<{fileName:string;content:string}>(`/attachments/${id}/preview`)
export const getAttachments = (assetId: string, contentVersionId?: string) => api.get<AssetAttachmentDTO[]>(`/attachments/asset/${assetId}`, { params: contentVersionId ? { contentVersionId } : undefined })
export const getAttachmentsByRole = (assetId: string, role: string) => api.get<AssetAttachmentDTO[]>(`/attachments/asset/${assetId}/role/${role}`)
export const uploadAttachment = (assetId: string, file: File, role: string = AttachmentRole.COVER, language?: string) => {
  const formData = new FormData()
  formData.append('assetId', assetId)
  formData.append('file', file)
  formData.append('role', role)
  if (language) formData.append('language', language)
  return api.post<AssetAttachmentDTO>('/attachments/upload', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
}
export const setAttachmentPrimary = (id: string) => api.post(`/attachments/${id}/set-primary`)
export const deleteAttachment = (id: string) => api.delete(`/attachments/${id}`)
export const updateAttachment = (id: string, data: Record<string, string>) => api.put<AssetAttachmentDTO>(`/attachments/${id}`, data)
export const getAttachmentRoles = () => api.get<AttachmentRoleDTO[]>('/attachments/roles')

// === SysOps Jobs ===
export const getOpsJobs = () => api.get<SysOpsJobDTO[]>('/ops/jobs')
export const createStorageMigrationJob = (sourceNodeId: string, targetNodeId: string, scope: string = 'ALL') =>
  api.post<SysOpsJobDTO>('/ops/jobs/migrate-storage', { sourceNodeId, targetNodeId, scope })
export const createLegacyCoverMigrationJob = () => api.post<SysOpsJobDTO>('/ops/jobs/migrate-legacy-covers')
export const executeOpsJob = (id: string) => api.post(`/ops/jobs/${id}/execute`)
export const pauseOpsJob = (id: string) => api.post(`/ops/jobs/${id}/pause`)
export const resumeOpsJob = (id: string) => api.post(`/ops/jobs/${id}/resume`)
export const cancelOpsJob = (id: string) => api.post(`/ops/jobs/${id}/cancel`)
export const retryOpsTask = (id: string) => api.post(`/ops/tasks/${id}/retry`)

// === System Dictionaries ===
export const getDictionaries = () => api.get<Record<string, Array<{ value: string; label: string }>>>('/system/dictionaries')
