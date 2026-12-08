import type { PipelineTask } from '@/api/types'

/**
 * B04：为当前待裁决实例生成稳定指纹。
 * - 同一任务确认后若尚未切走，仍读到同一条旧等待时指纹一致 → 继续显示「已提交/已排队」，防重复提交；
 * - 同一任务跳过前端可见的 RUNNING 直接进入新等待（等待类型变化、来源变化、同名冲突目标/核对依据变化、或进入新一轮 attempt）时指纹变化 → 立刻放行新裁决面板。
 */
export function waitingSignature(task: Pick<PipelineTask, 'id' | 'status' | 'currentAttemptNo' | 'organizationOutcome'> | null | undefined): string | null {
  if (!task || task.status !== 'PENDING_ARBITRATION') return null
  const outcome = task.organizationOutcome
  const waiting = outcome?.waiting
  const kind = waiting?.kind ?? 'LEGACY'
  const base = {
    taskId: task.id,
    attemptNo: task.currentAttemptNo ?? 0,
    startedAt: outcome?.startedAt ?? null,
    kind,
  }
  if (kind === 'TARGET_CONFLICT') {
    const rev = outcome?.targetConflictReview
    // 刻意不包含 decision：同一冲突快照被保存为 OVERWRITE/SKIP 时仍属于「刚确认的那一次等待」，
    // 只有目标位置、大小、时间、内容核对结果、输入指纹或轮次变化才算新一轮冲突。
    return JSON.stringify({
      ...base,
      storageNodeId: rev?.storageNodeId ?? null,
      plannedDestination: rev?.plannedDestination ?? null,
      canonicalDestination: rev?.canonicalDestination ?? null,
      fileName: rev?.fileName ?? null,
      inputHash: rev?.inputHash ?? null,
      incomingSize: rev?.incomingSize ?? null,
      incomingModifiedAt: rev?.incomingModifiedAt ?? null,
      existingSize: rev?.existingSize ?? null,
      existingModifiedAt: rev?.existingModifiedAt ?? null,
      contentMatches: rev?.contentMatches ?? null,
    })
  }
  if (kind === 'DOCUMENT_PURPOSE') {
    const rev = outcome?.purposeReview
    return JSON.stringify({
      ...base,
      inputHash: rev?.inputHash ?? null,
      purposeKind: rev?.kind ?? null,
      reasons: rev?.reasons ?? [],
    })
  }
  if (kind === 'SOURCE') {
    return JSON.stringify({
      ...base,
      source: waiting?.source ?? null,
      candidates: waiting?.candidates ?? null,
      reason: waiting?.reason ?? null,
    })
  }
  if (kind === 'METADATA') {
    return JSON.stringify({
      ...base,
      fields: Array.isArray(waiting?.fields) ? [...waiting.fields].sort() : [],
    })
  }
  if (kind === 'COVER') {
    return JSON.stringify({
      ...base,
      available: outcome?.covers?.available ?? null,
      unreadable: outcome?.covers?.unreadable ?? null,
      rejectedQuality: outcome?.covers?.rejectedQuality ?? null,
    })
  }
  return JSON.stringify(base)
}

export interface SubmittedDecisionFeedback {
  taskId: string
  mode: 'SUBMITTED' | 'QUEUED'
  waitingSig: string | null
}

/**
 * 判断上一次提交反馈是否仍然对应当前任务正在等待的那一轮裁决：
 * - 状态为 PENDING/QUEUED（刚接受续跑尚未进入 RUNNING）→ 保持已提交/已排队反馈；
 * - 状态为 PENDING_ARBITRATION 且 waitingSignature 与提交时一致 → 仍为同一条旧等待，保持反馈防重复提交；
 * - 状态为 PENDING_ARBITRATION 但 waitingSignature 已变化 → 新一轮待裁决，立刻失效反馈以展示新面板；
 * - 状态进入 RUNNING 或任意终态 → 失效反馈。
 */
