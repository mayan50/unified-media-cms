import api from './index'
export type AutomaticMode='INTERVAL'|'DAILY'|'WATCH'|'CRON'
export interface AutomaticRule {id:string;storageNodeId:string;path:string;intervalMinutes:number;enabled:boolean;initialized:boolean;lastScanAt:string|null;lastError:string|null;waiting:number;submitted:number;triggerMode:AutomaticMode;dailyTime:string;cronExpression:string;timeZone:string;nextScanAt:string|null;nextCheckAt:string|null;manualRunning?:boolean;manualError?:string|null;includeExisting?:boolean;watching?:boolean;processing?:number;attention?:number;completed?:number;targetLibraryId?:string|null}
export interface AutomaticDraft {id?:string;storageNodeId:string;path:string;intervalMinutes:number;enabled:boolean;triggerMode:AutomaticMode;dailyTime:string;cronExpression:string;timeZone:string;includeExisting?:boolean;targetLibraryId?:string|null}
export interface AutomaticHistory {jobId:string;runId:string;fileName:string;status:string;createdAt:string;fileCount?:number}
const root='/organizer-directory-watches'
export const automaticRules=()=>api.get<AutomaticRule[]>(root)
export const automaticCapabilities=(id:string)=>api.get<{modes:AutomaticMode[]}>(root+'/capabilities',{params:{storageNodeId:id}})
export const saveAutomaticRule=(draft:AutomaticDraft)=>api.post<{id:string}>(root,draft)
export const removeAutomaticRule=(id:string)=>api.delete(root+'/'+id)
export const checkAutomaticRule=(id:string)=>api.post(root+'/'+id+'/check')
export const executeAutomaticRule=(id:string)=>api.post<{count:number}>(root+'/'+id+'/execute')
export const automaticHistory=(id:string)=>api.get<AutomaticHistory[]>(root+'/'+id+'/history')
export const automaticSchedulePreview=(expression:string,timeZone:string,signal?:AbortSignal)=>api.post<{nextRuns:string[]}>(root+'/schedule-preview',{expression,timeZone},{signal})
