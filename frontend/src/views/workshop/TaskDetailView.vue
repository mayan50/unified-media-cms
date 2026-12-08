<script setup lang="ts">
import { ref, computed, onMounted, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getTaskDetail, getJob, getTaskNeighbors, retryTask, keepOldOriginalAndFinish, deleteTask, getNodeAttempts, scrapeResume, type TaskNeighborsResponse } from '../../api/endpoints'
import { formatDate as formatDateUtil, formatNumber as formatNumberUtil, formatFileSize } from '../../utils/format'
import BookCoverArt from '@/components/library/BookCoverArt.vue'
import StatusIcon, { type StatusIconState } from '@/components/ui/StatusIcon.vue'
import PathText from '@/components/ui/PathText.vue'
import TaskStudioFlow from '../../components/pipeline/TaskStudioFlow.vue'
import TaskWarningAction from '../../components/pipeline/TaskWarningAction.vue'
import { taskProgress, progressParams } from '@/utils/taskProgress'
import {taskPresentationStatus} from '@/utils/taskReminders'
import {outcomeNotices,failureStage,isReadingNote,readWarningPages,hasCoverFallback,pendingDecisionText,sourceDisplayName} from '@/utils/taskOutcomeNotices'
import {
  waitingSignature,
  isSubmittedFeedbackActive,
  createKeepOldSubmissionState,
  isStalePreviousKeepOldFailure,
  isKeepOldSubmissionActive,
  type SubmittedDecisionFeedback,
  type KeepOldSubmissionState,
} from '@/utils/arbitrationFeedback'
import {listGroupsByAsset,type GroupSummary} from '@/api/resourceLibraries'
import type { NodeAttempt } from '../../api/types'
import RecordDeletionDialog from '../../components/RecordDeletionDialog.vue'
import ReprocessDialog from '../../components/workshop/ReprocessDialog.vue'
import ScrapeSearchPanel from '../../components/ScrapeSearchPanel.vue'
import AssetDecisionPanel from '../../components/workshop/AssetDecisionPanel.vue'
import MetadataArbitrationPanel from '../../components/workshop/MetadataArbitrationPanel.vue'
import DocumentPurposePanel from '../../components/workshop/DocumentPurposePanel.vue'
import TargetConflictPanel from '../../components/workshop/TargetConflictPanel.vue'
import AssetEditDialog from '../../components/AssetEditDialog.vue'
import { usePipelineWs, type WsEvent } from '@/composables/usePipelineWs'
import { onConnectionChange } from '@/composables/useStompClient'
import { useAssetEdit } from '@/composables/useAssetEdit'
import { useToast } from '@/composables/useToast'
import { classifyReadFailure, extractApiError } from '@/utils/apiError'
import { CreatorRole } from '@/constants/creator-role'
import { navigatePageReturn, validReturnPath, processingReturnPath } from '@/composables/usePageReturn'
import { getTaskStatusConfig, getScrapeStatusConfig } from '@/constants/status'
import { completionStatusLabel } from '@/utils/completionStatus'
import { processingRecordTitle } from '@/utils/processingRecordTitle'
import { plainTextParagraphs } from '@/utils/textDisplay'
import { preferredReadingFile } from '@/reader/model/readingFiles'
import type { TaskDetailResponse, PipelineJob, PipelineTask, PipelineTaskListItem, Asset, FileDetailDTO } from '../../api/types'

const { t, locale } = useI18n()
function languageName(value: string | null | undefined) {
  if (!value) return ''
  try { return new Intl.DisplayNames([locale.value], { type: 'language' }).of(value) || value }
  catch { return value }
}

const route = useRoute()
const router = useRouter()
/** 来源 Job 详情页携带的 jobId/runId（返回时恢复选中的 Run） */
const fromJobId = route.query.jobId as string | undefined
const fromRunId = route.query.runId as string | undefined
const returnTo = route.query.returnTo as string | undefined
const taskListReturnTo = computed(() => {
  if (returnTo && validReturnPath(router, returnTo)) {
    const base = returnTo.split('?')[0] ?? ''
    if (base === '/workshop/pipeline/jobs' || base === '/workshop/pipeline/tasks') return returnTo
  }
  return '/workshop/pipeline/jobs'
})
function backToJobRun() {
  if (fromJobId && !runOrJobGone.value) {
    const query: Record<string, string> = {}
    const targetRunId = task.value?.runId || fromRunId
    if (targetRunId) query.runId = targetRunId
    const source=processingReturnPath(router,returnTo)
    if (source) query.returnTo = source
    navigatePageReturn(router, router.resolve({ path: `/workshop/pipeline/jobs/${task.value?.jobId || fromJobId}`, query }).fullPath)
    return
  }
  // 原批次已确认不存在时，不把人送回一个已失效的运行页。
  if (jobMissing.value) toast.warning(t('taskDetail.jobGoneHint'))
  navigatePageReturn(router, taskListReturnTo.value)
}
/** 所属批次或本次运行已确认不存在时，返回入口改为回整理记录，不再跳回失效运行。 */
const jobMissing = ref(false)
const runOrJobGone = computed(() => taskNotFound.value || jobMissing.value)
/**
 * 返回入口只保留一个：从某次运行进来回原运行（保留筛选、页码与位置），
 * 否则回整理记录。按钮旁直接写出去向的具体批次，不再用只写「返回」的箭头重复同一动作。
 */
const backLabel = computed(() => fromJobId && !runOrJobGone.value ? t('run.backToRun') : t('taskDetail.backToRecords'))
/** 去向说明：有效任务写明所回批次，让去向可核对而不是只凭按钮文字。 */
const backDestinationHint = computed(() => fromJobId && job.value?.name
  ? processingRecordTitle(job.value.name)
  : t('processing.title'))
/** 记录确实不存在时，原运行可能也已失效：主出口固定回整理记录列表。 */
function backToRecords() {
  navigatePageReturn(router, taskListReturnTo.value)
}
/** 唯一的返回入口按实际状态选去向：记录或运行不存在时不再跳回失效页面。 */
function goBack() {
  if (runOrJobGone.value) backToRecords()
  else backToJobRun()
}
const effectiveBackLabel = computed(() => runOrJobGone.value ? t('taskDetail.backToRecords') : backLabel.value)
/** 悬停说明补全去向：运行页带批次名，记录页说明列表，避免只凭箭头猜。 */
const backTitle = computed(() => runOrJobGone.value
  ? t('taskDetail.backToRecords')
  : fromJobId ? t('taskDetail.backToRunNamed', { name: backDestinationHint.value }) : t('taskDetail.backToRecords'))
/** 上一项/下一项导航继续携带 jobId/runId，保持在同一 Run 边界内 */
const navQuery = computed(() => {
  const q: Record<string, string> = {}
  if (fromJobId) q.jobId = fromJobId
  if (fromRunId) q.runId = fromRunId
  if (returnTo) q.returnTo = returnTo
  return q
})
const { connect: wsConnect, disconnect: wsDisconnect } = usePipelineWs()
const { toast } = useToast()

// === Asset edit composable (shared with AssetDetailView) ===
const {
  editDialog, editSaving, editForm,
  editError, editSession,
  editTags, editCategories, editAuthors, editTranslators, editExternalIds,
  authorSearch, translatorSearch, editLocked, externalIdSources,
  allLanguages, allCreators, allTags, allCategories, creatorNameItems,
  loadRefData, openEditDialog, saveEdit,
  addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
} = useAssetEdit()

// === Task data ===
const task = ref<PipelineTask | null>(null)
const asset = ref<Asset | null>(null)
const historicalSummary=ref<TaskDetailResponse['historicalSummary']>()
const contentVersionId = ref<string | null>(null), contentVersionRevision = ref<number | null>(null)
const contentVersionUnavailable = ref(false)
const versionFiles = ref<FileDetailDTO[]>([])
const savedReaderTarget = computed(() => {
  const saved = task.value
  const versionId = contentVersionId.value
  if (!saved?.assetId || !versionId || saved.contentVersionId !== versionId || contentVersionUnavailable.value
      || !['SUCCESS', 'WARN'].includes(saved.status)) return undefined
  const file = preferredReadingFile(versionFiles.value.filter(file =>
    file.contentVersionId === versionId && file.storageNode && file.remotePath))
  if (!file) return undefined
  return { name: 'AssetReader', params: { id: saved.assetId },
    query: { versionId, fileId: file.id, returnTo: route.fullPath } }
})
const bookDetail = ref<TaskDetailResponse['bookDetail']>(null)
const creators = ref<NonNullable<TaskDetailResponse['creators']>>([])
const externalIds = ref<NonNullable<TaskDetailResponse['externalIds']>>([])
const currentTags = ref<string[]>([])
const currentCategories = ref<string[]>([])
// === NodeAttempt 历史（DEV-05） ===
const nodeAttempts = ref<NodeAttempt[]>([])
const nodeAttemptsLoading = ref(false)
const nodeAttemptsError = ref('')
const taskNotFound = ref(false)
let progressTimer: ReturnType<typeof setTimeout> | undefined
let progressRevision = 0

function refreshProgress(taskId: string, generation: number) {
  if (progressTimer || retrying.value) return
  progressTimer = setTimeout(async () => {
    progressTimer = undefined
    const revision = ++progressRevision
    try {
      const { data } = await getTaskDetail(taskId)
      if (currentTask(taskId, generation) && !retrying.value && revision === progressRevision) applyTaskData(data)
    } catch { /* Existing progress is retained; terminal detail refresh also refreshes progress. */ }
  }, 400)
}
const job = ref<PipelineJob | null>(null)
const neighbors=ref<TaskNeighborsResponse>({previous:null,next:null,previousPending:null,nextPending:null,remainingPendingCount:0})
const loading = ref(true)
const retrying = ref(false)
const reprocessDialog = ref(false)
let taskGeneration=0,alive=true
function currentTask(id:string,generation:number){return alive&&generation===taskGeneration&&id===route.params.id}
const deleting = ref(false)
const err = ref('')
const summaryExpanded = ref(false)

/** B04：单条裁决提交被接受后立即反馈「已提交/已排队」，仅对应刚确认的那一次等待；读到新等待时自动放行。 */
const submittedFeedback = ref<SubmittedDecisionFeedback | null>(null)
const submittedTaskId = ref<string | null>(null)

/** A01：「保留旧件并完成」提交后的续跑反馈：识别并忽略上一次旧 FAILED 快照，仅在本次真正失败或派发失败时报错。 */
const keepOldFeedback = ref<KeepOldSubmissionState | null>(null)
const keepOldError = ref('')

// === Delete dialog ===
const deleteDialog = ref(false)

// === Search & Arbitration panels ===
const showSearchPanel = ref(false)
const showArbitrationPanel = ref(false)

// === Status configs (from constants/status) ===
function ts(s: string) { return getTaskStatusConfig(s) }
function ss(s: string) { return getScrapeStatusConfig(s) }
const extSourceLabels: Record<string, string> = {
  douban: t('taskDetail.doubanId'), isbn10: 'ISBN-10', isbn13: 'ISBN-13', asin: 'ASIN',
}

// === Navigation: prev/next task in same job ===
const prevTask = computed(() => neighbors.value.previous)
const nextTask = computed(() => neighbors.value.next)
const nextPendingTask = computed(() => neighbors.value.nextPending ?? null)
const remainingPendingCount = computed(() => {
  const count = neighbors.value.remainingPendingCount ?? 0
  if (count > 0) return count
  return nextPendingTask.value ? 1 : 0
})