export function isSubmittedFeedbackActive(
  task: Pick<PipelineTask, 'id' | 'status' | 'currentAttemptNo' | 'organizationOutcome'> | null | undefined,
  feedback: SubmittedDecisionFeedback | null | undefined,
): boolean {
  if (!task || !feedback || feedback.taskId !== task.id) return false
  if (task.status === 'PENDING' || task.status === 'QUEUED') return true
  if (task.status !== 'PENDING_ARBITRATION') return false
  const currentSig = waitingSignature(task)
  return feedback.waitingSig !== null && currentSig === feedback.waitingSig
}

export interface KeepOldSubmissionState {
  taskId: string
  mode: 'SUBMITTED' | 'QUEUED'
  prevAttemptNo: number
  prevStartedAt: string | null
  prevFinishedAt: string | null
  prevErrorMessage: string | null
  prevDispatchFailed: boolean
  seenNewAttempt: boolean
}

export function createKeepOldSubmissionState(
  task: Pick<PipelineTask, 'id' | 'currentAttemptNo' | 'errorMessage' | 'organizationOutcome'>,
  mode: 'SUBMITTED' | 'QUEUED',
): KeepOldSubmissionState {
  return {
    taskId: task.id,
    mode,
    prevAttemptNo: task.currentAttemptNo ?? 0,
    prevStartedAt: task.organizationOutcome?.startedAt ?? null,
    prevFinishedAt: task.organizationOutcome?.finishedAt ?? null,
    prevErrorMessage: task.errorMessage ?? null,
    prevDispatchFailed: task.organizationOutcome?.dispatchFailed === true,
    seenNewAttempt: false,
  }
}

/**
 * A01：判断提交「保留旧件并完成」或「继续完成」后读到的 FAILED 是否仍属于上一次旧失败快照或当前已排队。
 * - 若服务端已标记 resumeQueued=true，即使详情仍保留上次的 dispatchFailed=true，也以当前排队状态为准；
 * - 仅当出现新的 dispatchFailed（此前未失败）、或轮次/起止时间/错误信息已进入新一次执行时，才判定为本次新失败。
 */
export function isStalePreviousKeepOldFailure(
  task: Pick<PipelineTask, 'id' | 'status' | 'currentAttemptNo' | 'errorMessage' | 'resumeQueued' | 'organizationOutcome'> | null | undefined,
  submission: KeepOldSubmissionState | null | undefined,
): boolean {
  if (!task || !submission || submission.taskId !== task.id) return false
  if (task.status !== 'FAILED') return false
  if (task.resumeQueued === true) return true
  if (task.organizationOutcome?.dispatchFailed === true && !submission.prevDispatchFailed) return false
  if (submission.seenNewAttempt) return false
  if ((task.currentAttemptNo ?? 0) > submission.prevAttemptNo) return false
  const nextStartedAt = task.organizationOutcome?.startedAt ?? null
  if (nextStartedAt !== null && nextStartedAt !== submission.prevStartedAt) return false
  const nextFinishedAt = task.organizationOutcome?.finishedAt ?? null
  if (nextFinishedAt !== null && nextFinishedAt !== submission.prevFinishedAt) return false
  if (task.errorMessage && submission.prevErrorMessage && task.errorMessage !== submission.prevErrorMessage) {
    return false
  }
  return true
}

export function isKeepOldSubmissionActive(
  task: Pick<PipelineTask, 'id' | 'status' | 'currentAttemptNo' | 'errorMessage' | 'resumeQueued' | 'organizationOutcome'> | null | undefined,
  submission: KeepOldSubmissionState | null | undefined,
): boolean {
  if (!task || !submission || submission.taskId !== task.id) return false
  if (task.resumeQueued === true && (task.status === 'FAILED' || task.status === 'PENDING_ARBITRATION')) return true
  if (task.status === 'PENDING' || task.status === 'QUEUED') return true
  if (task.status === 'FAILED') return isStalePreviousKeepOldFailure(task, submission)
  return false
}
