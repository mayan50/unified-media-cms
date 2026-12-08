/**
 * 状态常量 — 集中管理所有状态到颜色/标签的映射。
 *
 * 枚举值定义保留（用于逻辑判断），标签从 DictStore 动态获取，颜色保留在本地（UI 关注点）。
 * 使用方式：
 * - 逻辑判断：if (status === TaskStatus.FAILED)
 * - 展示标签：dictStore.getLabel('PipelineTaskStatus', status)
 * - 展示颜色：getTaskStatusColor(status)
 */

import { useDictStore } from '@/stores/dict'
import i18n from '@/locales'

// ─── 通用状态颜色 ───
const C = {
  grey: '#8e92a8',
  blue: '#5b8def',
  green: '#3dd68c',
  red: '#f06580',
  orange: '#f0a840',
  purple: '#9b7bf5',
} as const

const BG = {
  grey: 'rgba(142,146,168,0.12)',
  blue: 'rgba(91,141,239,0.12)',
  green: 'rgba(61,214,140,0.12)',
  red: 'rgba(240,101,128,0.12)',
  orange: 'rgba(240,168,64,0.12)',
  purple: 'rgba(155,123,245,0.12)',
} as const

// ─── Pipeline Job 状态（提前声明，供颜色映射引用）───
export const JobStatus = {
  PENDING: 'PENDING',
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  COMPLETED: 'COMPLETED',
  FAILED: 'FAILED',
} as const

// ─── Pipeline Task 状态 ───
export const TaskStatus = {
  PENDING: 'PENDING',
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  SUCCESS: 'SUCCESS',
  WARN: 'WARN',
  FAILED: 'FAILED',
  SKIPPED: 'SKIPPED',
  PENDING_ARBITRATION: 'PENDING_ARBITRATION',
  SUBMITTED: 'SUBMITTED',
  QUEUED_RESUME: 'QUEUED_RESUME',
  CANCELLED: 'CANCELLED',
} as const

// ─── Pipeline Task 状态颜色映射（label 从 DictStore 获取）───
const taskStatusColors: Record<string, string> = {
  [TaskStatus.PENDING]:             C.grey,
  [TaskStatus.QUEUED]:              C.grey,
  [TaskStatus.RUNNING]:             C.blue,
  [TaskStatus.SUCCESS]:             C.green,
  [TaskStatus.WARN]:                C.orange,
  [TaskStatus.FAILED]:              C.red,
  [TaskStatus.SKIPPED]:             C.grey,
  [TaskStatus.PENDING_ARBITRATION]: C.purple,
  [TaskStatus.SUBMITTED]:           C.blue,
  [TaskStatus.QUEUED_RESUME]:       C.blue,
  [TaskStatus.CANCELLED]:           C.grey,
  [JobStatus.COMPLETED]:            C.green,
}

const nodeLogStatusColors: Record<string, string> = {
  [TaskStatus.PENDING]:             C.grey,
  [TaskStatus.QUEUED]:              C.grey,
  [TaskStatus.RUNNING]:             C.blue,
  [TaskStatus.SUCCESS]:             C.green,
  [TaskStatus.WARN]:                C.orange,
  [TaskStatus.FAILED]:              C.red,
  [TaskStatus.SKIPPED]:             C.grey,
  [TaskStatus.PENDING_ARBITRATION]: C.purple,
  [TaskStatus.CANCELLED]:           C.grey,
}

/** 任务状态配置：label 从 DictStore 动态获取，color 保留本地 */
export function getTaskStatusConfig(status: string) {
  // Completion with reminders is a terminal outcome, not a failed or still-running task.
  const dictionaryLabel=useDictStore().getLabel('PipelineTaskStatus',status)
  const label = status === TaskStatus.WARN || dictionaryLabel===status&&i18n.global.te('run.status.'+status) ? i18n.global.t('run.status.'+status) : dictionaryLabel
  const color = taskStatusColors[status] || C.grey
  return { label, color }
}

/** 节点日志状态配置：label 从 DictStore 动态获取 */
export function getNodeLogStatusConfig(status: string) {
  const label = useDictStore().getLabel('PipelineTaskStatus', status)
  const color = nodeLogStatusColors[status] || C.grey
  return { label, color }
}

