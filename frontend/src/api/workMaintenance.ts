import api from './index'
export interface MaintenanceWork {
  assetId: string; title: string; state: 'INCOMPLETE'|'UNUSABLE'|'UNCONFIRMED'
  message: string; cleanupEligible: boolean; checkedAt: string|null; pending: boolean
}
export interface MaintenancePage {
  items: MaintenanceWork[]; total: number; pending: number; unconfirmed: number
  /** 全库已检查出问题的作品数（INCOMPLETE/UNUSABLE/UNCONFIRMED），不受 search 影响，供全库动作与范围说明使用。 */
  libraryIssues: number
  /** 其中「暂时无法确认」的全库数量（UNCONFIRMED），仍可重试，但不等于已确认不可用。 */
  libraryUnconfirmed: number
  /** 全库当前真的可清理的作品数（已确认不可恢复、未排队未被占用），与清理预览的选择条件一致。 */
  libraryCleanup: number
}
export interface DeletionTarget {assetId: string; title: string; token: string}
export interface DeletionResult {assetId: string; removed: boolean; message: string}
export const listMaintenance = (params: {search:string; page:number; size:number}, signal?:AbortSignal) =>
  api.get<MaintenancePage>('/works/maintenance', {params, signal})
export const requestMaintenance = (ids:string[], all:boolean, repair:boolean) =>
  api.post<{queued:number}>('/works/maintenance/request', {ids, all, repair})
export const previewWorkDeletion = (ids:string[], cleanupAll:boolean) =>
  api.post<DeletionTarget[]>('/works/maintenance/delete-preview', {ids, cleanupAll})
export const deleteMaintenanceWorks = (targets:DeletionTarget[], cleanupOnly:boolean) =>
  api.post<DeletionResult[]>('/works/maintenance/delete', {targets, cleanupOnly}, {timeout:300000})
