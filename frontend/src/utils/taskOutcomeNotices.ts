import type {PipelineTask} from '@/api/types'

/**
 * 任务结果的展示口径：只读取后端已记录的事实，不根据缺失字段推断原因。
 * 列表要简短原因，详情要具体依据（页码、已保存成果、失败环节）。
 */
export type Translate = (key: string, params?: Record<string, unknown>) => string
export type TaskOutcome = PipelineTask['organizationOutcome']

export function isReadingNote(text: string): boolean {
  return text.startsWith('OCR文字已归一化：') || text.startsWith('OCR空白页：')
}

export interface PendingDecision {
  kind: string
  /** 后端已判定的原因码；没有时保持 null，界面不得猜成作者或书名。 */
  reason: string | null
  candidates: number | null
  fields: number | null
}

const REASON_KEYS: Record<string, string> = {
  AUTHOR_CONFLICT: 'taskNotices.reasonAuthor',
  AUTHOR_UNVERIFIED: 'taskNotices.reasonAuthor',
  NO_TITLE_MATCH: 'taskNotices.reasonTitle',
}

export function pendingDecision(task: Pick<PipelineTask, 'status' | 'organizationOutcome' | 'resumeQueued'>): PendingDecision | null {
  if (task.status !== 'PENDING_ARBITRATION' || task.resumeQueued) return null
  const waiting = task.organizationOutcome?.waiting
  if (!waiting || !waiting.kind) return null
  if (waiting.kind === 'DOCUMENT_PURPOSE') return null
  const candidates = typeof waiting.candidates === 'number' && Number.isFinite(waiting.candidates)
    ? waiting.candidates
    : waiting.kind === 'SOURCE' ? 1 : null
  return {
    kind: waiting.kind,
    reason: typeof waiting.reason === 'string' && waiting.reason ? waiting.reason : null,
    candidates,
    fields: Array.isArray(waiting.fields) ? waiting.fields.length : null,
  }
}

/** 「作者待确认 · 1 条候选」；多个可信候选时才用「多个候选」，未知原因不做替换。 */
export function pendingDecisionText(task: Pick<PipelineTask, 'status' | 'organizationOutcome' | 'resumeQueued'>, t: Translate): string | null {
  const decision = pendingDecision(task)
  if (!decision) return null
  const count = decision.candidates
  if (count != null && count > 1) return t('taskNotices.reasonMultiple', { count })
  if (decision.kind === 'METADATA') {
    return decision.fields == null ? t('taskNotices.reasonMetadata') : t('taskNotices.reasonMetadataCount', { count: decision.fields })
  }
  if (decision.kind === 'COVER') return t('taskNotices.reasonCover')
  if (decision.kind === 'TARGET_CONFLICT') return t('taskNotices.reasonTargetConflict')
  const reasonKey = decision.reason ? REASON_KEYS[decision.reason] : null
  const reason = reasonKey ? t(reasonKey) : t('taskNotices.reasonSource')
  return count === 1 ? t('taskNotices.reasonWithOneCandidate', { reason }) : reason
}

export interface FailureStage {
  stage: 'oldOriginalCleanup' | 'sourceCleanup' | 'workMetadata' | 'localIndex' | 'originalTransfer' | 'coverPublish' | 'publication'
  labelKey: string
  /** 后端记录的具体原因；只展示不改写，避免把封面失败说成原件传输失败。 */
  detail: string | null
  completedKeys: string[]
}

function completedSteps(outcome: TaskOutcome): string[] {
  const steps: string[] = []
  if (outcome?.information) steps.push('taskNotices.stepRead')
  if (outcome?.metadata?.finishedAt) steps.push('taskNotices.stepMetadata')
  const comparison = outcome?.textAnalysis?.comparison
  if (comparison === 'COMPLETE' || comparison === 'REVIEW_REQUIRED') steps.push('taskNotices.stepCompare')
  if (outcome?.content) steps.push('taskNotices.stepBody')
  if (Object.values(outcome?.images ?? {}).some(status => status === 'GENERATED' || status === 'KEPT_EXISTING')) {
    steps.push('taskNotices.stepCover')
  }
  const stages = outcome?.archiveStages ?? {}
  if (stages.originalTransfer?.status === 'COMPLETED') steps.push('taskNotices.stepCopy')
  if (stages.localIndex?.status === 'COMPLETED') steps.push('taskNotices.stepIndex')
  if (stages.workMetadata?.status === 'COMPLETED') steps.push('taskNotices.stepWrite')
  return [...new Set(steps)]
}