// === 待裁决：按真实等待类型装配对应面板，避免误请求别的裁决接口 ===
const waitingKind = computed(() => task.value?.organizationOutcome?.waiting?.kind ?? null)
const currentWaitingSig = computed(() => waitingSignature(task.value))
/** 历史数据可能缺 kind；缺省时沿用旧行为，已知类型严格分流。 */
const kindIs = (...kinds: string[]) => !waitingKind.value || kinds.includes(waitingKind.value)
const activeSubmittedFeedback = computed(() =>
  isSubmittedFeedbackActive(task.value, submittedFeedback.value) ? submittedFeedback.value : null
)
const activeKeepOldFeedback = computed(() =>
  isKeepOldSubmissionActive(task.value, keepOldFeedback.value) ? keepOldFeedback.value : null
)
const keepOldQueued = computed(() =>
  task.value?.status === 'FAILED'
  && task.value?.resumeQueued === true
  && failedStage.value?.stage === 'oldOriginalCleanup'
)
const keepOldPendingDisplay = computed<'SUBMITTED' | 'QUEUED' | null>(() => {
  if (keepOldQueued.value) return 'QUEUED'
  return activeKeepOldFeedback.value?.mode ?? null
})
const displayTaskStatus = computed(() => {
  if (!task.value) return 'PENDING'
  // 重试已受理、本次尝试尚未出现在数据里：状态显示「已提交」，不用旧的 FAILED。
  if (retryAwaitingStart.value) return 'SUBMITTED'
  if (task.value.status === 'RUNNING') return 'RUNNING'
  if (keepOldPendingDisplay.value) {
    return keepOldPendingDisplay.value === 'QUEUED' ? 'QUEUED_RESUME' : 'SUBMITTED'
  }
  if (activeSubmittedFeedback.value) {
    return activeSubmittedFeedback.value.mode === 'QUEUED' ? 'QUEUED_RESUME' : 'SUBMITTED'
  }
  return taskPresentationStatus(task.value)
})
const pendingActive = computed(() =>
  task.value?.status === 'PENDING_ARBITRATION'
  && !task.value?.resumeQueued
  && !activeSubmittedFeedback.value
)
const showDecisionFlowBanner = computed(() => {
  if (!task.value) return false
  if (activeSubmittedFeedback.value) return true
  if (task.value.status === 'RUNNING' && submittedTaskId.value === task.value.id) return true
  return false
})
const decisionFlowMessage = computed(() => {
  if (!task.value) return ''
  if (task.value.status === 'RUNNING') return t('run.arbitrationFlow.runningBanner')
  if (activeSubmittedFeedback.value?.mode === 'QUEUED') return t('run.arbitrationFlow.queuedBanner')
  return t('run.arbitrationFlow.submittedBanner')
})
function goToNextPending() {
  if (!nextPendingTask.value) return
  void router.push({ path: `/workshop/pipeline/tasks/${nextPendingTask.value.id}`, query: navQuery.value })
}
/**
 * 来源等待走搜索/裁决弹窗；资料完整性、封面、用途、目标冲突各有自己的面板或选择入口。
 * 封面等待虽然也带 MULTI_RESULT，但它的入口是资产裁决，不是来源裁决。
 */
const sourceWaiting = computed(() => pendingActive.value && kindIs('SOURCE'))
/** 封面等待的入口是资产裁决面板；资料等待的入口是资料完整性面板。 */
const coverWaiting = computed(() => pendingActive.value && waitingKind.value === 'COVER')
const metadataWaiting = computed(() => pendingActive.value && waitingKind.value === 'METADATA')

// === 处理提示：待确认、封面回退、来源异常、OCR 页级提醒分别展示 ===
const notices = computed(() => task.value ? outcomeNotices(task.value, t) : [])
const failedStage = computed(() => task.value ? failureStage(task.value) : null)
const oldOriginalReview = computed(() => task.value?.organizationOutcome?.oldOriginalCleanupReview ?? null)
const oldOriginalKept = computed(() => task.value?.organizationOutcome?.archiveStages?.oldOriginalCleanup?.status === 'KEPT_OLD')
const canKeepOldAndFinish = computed(() =>
  task.value?.status === 'FAILED'
  && !task.value?.resumeQueued
  && failedStage.value?.stage === 'oldOriginalCleanup'
  && oldOriginalReview.value?.keepOldAvailable === true
  && oldOriginalReview.value?.decision !== 'KEEP_OLD'
  && !keepOldPendingDisplay.value
)
const canContinueSavedKeepOld = computed(() =>
  task.value?.status === 'FAILED'
  && !task.value?.resumeQueued
  && failedStage.value?.stage === 'oldOriginalCleanup'
  && oldOriginalReview.value?.keepOldAvailable === true
  && oldOriginalReview.value?.decision === 'KEEP_OLD'
  && !keepOldPendingDisplay.value
)
const canRetryOldCleanup = computed(() =>
  task.value?.status === 'FAILED'
  && !task.value?.resumeQueued
  && failedStage.value?.stage === 'oldOriginalCleanup'
  && !canKeepOldAndFinish.value
  && !canContinueSavedKeepOld.value
  && !keepOldPendingDisplay.value
)
const keepingOldOriginal = ref(false)
const readWarnings = computed(() => task.value?.organizationOutcome?.information?.readWarnings ?? [])
const readingInfo = computed(() => readWarnings.value.filter(isReadingNote))
const readingIssues = computed(() => readWarnings.value.filter(warning => !readingInfo.value.includes(warning)))
const warningPages = computed(() => readWarningPages(readingIssues.value))
const coverFallbackDone = computed(() => !!task.value && task.value.status === 'WARN'
  && hasCoverFallback(task.value.organizationOutcome)
  && (task.value.organizationOutcome?.covers?.unreadable ?? 0) > 0)
const pendingText = computed(() => task.value ? pendingDecisionText(task.value, t) : null)
const savedBodyChapters = computed(() => task.value?.organizationOutcome?.content?.chapters ?? 0)
const matchedSources = computed(() => (task.value?.organizationOutcome?.metadata?.sources ?? [])
  .filter(source => source.status === 'FOUND' && (source.fields?.length ?? 0) > 0)
  .map(source => source.name || source.source))
const foundSources = computed(() => (task.value?.organizationOutcome?.metadata?.sources ?? [])
  .filter(source => source.status === 'FOUND')
  .map(source => source.name || source.source))
const stageCompleted = computed(() => (failedStage.value?.completedKeys ?? []).map(key => t(key)))
/** 已单独成块展示的提示不再重复进列表：待确认在上方，封面回退有整句说明。 */
const otherNotices = computed(() => notices.value.filter(notice => notice.code !== 'pending' && notice.code !== 'coverFallback' && notice.code !== 'ocr'))
const reviewNotices = computed(() => otherNotices.value.filter(notice => notice.severity === 'warning'))
const infoNotices = computed(() => otherNotices.value.filter(notice => notice.severity === 'info'))
/**
 * 重试已受理、但本次尝试还没在数据里出现：此时读到的还是上一次的 FAILED。
 * 这段窗口里页面的失败环节、旧错误、提醒都先按「正在跟进本次尝试」处理，
 * 不把旧尝试的结论当成现状。
 */
const retryFollowing = computed(() => retryOutcome.value === 'following')
const retryAwaitingStart = computed(() => retryFollowing.value || retryOutcome.value === 'gaveup')
/** 后端兜底 message 只在结构化提示都解释不了时展示，避免与失败环节、待同步说明重复。 */
const orphanError = computed(() => Boolean(task.value?.errorMessage) && !failedStage.value
  && !notices.value.length && !pendingSyncGroup.value && !retryAwaitingStart.value)
const showActionRequired = computed(() => !retryAwaitingStart.value && Boolean(
  failedStage.value || pendingText.value || pendingSyncGroup.value || orphanError.value
  || coverWaiting.value || metadataWaiting.value || oldOriginalKept.value || reviewNotices.value.length || readingIssues.value.length,
))
const infoNotesCount = computed(() =>
  (coverFallbackDone.value ? 1 : 0) + infoNotices.value.length + readingInfo.value.length,
)
const showInfoNotes = computed(() => !retryAwaitingStart.value && infoNotesCount.value > 0)

// 作品组结果清单同步：只读取现有状态，不在本页触发整理。
const workGroups = ref<GroupSummary[]>([])
const workGroupsLoading = ref(false)
const pendingSyncGroup = computed(() => workGroups.value.find(group => group.syncState === 'PENDING_SYNC') ?? null)
const comparisonState = computed(() => {
  const traits = pendingSyncGroup.value?.versionTraits as { textComparison?: { state?: string } } | undefined
  return traits?.textComparison?.state ?? null
})
let groupRequest = 0
async function loadWorkGroups(assetId: string | null | undefined) {
  const request = ++groupRequest
  if (!assetId) { workGroups.value = []; workGroupsLoading.value = false; return }
  workGroupsLoading.value = true
  try {
    const { data } = await listGroupsByAsset(assetId)
    if (request === groupRequest) workGroups.value = Array.isArray(data) ? data : []
  } catch {
    if (request === groupRequest) workGroups.value = []
  } finally { if (request === groupRequest) workGroupsLoading.value = false }
}

// === Helper functions ===
function fmt(d: string) { return formatDateUtil(d, 'full',locale.value) }
function extSourceLabel(s: string) {
  const key = (s || '').trim().toLowerCase()
  return extSourceLabels[key] || extSourceLabels[s] || sourceDisplayName({ source: key }) || s
}
function truncateFileName(name: string, maxLen = 20) {
  if (!name || name.length <= maxLen) return name
  return name.substring(0, maxLen - 3) + '...'
}
function taskDisplayName(t: {filePath:string|null;displayFileName?:string|null} | null) {
  return t?.displayFileName || t?.filePath?.split('/').pop() || t?.filePath || '-'
}
function formatNumber(n: number | null) { return formatNumberUtil(n) }

