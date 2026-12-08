import type {PipelineTask} from '@/api/types'

/**
 * 单文件整理进度：只把后端已写入的字段翻译成「这一本现在在做什么」。
 *
 * 事实来源（全部来自任务结果，不新增推断）：
 *  - `organizationOutcome.current`：执行器写入的阶段游标
 *    （INFORMATION → METADATA → SAVE → PUBLICATION → COMPLETE）；
 *  - `information.finishedAt`、`metadata.finishedAt`、`content`、`archiveStages[].updatedAt`
 *    ：各阶段实际完成/写入时间；
 *  - `readingProgress`：运行期 OCR 页数（仅 RUNNING 且白名单阶段写入）；
 *  - `waiting` / `resumeQueued`：是否需要用户决定、裁决后是否已排队。
 *
 * 明确不做：
 *  - 不用 `updatedAt` 反推某阶段耗时，只有同时存在该阶段的真实起止时间才算；
 *  - 不给完成百分比，除非后端给了可计算的页数进度；
 *  - 未进入的阶段不显示，不用「预计还剩」之类的推测文案。
 */

export type Translate = (key: string, params?: Record<string, unknown>) => string

/** 用户能理解的阶段顺序；SLOT 是判断「当前在哪、哪些已完成」的唯一依据。 */
const STAGE_ORDER = ['READ', 'LOOKUP', 'SAVE', 'ARCHIVE'] as const
export type StageKey = typeof STAGE_ORDER[number]

export interface StageStep {
  key: StageKey
  state: 'done' | 'active' | 'waiting' | 'todo'
  /** 后端记录的实际完成时间（该阶段自己的时间，不是任务更新时间） */
  finishedAt: string | null
  /** 仅当后端同时记录该阶段真实起止时间时才有值（秒）；否则 null。 */
  elapsedSeconds: number | null
}

export interface TaskProgress {
  /** 是否需要用户先处理；为 true 时面板首行给出去办事项 */
  needsUser: boolean
  /** 现在正在做什么（一句话）；未知阶段返回 null，由调用方只说已记录的完成情况 */
  activityKey: string | null
  /** 该状态是否「机器正在推进」（用于强调色），等待/完成/中断为 false */
  activityLive: boolean
  /** 已排队的续跑：裁定已确认，等同一运行里的在途任务结束 */
  resumeQueued: boolean
  /** 后端记录的 OCR 页数进度；没有记录就是 null，不猜。 */
  pages: {completed: number; total: number} | null
  /** 归档三段里正在做或最近失败的那一段（原始值，界面按白名单翻译） */
  archiveFocus: {key: string; status: string} | null
  steps: StageStep[]
  /** 后端是否有本次执行的分阶段记录；没有（历史任务/旧数据）时界面不摆四个空阶段。 */
  hasRecordedStages: boolean
}

function validTime(value: unknown): string | null {
  return typeof value === 'string' && Number.isFinite(Date.parse(value)) ? value : null
}

function elapsedSeconds(start: unknown, end: unknown): number | null {
  const from = validTime(start), to = validTime(end)
  if (!from || !to) return null
  const ms = Date.parse(to) - Date.parse(from)
  return Number.isFinite(ms) && ms >= 0 ? Math.round(ms / 1000) : null
}

/** 归档三段的顺序：原件传输 → 本地登记 → 作品资料写回；其余键按出现顺序排在后面。 */
const ARCHIVE_ORDER = ['originalTransfer', 'localIndex', 'workMetadata', 'oldOriginalCleanup', 'sourceCleanup']

function archiveStageList(task: Pick<PipelineTask, 'organizationOutcome'>) {
  const stages = task.organizationOutcome?.archiveStages ?? {}
  return Object.entries(stages)
    .sort(([a], [b]) => {
      const ai = ARCHIVE_ORDER.indexOf(a), bi = ARCHIVE_ORDER.indexOf(b)
      return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi)
    })
}

/**
 * 归档关注点回答「此刻正在归档/核验哪一步」：
 * 先找失败或等待中的段；否则按固定顺序找第一个尚未记录的段——
 * 后端只在某段真正结束时才写它，所以「上一段已完成、这一段还没写」就是正在做这一段。
 */