// ─── Scrape 状态 (对齐后端 ScrapeStatus 枚举) ───
export const ScrapeStatus = {
  PENDING: 'PENDING',
  RUNNING: 'RUNNING',
  NO_DATA: 'NO_DATA',
  SINGLE_RESULT: 'SINGLE_RESULT',
  MULTI_RESULT: 'MULTI_RESULT',
  ARBITRATION_RESOLVED: 'ARBITRATION_RESOLVED',
  FAILED: 'FAILED',
} as const

// ─── Scrape 状态颜色映射（label 从 DictStore 获取）───
const scrapeStatusColors: Record<string, string> = {
  [ScrapeStatus.PENDING]:              C.grey,
  [ScrapeStatus.RUNNING]:              C.blue,
  [ScrapeStatus.NO_DATA]:              C.grey,
  [ScrapeStatus.SINGLE_RESULT]:        C.green,
  [ScrapeStatus.MULTI_RESULT]:         C.orange,
  [ScrapeStatus.ARBITRATION_RESOLVED]: C.green,
  [ScrapeStatus.FAILED]:               C.red,
}

/** 刮削状态配置：label 从 DictStore 动态获取，color 保留本地 */
export function getScrapeStatusConfig(status: string) {
  const translated = useDictStore().getLabel('ScrapeStatus', status)
  const label = translated!==status?translated:i18n.global.t(Object.values(ScrapeStatus).includes(status as typeof ScrapeStatus[keyof typeof ScrapeStatus])?'scrape.states.'+status:'scrape.states.UNKNOWN')
  const color = scrapeStatusColors[status] || C.grey
  return { label, color }
}

// ─── Pipeline Job 状态颜色映射（label 从 DictStore 获取）───
// 注意：后端 Job 成功状态是 SUCCESS（来自 PipelineTaskStatus），不是 COMPLETED
const jobStatusColors: Record<string, string> = {
  WARN:                 C.orange,
  [JobStatus.PENDING]:   C.grey,
  [JobStatus.QUEUED]:    C.grey,
  [JobStatus.RUNNING]:   C.blue,
  [JobStatus.COMPLETED]: C.green,
  [JobStatus.FAILED]:    C.red,
  SUCCESS:               C.green,
  PENDING_ARBITRATION:   C.purple,
  SKIPPED:               C.grey,
}

const jobStatusBgs: Record<string, string> = {
  WARN:                 BG.orange,
  [JobStatus.PENDING]:   BG.grey,
  [JobStatus.QUEUED]:    BG.grey,
  [JobStatus.RUNNING]:   BG.blue,
  [JobStatus.COMPLETED]: BG.green,
  [JobStatus.FAILED]:    BG.red,
  SUCCESS:               BG.green,
  PENDING_ARBITRATION:   BG.purple,
  SKIPPED:               BG.grey,
}

/** Job 状态配置：label 从 DictStore 动态获取，color/bg 保留本地 */
export function getJobStatusConfig(status: string) {
  // COMPLETED 是 Job 独有状态（PipelineTaskStatus 枚举无此值），需本地 fallback
  const jobFallbackLabels: Record<string, string> = { COMPLETED: 'Completed' }
  const label = status==='WARN'?i18n.global.t('run.status.WARN'):jobFallbackLabels[status] || useDictStore().getLabel('PipelineTaskStatus', status)
  const color = jobStatusColors[status] || C.grey
  const bg = jobStatusBgs[status] || BG.grey
  return { label, color, bg }
}

// ─── Ops Job 状态（运维迁移任务）───
export const OpsJobStatus = {
  PENDING: 'PENDING',
  RUNNING: 'RUNNING',
  COMPLETED: 'COMPLETED',
  COMPLETED_WITH_ERRORS: 'COMPLETED_WITH_ERRORS',
  FAILED: 'FAILED',
  PAUSED: 'PAUSED',
  CANCELLED: 'CANCELLED',
} as const

/** Vuetify 颜色名（用于 :color="xxx" 绑定）— 纯前端 UI 关注点 */
const opsJobColors: Record<string, string> = {
  [OpsJobStatus.PENDING]:              'grey',
  [OpsJobStatus.RUNNING]:              'info',
  [OpsJobStatus.COMPLETED]:            'success',
  [OpsJobStatus.COMPLETED_WITH_ERRORS]:'warning',
  [OpsJobStatus.FAILED]:               'error',
  [OpsJobStatus.PAUSED]:               'warning',
  [OpsJobStatus.CANCELLED]:            'grey',
}

export function getOpsJobColor(status: string) { return opsJobColors[status] || 'grey' }
export function getOpsJobLabel(status: string) { return useDictStore().getLabel('OpsJobStatus', status) }