// === Studio layout derived data (100% backed by real task & asset fields) ===
const studioFlowRef = ref<InstanceType<typeof TaskStudioFlow> | null>(null)
const studioProgress = computed(() => task.value ? taskProgress(task.value) : null)
const studioActivityText = computed(() => {
  if (retryAwaitingStart.value) return t('progress.waitingThisAttempt')
  const p = studioProgress.value
  if (!p?.activityKey) return ''
  return t(p.activityKey, progressParams(p))
})
const ocrProgressPercent = computed(() => {
  const pages = studioProgress.value?.pages
  if (!pages || pages.total <= 0) return null
  return Math.min(100, Math.round((pages.completed / pages.total) * 100))
})
const heroStatusIcon = computed<StatusIconState>(() => {
  const s = displayTaskStatus.value
  if (s === 'RUNNING' || s === 'QUEUED') return 'run'
  if (s === 'FAILED') return 'fail'
  if (s === 'PENDING_ARBITRATION') return 'wait'
  if (s === 'WARN') return task.value?.warning?.acknowledgedAt ? 'ok' : 'warn'
  if (s === 'SUCCESS') return 'ok'
  return 'todo'
})
const heroToneClass = computed(() => {
  const s = displayTaskStatus.value
  if (s === 'RUNNING' || s === 'QUEUED') return 'is-run'
  if (s === 'FAILED') return 'is-fail'
  if (s === 'PENDING_ARBITRATION') return 'is-wait'
  if (s === 'WARN' && !task.value?.warning?.acknowledgedAt) return 'is-warn'
  if (s === 'SUCCESS' || s === 'WARN') return 'is-ok'
  return 'is-muted'
})
const isTerminalRestartable = computed(() => ['SUCCESS', 'WARN', 'CANCELLED', 'SKIPPED'].includes(task.value?.status ?? ''))
const isFailedRetryable = computed(() => task.value?.status === 'FAILED' && !task.value?.resumeQueued && !keepOldPendingDisplay.value)
const outputConvertedFiles = computed(() => {
  const pubFiles = (task.value?.organizationOutcome?.publication?.files ?? []).filter(f => f.role === 'CONVERTED_DOCUMENT')
  return pubFiles.map(pub => {
    const vf = versionFiles.value.find(f =>
      f.remotePath === pub.path
      || f.publicationPurpose === 'CONVERTED_DOCUMENT'
      || (f.mediaDetails as { assetRole?: string } | null)?.assetRole === 'CONVERTED_DOCUMENT',
    )
    return {
      path: pub.path,
      nodeName: vf?.storageNode?.name || null,
      format: vf?.mediaFormat || pub.path.split('.').pop()?.toUpperCase() || null,
      size: vf?.fileSize ?? null,
    }
  })
})
const outputOriginalFile = computed(() => {
  const pub = task.value?.organizationOutcome?.publication?.files?.find(f => f.role === 'ORIGINAL_SOURCE')
  const vf = versionFiles.value.find(f => f.publicationPurpose === 'ORIGINAL_SOURCE' || (f.mediaDetails as { assetRole?: string } | null)?.assetRole === 'ORIGINAL_SOURCE')
  if (pub) return { path: pub.path, nodeName: vf?.storageNode?.name || null, format: vf?.mediaFormat || task.value?.resultSummary?.format || null, size: vf?.fileSize ?? task.value?.resultSummary?.fileSize ?? null }
  if (vf?.remotePath) return { path: vf.remotePath, nodeName: vf.storageNode?.name || null, format: vf.mediaFormat || null, size: vf.fileSize ?? null }
  return null
})
const isConvertOnlyTask = computed(() => {
  const outcome = task.value?.organizationOutcome
  return Boolean(
    outcome
    && !outcome.information
    && !outcome.metadata
    && !outcome.content
    && !outcome.readingProgress
    && outputConvertedFiles.value.length > 0,
  )
})
const outputCoverFile = computed(() => {
  const pub = task.value?.organizationOutcome?.publication?.files?.find(f => f.role === 'COVER')
  return pub ? { path: pub.path } : null
})
const totalElapsedLabel = computed(() => {
  const start = task.value?.organizationOutcome?.startedAt || task.value?.createdAt
  const end = task.value?.organizationOutcome?.finishedAt || task.value?.updatedAt
  if (!start || !end) return ''
  const ms = Date.parse(end) - Date.parse(start)
  if (!Number.isFinite(ms) || ms <= 0) return ''
  if (ms < 1000) return '<1s'
  const sec = Math.round(ms / 1000)
  if (sec < 60) return `${sec}s`
  const min = Math.floor(sec / 60)
  return `${min}m ${sec % 60}s`
})
const headerSubtitleParts = computed(() => {
  const parts: string[] = []
  const authorNames = displayCreators.value
    .filter((c: { role?: string | null }) => !c.role || c.role === CreatorRole.AUTHOR)
    .map((c: { name: string }) => c.name)
    .join('、')
  if (authorNames) parts.push(authorNames)
  if (displayBook.value?.publisher) parts.push(displayBook.value.publisher)
  if (displayBook.value?.publishedDate) parts.push(displayBook.value.publishedDate.slice(0, 7))
  const fmtVal = task.value?.resultSummary?.format || task.value?.organizationOutcome?.information?.format
  const sizeVal = task.value?.resultSummary?.fileSize ?? task.value?.organizationOutcome?.information?.bytes
  if (fmtVal) parts.push(sizeVal ? `${fmtVal} · ${formatFileSize(sizeVal)}` : fmtVal)
  return parts
})
const isCompactTime = (iso?: string | null) => {
  if (!iso || !Number.isFinite(Date.parse(iso))) return ''
  const d = new Date(iso)
  const mm = String(d.getMonth() + 1).padStart(2, '0')
  const dd = String(d.getDate()).padStart(2, '0')
  const hh = String(d.getHours()).padStart(2, '0')
  const mi = String(d.getMinutes()).padStart(2, '0')
  return `${mm}-${dd} ${hh}:${mi}`
}
function openReaderAtPage(page: number) {
  const target = savedReaderTarget.value
  if (!target) return
  void router.push({
    name: target.name,
    params: target.params,
    query: { ...target.query, page: String(page) },
  })
}

function getTitle() {
  if(task.value?.resultSummary) return task.value.resultSummary.title || task.value.resultSummary.fileName || t('library.untitled')
  return asset.value?.title || historicalSummary.value?.title || task.value?.displayFileName || task.value?.filePath?.split('/').pop() || t('library.untitled')
}

const displayBook = computed(()=>task.value?.resultSummary ?? bookDetail.value)
const displaySummary = computed(()=>task.value?.resultSummary ? task.value.resultSummary.summary : asset.value?.summary)
/** 任务详情与作品详情共用同一安全纯文本口径：只改展示，不改写原始资料。 */
const summaryParagraphs = computed(()=>plainTextParagraphs(displaySummary.value))
const displayCreators = computed(()=>task.value?.resultSummary
  ? (task.value.resultSummary.authors||[]).map(name=>({name,role:CreatorRole.AUTHOR})) : creators.value)

// === Detail fields for left column ===
interface DetailField { key: string; label: string; value: unknown }
const detailFields = computed<DetailField[]>(() => {
  const bd = displayBook.value
  const a = asset.value
  const authorStr = creators.value
    .filter(c => !c.role || c.role === CreatorRole.AUTHOR)
    .map(c => c.name).join('、') || null
  const fields: DetailField[] = [
    { key: 'title',          label: t('assetDetail.title'),      value: a?.title },
    { key: 'author',         label: t('assetDetail.creators'),      value: authorStr },
    { key: 'publishedDate',  label: t('assetDetail.publishDate'),  value: bd?.publishedDate?.substring(0,7) || '' },
    { key: 'publisher',      label: t('assetDetail.publisher'),    value: bd?.publisher },
    { key: 'language',       label: t('assetDetail.language'),      value: languageName(bd?.language) },
    { key: 'completionStatus', label: t('assetDetail.completionStatus'), value: completionStatusLabel(bd?.completionStatus, key=>t(key)) },
    { key: 'subtitle',       label: t('taskDetail.subtitle'),    value: bd?.subtitle },
    ...(task.value?.resultSummary ? [] : externalIds.value).map(x => ({
      key: `ext_${x.source}`, label: extSourceLabel(x.source), value: x.identifier
    })),
    { key: 'pages',          label: t('assetDetail.pageCount'),      value: bd?.pages },
    { key: 'wordCount',      label: t('taskDetail.wordCount'),      value: bd?.wordCount != null ? formatNumber(bd.wordCount) : null },
    { key: 'chapterCount',   label: t('taskDetail.chapterCount'),    value: bd?.chapterCount },
    { key: 'seriesName',     label: t('taskDetail.series'),      value: bd?.seriesName },
    { key: 'seriesNumber',   label: t('taskDetail.seriesNumber'),  value: bd?.seriesNumber },
    { key: 'totalBooks',     label: t('taskDetail.totalBooks'),      value: bd?.totalBooks },
    { key: 'rating',         label: t('assetDetail.rating'),      value: bd?.rating },
  ]
  const shownInHeader=new Set(['title','author','publishedDate','publisher','language','completionStatus','pages','wordCount','rating'])
  return fields.filter(f => !shownInHeader.has(f.key) && f.value != null && f.value !== '')
})

// === Edit helpers (bridge between useAssetEdit and this view) ===
function handleOpenEditDialog() {
  if(contentVersionUnavailable.value || !asset.value) return
  openEditDialog({
    taskId: task.value?.id,
    contentVersionId: contentVersionId.value,
    contentVersionRevision: contentVersionRevision.value,
    asset: asset.value,
    bookDetail: bookDetail.value,
    creators: creators.value,
    externalIds: externalIds.value,
    currentTags: currentTags.value,
    currentCategories: currentCategories.value,
  })
}

async function handleSaveEdit() {
  if (!task.value?.assetId) return
  const success = await saveEdit(task.value.assetId, t)
  if (success) {
    // Reload task detail after save
    try {
      const { data } = await getTaskDetail(route.params.id as string)
      applyTaskData(data)
    } catch { /* reload failed, data is saved though */ }
  }
}
async function reloadTaskEditor() {
  const id = task.value?.id, session = editSession.value
  if(!id || editSaving.value) return
  editSaving.value = true
  try {
    const { data } = await getTaskDetail(id)
    if(!editDialog.value || id !== route.params.id || session !== editSession.value) return
    applyTaskData(data);handleOpenEditDialog()
  } catch (failure) {
    if(session === editSession.value) editError.value = extractApiError(failure,t('assetDetail.saveFailed')).message
  } finally { if(session === editSession.value) editSaving.value = false }
}

// === Task actions ===
/**
 * 重试受理后要跟进「本次尝试」，而不是当前这个 Task 对象碰巧呈现的状态。
 *
 * 后端受理重试是异步派发：第一次重读常常仍拿到上一次的 FAILED（任务行还没被新执行覆盖）。
 * 那种响应只是旧尝试的回声，不能据此报旧错误、也不能就此停止跟进。
 *
 * 判定本次尝试是否已经开始，用两件后端事实之一起算：
 *  1) 尝试编号 currentAttemptNo 变大（后端新的执行开始时会加一）；
 *  2) 真实状态变化：离开 FAILED（进入 QUEUED/RUNNING/终态）。
 * 两者都没有时，即使读到 FAILED 也继续等；等到后，才按本次尝试的结果提示。
 */
const retryOutcome = ref<'idle' | 'following' | 'gaveup'>('idle')
const retryAttemptBaseline = ref<number | null>(null)

/** 本次重试是否已经在后端生效：编号前进或状态离开失败态。 */
function retryAttemptAdvanced(baseline: number | null, task: PipelineTask | null | undefined): boolean {
  if (!task) return false
  const current = typeof task.currentAttemptNo === 'number' ? task.currentAttemptNo : null
  if (baseline != null && current != null && current > baseline) return true
  return task.status !== 'FAILED'
}

async function doRetry() {
  if(retrying.value)return
  const retriedTaskId=route.params.id as string,generation=taskGeneration
  retrying.value = true
  try {
    if(['SUCCESS','WARN','CANCELLED','SKIPPED'].includes(task.value?.status??'')) {
      // 终态任务走既有“重新处理”入口：弹窗内改选目标库/勾选资料复用，失败重试仍走下方冻结配置路径。
      reprocessDialog.value=true
      return
    }
    // 记下受理前的尝试编号；后端每次新执行会把它加一。
    const baseline = typeof task.value?.currentAttemptNo === 'number' ? task.value.currentAttemptNo : null
    retryAttemptBaseline.value = baseline
    progressRevision++
    await retryTask(retriedTaskId)
    if(!currentTask(retriedTaskId,generation))return
    retryOutcome.value = 'following'
    toast.info(t('workshop.retryStarted'))
    const terminalStatuses = ['SUCCESS','WARN','FAILED','CANCELLED','PENDING_ARBITRATION','SKIPPED']
    let started = false
    // 开始前后各留一个轮询窗口，慢启动时不占用本次执行的跟进时间。
    let remainingPolls = 60
    while (remainingPolls-- > 0) {
      await new Promise(r => setTimeout(r, 1000))
      if(!currentTask(retriedTaskId,generation))return
      try {
        const { data } = await getTaskDetail(retriedTaskId)
        // 轮询期间用户可能已切走：晚返回的旧 Task 响应不覆盖当前视图
        if (!currentTask(retriedTaskId,generation)) return
        if (!started) {
          // 还没看见本次尝试：旧的 FAILED 只是回声，不上屏、不提示、不停止跟进。
          if (!retryAttemptAdvanced(baseline, data.task)) continue
          started = true
          retryOutcome.value = 'idle'
          remainingPolls = 60
        }
        applyTaskData(data)
        if (terminalStatuses.includes(data.task.status)) {
          if (data.task.status === 'FAILED') toast.error(data.task.errorMessage || t('workshop.retryFailed'))
          if (data.task.status === 'SUCCESS') toast.success(t('workshop.retrySuccess'))
          return
        }
      } catch { /* keep polling */ }
    }
    if(!currentTask(retriedTaskId,generation))return
    if (!started) {
      // 一直没开始的，如实说没看到本次开始，不拿旧失败冒充本次结果。
      retryOutcome.value = 'gaveup'
      toast.warning(t('workshop.retryNotStarted'))
    }
  } catch (error) { if(currentTask(retriedTaskId,generation)){retryOutcome.value='idle';toast.error(extractApiError(error,t('workshop.retryFailed')).message)} }
  finally { if(currentTask(retriedTaskId,generation))retrying.value = false }
}