function archiveFocus(task: Pick<PipelineTask, 'organizationOutcome'>): TaskProgress['archiveFocus'] {
  const stages = task.organizationOutcome?.archiveStages ?? {}
  const stuck = Object.entries(stages).find(([, value]) => value && ['FAILED', 'PENDING'].includes(value.status))
  if (stuck) return {key: stuck[0], status: stuck[1]!.status}
  const finished = (key: string) => {
    const status = stages[key]?.status
    return status === 'COMPLETED' || status === 'KEPT_OLD' || status === 'SKIPPED'
  }
  // 三段主体：原件传输 → 本地登记 → 作品资料写回；都没有记录说明还在写文件本身。
  for (const key of ['originalTransfer', 'localIndex', 'workMetadata']) {
    if (!finished(key)) {
      // 原件传输未记录且后续段也没记录时，可能是本次不搬原件（NONE），此时不宣称正在传输。
      if (key === 'originalTransfer' && !stages.originalTransfer && !stages.localIndex && !stages.workMetadata) return null
      return {key, status: stages[key]?.status ?? 'PENDING'}
    }
  }
  return null
}

/** 当前阶段对应的文案键；只有后端确实停在那个阶段时才给。 */
function activityOf(task: PipelineTask, pages: TaskProgress['pages']): string | null {
  const outcome = task.organizationOutcome
  // 已裁决并排队的任务不再是「等你确认」：它已经确认过，只在等运行里的其他文件结束。
  if (task.resumeQueued && (task.status === 'PENDING_ARBITRATION' || task.status === 'FAILED')) return 'progress.resumeQueuedShort'
  if (task.status === 'PENDING_ARBITRATION') return 'progress.needsDecision'
  if (task.status === 'FAILED') return 'progress.stopped'
  if (task.status === 'CANCELLED') return 'progress.cancelled'
  if (task.status === 'SKIPPED') return 'progress.skipped'
  if (task.status === 'SUCCESS' || task.status === 'WARN') return 'progress.finished'
  if ((task.status === 'PENDING' || task.status === 'QUEUED') && !outcome?.startedAt) return 'progress.waitingDispatch'
  if (task.status === 'RUNNING' || task.status === 'QUEUED') {
    if (outcome?.waiting?.kind) return 'progress.needsDecision'
    const current = outcome?.current
    if (current === 'INFORMATION' || !outcome?.information) {
      // 有页数就用页数版；没有页数说明只是「正在读取」，不编造页数。
      return pages ? 'progress.scanningPages' : 'progress.reading'
    }
    if (current === 'METADATA') return outcome?.metadata ? 'progress.lookupNext' : 'progress.lookup'
    if (current === 'SAVE') return 'progress.saving'
    if (current === 'PUBLICATION' || current === 'COMPLETE') {
      const focus = archiveFocus(task)
      if (focus?.status === 'FAILED') return 'progress.archiveFailed'
      if (!focus) return 'progress.publishing'
      if (focus.key === 'originalTransfer') return 'progress.transferring'
      if (focus.key === 'localIndex') return 'progress.indexing'
      if (focus.key === 'workMetadata') return 'progress.writingBack'
      if (focus.key === 'sourceCleanup') return 'progress.cleanup'
      return 'progress.publishing'
    }
    return 'progress.running'
  }
  return null
}

