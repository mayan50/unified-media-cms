import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const require = createRequire(import.meta.url)
const ts = require('typescript')
function loadTs(source) {
  const code = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText
  const module = { exports: {} }
  new Function('require', 'module', 'exports', code)((id) => require(id), module, module.exports)
  return module.exports
}

const fb = loadTs(readFileSync(new URL('../src/utils/arbitrationFeedback.ts', import.meta.url), 'utf8'))

test('B04: 读到同一条旧等待（含 decision 刚落盘）继续保持已提交反馈，防重复提交', () => {
  const conflict1 = {
    id: 't1',
    status: 'PENDING_ARBITRATION',
    currentAttemptNo: 1,
    organizationOutcome: {
      startedAt: '2026-11-29T10:00:00Z',
      waiting: { kind: 'TARGET_CONFLICT' },
      targetConflictReview: {
        storageNodeId: 'n1', plannedDestination: '/books/a.txt', canonicalDestination: '/20/111',
        fileName: 'a.txt', inputHash: 'h1', incomingSize: 2048, incomingModifiedAt: '2026-11-29T09:00:00Z',
        existingSize: 1024, existingModifiedAt: '2026-11-28T09:00:00Z', contentMatches: false, decision: 'PENDING',
      },
    },
  }
  const feedback = { taskId: 't1', mode: 'SUBMITTED', waitingSig: fb.waitingSignature(conflict1) }

  // 完全相同的旧等待快照 → 保持反馈
  assert.equal(fb.isSubmittedFeedbackActive(conflict1, feedback), true)
  // 同一等待被后端保存为 decision=OVERWRITE → 仍属于刚确认的这一次等待
  const sameDecided = {
    ...conflict1,
    organizationOutcome: {
      ...conflict1.organizationOutcome,
      targetConflictReview: { ...conflict1.organizationOutcome.targetConflictReview, decision: 'OVERWRITE' },
    },
  }
  assert.equal(fb.isSubmittedFeedbackActive(sameDecided, feedback), true)
})

test('B04: 同一任务跳过 RUNNING 直接出现新等待（类型变化或目标/依据变化）立刻失效旧反馈', () => {
  const conflict1 = {
    id: 't1',
    status: 'PENDING_ARBITRATION',
    currentAttemptNo: 1,
    organizationOutcome: {
      startedAt: '2026-11-29T10:00:00Z',
      waiting: { kind: 'TARGET_CONFLICT' },
      targetConflictReview: {
        storageNodeId: 'n1', plannedDestination: '/books/a.txt', canonicalDestination: '/20/111',
        fileName: 'a.txt', inputHash: 'h1', incomingSize: 2048, incomingModifiedAt: '2026-11-29T09:00:00Z',
        existingSize: 1024, existingModifiedAt: '2026-11-28T09:00:00Z', contentMatches: false, decision: 'PENDING',
      },
    },
  }
  const feedback = { taskId: 't1', mode: 'SUBMITTED', waitingSig: fb.waitingSignature(conflict1) }

  // 1) 同类型冲突换了目标大小
  const changedSize = {
    ...conflict1,
    organizationOutcome: {
      ...conflict1.organizationOutcome,
      targetConflictReview: { ...conflict1.organizationOutcome.targetConflictReview, existingSize: 4096 },
    },
  }
  assert.equal(fb.isSubmittedFeedbackActive(changedSize, feedback), false)

  // 2) 同类型冲突同大小同时间但远端对象定位（canonicalDestination）变化
  const changedObjectId = {
    ...conflict1,
    organizationOutcome: {
      ...conflict1.organizationOutcome,
      targetConflictReview: { ...conflict1.organizationOutcome.targetConflictReview, canonicalDestination: '/20/999' },
    },
  }
  assert.equal(fb.isSubmittedFeedbackActive(changedObjectId, feedback), false)

  // 3) 同类型冲突核对依据（contentMatches）变化
  const changedMatch = {
    ...conflict1,
    organizationOutcome: {
      ...conflict1.organizationOutcome,
      targetConflictReview: { ...conflict1.organizationOutcome.targetConflictReview, contentMatches: true },
    },
  }
  assert.equal(fb.isSubmittedFeedbackActive(changedMatch, feedback), false)

  // 4) 等待类型变化（TARGET_CONFLICT → METADATA）
  const changedKind = {
    ...conflict1,
    organizationOutcome: {
      startedAt: '2026-11-29T10:00:00Z',
      waiting: { kind: 'METADATA', fields: ['author'] },
    },
  }
  assert.equal(fb.isSubmittedFeedbackActive(changedKind, feedback), false)
})