async function doKeepOldAndFinish() {
  if (keepingOldOriginal.value || !task.value?.id) return
  const targetTaskId = task.value.id
  const generation = taskGeneration
  const snapshot = createKeepOldSubmissionState(task.value, 'SUBMITTED')
  keepingOldOriginal.value = true
  keepOldError.value = ''
  try {
    const res = await keepOldOriginalAndFinish(targetTaskId)
    if (!currentTask(targetTaskId, generation)) return
    const body = res.data
    if (body?.dispatchAccepted === false) {
      keepOldFeedback.value = null
      const msg = body.message || t('taskNotices.oldOriginalKeepFailed')
      keepOldError.value = msg
      toast.error(msg)
      if (body.decision === 'KEEP_OLD' && task.value?.organizationOutcome?.oldOriginalCleanupReview) {
        task.value.organizationOutcome.oldOriginalCleanupReview.decision = 'KEEP_OLD'
      }
      try {
        const { data } = await getTaskDetail(targetTaskId)
        if (currentTask(targetTaskId, generation)) applyTaskData(data)
      } catch { /* keep local saved-decision state */ }
      return
    }
    if (body?.queued) {
      keepOldFeedback.value = { ...snapshot, mode: 'QUEUED' }
      toast.info(body.message || t('taskNotices.oldOriginalKeepQueued'))
      try {
        const { data } = await getTaskDetail(targetTaskId)
        if (currentTask(targetTaskId, generation)) applyTaskData(data)
      } catch { /* keep queued banner */ }
      return
    }
    // 后端已接受续跑：立即进入「已提交」，忽略慢启动期间读到的上一次旧 FAILED 快照
    keepOldFeedback.value = snapshot
    toast.info(t('taskNotices.oldOriginalKeepSubmitted'))
    const nonFailedTerminal = ['SUCCESS', 'WARN', 'CANCELLED', 'PENDING_ARBITRATION', 'SKIPPED']
    for (let i = 0; i < 30; i++) {
      await new Promise(r => setTimeout(r, 500))
      if (!currentTask(targetTaskId, generation)) return
      try {
        const { data } = await getTaskDetail(targetTaskId)
        if (!currentTask(targetTaskId, generation)) return
        const nextTask = data.task
        if (nextTask.status === 'RUNNING') {
          snapshot.seenNewAttempt = true
          keepOldFeedback.value = null
          applyTaskData(data)
          continue
        }
        if (nextTask.status === 'PENDING' || nextTask.status === 'QUEUED') {
          applyTaskData(data)
          continue
        }
        if (nextTask.status === 'FAILED') {
          if (nextTask.resumeQueued === true) {
            keepOldFeedback.value = { ...snapshot, mode: 'QUEUED' }
            applyTaskData(data)
            break
          }
          if (isStalePreviousKeepOldFailure(nextTask, snapshot)) {
            // 仍为提交前的上一次旧失败快照：不中止等待、不重报旧错误
            applyTaskData(data)
            continue
          }
          // 确认属于本次新执行的失败或新派发失败：停止等待并报告具体原因
          keepOldFeedback.value = null
          applyTaskData(data)
          const reason = nextTask.errorMessage || t('taskNotices.oldOriginalKeepFailed')
          keepOldError.value = reason
          toast.error(reason)
          break
        }
        applyTaskData(data)
        if (nonFailedTerminal.includes(nextTask.status || '')) {
          keepOldFeedback.value = null
          if (nextTask.status === 'WARN' || nextTask.status === 'SUCCESS') {
            toast.success(t('taskNotices.oldOriginalKeepDone'))
          }
          break
        }
      } catch { /* keep polling */ }
    }
  } catch (error) {
    if (currentTask(targetTaskId, generation)) {
      keepOldFeedback.value = null
      const errResp = (error as { response?: { status?: number; data?: { decision?: string; message?: string } } })?.response
      const errData = errResp?.data
      const savedButDispatchFailed = errResp?.status === 503 && errData?.decision === 'KEEP_OLD'
      const msg = savedButDispatchFailed
        ? t('taskNotices.oldOriginalKeepDispatchFailed')
        : extractApiError(error, t('taskNotices.oldOriginalKeepFailed')).message
      keepOldError.value = msg
      toast.error(msg)
      if (errData?.decision === 'KEEP_OLD' && task.value?.organizationOutcome?.oldOriginalCleanupReview) {
        task.value.organizationOutcome.oldOriginalCleanupReview.decision = 'KEEP_OLD'
      }
      try {
        const { data } = await getTaskDetail(targetTaskId)
        if (currentTask(targetTaskId, generation)) applyTaskData(data)
      } catch { /* keep local saved-decision state so continue button remains usable */ }
    }
  } finally {
    if (currentTask(targetTaskId, generation)) keepingOldOriginal.value = false
  }
}

async function onReprocessed(data: { jobId: string; runId: string }) {
  reprocessDialog.value = false
  await router.push({ path: `/workshop/pipeline/jobs/${data.jobId}`, query: { runId: data.runId, returnTo: route.fullPath } })
}

async function doDelete(deleteAsset: boolean, deleteSource: boolean) {
  deleting.value = true
  try {
    await deleteTask(route.params.id as string, deleteAsset, deleteSource)
    deleteDialog.value = false
    toast.success(t('toast.deleted'))
    setTimeout(() => router.push('/workshop/pipeline/tasks'), 800)
  } catch { toast.error(t('toast.deleteFailed')) }
  finally { deleting.value = false }
}

function afterRecordDeletion(historyDeleted:boolean) {
  if(historyDeleted)backToJobRun();else void loadTask(route.params.id as string)
}

// === Search & Arbitration callbacks ===
const authorStr = computed(() =>
  creators.value
    .filter(c => !c.role || c.role === CreatorRole.AUTHOR)
    .map(c => c.name).join(' ')
)

async function refreshTaskAndNeighbors(targetTaskId: string, generation: number) {
  try {
    const [detailRes, neighborRes] = await Promise.allSettled([
      getTaskDetail(targetTaskId),
      getTaskNeighbors(targetTaskId),
    ])
    if (!currentTask(targetTaskId, generation)) return
    if (detailRes.status === 'fulfilled') applyTaskData(detailRes.value.data)
    if (neighborRes.status === 'fulfilled' && neighborRes.value.data && 'previous' in neighborRes.value.data) {
      neighbors.value = neighborRes.value.data
    }
  } catch { /* reload failed */ }
}

async function onDecisionSubmitted(payload?: { queued?: boolean }) {
  const targetTaskId = (task.value?.id || route.params.id) as string
  const generation = taskGeneration
  if (!targetTaskId || !currentTask(targetTaskId, generation)) return
  const confirmedSig = waitingSignature(task.value)
  submittedTaskId.value = targetTaskId
  submittedFeedback.value = {
    taskId: targetTaskId,
    mode: payload?.queued ? 'QUEUED' : 'SUBMITTED',
    waitingSig: confirmedSig,
  }
  showArbitrationPanel.value = false
  await refreshTaskAndNeighbors(targetTaskId, generation)
}

async function onMetadataDecisionResolved(payload?: { queued?: boolean }) {
  await onDecisionSubmitted(payload)
}

const resumingQueued = ref(false)
async function resumeQueuedTask() {
  if (!task.value?.id || resumingQueued.value) return
  const targetTaskId = task.value.id
  const generation = taskGeneration
  const confirmedSig = waitingSignature(task.value)
  resumingQueued.value = true
  try {
    const res = await scrapeResume(targetTaskId)
    if (!currentTask(targetTaskId, generation)) return
    const body = res.data as { queued?: boolean; message?: string } | undefined
    submittedTaskId.value = targetTaskId
    submittedFeedback.value = {
      taskId: targetTaskId,
      mode: body?.queued ? 'QUEUED' : 'SUBMITTED',
      waitingSig: confirmedSig,
    }
    if (body?.queued) toast.info(body.message || t('internetReview.queuedSaved'))
    else toast.success(t('workshop.retryStarted'))
    await refreshTaskAndNeighbors(targetTaskId, generation)
  } catch (error) {
    if (currentTask(targetTaskId, generation)) toast.error(extractApiError(error, t('scrape.resumeFailed')).message)
  } finally {
    if (currentTask(targetTaskId, generation)) resumingQueued.value = false
  }
}

async function onSearchApplied() {
  const targetTaskId = (task.value?.id || route.params.id) as string
  const generation = taskGeneration
  if (!targetTaskId) return
  await refreshTaskAndNeighbors(targetTaskId, generation)
}

// === Data loading ===
function applyTaskData(data: TaskDetailResponse) {
  if(!alive||data.task?.id!==route.params.id)return
  if (retryOutcome.value === 'gaveup' && retryAttemptAdvanced(retryAttemptBaseline.value, data.task)) retryOutcome.value = 'idle'
  task.value = data.task
  if (submittedFeedback.value?.taskId === data.task.id
      && !isSubmittedFeedbackActive(data.task, submittedFeedback.value)) {
    submittedFeedback.value = null
  }
  if (keepOldFeedback.value?.taskId === data.task.id) {
    if (data.task.status === 'RUNNING') {
      keepOldFeedback.value = null
    } else if (!isKeepOldSubmissionActive(data.task, keepOldFeedback.value)) {
      keepOldFeedback.value = null
    }
  }
  if(data.task.organizationOutcome) nodeAttempts.value=[]
  asset.value = data.asset || null
  historicalSummary.value=data.historicalSummary
  progressRevision++
  contentVersionId.value = data.contentVersionId ?? null
  contentVersionRevision.value = data.contentVersionRevision ?? null
  contentVersionUnavailable.value = data.contentVersionUnavailable === true
  versionFiles.value = data.versionFiles ?? []
  bookDetail.value = data.bookDetail || null
  creators.value = data.creators || []
  externalIds.value = data.externalIds || []
  currentTags.value = (data.tags || []).map(t => t.name)
  currentCategories.value = (data.categories || []).map(c => c.name)
}

// 确保编辑对话框状态干净（单例 composable 在页面切换时可能残留旧状态）
editDialog.value = false

// Historical records are read-only; fixed workflows never request node attempts.
async function loadNodeAttempts(taskId: string) {
  if(task.value?.id!==taskId||task.value.organizationOutcome)return
  const generation=taskGeneration
  nodeAttemptsLoading.value = true
  nodeAttemptsError.value = ''
  try {
    const { data } = await getNodeAttempts(taskId)
    // 快速切换 Task 时，晚返回的旧 Task Attempt 响应不得覆盖当前视图（DEV-05 场景 12）
    if (!currentTask(taskId,generation)) return
    nodeAttempts.value = data.items || []
  } catch (e: unknown) {
    if (!currentTask(taskId, generation)) return
    nodeAttemptsError.value = classifyReadFailure(e, t, 'nodeAttempt.loadFailed').message
  } finally {
    if (currentTask(taskId, generation)) nodeAttemptsLoading.value = false
  }
}

function onAssetDecisionsResolved(payload?: { queued?: boolean }) {
  void onDecisionSubmitted(payload)
}

let connectionUnsub: (() => void) | null = null
onMounted(() => {
  loadTask(route.params.id as string)
  // 断线期间的处理状态推送不会补发，重连后重读本任务与处理过程。
  connectionUnsub = onConnectionChange(connected => {
    if (connected && alive && !retrying.value) void loadTask(route.params.id as string)
  })
})
onBeforeUnmount(() => {
  alive=false;taskGeneration++;clearTimeout(progressTimer);wsDisconnect()
  if (connectionUnsub) { connectionUnsub(); connectionUnsub = null }
})

