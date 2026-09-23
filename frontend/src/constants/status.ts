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

// ─── 通用状态颜色 ───
const C = {
  grey: '#8e92a8',
  blue: '#5b8def',
  green: '#3dd68c',
  red: '#f06580',
  orange: '#f0a840',
} as const

const BG = {
  grey: 'rgba(142,146,168,0.12)',
  blue: 'rgba(91,141,239,0.12)',
  green: 'rgba(61,214,140,0.12)',
  red: 'rgba(240,101,128,0.12)',
  orange: 'rgba(240,168,64,0.12)',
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
  FAILED: 'FAILED',
  SKIPPED: 'SKIPPED',
  PENDING_ARBITRATION: 'PENDING_ARBITRATION',
} as const

// ─── Pipeline Task 状态颜色映射（label 从 DictStore 获取）───
const taskStatusColors: Record<string, string> = {
  [TaskStatus.PENDING]:             C.grey,
  [TaskStatus.QUEUED]:              C.grey,
  [TaskStatus.RUNNING]:             C.blue,
  [TaskStatus.SUCCESS]:             C.green,
  [TaskStatus.FAILED]:              C.red,
  [TaskStatus.SKIPPED]:             C.grey,
  [TaskStatus.PENDING_ARBITRATION]: C.orange,
  [JobStatus.COMPLETED]:            C.green,
}

const nodeLogStatusColors: Record<string, string> = {
  [TaskStatus.PENDING]:             C.grey,
  [TaskStatus.QUEUED]:              C.grey,
  [TaskStatus.RUNNING]:             C.blue,
  [TaskStatus.SUCCESS]:             C.green,
  [TaskStatus.FAILED]:              C.red,
  [TaskStatus.SKIPPED]:             C.grey,
  [TaskStatus.PENDING_ARBITRATION]: C.orange,
}

/** 任务状态配置：label 从 DictStore 动态获取，color 保留本地 */
export function getTaskStatusConfig(status: string) {
  const label = useDictStore().getLabel('PipelineTaskStatus', status)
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
  const label = useDictStore().getLabel('ScrapeStatus', status)
  const color = scrapeStatusColors[status] || C.grey
  return { label, color }
}

// ─── Pipeline Job 状态颜色映射（label 从 DictStore 获取）───
const jobStatusColors: Record<string, string> = {
  [JobStatus.PENDING]:   C.grey,
  [JobStatus.QUEUED]:    C.grey,
  [JobStatus.RUNNING]:   C.blue,
  [JobStatus.COMPLETED]: C.green,
  [JobStatus.FAILED]:    C.red,
}

const jobStatusBgs: Record<string, string> = {
  [JobStatus.PENDING]:   BG.grey,
  [JobStatus.QUEUED]:    BG.grey,
  [JobStatus.RUNNING]:   BG.blue,
  [JobStatus.COMPLETED]: BG.green,
  [JobStatus.FAILED]:    BG.red,
}

/** Job 状态配置：label 从 DictStore 动态获取，color/bg 保留本地 */
export function getJobStatusConfig(status: string) {
  // COMPLETED 是 Job 独有状态（PipelineTaskStatus 枚举无此值），需本地 fallback
  const jobFallbackLabels: Record<string, string> = { COMPLETED: 'Completed' }
  const label = jobFallbackLabels[status] || useDictStore().getLabel('PipelineTaskStatus', status)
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
  ongoing: 'ongoing',
  completed: 'completed',
}