test('A01: 保留旧件提交后读到上一次旧 FAILED 视为过期快照继续等待，新一次失败或派发失败才报错', () => {
  const prevFailed = {
    id: 'a1',
    status: 'FAILED',
    currentAttemptNo: 1,
    errorMessage: '旧原件清理失败：内容指纹不一致',
    resumeQueued: false,
    organizationOutcome: {
      startedAt: '2026-11-29T10:00:00Z',
      finishedAt: '2026-11-29T10:01:00Z',
    },
  }
  const sub = fb.createKeepOldSubmissionState(prevFailed, 'SUBMITTED')

  // 1) 第一次详情仍返回上一次 FAILED → 识别为旧快照，保持已提交不误报
  assert.equal(fb.isStalePreviousKeepOldFailure(prevFailed, sub), true)
  assert.equal(fb.isKeepOldSubmissionActive(prevFailed, sub), true)

  // 2) 派发失败（dispatchFailed=true）→ 立即视为本次失败
  const dispatchFail = {
    ...prevFailed,
    organizationOutcome: { ...prevFailed.organizationOutcome, dispatchFailed: true },
  }
  assert.equal(fb.isStalePreviousKeepOldFailure(dispatchFail, sub), false)
  assert.equal(fb.isKeepOldSubmissionActive(dispatchFail, sub), false)

  // 3) 进入新一轮 attempt 后真正失败 → 立即视为本次失败
  const newAttemptFail = {
    ...prevFailed,
    currentAttemptNo: 2,
    errorMessage: 'MOVE 源文件删除权限不足',
    organizationOutcome: { startedAt: '2026-11-29T10:02:00Z', finishedAt: '2026-11-29T10:02:05Z' },
  }
  assert.equal(fb.isStalePreviousKeepOldFailure(newAttemptFail, sub), false)
  assert.equal(fb.isKeepOldSubmissionActive(newAttemptFail, sub), false)

  // 4) 已进入新执行（seenNewAttempt=true）后的失败 → 立即视为本次失败
  const seenSub = { ...sub, seenNewAttempt: true }
  assert.equal(fb.isStalePreviousKeepOldFailure(prevFailed, seenSub), false)

  // 5) 上次派发失败（dispatchFailed=true）后点击「继续完成」得到 202 排队，详情同时带旧 dispatchFailed=true 与新 resumeQueued=true：
  //    必须以当前排队状态为准，保持已排队反馈，不得撤掉排队或退回「继续完成」
  const queuedAfterDispatchFail = {
    ...dispatchFail,
    resumeQueued: true,
  }
  const queuedSub = fb.createKeepOldSubmissionState(dispatchFail, 'QUEUED')
  assert.equal(fb.isStalePreviousKeepOldFailure(queuedAfterDispatchFail, queuedSub), true)
  assert.equal(fb.isKeepOldSubmissionActive(queuedAfterDispatchFail, queuedSub), true)

  // 6) 上次派发失败（prevDispatchFailed=true）后点击「继续完成」拿到 200 慢启动，首次详情仍返回上次旧 dispatchFailed 快照：
  //    识别为上次旧快照继续等待，不重报旧错
  const retryFromDispatchSub = fb.createKeepOldSubmissionState(dispatchFail, 'SUBMITTED')
  assert.equal(fb.isStalePreviousKeepOldFailure(dispatchFail, retryFromDispatchSub), true)
  assert.equal(fb.isKeepOldSubmissionActive(dispatchFail, retryFromDispatchSub), true)
})