watch(() => route.params.id, (newId) => {
  if (newId) loadTask(newId as string)
})

// Watch for PENDING_ARBITRATION status → auto-show the source arbitration panel only for source waits
watch([() => task.value?.scrapeStatus, () => task.value?.status, () => task.value?.resumeQueued, () => waitingKind.value, () => currentWaitingSig.value], ([scrapeStatus, status, queued]) => {
  if (scrapeStatus === 'MULTI_RESULT' && status === 'PENDING_ARBITRATION' && !queued && sourceWaiting.value) {
    showArbitrationPanel.value = true
  }
})

async function loadTask(taskId: string) {
  const generation=++taskGeneration
  if(task.value?.id !== taskId) {
    retryOutcome.value = 'idle'
    retryAttemptBaseline.value = null
    editDialog.value = false
    submittedFeedback.value = null
    submittedTaskId.value = null
    keepOldFeedback.value = null
    keepOldError.value = ''
  }
  loading.value = true
  err.value = ''
  taskNotFound.value = false
  jobMissing.value = false
  nodeAttemptsError.value = ''
  nodeAttemptsLoading.value = false
  task.value = null
  retrying.value=false
  keepingOldOriginal.value=false
  job.value=null
  showArbitrationPanel.value=false
  contentVersionId.value=null;contentVersionRevision.value=null;contentVersionUnavailable.value=false
  versionFiles.value = []
  neighbors.value={previous:null,next:null,previousPending:null,nextPending:null,remainingPendingCount:0}
  asset.value = null
  historicalSummary.value=undefined
  bookDetail.value = null
  creators.value = []
  externalIds.value = []
  currentTags.value = []
  currentCategories.value = []
  nodeAttempts.value = []
  workGroups.value = []
  workGroupsLoading.value = false
  groupRequest++
  clearTimeout(progressTimer); progressTimer = undefined; progressRevision++
  wsDisconnect()

  try {
    const { data } = await getTaskDetail(taskId)
    if(!currentTask(taskId,generation))return
    applyTaskData(data)
    // 结果清单同步属于作品组状态：在有警告或失败（如写回资料未确认）的任务上读取，失败不影响主视图。
    if ((data.task.status === 'WARN' || data.task.status === 'FAILED') && data.task.assetId) void loadWorkGroups(data.task.assetId)

    if(!data.task.organizationOutcome) void loadNodeAttempts(taskId)

    if (data.task?.jobId) {
      const [jobRes, tasksRes] = await Promise.allSettled([
        getJob(data.task.jobId),
        getTaskNeighbors(taskId),
      ])
      if (!currentTask(taskId, generation)) return
      if (jobRes.status === 'fulfilled') job.value = jobRes.value.data
      else jobMissing.value = classifyReadFailure(jobRes.reason, t, 'processing.loadFailed').notFound
      if (tasksRes.status === 'fulfilled' && tasksRes.value.data && 'previous' in tasksRes.value.data) {
        neighbors.value = tasksRes.value.data
      }
    }

    if(!currentTask(taskId,generation))return
    // Auto-show the source arbitration panel only when the wait is actually about sources
    // (cover waits also carry MULTI_RESULT but belong to the asset decision panel).
    if (sourceWaiting.value) showArbitrationPanel.value = true
  } catch (e: unknown) {
    if(!currentTask(taskId,generation))return
    const failure = classifyReadFailure(e, t, 'workshop.loadFailed')
    taskNotFound.value = failure.notFound
    err.value = failure.message
  } finally { if(currentTask(taskId,generation))loading.value = false }
  if(currentTask(taskId,generation))connectWs(taskId,generation)
}

function connectWs(taskId: string,generation:number) {
  wsConnect(`/topic/task/${taskId}`, (event: WsEvent) => {
    if(!currentTask(taskId,generation)||(event.taskId&&event.taskId!==taskId))return
    if (event.type === 'logsCleared') {
      nodeAttempts.value = []
    } else if (event.type === 'nodeAttemptStarted' || event.type === 'nodeAttemptFinished') {
      mergeAttemptEvent(event, taskId)
      refreshProgress(taskId, generation)
    } else if (event.type === 'statusChanged') {
      if (retrying.value) return // The retry poll owns status while identifying this attempt.
      refreshProgress(taskId,generation)
      if (task.value && event.status) {
        task.value.status = event.status
        task.value.errorMessage = event.errorMessage || null
        if (submittedFeedback.value?.taskId === taskId
            && ['RUNNING', 'SUCCESS', 'WARN', 'FAILED', 'CANCELLED', 'SKIPPED'].includes(event.status)) {
          submittedFeedback.value = null
        }
        if (keepOldFeedback.value?.taskId === taskId
            && ['RUNNING', 'SUCCESS', 'WARN', 'CANCELLED', 'SKIPPED'].includes(event.status)) {
          keepOldFeedback.value = null
        }
      }
      // ★ D-12: 终态时刷新全部数据（资产/详情/创作者/标签/分类）
      const terminalStatuses = ['SUCCESS','WARN','FAILED','CANCELLED','PENDING_ARBITRATION','SKIPPED']
      if (event.status && terminalStatuses.includes(event.status)) {
        const revision = progressRevision
        getTaskDetail(taskId)
          .then(({ data }) => {if(currentTask(taskId,generation)&&!retrying.value&&revision===progressRevision)applyTaskData(data)})
          .catch(() => {})
        // 终态时兜底刷新一次，以获得服务端计算的 retryable/retryBlockedReason。
        loadNodeAttempts(taskId)
      }
    } else if (event.type === 'scrapeStatusChanged') {
      if (task.value) task.value.scrapeStatus = event.scrapeStatus || null
    }
  })
}

function mergeAttemptEvent(event: WsEvent, subscribedTaskId: string) {
  if (!event.attemptId || event.taskId !== subscribedTaskId
      || subscribedTaskId !== (route.params.id as string)) return
  const index = nodeAttempts.value.findIndex(a => a.id === event.attemptId)
  const existing = index >= 0 ? nodeAttempts.value[index] : null
  const merged: NodeAttempt = {
    id: event.attemptId,
    runId: event.runId ?? existing?.runId ?? null,
    taskId: event.taskId,
    taskAttemptNo: event.taskAttemptNo ?? existing?.taskAttemptNo ?? 1,
    nodeId: event.nodeId ?? existing?.nodeId ?? null,
    nodeName: event.nodeName ?? existing?.nodeName ?? event.nodeId ?? 'UnknownNode',
    nodeLabel: event.nodeLabel ?? existing?.nodeLabel ?? null,
    nodeAttemptNo: event.nodeAttemptNo ?? existing?.nodeAttemptNo ?? 1,
    sequenceNo: event.sequenceNo ?? existing?.sequenceNo ?? null,
    triggerType: event.triggerType ?? existing?.triggerType ?? 'INITIAL',
    status: event.status ?? existing?.status ?? 'RUNNING',
    scrapeStatus: event.scrapeStatus ?? existing?.scrapeStatus ?? null,
    startTime: event.startTime ?? existing?.startTime ?? null,
    endTime: event.endTime ?? existing?.endTime ?? null,
    durationMs: event.durationMs ?? existing?.durationMs ?? null,
    logOutput: event.logOutput ?? existing?.logOutput ?? null,
    errorMessage: event.errorMessage ?? existing?.errorMessage ?? null,
    retryable: existing?.retryable ?? false,
    retryBlockedReason: existing?.retryBlockedReason ?? null,
    failureMode: event.failureMode ?? existing?.failureMode ?? 'REQUIRED',
    executionTryNo: event.executionTryNo ?? existing?.executionTryNo ?? 1,
    executionTryLimit: event.executionTryLimit ?? existing?.executionTryLimit ?? 1,
    createdAt: existing?.createdAt ?? new Date(event.timestamp ?? Date.now()).toISOString(),
  }
  if (index >= 0) {
    nodeAttempts.value = nodeAttempts.value.map((attempt, i) => i === index ? merged : attempt)
  } else {
    nodeAttempts.value = [...nodeAttempts.value, merged]
  }
}

// Load ref data on mount
loadRefData()
</script>