/** 失败任务的实际环节：摘要来自 archiveStages，角色来自 publication.failures。 */
export function failureStage(task: Pick<PipelineTask, 'status' | 'organizationOutcome'>): FailureStage | null {
  if (task.status !== 'FAILED') return null
  const outcome = task.organizationOutcome
  if (!outcome) return null
  const stages = outcome.archiveStages ?? {}
  const failures = outcome.publication?.failures ?? []
  const coverFailure = failures.find(item => item.role === 'COVER')
  const originalFailure = failures.find(item => item.role === 'ORIGINAL_SOURCE')
  const completedKeys = completedSteps(outcome)
  const firstReason = failures.find(item => item.reason)?.reason ?? null

  if (stages.oldOriginalCleanup?.status === 'FAILED') {
    return { stage: 'oldOriginalCleanup', labelKey: 'taskNotices.stageOldOriginalCleanup', detail: stages.oldOriginalCleanup.error ?? firstReason, completedKeys }
  }
  if (stages.sourceCleanup?.status === 'FAILED' || stages.sourceCleanup?.status === 'PENDING') {
    return { stage: 'sourceCleanup', labelKey: 'taskNotices.stageSourceCleanup', detail: stages.sourceCleanup.error ?? firstReason, completedKeys }
  }
  if (stages.workMetadata?.status === 'FAILED') {
    return { stage: 'workMetadata', labelKey: 'taskNotices.stageWrite', detail: stages.workMetadata.error ?? firstReason, completedKeys }
  }
  if (stages.localIndex?.status === 'FAILED') {
    return { stage: 'localIndex', labelKey: 'taskNotices.stageIndex', detail: stages.localIndex.error ?? firstReason, completedKeys }
  }
  if (stages.originalTransfer?.status === 'FAILED') {
    if (coverFailure && !originalFailure) {
      return { stage: 'coverPublish', labelKey: 'taskNotices.stageCover', detail: coverFailure.reason ?? stages.originalTransfer.error ?? null, completedKeys }
    }
    return { stage: 'originalTransfer', labelKey: 'taskNotices.stageCopy', detail: stages.originalTransfer.error ?? originalFailure?.reason ?? null, completedKeys }
  }
  if (coverFailure) {
    return { stage: 'coverPublish', labelKey: 'taskNotices.stageCover', detail: coverFailure.reason ?? null, completedKeys }
  }
  if (failures.length) {
    return { stage: 'publication', labelKey: 'taskNotices.stagePublish', detail: firstReason, completedKeys }
  }
  if (outcome.current === 'PUBLICATION') {
    return { stage: 'publication', labelKey: 'taskNotices.stagePublish', detail: null, completedKeys }
  }
  return null
}

const SOURCE_NAMES: Record<string, string> = {
  douban: '豆瓣图书', fanqie: '番茄小说', jjwxc: '晋江文学城', qidian: '起点中文网',
  changpei: '长佩文学', weread: '微信读书', qqreading: 'QQ阅读', qimao: '七猫小说',
  zongheng: '纵横中文网', seventeenk: '17K小说网', bookwalker: 'BOOK☆WALKER',
  openlibrary: 'Open Library', googlebooks: 'Google Books', nlc: '国家图书馆', commercialpress: '商务印书馆',
}

export function sourceDisplayName(source: { source?: string; name?: string } | null | undefined): string {
  if (!source) return ''
  if (source.name) return source.name
  return SOURCE_NAMES[source.source ?? ''] ?? source.source ?? ''
}

export interface OutcomeNotice {
  code: string
  severity: 'warning' | 'info'
  text: string
  stage?: string
  category?: string
}

/** 判断历史任务（尚未写入 findings）是否属于「执行了外部书源查询但未命中任何来源」。 */
export function hasLegacyNoMetadataMatch(outcome: TaskOutcome): boolean {
  const metadata = outcome?.metadata
  if (!metadata || metadata.selected) return false
  const sources = metadata.sources ?? []
  if (!sources.length) return false
  if (sources.some(source => source.status === 'FOUND')) return false
  if (metadata.internetFields?.length) return false
  return true
}

/**
 * 一条任务的全部可展示提醒：
 * 1) 优先读取后端通用契约 organizationOutcome.findings（适用于图书、有声书及后续所有媒体类型）；
 * 2) 无 findings 的历史任务按旧字段回退，不凭空编造原因。
 */