export function taskProgress(task: PipelineTask): TaskProgress {
  const outcome = task.organizationOutcome
  const progressRaw = outcome?.readingProgress
  const pages = progressRaw && progressRaw.stage === 'OCR'
    && Number.isFinite(progressRaw.totalPages) && progressRaw.totalPages > 0
    && Number.isFinite(progressRaw.completedPages)
    ? {completed: Math.max(0, Math.min(progressRaw.completedPages, progressRaw.totalPages)), total: progressRaw.totalPages}
    : null

  const readDone = validTime(outcome?.information?.finishedAt)
  const lookupDone = validTime(outcome?.metadata?.finishedAt)
  // 正文保存阶段没有自己的完成时间字段；只用「是否已有正文」判断完成，不用其他时间冒充。
  const saveDone = outcome?.content ? true : false
  const archive = archiveStageList(task)
  const archiveTimes = archive.map(([, value]) => validTime(value?.updatedAt)).filter(Boolean) as string[]
  // 归档是否收尾：必须三段主体都已有结论（完成/跳过/保留旧件），
  // 「只写了原件传输」不能算归档完成。
  const archiveSettled = (key: string) => {
    const status = (outcome?.archiveStages ?? {})[key]?.status
    return status === 'COMPLETED' || status === 'SKIPPED' || status === 'KEPT_OLD'
  }
  const archiveDone = ['originalTransfer', 'localIndex', 'workMetadata'].every(archiveSettled)
    ? archiveTimes.at(-1) ?? null
    : null

  const isWaitingUser = task.status === 'PENDING_ARBITRATION' && !task.resumeQueued
  // 只有「机器确实在往前推进」的那些状态才用强调色；等待用户、已完成、中断都不算。
  const liveKeys = new Set(['progress.running', 'progress.reading', 'progress.scanningPages',
    'progress.lookup', 'progress.lookupNext', 'progress.saving', 'progress.publishing',
    'progress.transferring', 'progress.indexing', 'progress.writingBack', 'progress.cleanup',
    'progress.waitingDispatch'])
  // 当前阶段只按后端已有记录推断：正文已存在即 SAVE 完成；否则看归档是否已完成。
  // 已排进运行但还没开始的（等待派发）没有任何阶段在进行，不能把「读取」标成进行中。
  const terminal = ['SUCCESS', 'WARN', 'FAILED', 'CANCELLED', 'SKIPPED'].includes(task.status)
  const notStarted = !outcome?.startedAt && (task.status === 'PENDING' || task.status === 'QUEUED')
  const activeStage: StageKey | null = terminal || notStarted
    ? null
    : isWaitingUser ? 'LOOKUP'
    : !readDone ? 'READ'
    : !lookupDone ? 'LOOKUP'
    : !saveDone ? 'SAVE'
    : !archiveDone ? 'ARCHIVE'
    : null

  // 有页数进度就说明这一遍读取还没结束：即使旧记录里已有 information，
  // 也按「正在识别」显示，避免出现「正在识别扫描页」同时「读取已完成」的矛盾。
  const scanning = Boolean(pages) && task.status === 'RUNNING'
  const steps: StageStep[] = [
    {key: 'READ', state: scanning ? 'active' : readDone ? 'done' : activeStage === 'READ' ? 'active' : 'todo',
      finishedAt: readDone,
      elapsedSeconds: elapsedSeconds(outcome?.startedAt, outcome?.information?.finishedAt)},
    {key: 'LOOKUP', state: lookupDone ? 'done' : isWaitingUser ? 'waiting' : activeStage === 'LOOKUP' ? 'active' : 'todo',
      finishedAt: lookupDone,
      elapsedSeconds: elapsedSeconds(outcome?.information?.finishedAt, outcome?.metadata?.finishedAt)},
    {key: 'SAVE', state: saveDone ? 'done' : activeStage === 'SAVE' ? 'active' : 'todo',
      finishedAt: null,
      elapsedSeconds: null},
    {key: 'ARCHIVE', state: archiveDone ? 'done' : activeStage === 'ARCHIVE' ? 'active' : 'todo',
      finishedAt: archiveDone,
      elapsedSeconds: archiveTimes.length > 1 ? elapsedSeconds(archiveTimes[0], archiveTimes.at(-1)) : null},
  ]

  const activityKey = activityOf(task, pages)
  // 失败与仍需裁决都要用户动手；已排队的续跑不需要——系统会在本次运行结束后自动接上。
  const needsUser = isWaitingUser || (task.status === 'FAILED' && !task.resumeQueued)
  // 有「已记录」或「正在进行/等待」的阶段才摆阶段列表；
  // 完全没有任何阶段痕迹的历史任务只留一句结论，不摆四个空行。
  const hasRecordedStages = steps.some(step => step.state !== 'todo')
  return {
    needsUser,
    hasRecordedStages,
    activityKey,
    activityLive: Boolean(activityKey && liveKeys.has(activityKey)),
    resumeQueued: Boolean(task.resumeQueued),
    pages,
    archiveFocus: archiveFocus(task),
    steps,
  }
}

export const PROGRESS_STAGE_ORDER = STAGE_ORDER

/** 阶段文案的参数；页数只在有记录时给，避免出现「已识别 0 / 0 页」。 */
export function progressParams(progress: TaskProgress): Record<string, unknown> {
  return progress.pages ? {completed: progress.pages.completed, total: progress.pages.total} : {}
}

/** 阶段耗时只在后端有该阶段真实起止时间时格式化；否则返回空串。 */
export function stageElapsedText(seconds: number | null): string {
  if (seconds == null || !Number.isFinite(seconds) || seconds < 0) return ''
  if (seconds < 60) return `${seconds} 秒`
  const minutes = Math.floor(seconds / 60), rest = seconds % 60
  return rest ? `${minutes} 分 ${rest} 秒` : `${minutes} 分`
}