<template>
  <div class="td-page">
    <!-- 顶部栏：单返回入口 + 面包屑 + 任务间切换 -->
    <div class="td-topbar">
      <div class="td-crumb-group">
        <button type="button" class="td-back" :aria-label="effectiveBackLabel" :title="backTitle" data-testid="task-back" @click="goBack">
          <v-icon icon="mdi-arrow-left" size="16" aria-hidden="true" />
          <span class="td-back-text">{{ effectiveBackLabel }}</span>
          <span v-if="fromJobId && !runOrJobGone && !effectiveBackLabel.includes(backDestinationHint)" class="td-back-dest">{{ backDestinationHint }}</span>
        </button>
        <nav class="td-trail" aria-label="Breadcrumb">
          <button type="button" class="td-trail-link" @click="router.push('/workshop/files')">{{ t('nav.workshop') }}</button>
          <span class="td-trail-sep">/</span>
          <button type="button" class="td-trail-link" @click="router.push(taskListReturnTo)">{{ t('processing.recordsNav') }}</button>
          <span class="td-trail-sep">/</span>
          <span class="td-trail-cur" :title="task?.filePath || ''">{{ taskDisplayName(task) }}</span>
        </nav>
      </div>

      <div v-if="prevTask || nextTask || nextPendingTask" class="td-nav-group">
        <v-btn
          v-if="nextPendingTask"
          size="x-small"
          variant="tonal"
          color="warning"
          prepend-icon="mdi-gavel"
          data-testid="nav-next-pending"
          @click="goToNextPending"
        >
          {{ remainingPendingCount > 1
            ? t('run.arbitrationFlow.nextPendingWithCount', { count: remainingPendingCount })
            : t('run.arbitrationFlow.nextPending') }}
          · {{ truncateFileName(taskDisplayName(nextPendingTask), 16) }}
        </v-btn>
        <div v-if="prevTask || nextTask" class="td-pager">
          <button
            type="button"
            class="td-pager-btn"
            :disabled="!prevTask"
            :title="prevTask ? taskDisplayName(prevTask) : ''"
            @click="prevTask && router.push({ path: `/workshop/pipeline/tasks/${prevTask.id}`, query: navQuery })"
          >
            <v-icon icon="mdi-chevron-left" size="16" />
          </button>
          <button
            type="button"
            class="td-pager-btn"
            :disabled="!nextTask"
            :title="nextTask ? taskDisplayName(nextTask) : ''"
            @click="nextTask && router.push({ path: `/workshop/pipeline/tasks/${nextTask.id}`, query: navQuery })"
          >
            <v-icon icon="mdi-chevron-right" size="16" />
          </button>
        </div>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-3" />

    <!-- 404 状态 -->
    <div v-if="err && taskNotFound" class="td-empty-card" data-testid="task-not-found" role="alert">
      <v-icon icon="mdi-file-question-outline" size="34" color="secondary" />
      <h2>{{ t('taskDetail.notFoundTitle') }}</h2>
      <p>{{ t('taskDetail.notFoundBody') }}</p>
      <p class="td-empty-id mono">{{ t('taskDetail.notFoundRecordId', { id: route.params.id }) }}</p>
      <div class="mt-2">
        <v-btn color="primary" variant="tonal" size="small" data-testid="task-not-found-back" @click="backToRecords">
          {{ t('taskDetail.backToRecords') }}
        </v-btn>
      </div>
    </div>

    <!-- 其他加载错误 -->
    <div v-else-if="err" class="td-empty-card" data-testid="task-load-error">
      <v-alert type="error" variant="tonal" role="alert" class="mb-3">{{ err }}</v-alert>
      <v-btn color="primary" variant="tonal" size="small" :loading="loading" data-testid="task-load-retry" @click="loadTask(route.params.id as string)">
        {{ t('common.retry') }}
      </v-btn>
    </div>

    <template v-if="task">
      <!-- 顶部上下文提示（删除作品 / 版本不可用 / 重试跟进 / 裁决流转） -->
      <v-alert v-if="!task.assetId && task.contentVersionSnapshot?.deletedWorkTitle" type="info" variant="tonal" density="compact" class="mb-3">
        {{ t('recordDeletion.workDeleted') }}
      </v-alert>
      <v-alert v-else-if="contentVersionUnavailable" type="info" variant="tonal" density="compact" class="mb-3">
        {{ t('taskDetail.versionUnavailable') }}
      </v-alert>

      <v-alert v-if="retryFollowing" type="info" variant="tonal" density="compact" class="mb-3" role="status" data-testid="task-retry-following">
        {{ t('workshop.retryFollowing', { attempt: retryAttemptBaseline ?? '-' }) }}
      </v-alert>
      <v-alert v-else-if="retryOutcome === 'gaveup'" type="warning" variant="tonal" density="compact" class="mb-3" role="status" data-testid="task-retry-not-started">
        {{ t('workshop.retryNotStarted') }}
        <template #append>
          <v-btn size="small" variant="text" data-testid="task-retry-refresh" @click="loadTask(task.id)">{{ t('common.refresh') }}</v-btn>
        </template>
      </v-alert>
      <v-alert v-if="keepOldPendingDisplay" type="info" variant="tonal" density="compact" class="mb-3" role="status" data-testid="task-keep-old-status">
        {{ keepOldPendingDisplay === 'QUEUED' ? t('taskNotices.oldOriginalKeepQueued') : t('taskNotices.oldOriginalKeepSubmitted') }}
        <template #append>
          <v-btn size="small" variant="text" @click="refreshTaskAndNeighbors(task.id, taskGeneration)">{{ t('common.refresh') }}</v-btn>
        </template>
      </v-alert>
      <v-alert v-else-if="showDecisionFlowBanner" type="info" variant="tonal" density="compact" class="mb-3" role="status" data-testid="task-decision-submitted">
        <span>{{ decisionFlowMessage }}</span>
        <span v-if="!nextPendingTask" class="ml-2 text-medium-emphasis">{{ t('run.arbitrationFlow.allPendingSubmitted') }}</span>
        <template #append>
          <v-btn size="small" variant="text" data-testid="task-decision-refresh" @click="refreshTaskAndNeighbors(task.id, taskGeneration)">{{ t('common.refresh') }}</v-btn>
          <v-btn v-if="nextPendingTask" size="small" variant="flat" color="primary" prepend-icon="mdi-arrow-right"
                 data-testid="next-pending-arbitration-btn" @click="goToNextPending">
            {{ remainingPendingCount > 1
              ? t('run.arbitrationFlow.nextPendingWithCount', { count: remainingPendingCount })
              : t('run.arbitrationFlow.nextPending') }}
          </v-btn>
          <v-btn v-else size="small" variant="text" @click="backToJobRun">{{ t('run.backToRun') }}</v-btn>
        </template>
      </v-alert>
      <v-alert v-else-if="(task.status === 'PENDING_ARBITRATION' || task.status === 'FAILED') && task.resumeQueued" type="info" variant="tonal" density="compact" class="mb-3" data-testid="task-resume-queued">
        {{ t('internetReview.queuedSaved') }}
        <template #append>
          <v-btn v-if="nextPendingTask" size="small" variant="flat" color="primary" prepend-icon="mdi-arrow-right"
                 data-testid="next-pending-arbitration-btn" @click="goToNextPending">
            {{ remainingPendingCount > 1
              ? t('run.arbitrationFlow.nextPendingWithCount', { count: remainingPendingCount })
              : t('run.arbitrationFlow.nextPending') }}
          </v-btn>
          <v-btn size="small" variant="text" @click="loadTask(task.id)">{{ t('common.refresh') }}</v-btn>
          <v-btn size="small" variant="tonal" color="primary" :loading="resumingQueued" data-testid="task-resume-queued-continue" @click="resumeQueuedTask">{{ t('scrape.resumeCommitted') }}</v-btn>
        </template>
      </v-alert>

      <!-- ====== 无框工作台头部（作品信息 + 一行实时状态 + 最多 1 个主实心 CTA） ====== -->
      <header class="td-hd" data-testid="task-progress-card">
        <div class="td-hd-main">
          <div v-if="asset?.coverUrl" class="td-cover">
            <BookCoverArt
              :src="asset.coverUrl"
              :title="getTitle()"
              :author="authorStr || null"
              fit="cover"
            />
          </div>
          <div v-else class="td-file-badge">
            <v-icon icon="mdi-file-document-outline" size="22" />
          </div>

          <div class="td-hd-info">
            <div class="td-title-row">
              <h1 class="td-title">{{ getTitle() }}</h1>
              <span
                class="td-status-pill"
                :class="heroToneClass"
                data-testid="task-status-badge"
                :title="task.errorMessage || ''"
              >
                <StatusIcon :state="heroStatusIcon" :size="13" />
                <span data-testid="task-progress-activity">{{ (displayTaskStatus === 'RUNNING' || retryAwaitingStart) && studioActivityText ? studioActivityText : ts(displayTaskStatus).label }}</span>
              </span>
              <span v-if="studioProgress?.pages" class="td-pages-badge" data-testid="task-progress-pages">
                {{ studioProgress.pages.completed }} / {{ studioProgress.pages.total }} 页
                <template v-if="ocrProgressPercent !== null"> ({{ ocrProgressPercent }}%)</template>
              </span>
              <span v-if="task.resumeQueued" class="td-chip is-info" data-testid="task-progress-resume-queued">
                {{ t('progress.resumeQueued') }}
              </span>
              <span v-if="coverWaiting && !asset?.coverUrl" class="td-chip is-muted" data-test="cover-status-chip">
                {{ t('taskDetail.coverMissing') }}
              </span>
              <span v-if="task.scrapeStatus && task.scrapeStatus !== 'PENDING'" class="td-chip is-muted">
                {{ ss(task.scrapeStatus).label }}
              </span>
            </div>

            <div v-if="headerSubtitleParts.length || detailFields.length" class="td-sub-row">
              <span v-for="(part, idx) in headerSubtitleParts" :key="`h-${idx}`" class="td-sub-item">{{ part }}</span>
              <span v-for="f in detailFields" :key="f.key" class="td-sub-item">{{ f.label }} {{ f.value }}</span>
            </div>

            <!-- 作品简介紧随作品信息一体排布（默认 2 行收紧 + 限阅读行宽 + 展开/收起） -->
            <div v-if="summaryParagraphs" class="td-hd-summary">
              <p
                class="td-summary"
                data-testid="task-summary-text"
                :class="{ clamped: !summaryExpanded && summaryParagraphs.length > 100 }"
              >
                {{ summaryParagraphs }}
              </p>
              <button
                v-if="summaryParagraphs.length > 100"
                type="button"
                class="td-summary-toggle"
                :aria-expanded="summaryExpanded"
                data-testid="task-summary-toggle"
                @click="summaryExpanded = !summaryExpanded"
              >
                {{ summaryExpanded ? t('taskDetail.collapse') : t('taskDetail.expandAll') }}
              </button>
            </div>
          </div>

          <!-- 右侧操作区：克制原则，整屏最多 1 个实心主按钮，破坏性删除收进 ⋯ 菜单 -->
          <div class="td-hd-actions">
            <TaskWarningAction :task="task" history @refresh="loadTask(task.id)" />

            <v-btn
              v-if="isFailedRetryable"
              color="primary"
              variant="flat"
              size="small"
              prepend-icon="mdi-refresh"
              :loading="retrying"
              @click="doRetry"
            >
              {{ t('common.retry') }}
            </v-btn>
            <v-btn
              v-else-if="sourceWaiting"
              color="primary"
              variant="flat"
              size="small"
              prepend-icon="mdi-gavel"
              @click="showArbitrationPanel = true"
            >
              {{ t('workshop.assetDecisions') }}
            </v-btn>
            <v-btn
              v-else-if="savedReaderTarget"
              :to="savedReaderTarget"
              color="primary"
              variant="flat"
              size="small"
              prepend-icon="mdi-book-open-page-variant-outline"
            >
              {{ t('taskDetail.readSavedVersion') }}
            </v-btn>
            <v-btn
              v-else-if="task.assetId"
              color="primary"
              variant="flat"
              size="small"
              prepend-icon="mdi-book-open-outline"
              @click="router.push({ path: `/asset/${task.assetId}`, query: { returnTo: route.fullPath } })"
            >
              {{ t('organizer.viewWork') }}
            </v-btn>

            <v-btn
              v-if="task.assetId && (savedReaderTarget || isFailedRetryable || sourceWaiting)"
              variant="outlined"
              size="small"
              prepend-icon="mdi-book-open-outline"
              @click="router.push({ path: `/asset/${task.assetId}`, query: { returnTo: route.fullPath } })"
            >
              {{ t('organizer.viewWork') }}
            </v-btn>

            <v-btn
              v-if="task.status !== 'PENDING_ARBITRATION' && !isFailedRetryable"
              variant="text"
              size="small"
              prepend-icon="mdi-refresh"
              :title="isTerminalRestartable ? t('run.reprocessTaskScope') : t('run.retryTaskScope')"
              :disabled="task.status === 'RUNNING' || task.resumeQueued === true || Boolean(keepOldPendingDisplay)"
              :loading="retrying"
              @click="doRetry"
            >
              {{ t(isTerminalRestartable ? 'processingActions.restart' : 'common.retry') }}
            </v-btn>

            <v-menu location="bottom end">
              <template #activator="{ props: menuProps }">
                <v-btn
                  v-bind="menuProps"
                  icon="mdi-dots-horizontal"
                  size="small"
                  variant="outlined"
                  class="td-more-icon-btn"
                  aria-label="更多操作"
                  data-testid="task-more-actions"
                />
              </template>
              <v-list density="compact" min-width="176">
                <v-list-item
                  v-if="task.assetId"
                  prepend-icon="mdi-pencil-outline"
                  :disabled="!asset || contentVersionUnavailable"
                  @click="handleOpenEditDialog"
                >
                  <v-list-item-title>{{ t('assetDetail.editAsset') }}</v-list-item-title>
                </v-list-item>
                <v-list-item
                  v-if="task.assetId"
                  prepend-icon="mdi-magnify"
                  @click="showSearchPanel = true"
                >
                  <v-list-item-title>{{ t('scrape.searchMetadata') }}</v-list-item-title>
                </v-list-item>
                <v-list-item
                  v-if="task.status !== 'PENDING_ARBITRATION' && !isFailedRetryable"
                  prepend-icon="mdi-refresh"
                  :disabled="task.status === 'RUNNING' || task.resumeQueued === true || Boolean(keepOldPendingDisplay)"
                  @click="doRetry"
                >
                  <v-list-item-title>{{ t(isTerminalRestartable ? 'processingActions.restart' : 'common.retry') }}</v-list-item-title>
                </v-list-item>
                <v-list-item
                  prepend-icon="mdi-text-box-outline"
                  @click="studioFlowRef?.openLogs()"
                >
                  <v-list-item-title>查看运行日志</v-list-item-title>
                </v-list-item>
                <v-divider class="my-1" />
                <v-list-item
                  prepend-icon="mdi-delete-outline"
                  base-color="error"
                  :disabled="deleting"
                  data-testid="task-delete-action"
                  @click="deleteDialog = true"
                >
                  <v-list-item-title>{{ t('common.delete') }}</v-list-item-title>
                </v-list-item>
              </v-list>
            </v-menu>
          </div>
        </div>

        <!-- 任务来源一行轻底栏（原文件路径 + 所属作业 + 时间耗时） -->
        <div class="td-source-line">
          <div class="td-meta-item td-meta-path">
            <span class="td-meta-k">{{ t('workshop.filePath') }}</span>
            <PathText v-if="task.filePath" :path="task.filePath" />
            <span v-else class="td-meta-v is-muted">-</span>
          </div>
          <div v-if="job" class="td-meta-item">
            <span class="td-meta-k">{{ t('taskDetail.parentJob') }}</span>
            <router-link
              class="td-meta-link"
              :to="{ path: `/workshop/pipeline/jobs/${job.id}`, query: { runId: task.runId || undefined, returnTo: route.fullPath } }"
              :title="job.name || undefined"
            >
              {{ processingRecordTitle(job.name) }}
            </router-link>
          </div>
          <div class="td-meta-item" :title="`${t('common.createdAt')} ${fmt(task.createdAt)} · ${t('common.updatedAt')} ${fmt(task.updatedAt)}`">
            <span class="td-meta-k">时间</span>
            <span class="td-meta-v tabular">
              {{ isCompactTime(task.createdAt) || fmt(task.createdAt) }}
              <template v-if="isCompactTime(task.updatedAt) && isCompactTime(task.updatedAt) !== isCompactTime(task.createdAt)">
                → {{ isCompactTime(task.updatedAt) }}
              </template>
              <span v-if="totalElapsedLabel" class="td-elapsed-tag">· {{ totalElapsedLabel }}</span>
            </span>
          </div>
          <span v-if="workGroupsLoading && !pendingSyncGroup" class="td-sync-loading">
            {{ t('taskNotices.syncLoading') }}
          </span>
        </div>

        <!-- 顶部分隔线：运行中有 OCR 页进度时化作 2px 实时进度条 -->
        <div class="td-hd-divider" :class="{ 'is-running': task.status === 'RUNNING' && ocrProgressPercent !== null }">
          <div
            v-if="task.status === 'RUNNING' && ocrProgressPercent !== null"
            class="td-hd-divider-fill"
            :style="{ width: `${ocrProgressPercent}%` }"
          />
        </div>
      </header>

      <!-- 历史任务（无 organizationOutcome）兜底异常与裁决面板 -->
      <template v-if="!task.organizationOutcome">
        <v-alert v-if="orphanError && task.errorMessage" type="error" variant="tonal" density="compact" class="mb-4" data-testid="task-orphan-error">
          {{ task.errorMessage }}
        </v-alert>
        <p v-if="pendingText" class="td-pending-note mb-3" data-testid="task-pending-summary">{{ pendingText }}</p>
        <AssetDecisionPanel v-if="pendingActive || !task.organizationOutcome" :task-id="task.id" hide-empty @resolved="onAssetDecisionsResolved" />
        <MetadataArbitrationPanel :task-id="task.id" :task-status="pendingActive ? task.status : 'RESOLVED'" :waiting-kind="waitingKind ?? undefined" @resolved="onMetadataDecisionResolved" />
      </template>

      <!-- ====== 横向「本次产出」速览条（紧接头部，下方直接进处理流程） ====== -->
      <section class="td-overview" aria-label="本次产出">
        <div
          class="td-out-strip"
          :class="{ 'is-two': isConvertOnlyTask, 'is-five': !isConvertOnlyTask && outputConvertedFiles.length > 0 }"
          aria-label="本次产出"
        >
          <template v-if="isConvertOnlyTask">
            <div v-for="(cf, idx) in outputConvertedFiles" :key="idx" class="td-out-cell saved-file">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon state="ok" :size="13" />
                  <span>转换产物</span>
                </span>
                <span v-if="cf.size" class="td-out-meta tabular">{{ formatFileSize(cf.size) }}</span>
                <span v-else-if="cf.format" class="td-out-meta">{{ cf.format }}</span>
              </div>
              <PathText :path="cf.path" :node-name="cf.nodeName" />
              <router-link v-if="idx === 0 && savedReaderTarget" :to="savedReaderTarget" class="td-out-link">
                打开阅读器 →
              </router-link>
            </div>
            <div v-if="task.assetId" class="td-out-cell">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon state="ok" :size="13" />
                  <span>关联作品</span>
                </span>
              </div>
              <div class="td-out-v">
                <span>{{ getTitle() }}</span>
                <router-link
                  :to="{ path: `/asset/${task.assetId}`, query: { returnTo: route.fullPath } }"
                  class="td-out-link"
                >
                  查看作品详情 →
                </router-link>
              </div>
            </div>
          </template>

          <template v-else>
            <!-- 1. 书目资料 -->
            <div class="td-out-cell">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon
                    :state="(matchedSources.length || foundSources.length) ? 'ok' : (sourceWaiting || metadataWaiting) ? 'wait' : task.status === 'FAILED' ? 'fail' : 'todo'"
                    :size="13"
                  />
                  <span>书目资料</span>
                </span>
              </div>
              <div class="td-out-v">
                <span v-if="matchedSources.length" data-testid="task-matched-sources">{{ matchedSources.join('、') }}</span>
                <span v-else-if="foundSources.length">{{ foundSources.join('、') }}</span>
                <span v-else-if="sourceWaiting || metadataWaiting" class="is-warn">待确认</span>
                <span v-else class="is-muted">未采用外部书源</span>
              </div>
            </div>

            <!-- 2. 正文入库 -->
            <div class="td-out-cell">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon
                    :state="(savedBodyChapters > 0 || savedReaderTarget) ? 'ok' : task.status === 'RUNNING' ? 'run' : task.status === 'FAILED' ? 'fail' : 'todo'"
                    :size="13"
                  />
                  <span>正文入库</span>
                </span>
              </div>
              <div class="td-out-v">
                <span v-if="savedBodyChapters > 0" data-testid="task-saved-body">{{ savedBodyChapters }} 章</span>
                <span v-else-if="savedReaderTarget">可直接阅读</span>
                <span v-else-if="task.status === 'RUNNING'" class="is-muted">处理中</span>
                <span v-else class="is-muted">未保存</span>
                <router-link v-if="savedReaderTarget" :to="savedReaderTarget" class="td-out-link">
                  打开阅读器 →
                </router-link>
              </div>
            </div>

            <!-- 3. 原件归档 -->
            <div class="td-out-cell" :class="{ 'saved-file': Boolean(outputOriginalFile) }">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon
                    :state="outputOriginalFile ? 'ok' : task.status === 'FAILED' ? 'fail' : 'todo'"
                    :size="13"
                  />
                  <span>原件归档</span>
                </span>
                <span v-if="outputOriginalFile?.size" class="td-out-meta tabular">{{ formatFileSize(outputOriginalFile.size) }}</span>
              </div>
              <PathText
                v-if="outputOriginalFile"
                :path="outputOriginalFile.path"
                :node-name="outputOriginalFile.nodeName"
              />
              <div v-else class="td-out-v"><span class="is-muted">未归档</span></div>
            </div>

            <!-- 3b. 转换文件（若完整整理同时产出转换文件） -->
            <div v-for="(cf, idx) in outputConvertedFiles" :key="`conv-${idx}`" class="td-out-cell saved-file">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon state="ok" :size="13" />
                  <span>转换文件</span>
                </span>
                <span v-if="cf.size" class="td-out-meta tabular">{{ formatFileSize(cf.size) }}</span>
              </div>
              <PathText :path="cf.path" :node-name="cf.nodeName" />
            </div>

            <!-- 4. 作品封面 -->
            <div class="td-out-cell">
              <div class="td-out-k">
                <span class="td-out-k-left">
                  <StatusIcon
                    :state="asset?.coverUrl || outputCoverFile ? (coverFallbackDone ? 'warn' : 'ok') : coverWaiting ? 'wait' : 'todo'"
                    :size="13"
                  />
                  <span>作品封面</span>
                </span>
                <span v-if="coverFallbackDone" class="td-out-meta is-warn">文字封面</span>
                <span v-else-if="asset?.coverUrl || outputCoverFile" class="td-out-meta">已保存</span>
              </div>
              <PathText v-if="outputCoverFile" :path="outputCoverFile.path" />
              <div v-else class="td-out-v">
                <span v-if="coverFallbackDone" class="is-warn">文字封面（已回退）</span>
                <span v-else-if="asset?.coverUrl">已保存</span>
                <span v-else-if="coverWaiting" class="is-warn">待选择</span>
                <span v-else class="is-muted">暂无</span>
              </div>
            </div>
          </template>
        </div>
      </section>

      <!-- ====== 下半区主角：全宽统一「处理流程」 ====== -->
      <div class="td-flow-region">
        <TaskStudioFlow
          ref="studioFlowRef"
          :task="task"
          :awaiting-retry="retryAwaitingStart"
          :display-pages="displayBook?.pages ?? null"
          :saved-reader-target="savedReaderTarget"
          :review-notices="reviewNotices"
          :info-notices="infoNotices"
          :cover-fallback-done="coverFallbackDone"
          :orphan-error="orphanError"
          :pending-sync-group="pendingSyncGroup"
          :comparison-state="comparisonState"
          :old-original-kept="oldOriginalKept"
          :can-keep-old-and-finish="canKeepOldAndFinish"
          :can-continue-saved-keep-old="canContinueSavedKeepOld"
          :can-retry-old-cleanup="canRetryOldCleanup"
          :keeping-old-original="keepingOldOriginal"
          :keep-old-pending-display="keepOldPendingDisplay"
          :keep-old-error="keepOldError"
          :retrying="retrying"
          :source-waiting="sourceWaiting"
          :cover-waiting="coverWaiting"
          :metadata-waiting="metadataWaiting"
          :pending-active="pendingActive"
          :node-attempts="nodeAttempts"
          :node-attempts-loading="nodeAttemptsLoading"
          :node-attempts-error="nodeAttemptsError"
          :return-to-path="route.fullPath"
          @retry="doRetry"
          @keep-old-and-finish="doKeepOldAndFinish"
          @open-search="showSearchPanel = true"
          @open-arbitration="showArbitrationPanel = true"
          @open-reader-page="openReaderAtPage"
          @retry-node-attempts="loadNodeAttempts(task.id)"
        >
          <template #purpose-panel>
            <DocumentPurposePanel
              v-if="pendingActive && task.organizationOutcome?.waiting?.kind === 'DOCUMENT_PURPOSE' && task.organizationOutcome.purposeReview"
              :task-id="task.id"
              :review="task.organizationOutcome.purposeReview"
              @resolved="onMetadataDecisionResolved"
            />
          </template>

          <template #lookup-panels>
            <p v-if="pendingText" class="td-pending-note mb-2" data-testid="task-pending-summary">{{ pendingText }}</p>
            <AssetDecisionPanel
              v-if="pendingActive || !task.organizationOutcome?.waiting?.kind"
              :task-id="task.id"
              hide-empty
              @resolved="onAssetDecisionsResolved"
            />
            <MetadataArbitrationPanel
              :task-id="task.id"
              :task-status="pendingActive ? task.status : 'RESOLVED'"
              :waiting-kind="waitingKind ?? undefined"
              @resolved="onMetadataDecisionResolved"
            />
          </template>

          <template #conflict-panel>
            <TargetConflictPanel
              v-if="pendingActive && task.organizationOutcome?.waiting?.kind === 'TARGET_CONFLICT' && task.organizationOutcome.targetConflictReview"
              :task-id="task.id"
              :review="task.organizationOutcome.targetConflictReview"
              @resolved="onMetadataDecisionResolved"
            />
          </template>
        </TaskStudioFlow>
      </div>
    </template>

    <!-- Edit Dialog -->
    <AssetEditDialog
      @save="handleSaveEdit"
      @reload="reloadTaskEditor"
    />

    <!-- Search & Arbitration Panels -->
    <ScrapeSearchPanel
      v-model:show="showSearchPanel"
      v-model:show-arbitration="showArbitrationPanel"
      :task-id="task?.id"
      :asset-id="task?.assetId ?? undefined"
      :content-version-id="contentVersionId"
      :asset-title="getTitle()"
      :author-str="authorStr"
      :task-status="task?.status"
      :last-completed-node="task?.lastCompletedNode"
      :scrape-status="task?.scrapeStatus ?? undefined"
      @applied="onSearchApplied"
      @decision-submitted="onDecisionSubmitted"
    />

    <!-- Delete & Reprocess Dialogs -->
    <RecordDeletionDialog
      v-model="deleteDialog"
      kind="task"
      :record-id="route.params.id as string"
      @completed="afterRecordDeletion"
    />
    <ReprocessDialog
      v-model="reprocessDialog"
      kind="task"
      :record-id="route.params.id as string"
      @submitted="onReprocessed"
    />
  </div>
