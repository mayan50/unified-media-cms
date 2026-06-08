import api from './index'

// === Storage Nodes ===
export const getStorageNodes = () => api.get('/storage-nodes')
export const getStorageNode = (id: string) => api.get(`/storage-nodes/${id}`)
export const getStorageNodeStats = () => api.get('/storage-nodes/stats')
export const createStorageNode = (data: any) => api.post('/storage-nodes', data)
export const updateStorageNode = (id: string, data: any) => api.put(`/storage-nodes/${id}`, data)
export const updateStorageNodeThreshold = (id: string, threshold: number) => api.put(`/storage-nodes/${id}/threshold`, { autoSwitchThreshold: threshold })
export const verifyBasePath = (id: string, newBasePath: string) => api.post(`/storage-nodes/${id}/verify-base-path`, { newBasePath })
export const updateBasePath = (id: string, newBasePath: string) => api.put(`/storage-nodes/${id}/base-path`, { newBasePath })
export const deleteStorageNode = (id: string) => api.delete(`/storage-nodes/${id}`)
export const browseStorageNode = (id: string, path: string = '/') => api.get(`/storage-nodes/${id}/browse`, { params: { path } })

// === Settings / LLM ===
export const getLlmConfig = () => api.get('/settings/llm')
export const saveLlmConfig = (data: any) => api.post('/settings/llm', data)

// === Assets ===
export const getAssets = (params?: any) => api.get('/assets', { params })
export const getAssetSummaries = () => api.get('/assets/summaries')
export const getAssetDetail = (id: string) => api.get(`/assets/${id}/detail`)
export const getAssetRecommendations = (id: string, limit = 10) => api.get(`/assets/${id}/recommendations`, { params: { limit } })
export const updateAsset = (id: string, data: any) => api.put(`/assets/${id}`, data)
export const updateAssetFull = (id: string, data: any) => api.put(`/assets/${id}/full`, data)
export const deleteAsset = (id: string) => api.delete(`/assets/${id}`)
export const batchDeleteAssets = (ids: string[]) => api.post('/assets/batch-delete', { ids })

// === Jobs ===
export const getJobs = (params?: any) => api.get('/pipeline/jobs', { params })
export const getJob = (id: string) => api.get(`/pipeline/jobs/${id}`)
export const createJob = (data: any) => api.post('/pipeline/jobs', data)
export const startJob = (id: string) => api.post(`/pipeline/jobs/${id}/start`)
export const continueJob = (id: string) => api.post(`/pipeline/jobs/${id}/continue`)
export const stopJob = (id: string) => api.post(`/pipeline/jobs/${id}/stop`)
export const resetJob = (id: string) => api.post(`/pipeline/jobs/${id}/reset`)
export const updateJob = (id: string, data: any) => api.put(`/pipeline/jobs/${id}`, data)
export const deleteJob = (id: string, params?: any) => api.delete(`/pipeline/jobs/${id}`, { params })
export const getJobPendingCount = () => api.get('/pipeline/jobs/count')

// === Tasks ===
export const getJobTasks = (jobId: string, page = 1, size = 50) => api.get(`/pipeline/jobs/${jobId}/tasks`, { params: { page, size } })
export const getTasks = (params?: any) => api.get('/pipeline/tasks', { params })
export const getTask = (id: string) => api.get(`/pipeline/tasks/${id}`)
export const getTaskDetail = (id: string) => api.get(`/pipeline/tasks/${id}/detail`)
export const retryTask = (id: string) => api.post(`/pipeline/tasks/${id}/retry`)
export const deleteTask = (taskId: string, deleteAsset = false, deleteSourceFiles = false) =>
  api.delete(`/pipeline/tasks/${taskId}`, { params: { deleteAsset, deleteSourceFiles } })


// === Nodes ===
export const getNodeRegistry = () => api.get('/nodes/registry')

// === Templates ===
export const getTemplates = () => api.get('/templates')
export const createTemplate = (data: any) => api.post('/templates', data)
export const updateTemplate = (id: string, data: any) => api.put(`/templates/${id}`, data)

// === Categories & Tags ===
export const getCategories = () => api.get('/categories')
export const getTags = () => api.get('/tags')
export const createCategory = (data: any) => api.post('/categories', data)
export const updateCategory = (id: string, data: any) => api.put(`/categories/${id}`, data)
export const deleteCategory = (id: string) => api.delete(`/categories/${id}`)
export const createTag = (data: any) => api.post('/tags', data)
export const updateTag = (id: string, data: any) => api.put(`/tags/${id}`, data)
export const deleteTag = (id: string) => api.delete(`/tags/${id}`)

// === Languages & Creators ===
export const getLanguages = () => api.get('/languages')
export const getCreators = (params?: any) => api.get('/creators', { params })

// === Scrape ===
export const scrapeSearch = (body: any) => api.post('/scrape/search', body)
export const scrapeSources = (mediaType: string = 'Book') => api.get('/scrape/sources', { params: { mediaType } })
export const scrapeApply = (assetId: string, taskId: string, result: any) => api.post('/scrape/apply', { assetId, taskId, result })
export const scrapeResume = (taskId: string) => api.post(`/scrape/tasks/${taskId}/resume`)
export const scrapeCandidates = (taskId: string) => api.get(`/scrape/tasks/${taskId}/candidates`)

// === Storage Routings ===
export const getStorageRoutings = () => api.get('/storage-routings')
export const createStorageRouting = (data: StorageRoutingRequest) => api.post('/storage-routings', data)
export const updateStorageRouting = (id: string, data: StorageRoutingRequest) => api.put(`/storage-routings/${id}`, data)
export const deleteStorageRouting = (id: string) => api.delete(`/storage-routings/${id}`)

// === Attachments ===
export const getAttachments = (assetId: string) => api.get(`/attachments/asset/${assetId}`)
export const getAttachmentsByRole = (assetId: string, role: string) => api.get(`/attachments/asset/${assetId}/role/${role}`)
export const uploadAttachment = (assetId: string, file: File, role: string = 'COVER', language?: string) => {
  const formData = new FormData()
  formData.append('assetId', assetId)
  formData.append('file', file)
  formData.append('role', role)
  if (language) formData.append('language', language)
  return api.post('/attachments/upload', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
}
export const setAttachmentPrimary = (id: string) => api.post(`/attachments/${id}/set-primary`)
export const deleteAttachment = (id: string) => api.delete(`/attachments/${id}`)
export const updateAttachment = (id: string, data: Record<string, string>) => api.put(`/attachments/${id}`, data)
export const getAttachmentRoles = () => api.get('/attachments/roles')

// === SysOps Jobs ===
export const getOpsJobs = () => api.get('/ops/jobs')
export const createStorageMigrationJob = (sourceNodeId: string, targetNodeId: string, scope: string = 'ALL') =>
  api.post('/ops/jobs/migrate-storage', { sourceNodeId, targetNodeId, scope })
export const createLegacyCoverMigrationJob = () => api.post('/ops/jobs/migrate-legacy-covers')
export const executeOpsJob = (id: string) => api.post(`/ops/jobs/${id}/execute`)
export const pauseOpsJob = (id: string) => api.post(`/ops/jobs/${id}/pause`)
export const resumeOpsJob = (id: string) => api.post(`/ops/jobs/${id}/resume`)
export const cancelOpsJob = (id: string) => api.post(`/ops/jobs/${id}/cancel`)
export const retryOpsTask = (id: string) => api.post(`/ops/tasks/${id}/retry`)
