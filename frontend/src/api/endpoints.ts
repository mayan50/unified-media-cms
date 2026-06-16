import api from './index'
import { AttachmentRole } from '@/constants/media'
import type {
  StorageNode, StorageNodeRequest, StorageNodeStats,
  LlmConfig, LlmConfigRequest,
  AssetSummaryDTO, AssetDetailResponse, AssetUpdateFullRequest, AssetRecommendation,
  PipelineJob, JobSubmitRequest, JobUpdateRequest, JobPendingCountResponse,
  PipelineTask, TaskDetailResponse,
  Template, TemplateRequest,
  Category, CategoryRequest, Tag, TagRequest,
  Language, Creator,
  StorageRouting, StorageRoutingRequest,
  AssetAttachmentDTO, AttachmentRoleDTO,
  SysOpsJobDTO, SysOpsTaskDTO,
  NodeRegistryCategory, BrowseEntry,
  ScrapeSearchResult, ScrapeSource,
  PathProbeResult,
  ConnectionTestResult,
  PageResponse,
} from './types'

// === Storage Nodes ===
export const getStorageNodes = () => api.get<StorageNode[]>('/storage-nodes')
export const getStorageNode = (id: string) => api.get<StorageNode>(`/storage-nodes/${id}`)
export const getStorageNodeStats = () => api.get<StorageNodeStats[]>('/storage-nodes/stats')
export const createStorageNode = (data: StorageNodeRequest) => api.post<StorageNode>('/storage-nodes', data)
export const updateStorageNode = (id: string, data: StorageNodeRequest) => api.put<StorageNode>(`/storage-nodes/${id}`, data)
export const updateStorageNodeThreshold = (id: string, threshold: number) => api.put<StorageNode>(`/storage-nodes/${id}/threshold`, { autoSwitchThreshold: threshold })
export const verifyBasePath = (id: string, newBasePath: string) => api.post<PathProbeResult>(`/storage-nodes/${id}/verify-base-path`, { newBasePath })
export const updateBasePath = (id: string, newBasePath: string) => api.put<StorageNode>(`/storage-nodes/${id}/base-path`, { newBasePath })
export const deleteStorageNode = (id: string) => api.delete(`/storage-nodes/${id}`)
export const testStorageConnection = (id: string) => api.post<ConnectionTestResult>(`/storage-nodes/${id}/test-connection`)
export const browseStorageNode = (id: string, path: string = '/') => api.get<BrowseEntry[]>(`/storage-nodes/${id}/browse`, { params: { path } })

// === Settings / LLM ===
export const getLlmConfig = () => api.get<LlmConfig>('/settings/llm')
export const saveLlmConfig = (data: LlmConfigRequest) => api.post<LlmConfig>('/settings/llm', data)
export const listOllamaModels = (baseUrl: string) => api.get<Array<{ name: string; size: number }>>('/settings/ollama/models', { params: { baseUrl } })

// === Assets ===
export const getAssetSummaries = () => api.get<AssetSummaryDTO[]>('/assets/summaries')
export const getAssetDetail = (id: string) => api.get<AssetDetailResponse>(`/assets/${id}/detail`)
export const getAssetRecommendations = (id: string, limit = 10) => api.get<AssetRecommendation[]>(`/assets/${id}/recommendations`, { params: { limit } })
export const updateAssetFull = (id: string, data: AssetUpdateFullRequest) => api.put<Asset>(`/assets/${id}/full`, data)
export const deleteAsset = (id: string) => api.delete(`/assets/${id}`)
export const batchDeleteAssets = (ids: string[]) => api.post('/assets/batch-delete', { ids })

// === Jobs ===
export const getJobs = (params?: Record<string, unknown>) => api.get<PageResponse<PipelineJob>>('/pipeline/jobs', { params })
export const getJob = (id: string) => api.get<PipelineJob>(`/pipeline/jobs/${id}`)
export const createJob = (data: JobSubmitRequest) => api.post<PipelineJob>('/pipeline/jobs', data)
export const startJob = (id: string) => api.post(`/pipeline/jobs/${id}/start`)
export const continueJob = (id: string) => api.post(`/pipeline/jobs/${id}/continue`)
export const stopJob = (id: string) => api.post(`/pipeline/jobs/${id}/stop`)
export const resetJob = (id: string) => api.post(`/pipeline/jobs/${id}/reset`)
export const updateJob = (id: string, data: JobUpdateRequest) => api.put<PipelineJob>(`/pipeline/jobs/${id}`, data)
export const deleteJob = (id: string, params?: Record<string, unknown>) => api.delete(`/pipeline/jobs/${id}`, { params })
export const getJobPendingCount = () => api.get<JobPendingCountResponse>('/pipeline/jobs/count')

// === Tasks ===
export const getJobTasks = (jobId: string, page = 1, size = 50) => api.get<PageResponse<PipelineTask>>(`/pipeline/jobs/${jobId}/tasks`, { params: { page, size } })
export const getTasks = (params?: Record<string, unknown>) => api.get<PageResponse<PipelineTask>>('/pipeline/tasks', { params })
export const getTask = (id: string) => api.get<PipelineTask>(`/pipeline/tasks/${id}`)
export const getTaskDetail = (id: string) => api.get<TaskDetailResponse>(`/pipeline/tasks/${id}/detail`)
export const retryTask = (id: string) => api.post(`/pipeline/tasks/${id}/retry`)
export const deleteTask = (taskId: string, deleteAsset = false, deleteSourceFiles = false) =>
  api.delete(`/pipeline/tasks/${taskId}`, { params: { deleteAsset, deleteSourceFiles } })

// === Nodes ===
export const getNodeRegistry = () => api.get<NodeRegistryCategory[]>('/nodes/registry')

// === Templates ===
export const getTemplates = () => api.get<Template[]>('/templates')
export const createTemplate = (data: TemplateRequest) => api.post<Template>('/templates', data)
export const updateTemplate = (id: string, data: TemplateRequest) => api.put<Template>(`/templates/${id}`, data)
export const deleteTemplate = (id: string) => api.delete(`/templates/${id}`)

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

// === Scrape ===
export const scrapeSearch = (body: Record<string, unknown>) => api.post<ScrapeSearchResult[]>('/scrape/search', body)
export const scrapeSources = (mediaType: string = 'Book') => api.get<ScrapeSource[]>('/scrape/sources', { params: { mediaType } })
export const scrapeApply = (assetId: string, taskId: string | undefined, result: Record<string, unknown>) => {
  const body: Record<string, unknown> = { assetId, result }
  if (taskId) body.taskId = taskId
  return api.post('/scrape/apply', body)
}
export const scrapeResume = (taskId: string, mode: 'skip' | 'ai' = 'skip') => api.post(`/scrape/tasks/${taskId}/resume`, null, { params: { mode } })
export const scrapeCandidates = (taskId: string) => api.get<ScrapeSearchResult[]>(`/scrape/tasks/${taskId}/candidates`)

// === Storage Routings ===
export const getStorageRoutings = () => api.get<StorageRouting[]>('/storage-routings')
export const createStorageRouting = (data: StorageRoutingRequest) => api.post<StorageRouting>('/storage-routings', data)
export const updateStorageRouting = (id: string, data: StorageRoutingRequest) => api.put<StorageRouting>(`/storage-routings/${id}`, data)
export const deleteStorageRouting = (id: string) => api.delete(`/storage-routings/${id}`)

// === Attachments ===
export const getAttachments = (assetId: string) => api.get<AssetAttachmentDTO[]>(`/attachments/asset/${assetId}`)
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