</template>

<style scoped>
.td-page {
  width: 100%;
  max-width: 100%;
  height: 100%;
  overflow-y: auto;
  overflow-x: hidden;
  padding: 18px 28px 36px;
}

/* ====== 顶部栏 ====== */
.td-topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 18px;
}
.td-crumb-group {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}
.td-back {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border-radius: var(--radius-sm, 6px);
  border: 1px solid rgb(var(--v-theme-border-color));
  background: rgb(var(--v-theme-surface));
  color: rgb(var(--v-theme-on-surface));
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
  transition: background-color .14s, border-color .14s;
}
.td-back:hover {
  background: rgb(var(--v-theme-surface-variant));
  border-color: rgba(var(--v-theme-on-surface), .24);
}
.td-back-text { white-space: nowrap; }
.td-back-dest {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 12px;
}
.td-back-dest::before { content: '·'; margin-right: 4px; }

.td-trail {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: rgb(var(--v-theme-on-surface-variant));
  min-width: 0;
}
.td-trail-link {
  border: 0;
  background: none;
  padding: 0;
  font: inherit;
  color: inherit;
  cursor: pointer;
  transition: color .14s;
}
.td-trail-link:hover { color: rgb(var(--v-theme-on-surface)); }
.td-trail-sep { opacity: .35; }
.td-trail-mid {
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.td-trail-cur {
  color: rgb(var(--v-theme-on-surface));
  font-weight: 500;
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.td-nav-group {
  display: flex;
  align-items: center;
  gap: 8px;
}
.td-pager {
  display: inline-flex;
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: var(--radius-sm, 6px);
  overflow: hidden;
}
.td-pager-btn {
  width: 28px;
  height: 26px;
  display: grid;
  place-items: center;
  border: 0;
  background: rgb(var(--v-theme-surface));
  color: rgb(var(--v-theme-on-surface-variant));
  cursor: pointer;
  transition: background-color .14s, color .14s;
}
.td-pager-btn + .td-pager-btn {
  border-left: 1px solid rgb(var(--v-theme-border-color));
}
.td-pager-btn:hover:not(:disabled) {
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface));
}
.td-pager-btn:disabled { opacity: .35; cursor: not-allowed; }

