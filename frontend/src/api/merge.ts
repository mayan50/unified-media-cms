import api from './index'

export interface MergePreviewField {
  fieldName: string
  fieldLabel: string
  targetValue: string | null
  sourceValues: { assetId: string; value: string | null }[]
  conflict: boolean
  fieldType: 'scalar' | 'collection'
}

export interface CollectionSourceValues {
  assetId: string
  values: string[]
}

export interface MergeCollectionField {
  fieldName: string
  fieldLabel: string
  targetValues: string[]
  sourceValues: CollectionSourceValues[]
  targetOnly: string[]
  sourceOnly: string[]
  common: string[]
  /** 合并结果预览（默认并集），用户可在此基础上增删 */
  mergedValues: string[]
}

export interface MergeFileEntry {
  fileId: string
  assetId: string
  fileName: string
  mediaFormat: string | null
  fileSize: number | null
  contentHash: string | null
  attachmentRole: string | null
  markedForDelete: boolean
}

export interface MergePreviewResponse {
  targetId: string
  sourceIds: string[]
  autoMergedFields: MergePreviewField[]
  conflictFields: MergePreviewField[]
  collectionFields: MergeCollectionField[]
  files: MergeFileEntry[]
  canAutoMerge: boolean
}

export interface MergeRequest {
  targetAssetId: string
  sourceAssetIds: string[]
  conflictResolutions?: Record<string, string>
  filesToDelete?: string[]
  /** 集合字段最终值：key=字段名, value=值列表 */
  collectionResolutions?: Record<string, string[]>
}

export interface DuplicateInfo {
  assetId: string
  title: string
  signal: string
  strength: string
  hash?: string
  identifier?: string
}

// 合并预览
export function mergePreview(req: MergeRequest) {
  return api.post<MergePreviewResponse>('/assets/merge-preview', req)
}

// 手动合并
export function mergeAssets(req: MergeRequest) {
  return api.post('/assets/merge', req)
}

// 自动合并
export function autoMerge(req: MergeRequest) {
  return api.post('/assets/auto-merge', req)
}

// 疑似重复检测
export function findDuplicates(assetId: string) {
  return api.get<DuplicateInfo[]>(`/assets/${assetId}/duplicates`)
}
