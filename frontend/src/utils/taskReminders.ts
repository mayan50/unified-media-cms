import type {PipelineTask} from '@/api/types'
import {isReadingNote} from './taskOutcomeNotices'

export function taskPresentationStatus(task:Pick<PipelineTask,'status'|'warning'|'resumeQueued'>):string{
  if((task.status==='PENDING_ARBITRATION'||task.status==='FAILED')&&task.resumeQueued)return 'QUEUED_RESUME'
  return task.status==='WARN'&&task.warning?.acknowledgedAt?'SUCCESS':task.status
}
const OUTCOME_ORDER = [
  'SUCCESS',
  'WARN',
  'PENDING_ARBITRATION',
  'FAILED',
  'RUNNING',
  'QUEUED_RESUME',
  'QUEUED',
  'PENDING',
  'SKIPPED',
  'CANCELLED',
]

/**
 * 批次结果计数（B02）：单列 WARN（警告），不再并入 SUCCESS，便于列表和概览直接点击定位警告任务；
 * 已完成总数仍由 completedFileCount() 计入 SUCCESS + WARN。
 */
export function outcomeCounts(counts:Record<string,number>):Record<string,number>{
  const result:Record<string,number>={}
  for(const key of OUTCOME_ORDER){
    const value=counts[key]
    if(typeof value==='number'&&Number.isFinite(value)&&value>0)result[key]=value
  }
  for(const [key,value] of Object.entries(counts)){
    if(key in result)continue
    if(typeof value==='number'&&Number.isFinite(value)&&value>0)result[key]=value
  }
  return result
}

/** Only facts captured in the task result; never infer warnings from a missing lookup result. */
export function taskReminderKeys(task:Pick<PipelineTask,'status'|'organizationOutcome'>):string[]{
  if(task.status!=='WARN')return []
  const result=task.organizationOutcome
  if(!result)return ['recordExperience.viewReminders']
  const keys:string[]=[]
  if(result.information?.readWarnings?.some(text=>!isReadingNote(text)))keys.push('bookResults.readDamaged')
  const assistance=result.information?.assistance
  if(assistance==='CONFLICT')keys.push('bookResults.aiStates.CONFLICT')
  else if(assistance==='FAILED'||result.information?.assistanceFailed)keys.push('bookResults.identityFailed')
  if(result.metadata?.supplements?.some(item=>item.status==='FAILED'))keys.push('bookResults.supplementFailed')
  if(Object.values(result.images||{}).includes('FAILED'))keys.push('bookResults.coverFailed')
  return keys.length?keys:['recordExperience.viewReminders']
}

export function completedFileCount(counts:Record<string,number>):number{
  return ['SUCCESS','WARN'].reduce((sum,status)=>{const count=counts[status];return sum+(typeof count==='number'&&Number.isSafeInteger(count)&&count>0?count:0)},0)
}