export function outcomeNotices(task: Pick<PipelineTask, 'status' | 'organizationOutcome' | 'resumeQueued'>, t: Translate): OutcomeNotice[] {
  const notices: OutcomeNotice[] = []
  const pending = pendingDecisionText(task, t)
  if (pending) notices.push({ code: 'pending', severity: 'warning', text: pending, stage: 'LOOKUP' })
  const outcome = task.organizationOutcome
  if (!outcome) return notices

  if (Array.isArray(outcome.findings) && outcome.findings.length > 0) {
    for (const finding of outcome.findings) {
      if (!finding?.summary) continue
      notices.push({
        code: finding.code || 'finding',
        severity: finding.level === 'WARN' ? 'warning' : 'info',
        text: finding.summary,
        stage: finding.stage,
        category: finding.category,
      })
    }
    return notices.sort((left, right) => Number(right.severity === 'warning') - Number(left.severity === 'warning'))
  }

  const unreadable = outcome.covers?.unreadable ?? 0
  const textCover = outcome.images?.['text-cover']
  if (unreadable > 0) {
    const keptExisting = hasCoverFallback(outcome)
    const code = keptExisting && task.status === 'WARN' ? 'coverFallback' : 'coverUnreadable'
    const message = textCover === 'GENERATED' ? 'coverGenerated' : keptExisting ? 'coverFallback' : 'coverUnreadable'
    notices.push({ code, severity: 'info', text: t('taskNotices.' + message, { count: unreadable }), stage: 'LOOKUP', category: 'COVER' })
    if (outcome.covers?.failures?.FORBIDDEN_TARGET) {
      notices.push({ code: 'coverDestinationBlocked', severity: 'info', text: t('taskNotices.coverDestinationBlocked'), stage: 'LOOKUP', category: 'COVER' })
    }
    if (outcome.covers?.failures?.TIMEOUT) {
      notices.push({ code: 'coverTimeout', severity: 'info', text: t('taskNotices.coverTimeout'), stage: 'LOOKUP', category: 'COVER' })
    }
  }
  const metadata = outcome.metadata
  const sources = metadata?.sources ?? []
  for (const source of sources) {
    if (source.status !== 'ERROR') continue
    const name = sourceDisplayName(source)
    const text = source.summary ? `${name} · ${source.summary}` : t('taskNotices.sourceError', { source: name })
    notices.push({ code: `sourceError:${source.source}`, severity: 'info', text, stage: 'LOOKUP', category: 'SOURCE' })
  }
  if (metadata?.partialSearchFailure || metadata?.details?.failed || metadata?.details?.unavailable
    || ['ERROR', 'NOT_FOUND', 'MISSING_TITLE'].includes(metadata?.internet ?? '')) {
    notices.push({ code: 'internetSupplement', severity: 'info', text: t('recordExperience.internetReminder'), stage: 'LOOKUP', category: 'SOURCE' })
  }
  // 正文比较只在后端已判 REVIEW_REQUIRED 时提示；NO_COMPARABLE 属作品组结果，留给详情说明。
  if (outcome.textAnalysis?.comparison === 'REVIEW_REQUIRED') {
    notices.push({ code: 'textComparison', severity: 'warning', text: t('taskNotices.textComparisonReview'), stage: 'ARCHIVE', category: 'ARCHIVE' })
  }
  if (outcome.archiveStages?.originalTransfer?.status === 'SKIPPED') {
    notices.push({ code: 'originalSkipped', severity: 'info', text: t('taskNotices.originalSkipped'), stage: 'ARCHIVE', category: 'ARCHIVE' })
  }
  if (outcome.archiveStages?.oldOriginalCleanup?.status === 'KEPT_OLD') {
    notices.push({ code: 'oldOriginalKept', severity: 'warning', text: t('taskNotices.oldOriginalKept'), stage: 'ARCHIVE', category: 'ARCHIVE' })
  }
  const warnings = outcome.information?.readWarnings?.filter(text => !isReadingNote(text)) ?? []
  if (warnings.length) {
    notices.push({ code: 'ocr', severity: 'warning', text: t('taskNotices.ocrWarnings', { count: warnings.length }), stage: 'READ', category: 'CONTENT' })
  }
  return notices.sort((left, right) => Number(right.severity === 'warning') - Number(left.severity === 'warning'))
}

/** OCR 提醒的页码依据：后端文案里已带页码，这里只提取数字用于详情摘要，不补造页码。 */
export function readWarningPages(warnings: string[]): number[] {
  const pages = new Set<number>()
  for (const warning of warnings) {
    const matched = warning.match(/第\s*([0-9]+(?:\s*[、,，]\s*[0-9]+)*)\s*页/g)
    if (!matched) continue
    for (const group of matched) {
      for (const value of group.match(/[0-9]+/g) ?? []) pages.add(Number(value))
    }
  }
  return [...pages].sort((a, b) => a - b)
}

export function hasCoverFallback(outcome: TaskOutcome): boolean {
  return outcome?.images?.['text-cover'] === 'KEPT_EXISTING' && outcome.covers?.available === 0
}