// ─── Ops Task 状态 ───
const opsTaskColors: Record<string, string> = {
  PENDING: 'grey', RUNNING: 'info', COMPLETED: 'success', FAILED: 'error', CANCELLED: 'grey',
}
export function getOpsTaskColor(status: string) { return opsTaskColors[status] || 'grey' }
export function getOpsTaskLabel(status: string) { return useDictStore().getLabel('OpsTaskStatus', status) }

// ─── 图书连载状态 ───
export const completionStatusLabel: Record<string, string> = {
  ongoing: '连载中',
  completed: '已完结',
}

// ─── Pipeline Run 状态（DEV-04 集中式配置；DEV-06A 补充取消状态）───
export const RunStatus = {
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  CANCELLING: 'CANCELLING',
  SUCCESS: 'SUCCESS',
  WARN: 'WARN',
  FAILED: 'FAILED',
  PENDING_ARBITRATION: 'PENDING_ARBITRATION',
  SKIPPED: 'SKIPPED',
  CANCELLED: 'CANCELLED',
} as const

export const RunTriggerType = {
  MANUAL: 'MANUAL',
  CRON: 'CRON',
  INTERVAL: 'INTERVAL',
  WATCH: 'WATCH',
  RECOVERY: 'RECOVERY',
  LEGACY: 'LEGACY',
} as const

/** Run 是否处于活跃（排队/执行中/取消中）状态 */
export function isRunActive(status: string | null | undefined): boolean {
  return status === RunStatus.QUEUED || status === RunStatus.RUNNING || status === RunStatus.CANCELLING
}

export interface RunStatusConfig {
  /** Vuetify 颜色名 */
  color: string
  /** 十六进制色（内联样式） */
  hex: string
  /** i18n key：run.status.<STATUS> */
  labelKey: string
  icon: string
}

/** Run 状态集中配置 — 页面不得重复写颜色/标签 */
export function getRunStatusConfig(status: string | null | undefined): RunStatusConfig {
  switch (status) {
    case RunStatus.QUEUED:             return { color: 'grey',   hex: C.grey,   labelKey: 'run.status.QUEUED',              icon: 'mdi-clock-outline' }
    case RunStatus.RUNNING:            return { color: 'info',   hex: C.blue,   labelKey: 'run.status.RUNNING',             icon: 'mdi-play-circle-outline' }
    case RunStatus.CANCELLING:         return { color: 'warning',hex: C.orange, labelKey: 'run.status.CANCELLING',          icon: 'mdi-cancel' }
    case RunStatus.SUCCESS:            return { color: 'success',hex: C.green,  labelKey: 'run.status.SUCCESS',             icon: 'mdi-check-circle-outline' }
    case RunStatus.WARN:               return { color: 'warning',hex: C.orange, labelKey: 'run.status.WARN',                icon: 'mdi-alert-outline' }
    case RunStatus.FAILED:             return { color: 'error',  hex: C.red,    labelKey: 'run.status.FAILED',              icon: 'mdi-alert-circle-outline' }
    case RunStatus.PENDING_ARBITRATION:return { color: 'arbitration',hex: C.purple, labelKey: 'run.status.PENDING_ARBITRATION', icon: 'mdi-gavel' }
    case RunStatus.SKIPPED:            return { color: 'grey',   hex: C.grey,   labelKey: 'run.status.SKIPPED',             icon: 'mdi-skip-next-outline' }
    case RunStatus.CANCELLED:          return { color: 'grey',   hex: C.grey,   labelKey: 'run.status.CANCELLED',           icon: 'mdi-cancel' }
    default:                           return { color: 'grey',   hex: C.grey,   labelKey: 'run.status.UNKNOWN',             icon: 'mdi-help-circle-outline' }
  }
}

/** Run 触发类型的 i18n key：run.trigger.<TYPE> */
export function getRunTriggerLabelKey(type: string | null | undefined): string {
  switch (type) {
    case RunTriggerType.MANUAL:   return 'run.trigger.MANUAL'
    case RunTriggerType.CRON:     return 'run.trigger.CRON'
    case RunTriggerType.INTERVAL: return 'run.trigger.INTERVAL'
    case RunTriggerType.WATCH:    return 'run.trigger.WATCH'
    case RunTriggerType.RECOVERY: return 'run.trigger.RECOVERY'
    case RunTriggerType.LEGACY:   return 'run.trigger.LEGACY'
    default: return 'run.trigger.UNKNOWN'
  }
}