/* ====== 空状态 / 404 ====== */
.td-empty-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  max-width: 560px;
  margin: 24px 0;
  padding: 20px;
  border-radius: var(--radius-lg, 12px);
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
}
.td-empty-card h2 { font-size: 16px; font-weight: 600; margin: 2px 0 0; }
.td-empty-card p { margin: 0; font-size: 13.5px; line-height: 1.65; color: rgb(var(--v-theme-on-surface-variant)); }
.td-empty-id { font-size: 12px !important; word-break: break-all; }

/* ====== 无框工作台头部 ====== */
.td-hd {
  margin-bottom: 22px;
}
.td-hd-main {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  padding-bottom: 16px;
}
.td-cover {
  flex-shrink: 0;
  width: 56px;
  height: 80px;
  border-radius: var(--radius-sm, 6px);
  overflow: hidden;
  border: 1px solid rgb(var(--v-theme-border-color));
  box-shadow: 0 2px 8px rgba(0, 0, 0, .14);
}
.td-file-badge {
  flex-shrink: 0;
  width: 46px;
  height: 58px;
  border-radius: var(--radius-md, 8px);
  background: rgba(var(--v-theme-on-surface), .05);
  border: 1px solid rgb(var(--v-theme-border-color));
  color: rgb(var(--v-theme-on-surface-variant));
  display: grid;
  place-items: center;
}
.td-hd-info {
  flex: 1;
  min-width: 0;
}
.td-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.td-title {
  margin: 0;
  font-family: var(--font-sans, system-ui, sans-serif);
  font-size: 20px;
  font-weight: 650;
  line-height: 1.3;
  letter-spacing: -0.015em;
  color: rgb(var(--v-theme-on-surface));
  overflow-wrap: anywhere;
}

/* 状态药丸：成功克制灰绿，异常/运行中才着色 */
.td-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}
.td-status-pill.is-ok {
  background: rgba(var(--v-theme-on-surface), .06);
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-status-pill.is-warn,
.td-status-pill.is-wait {
  background: rgba(var(--v-theme-warning), .14);
  color: rgb(var(--v-theme-warning));
}
.td-status-pill.is-fail {
  background: rgba(var(--v-theme-error), .14);
  color: rgb(var(--v-theme-error));
}
.td-status-pill.is-run {
  background: rgba(var(--v-theme-primary), .14);
  color: rgb(var(--v-theme-primary));
}
.td-status-pill.is-muted {
  background: rgba(var(--v-theme-on-surface), .06);
  color: rgb(var(--v-theme-on-surface-variant));
}

.td-sub-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 0;
  margin-top: 4px;
  font-size: 12.5px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-sub-item + .td-sub-item::before {
  content: '·';
  margin: 0 7px;
  opacity: .5;
}
.td-sub-item.mono {
  font-family: var(--font-mono, monospace);
  font-size: 11.5px;
}

.td-activity-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
  font-size: 13px;
}
.td-activity-text {
  color: rgb(var(--v-theme-on-surface));
  font-weight: 500;
}
.td-pages-badge {
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(var(--v-theme-primary), .12);
  color: rgb(var(--v-theme-primary));
  font-weight: 600;
}
.td-chip {
  font-size: 11.5px;
  padding: 1px 7px;
  border-radius: 999px;
  font-weight: 500;
}
.td-chip.is-muted {
  background: rgba(var(--v-theme-on-surface), .06);
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-chip.is-info {
  background: rgba(var(--v-theme-info), .14);
  color: rgb(var(--v-theme-info));
}

.td-jump-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid transparent;
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color .14s, border-color .14s;
}
.td-jump-chip.is-warn {
  background: rgba(var(--v-theme-warning), .12);
  border-color: rgba(var(--v-theme-warning), .28);
  color: rgb(var(--v-theme-warning));
}
.td-jump-chip.is-warn:hover { background: rgba(var(--v-theme-warning), .2); }
.td-jump-chip.is-muted {
  background: rgba(var(--v-theme-on-surface), .05);
  border-color: rgb(var(--v-theme-border-color));
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-jump-chip.is-muted:hover {
  background: rgba(var(--v-theme-on-surface), .1);
  color: rgb(var(--v-theme-on-surface));
}

.td-hd-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
  flex-wrap: wrap;
}
.td-more-icon-btn {
  border-color: rgb(var(--v-theme-border-color)) !important;
}

/* 顶部分隔线 / 2px OCR 实时进度条 */
.td-hd-divider {
  position: relative;
  height: 1px;
  background: rgb(var(--v-theme-border-color));
  overflow: hidden;
  border-radius: 2px;
}
.td-hd-divider.is-running {
  height: 2px;
  background: rgba(var(--v-theme-primary), .18);
}
.td-hd-divider-fill {
  height: 100%;
  background: rgb(var(--v-theme-primary));
  transition: width .35s ease;
}

.td-pending-note {
  margin: 0;
  font-size: 13px;
  color: rgb(var(--v-theme-warning));
  line-height: 1.6;
}

/* 头部内作品简介（限舒适阅读行宽，与书名/书目属性一体） */
.td-hd-summary {
  margin-top: 8px;
  max-width: 820px;
}

/* 头部底端轻任务来源行 */
.td-source-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 20px;
  padding: 0 0 12px;
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
}

/* ====== 本次产出横向速览条 ====== */
.td-overview {
  margin-bottom: 20px;
}

.td-meta-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  max-width: 100%;
}
.td-meta-path {
  max-width: 480px;
}
.td-meta-k {
  color: rgb(var(--v-theme-on-surface-variant));
  flex-shrink: 0;
  font-size: 12px;
}
.td-meta-v {
  color: rgb(var(--v-theme-on-surface));
  overflow-wrap: anywhere;
}
.td-meta-v.is-muted {
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-meta-link {
  color: rgb(var(--v-theme-primary));
  text-decoration: none;
  font-weight: 500;
}
.td-meta-link:hover { text-decoration: underline; }
.tabular { font-variant-numeric: tabular-nums; }
.td-elapsed-tag {
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 11.5px;
  margin-left: 2px;
}
.td-sync-loading {
  margin: 0;
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
}

.td-summary {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.65;
  color: rgb(var(--v-theme-on-surface-variant));
  white-space: pre-line;
  word-break: break-word;
}
.td-summary.clamped {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.td-summary-toggle {
  margin-top: 2px;
  border: 0;
  background: none;
  padding: 0;
  font-size: 12px;
  color: rgb(var(--v-theme-primary));
  cursor: pointer;
}
.td-summary-toggle:hover { text-decoration: underline; }

/* 横向「本次产出」速览条 */
.td-out-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: var(--radius-lg, 12px);
  background: rgb(var(--v-theme-surface));
  overflow: hidden;
}
.td-out-strip.is-two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.td-out-strip.is-five {
  grid-template-columns: repeat(5, minmax(0, 1fr));
}
.td-out-cell {
  padding: 11px 15px;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.td-out-cell + .td-out-cell {
  border-left: 1px solid rgb(var(--v-theme-border-color));
}
.td-out-k {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 11.5px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-out-k-left {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.td-out-meta {
  font-size: 11.5px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-out-meta.is-warn {
  color: rgb(var(--v-theme-warning));
}
.td-out-v {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  font-size: 13.5px;
  font-weight: 550;
  color: rgb(var(--v-theme-on-surface));
  min-width: 0;
  overflow-wrap: anywhere;
}
.td-out-v .is-muted {
  color: rgb(var(--v-theme-on-surface-variant));
  font-weight: 400;
}
.td-out-v .is-warn {
  color: rgb(var(--v-theme-warning));
}
.td-out-link {
  display: inline-block;
  font-size: 12px;
  font-weight: 500;
  color: rgb(var(--v-theme-primary));
  text-decoration: none;
  white-space: nowrap;
}
.td-out-link:hover { text-decoration: underline; }

/* ====== 下半区主角：处理流程 ====== */
.td-flow-region {
  min-width: 0;
}

/* ====== 响应式断点 ====== */
@media (max-width: 1080px) {
  .td-out-strip,
  .td-out-strip.is-five {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .td-out-cell:nth-child(odd) {
    border-left: 0;
  }
  .td-out-cell:nth-child(n + 3) {
    border-top: 1px solid rgb(var(--v-theme-border-color));
  }
}

@media (max-width: 650px) {
  .td-page { padding: 12px 16px 28px; }
  .td-trail { display: none; }
  .td-hd-main { flex-wrap: wrap; gap: 12px; }
  .td-hd-actions { width: 100%; justify-content: flex-start; }
  .td-title { font-size: 18px; }
  .td-meta-path { max-width: 100%; }
  .td-out-strip,
  .td-out-strip.is-two,
  .td-out-strip.is-five {
    grid-template-columns: 1fr;
  }
  .td-out-cell + .td-out-cell {
    border-left: 0;
    border-top: 1px solid rgb(var(--v-theme-border-color));
  }
  .td-summary-bar {
    flex-direction: column;
    gap: 2px;
  }
}
</style>
