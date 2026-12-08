<script setup lang="ts">
import {processingRecordTitle} from '@/utils/processingRecordTitle'
import {readPageViewState,savePageViewState} from '@/utils/pageViewState'
/**
 * Job 详情 — 三级运行视图（DEV-04）：
 * PipelineJob → PipelineRun（?runId= 选中） → PipelineTask → TaskDetailView。
 * 左侧运行历史；右侧选中 Run 的概览/任务列表/配置快照。
 * 实时更新：WS runStatusChanged/task 事件（按 runId 过滤 + 防抖）+ 活跃 Run 5s 兜底轮询。
 */
import { ref, reactive, computed, nextTick, onMounted, onBeforeUnmount, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import {
  getJob, getJobRuns, getRun, getRunTasks, startJob, continueJob, retryTask,
  deleteJob, stopJob, cancelRun,
} from '../../api/endpoints'
import { usePipelineWs, type WsEvent } from '@/composables/usePipelineWs'
import { onConnectionChange } from '@/composables/useStompClient'
import { useToast } from '@/composables/useToast'
import { classifyReadFailure, extractApiError, isRunMissingOrWrongJob } from '@/utils/apiError'
import { formatDate as formatDateUtil } from '../../utils/format'
import { getTaskStatusConfig, getRunStatusConfig, isRunActive } from '@/constants/status'
import type { CancelRunResponse, PipelineJob, PipelineRun, PipelineRunDetail, PipelineRunStatus, PipelineTask, PipelineTaskListItem } from '../../api/types'
import { isRunStatus } from '../../api/types'
import RunHistoryPanel from '../../components/pipeline/RunHistoryPanel.vue'
import RunOverviewPanel from '../../components/pipeline/RunOverviewPanel.vue'
import RunTaskTable from '../../components/pipeline/RunTaskTable.vue'
import RunCancelConfirmDialog from '../../components/pipeline/RunCancelConfirmDialog.vue'
import { navigatePageReturn, validReturnPath, processingReturnPath } from '../../composables/usePageReturn'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const jobId = route.params.id as string
const { toast } = useToast()
const { connect: wsConnect, disconnect: wsDisconnect } = usePipelineWs()

const jobsReturnTo = computed(() => {
  const raw = route.query.returnTo
  const target=processingReturnPath(router,raw)
  if (target) return target
  return '/workshop/pipeline/jobs'
})
const returnLabel=computed(()=>jobsReturnTo.value.split('?')[0]==='/workshop/files'?t('fileManager.title'):t('processing.title'))

function backToJobs() {
  navigatePageReturn(router, jobsReturnTo.value)
}

// ==================== 状态 ====================
const pageRef = ref<HTMLElement | null>(null)
const job = ref<PipelineJob | null>(null)
const jobLoading = ref(true)
const jobNotFound = ref(false)
const jobError = ref('')

const runs = ref<PipelineRun[]>([])
const runsTotal = ref(0)
const runsPage = ref(1)
const runsPageSize = 20
const runsLoading = ref(false)
const runsError = ref('')

const selectedRunId = ref<string | null>(null)
const selectedRun = ref<PipelineRun | PipelineRunDetail | null>(null)
const runDetailLoading = ref(false)
const runDetailError = ref('')
/** 后台刷新（轮询/重连/事件）失败时的提示：保留已有内容，不卸载统计与文件列表。 */
const backgroundErrors = reactive({ detail: '', tasks: '', history: '' })
const backgroundError = computed(() => backgroundErrors.detail || backgroundErrors.tasks || backgroundErrors.history)

const runTasks = ref<PipelineTask[]>([])
const runTasksTotal = ref(0)
const runTasksPage = ref(1)
const runTasksPageSize = ref(50)
const runTasksLoading = ref(false)
const runTasksError = ref('')
const runTaskFilters = ref({search:'',status:''})
const taskSection=ref<HTMLElement|null>(null)
let pendingScrollRestore: number | null = null
function focusFiles(status:string){
  runTaskFilters.value={search:'',status};runTasksPage.value=1;void loadRunTasks()
  taskSection.value?.scrollIntoView({block:'start'})
  taskSection.value?.focus({preventScroll:true})
}
watch([runTasksPage,runTasksPageSize,runTaskFilters],()=>{
  if(selectedRunId.value)savePageViewState(`run:${jobId}:${selectedRunId.value}`,{page:runTasksPage.value,pageSize:runTasksPageSize.value,...runTaskFilters.value,scrollTop:pageRef.value?.scrollTop??0})
},{deep:true})

const actionLoading = ref('')
const retryingTaskId = ref('')

// 取消 Run（DEV-06D.2）：确认对话框 + 请求状态 + 对话框内错误
const cancelDialogOpen = ref(false)
const cancelLoading = ref(false)
const cancelError = ref('')

// 竞态防护：请求序号（晚返回的旧请求不得覆盖新 Run 数据）
let detailSeq = 0
let tasksSeq = 0
let runsSeq = 0
// 防抖/轮询句柄
let nodeLogDebounceTimer: ReturnType<typeof setTimeout> | null = null
let pollTimer: ReturnType<typeof setInterval> | null = null
let connectionUnsub: (() => void) | null = null

const isLatestRunSelected = computed(() => {
  if (!runs.value.length || !selectedRunId.value) return false
  return runs.value[0].id === selectedRunId.value
})

const canContinue = computed(() =>
  isLatestRunSelected.value
  && selectedRun.value?.status === 'FAILED'
  && !runService_hasActiveRun(),
)
// Job 兼容投影可能滞后；活跃判断以历史列表中是否有 QUEUED/RUNNING Run 为准
function runService_hasActiveRun(): boolean {
  return runs.value.some(r => isRunActive(r.status))
}

function sc(s: string) { return getTaskStatusConfig(s) }
function fmt(d: string) { return formatDateUtil(d, 'full') }

/** WsEvent.data 类型守卫：安全提取 nodeLabel/nodeName（data 为 unknown） */
function nodeLabelFromData(data: unknown): string | null {
  if (data && typeof data === 'object') {
    const d = data as { nodeLabel?: unknown; nodeName?: unknown }
    if (typeof d.nodeLabel === 'string' && d.nodeLabel) return d.nodeLabel
    if (typeof d.nodeName === 'string' && d.nodeName) return d.nodeName
  }
  return null
}

// ==================== 数据加载 ====================

async function loadJob(): Promise<boolean> {
  jobLoading.value = true
  jobNotFound.value = false
  jobError.value = ''
  try {
    const jobRes = await getJob(jobId)
    job.value = jobRes.data
    return true
  } catch (e: unknown) {
    const failure = classifyReadFailure(e, t, 'processing.loadFailed')
    if (failure.notFound) jobNotFound.value = true
    else jobError.value = failure.message
    return false
  } finally {
    jobLoading.value = false
  }
}

async function retryLoadJob() {
  if (!await loadJob()) return
  await loadRuns(1)
  await router.isReady()
  await resolveInitialRun()
  connectWs()
}

/**
 * 运行历史列表。background=true（轮询/重连/事件）时不打开 loading、失败保留已有历史与分页，
 * 避免左栏统计在每次后台刷新时被换成进度条或错误条。
 */
async function loadRuns(page = runsPage.value, background = false) {
  if (background && runsLoading.value) return
  const seq = ++runsSeq
  if (!background) {
    runsLoading.value = true
    runsError.value = ''
  }
  try {
    const { data } = await getJobRuns(jobId, page, runsPageSize)
    if (seq !== runsSeq) return
    runs.value = data.items || []
    runsTotal.value = data.total || 0
    runsPage.value = page
    runsError.value = ''
    backgroundErrors.history = ''
  } catch (e: unknown) {
    if (seq !== runsSeq) return
    if (background && runs.value.length) {
      backgroundErrors.history = classifyReadFailure(e, t, 'run.loadFailed').message
      return
    }
    runsError.value = classifyReadFailure(e, t, 'run.loadFailed').message
  } finally {
    if (seq === runsSeq && !background) runsLoading.value = false
  }
}

async function fallbackToLatestRun() {
  toast.warning(t('run.invalidRunId'))
  if (runs.value.length) {
    await selectRun(runs.value[0], { urlMode: 'replace' })
  } else {
    selectedRunId.value = null
    selectedRun.value = null
    runDetailError.value = ''
    const query = { ...route.query }
    delete query.runId
    router.replace({ query })
  }
}

/**
 * 加载 Run 详情 — seq 防竞态；仅 404 或归属不符才回退，其余保留当前 runId 并支持原地重试。
 * background=true 用于 5 秒轮询、重连和事件刷新：不打开 detailLoading，不清空错误，
 * 失败时保留已有统计与文件列表，只在原地给一句「后台刷新失败」，避免左栏被摘掉再挂回。
 */
async function loadRunDetail(runId: string, background = false) {
  if (background && runDetailLoading.value) return
  const seq = ++detailSeq
  if (!background) {
    runDetailLoading.value = true
    runDetailError.value = ''
  }
  try {
    const { data } = await getRun(runId)
    if (seq !== detailSeq) return // 旧请求晚返回，丢弃
    // 迟到响应不得覆盖已切换的新运行
    if (selectedRunId.value !== runId) return
    if (data.jobId && data.jobId !== jobId) {
      await fallbackToLatestRun()
      return
    }
    selectedRun.value = data
    runDetailError.value = ''
    backgroundErrors.detail = ''
    // A terminal notification can arrive before its DB transaction commits.
    // If the immediate reload still reads an active state, re-arm the fallback
    // poll instead of leaving the panel stuck after the notification stopped it.
    if (selectedRunId.value === runId) {
      if (isRunActive(data.status)) startPolling()
      else stopPolling()
    }
  } catch (e: unknown) {
    if (seq !== detailSeq || selectedRunId.value !== runId) return
    const failure = classifyReadFailure(e, t, 'run.overviewLoadFailed')
    if (isRunMissingOrWrongJob(failure.status, false) && selectedRunId.value === runId && !runs.value.some(r => r.id === runId)) {
      await fallbackToLatestRun()
      return
    }
    if (background) {
      // 暂时读不到：保留当前概览（含统计、诊断展开和运行选择），可原地重试。
      backgroundErrors.detail = failure.message
    } else if (!selectedRun.value || selectedRun.value.id !== runId) {
      runDetailError.value = failure.message
    } else {
      backgroundErrors.detail = failure.message
    }
  } finally {
    if (seq === detailSeq && !background) runDetailLoading.value = false
  }
}

async function retryRunDetail() {
  const runId = selectedRunId.value
  if (!runId) return
  if (backgroundError.value) {
    const jobs: Promise<void>[] = []
    if (backgroundErrors.detail) jobs.push(loadRunDetail(runId, true))
    if (backgroundErrors.tasks) jobs.push(loadRunTasks(true))
    if (backgroundErrors.history) jobs.push(loadRuns(runsPage.value, true))
    await Promise.all(jobs)
    return
  }
  const jobs: Promise<void>[] = [loadRunDetail(runId)]
  if (runsError.value) jobs.push(loadRuns(runsPage.value))
  if (runTasksError.value) jobs.push(loadRunTasks())
  await Promise.all(jobs)
}

/**
 * 加载选中 Run 的 Task 列表 — seq 防竞态。
 * background=true（轮询/事件/重连）时不打开 loading、不清空错误，失败保留已有列表、筛选与分页，
 * 只有真正首次读取才展示错误条。
 */
async function loadRunTasks(background = false) {
  if (!selectedRunId.value || (background && runTasksLoading.value)) return
  const seq = ++tasksSeq
  const runId = selectedRunId.value
  if (!background) {
    runTasksLoading.value = true
    runTasksError.value = ''
  }
  try {
    const { data } = await getRunTasks(runId, runTasksPage.value, runTasksPageSize.value, runTaskFilters.value)
    if (seq !== tasksSeq || selectedRunId.value !== runId) return
    runTasks.value = data.items || []
    runTasksTotal.value = data.total || 0
    runTasksError.value = ''
    backgroundErrors.tasks = ''
    const lastPage=Math.max(1,Math.ceil(runTasksTotal.value/runTasksPageSize.value))
    if(runTasksPage.value>lastPage){runTasksPage.value=lastPage;return await loadRunTasks(background)}
    if (pendingScrollRestore && pendingScrollRestore > 0) {
      const targetScroll = pendingScrollRestore
      pendingScrollRestore = null
      void nextTick(() => {
        requestAnimationFrame(() => {
          if (pageRef.value) pageRef.value.scrollTop = targetScroll
        })
      })
    }
  } catch (e: unknown) {
    if (seq !== tasksSeq || selectedRunId.value !== runId) return
    if (background) {
      // 后台刷新失败：保留当前文件列表与操作，只提示一次可在原地重试。
      backgroundErrors.tasks = classifyReadFailure(e, t, 'processing.loadFailed').message
      return
    }
    runTasksError.value = classifyReadFailure(e, t, 'processing.loadFailed').message
  } finally {
    if (seq === tasksSeq && !background) runTasksLoading.value = false
  }
}
async function refreshWarningState(){
 const runId=selectedRunId.value
 if(runId)await Promise.all([loadRunTasks(true),loadRunDetail(runId,true),loadRuns(runsPage.value,true)])
}

// ==================== Run 选择与 URL 同步 ====================

/** URL 写入模式：replace=自动写入/纠正 URL（默认选中、非法回退），不新增历史；
 *  push=用户主动导航（点击 Run、start 进入新 Run），新增可返回的历史条目；
 *  none=URL 已正确（直连合法 runId、Back/Forward 恢复、continue/retry 刷新），不重复写入。 */
type UrlMode = 'replace' | 'push' | 'none'

function writeRunIdToQueryMode(runId: string, mode: UrlMode) {
  if (mode === 'none') return
  const query = { ...route.query, runId }
  // push 显式携带 path + force，确保 Vue Router 对同 path 仅 query 变化也产生新历史条目
  if (mode === 'push') {
    router.push({ path: route.path, query, force: true })
  } else {
    router.replace({ path: route.path, query })
  }
}

/**
 * 选中 Run（DEV-04.1）：重置 Task 分页/筛选 → 并行加载详情与任务 → 同步 URL → 维护轮询。
 * forceReload=true 时即使 ID 未变化也强制重载（continue/retry/内部刷新场景）。
 * @param urlMode replace=自动写入/纠正 URL（默认选中最新 Run、非法 runId 回退），不新增历史；
 *                push=用户主动导航（点击另一条 Run、start 成功/503 进入新 Run），新增历史条目；
 *                none=URL 已正确（直连合法 runId、Back/Forward 恢复、continue/retry 刷新），不重复写入。
 */
function restoreRunTaskState(runId: string, initialStatus?: string) {
  const saved = readPageViewState(`run:${jobId}:${runId}`)
  const savedSize = saved.pageSize
  runTasksPageSize.value = savedSize === 20 || savedSize === 100 ? savedSize : 50
  if (initialStatus) {
    runTasksPage.value = 1
    runTaskFilters.value = { search: '', status: initialStatus }
    pendingScrollRestore = null
    return
  }
  runTasksPage.value = typeof saved.page === 'number' && Number.isInteger(saved.page) && saved.page > 0 && saved.page <= 100000 ? saved.page : 1
  runTaskFilters.value = {
    search: typeof saved.search === 'string' ? saved.search : '',
    status: typeof saved.status === 'string' ? saved.status : '',
  }
  pendingScrollRestore = typeof saved.scrollTop === 'number' && Number.isFinite(saved.scrollTop) && saved.scrollTop > 0 ? saved.scrollTop : null
}

async function selectRun(
  run: PipelineRun | { id: string },
  opts: { urlMode?: UrlMode; forceReload?: boolean; preloadedRun?: PipelineRunDetail; initialStatus?: string } = {},
) {
  const runId = run.id
  if (selectedRunId.value === runId && !opts.forceReload && !opts.preloadedRun) return
  const isNewSelection = selectedRunId.value !== runId
  selectedRunId.value = runId
  if (isNewSelection) {
    backgroundErrors.detail = ''
    backgroundErrors.tasks = ''
  }
  if (isNewSelection || opts.initialStatus) {
    restoreRunTaskState(runId, opts.initialStatus)
  }
  const resolvedMode = opts.urlMode ?? (isNewSelection ? 'push' : 'none')
  writeRunIdToQueryMode(runId, resolvedMode)

  stopPolling()
  if (opts.preloadedRun) {
    selectedRun.value = opts.preloadedRun
    runDetailError.value = ''
    runDetailLoading.value = false
    await loadRunTasks()
  } else {
    // 先用列表项填充概览（秒开），详情请求回来后覆盖（含快照）
    const listItem = runs.value.find(r => r.id === runId)
    selectedRun.value = listItem || null
    await Promise.all([loadRunDetail(runId), loadRunTasks()])
  }
  if (selectedRunId.value === runId && isRunActive(selectedRun.value?.status)) startPolling()
  if (opts.initialStatus) {
    void nextTick(() => {
      taskSection.value?.scrollIntoView({ block: 'start' })
      taskSection.value?.focus({ preventScroll: true })
    })
  }
}

/**
 * 打开指定历史运行（B03）：
 * - 确认不存在（404）或归属不符（jobId !== 当前批次）才提示并回退到最新运行；
 * - 鉴权/限流/服务异常/网络失败时保留当前 runId 与 URL，展示具体原因和原地重试，并独立加载文件列表。
 */
async function openSpecifiedRun(targetRunId: string, initialStatus = ''): Promise<boolean> {
  try {
    const { data } = await getRun(targetRunId)
    if (isRunMissingOrWrongJob(200, data.jobId !== jobId)) {
      await fallbackToLatestRun()
      return true
    }
    await selectRun(data, { urlMode: 'none', preloadedRun: data, initialStatus })
    return true
  } catch (e: unknown) {
    const failure = classifyReadFailure(e, t, 'run.overviewLoadFailed')
    if (isRunMissingOrWrongJob(failure.status, false)) {
      await fallbackToLatestRun()
      return true
    }
    // 暂时无法读取：保留选中的历史运行与 URL，不误报不存在、不静默回退；文件列表仍独立加载
    selectedRunId.value = targetRunId
    selectedRun.value = runs.value.find(r => r.id === targetRunId) ?? null
    restoreRunTaskState(targetRunId, initialStatus)
    stopPolling()
    runDetailLoading.value = false
    runDetailError.value = failure.message
    await loadRunTasks()
    if (initialStatus) {
      void nextTick(() => {
        taskSection.value?.scrollIntoView({ block: 'start' })
        taskSection.value?.focus({ preventScroll: true })
      })
    }
    return true
  }
}

/** URL 带 runId 时校验合法性；仅确认不存在或跨 Job 时回退最新 Run */
async function resolveInitialRun(): Promise<boolean> {
  const queryRunId = typeof route.query.runId === 'string' && route.query.runId ? route.query.runId : undefined
  const initialStatus = typeof route.query.status === 'string' && route.query.status ? route.query.status : ''
  if (queryRunId) {
    return await openSpecifiedRun(queryRunId, initialStatus)
  }
  // URL 无 runId：默认选中最新 Run（replace，避免在历史中留下额外的无参数 Job 页面）
  if (runs.value.length) {
    await selectRun(runs.value[0], { urlMode: 'replace', initialStatus })
    return true
  }
  return false
}

// ==================== 操作（start/continue/retry/stop/delete） ====================

async function doStartNewRun() {
  actionLoading.value = 'start'
  try {
    const { data } = await startJob(jobId)
    toast.success(t('run.newRunStarted'))
    runsPage.value = 1
    await loadRuns(1)
    // 自动选中响应中的真实新 Run（用户主动 start → push，产生可返回的历史记录）
    const newRun = runs.value.find(r => r.id === data.runId)
    if (newRun) await selectRun(newRun, { urlMode: 'push' })
    else await selectRun({ id: data.runId }, { urlMode: 'push', forceReload: true })
  } catch (e: unknown) {
    const err = extractApiError(e, t('common.failed'))
    if (err.status === 409) toast.warning(err.message || t('run.runConflict'))
    else if (err.status === 503) {
      toast.error(err.message || t('run.dispatchRejected'))
      // 加载历史第 1 页；响应带 runId 时即使不在当前列表也直接选中并加载详情
      // （start 被拒但已落库的 Run → push，用户主动触发的导航）
      await loadRuns(1)
      if (err.runId) {
        const failedRun = runs.value.find(r => r.id === err.runId)
        if (failedRun) await selectRun(failedRun, { urlMode: 'push' })
        else await selectRun({ id: err.runId }, { urlMode: 'push', forceReload: true })
      }
    } else toast.error(err.message)
  } finally { actionLoading.value = '' }
}

async function doContinueFailedRun() {
  actionLoading.value = 'continue'
  try {
    const { data } = await continueJob(jobId)
    // 继续运行不新建 Run：保持选中原 Run ID，强制重载详情/任务/历史并启动轮询
    await selectRun({ id: data.runId }, { urlMode: 'none', forceReload: true })
    await loadRuns(runsPage.value)
  } catch (e: unknown) {
    const err = extractApiError(e, t('common.failed'))
    if (err.status === 409) toast.warning(err.message || t('run.runConflict'))
    else if (err.status === 503) {
      // 503：后端已把 Run/Task 落库为 FAILED —— 重载详情与历史展示真实状态
      toast.error(err.message || t('run.dispatchRejected'))
      await Promise.all([
        selectedRunId.value ? loadRunDetail(selectedRunId.value) : Promise.resolve(),
        loadRuns(runsPage.value),
      ])
    } else toast.error(err.message)
  } finally { actionLoading.value = '' }
}

async function doRetryTask(taskId: string) {
  retryingTaskId.value = taskId
  try {
    const res = await retryTask(taskId)
    const body = res.data as { queued?: boolean; message?: string } | undefined
    if (body?.queued) {
      toast.info(body.message || t('run.status.QUEUED_RESUME'))
      await loadRunTasks()
      return
    }
    // retry 后强制重载当前 Run 详情/任务/历史（后端已激活 Run → RUNNING，启动轮询）
    await selectRun({ id: selectedRunId.value! }, { urlMode: 'none', forceReload: true })
    await loadRuns(runsPage.value)
  } catch (e: unknown) {
    const err = extractApiError(e, t('common.failed'))
    if (err.status === 503) {
      // 503：Run/Task 已由后端落库为 FAILED —— 重载展示真实状态
      toast.error(err.message || t('run.dispatchRejected'))
      await Promise.all([
        selectedRunId.value ? loadRunDetail(selectedRunId.value) : Promise.resolve(),
        loadRuns(runsPage.value),
      ])
    } else toast.error(err.message)
  } finally { retryingTaskId.value = '' }
}

async function doStop() {
  actionLoading.value = 'stop'
  try { await stopJob(jobId); await loadRuns(runsPage.value) }
  finally { actionLoading.value = '' }
}

// ==================== 取消当前 Run（DEV-06D.2） ====================

function openCancelDialog() {
  cancelError.value = ''
  cancelDialogOpen.value = true
}

/**
 * 取消响应落地：立即按响应刷新历史项与选中详情；不写 URL、不新增历史条目。
 * 只操作响应对应 runId 的数据 —— 用户已切换 Run 时仅更新历史项，不触碰新选中 Run。
 */
async function applyCancelSuccess(runId: string, data: CancelRunResponse) {
  const item = runs.value.find(r => r.id === runId)
  if (item) {
    item.status = data.status
    item.cancelRequestedAt = data.cancelRequestedAt
    if (data.finishedAt) item.finishedAt = data.finishedAt
  }
  const stillSelected = runId === selectedRunId.value
  if (stillSelected && selectedRun.value && selectedRun.value.id === runId) {
    selectedRun.value.status = data.status
    selectedRun.value.cancelRequestedAt = data.cancelRequestedAt
    if (data.finishedAt) selectedRun.value.finishedAt = data.finishedAt
  }
  // CANCELLING → 启动/保持兜底轮询；终态且仍是当前选中 → 停轮询
  if (data.status === 'CANCELLING') {
    if (stillSelected) startPolling()
  } else if (!isRunActive(data.status) && stillSelected) {
    stopPolling()
  }
  const reloads: Promise<void>[] = [loadRuns(runsPage.value)]
  if (stillSelected) reloads.push(loadRunDetail(runId), loadRunTasks())
  await Promise.all(reloads)
}

async function confirmCancelRun(reason: string) {
  const runId = selectedRunId.value
  if (!runId || cancelLoading.value) return // 连点只发一次
  cancelLoading.value = true
  cancelError.value = ''
  try {
    // 空原因不发送空字符串；后端 reason ≤500 字符（对话框已硬限制）
    const trimmed = reason.trim()
    const { data } = await cancelRun(runId, trimmed ? { reason: trimmed } : undefined)
    await applyCancelSuccess(runId, data)
    cancelDialogOpen.value = false
    if (data.status === 'CANCELLING') toast.info(data.message || t('run.cancelCancellingToast'))
    else toast.success(data.message || t('run.cancelSuccess'))
  } catch (e: unknown) {
    const err = extractApiError(e, t('run.cancelRequestFailed'))
    if (err.status === 400) {
      // 400（reason 超长等）：对话框保持打开，展示后端消息
      cancelError.value = err.message
    } else if (err.status === 404 || err.status === 409) {
      // 404 / 409：提示并关闭，重读详情/历史，以服务器状态为准
      cancelDialogOpen.value = false
      toast.warning(err.message || t('run.cancelNotPossible'))
      const reloads: Promise<void>[] = [loadRuns(runsPage.value)]
      if (selectedRunId.value) reloads.push(loadRunDetail(selectedRunId.value), loadRunTasks())
      await Promise.all(reloads)
    } else {
      // 网络/5xx：提示失败并重读真实状态，不盲目回滚本地状态
      cancelDialogOpen.value = false
      toast.error(err.message)
      await loadRuns(runsPage.value)
      if (selectedRunId.value) await loadRunDetail(selectedRunId.value)
    }
  } finally { cancelLoading.value = false }
}

async function doDelete() {
  actionLoading.value = 'delete'
  try { await deleteJob(jobId); backToJobs() }
  catch (e: unknown) {
    const err = extractApiError(e, t('common.failed'))
    toast.warning(err.message)
  }
  finally { actionLoading.value = '' }
}

function openTask(task: PipelineTask) {
  if(selectedRunId.value)savePageViewState(`run:${jobId}:${selectedRunId.value}`,{page:runTasksPage.value,pageSize:runTasksPageSize.value,...runTaskFilters.value,scrollTop:pageRef.value?.scrollTop??0})
  // 返回入口携带 jobId/runId，回到原选中的 Run
  router.push({
    path: `/workshop/pipeline/tasks/${task.id}`,
    query: {
      jobId,
      runId: selectedRunId.value || '',
      returnTo: jobsReturnTo.value,
    },
  })
}

// ==================== 实时更新 ====================

/** 节点事件防抖刷新（400ms），避免每条 NodeLog 触发多个 HTTP 请求 */
function debouncedTaskReload() {
  if (nodeLogDebounceTimer) clearTimeout(nodeLogDebounceTimer)
  nodeLogDebounceTimer = setTimeout(() => {
    nodeLogDebounceTimer = null
    if (selectedRunId.value) void loadRunTasks(true)
  }, 400)
}

/** 活跃 Run 的 5s 兜底轮询：全部走后台刷新，不卸载左栏统计与右侧文件列表。 */
function startPolling() {
  if (pollTimer) return
  let pollPending = false
  pollTimer = setInterval(async () => {
    if (pollPending) return
    if (!selectedRunId.value || !isRunActive(selectedRun.value?.status)) { stopPolling(); return }
    const runId = selectedRunId.value
    pollPending = true
    try {
      await Promise.all([loadRunDetail(runId, true), loadRunTasks(true), loadRuns(runsPage.value, true)])
    } finally {
      pollPending = false
    }
    // 轮询期间已切换运行：迟到响应已被 seq 与 runId 双重丢弃，这里不据此停掉新运行的轮询。
    if (selectedRunId.value !== runId) return
    if (!isRunActive(selectedRun.value?.status)) stopPolling()
  }, 5000)
}

function stopPolling() {
  if (pollTimer) { clearInterval(pollTimer); pollTimer = null }
}

function connectWs() {
  wsConnect(`/topic/job/${jobId}`, (event: WsEvent) => {
    // Run 状态事件：精确更新对应历史项
    if (event.type === 'runStatusChanged' && event.runId) {
      const item = runs.value.find(r => r.id === event.runId)
      if (item && isRunStatus(event.status)) {
        item.status = event.status
        item.errorMessage = event.errorMessage || null
        // ★ DEV-06D.2：统一以 isRunActive 判定活跃态 —— CANCELLING 不是终态，
        //   不填 finishedAt（持续时间继续增长），CANCELLED/SUCCESS/FAILED 等才落
        if (!isRunActive(event.status) && !item.finishedAt) {
          item.finishedAt = new Date().toISOString()
        }
      }
      // 当前选中 Run：同步详情
      if (event.runId === selectedRunId.value && selectedRun.value && isRunStatus(event.status)) {
        selectedRun.value.status = event.status as PipelineRunStatus
        if (event.errorMessage) selectedRun.value.errorMessage = event.errorMessage
        // 进入活动状态（QUEUED/RUNNING/CANCELLING 均需）→ 启动兜底轮询
        if (isRunActive(event.status)) startPolling()
      }
      // Run 进入终态（非 QUEUED/RUNNING/CANCELLING）→ 停轮询并重载详情/任务/历史
      if (event.runId === selectedRunId.value && isRunStatus(event.status)
          && !isRunActive(event.status)) {
        stopPolling()
        // 终态刷新同样走后台路径：已有统计、滚动位置和筛选保持原地更新。
        void loadRunDetail(event.runId, true)
        void loadRunTasks(true)
        void loadRuns(runsPage.value, true)
      }
      return
    }
    // Task/节点事件归属（DEV-04.1）：
    // - 有 runId → 严格匹配 selectedRunId，否则忽略；
    // - 无 runId（LEGACY）→ 仅当 taskId 已存在于当前 Run 表格时做本地更新，不触发 HTTP 刷新
    if (event.runId && event.runId !== selectedRunId.value) return
    if (event.type === 'nodeLog' && event.taskId) {
      const task = runTasks.value.find(x => x.id === event.taskId)
      if (!task && !event.runId) return // 无 runId 且不属于当前表格 → 不刷新
      if (task) task.lastCompletedNode = nodeLabelFromData(event.data)
      if (event.runId) debouncedTaskReload() // 有 runId 才允许触发 HTTP 刷新
    } else if (event.type === 'taskStatusChanged' && event.taskId) {
      const task = runTasks.value.find(x => x.id === event.taskId)
      if (task && event.status) task.status = event.status
      if (event.runId) debouncedTaskReload()
    } else if (event.type === 'jobStatusChanged') {
      if (job.value && event.status) job.value.status = event.status
    } else if (event.type === 'logsCleared' && event.taskId) {
      const task = runTasks.value.find(x => x.id === event.taskId)
      if (task) task.lastCompletedNode = t('workshop.waitingForRetry')
    } else if (event.type === 'scrapeStatusChanged' && event.taskId) {
      const task = runTasks.value.find(x => x.id === event.taskId)
      if (task) task.scrapeStatus = event.scrapeStatus || null
    }
  })
}

// ==================== 生命周期 ====================

onMounted(async () => {
  if (!await loadJob()) return
  await loadRuns(1)
  // ★ DEV-04.1：等待 Vue Router 初始导航完成再写 URL，
  //   否则后续 push 会被误判为首导航而使用 replaceState
  await router.isReady()
  await resolveInitialRun()
  connectWs()
  // 断线期间推送不会补发，重连后重读历史、概览与文件列表。
  connectionUnsub = onConnectionChange(connected => {
    if (!connected) return
    // 后台补状态：保留当前概览、滚动、筛选和已展开的诊断。
    void loadRuns(runsPage.value, true)
    const runId = selectedRunId.value
    if (runId) {
      void loadRunDetail(runId, true)
      void loadRunTasks(true)
    }
  })
})

onBeforeUnmount(() => {
  wsDisconnect()
  stopPolling()
  if (connectionUnsub) { connectionUnsub(); connectionUnsub = null }
  if (nodeLogDebounceTimer) clearTimeout(nodeLogDebounceTimer)
})

// URL 查询参数变化（浏览器前进/后退）：同步选中 Run（DEV-04.1）
watch(() => route.query.runId, async (newId) => {
  if (!job.value) return // Job 未加载前由 onMounted 处理
  const target = typeof newId === 'string' && newId ? newId : null

  // 参数被移除（浏览器返回到无参数状态）→ 恢复默认最新 Run（URL 已正确，不重复写入）
  if (!target) {
    if (runs.value.length && selectedRunId.value !== runs.value[0].id) {
      await selectRun(runs.value[0], { urlMode: 'none' })
    }
    return
  }
  if (target === selectedRunId.value) return // selectRun 自己写入的 URL，跳过防循环

  // 当前分页内的 Run
  const inPage = runs.value.find(r => r.id === target)
  if (inPage) {
    await selectRun(inPage, { urlMode: 'none' })
    return
  }
  // 不在当前分页：按 B03 语义加载，仅确认不存在或归属不符才回退
  await openSpecifiedRun(target)
})
</script>

<template>
  <div ref="pageRef" class="jd-page">
    <v-progress-linear v-if="jobLoading && !job" indeterminate color="primary" />

    <!-- Job 404（仅确认 404 不存在） -->
    <div v-if="jobNotFound" class="text-center py-10" data-testid="job-not-found">
      <div class="text-disabled mb-4">{{ t('workshop.notFound') }}</div>
      <v-btn color="primary" variant="tonal" @click="backToJobs">{{ t('processing.title') }}</v-btn>
    </div>

    <!-- Job 读取失败（鉴权/限流/服务异常/网络错误：不误报不存在，原地可重试） -->
    <div v-else-if="jobError" class="jd-card my-4" data-testid="job-load-error">
      <v-alert type="error" variant="tonal" role="alert" class="mb-4">{{ jobError }}</v-alert>
      <div class="d-flex ga-2">
        <v-btn color="primary" variant="tonal" :loading="jobLoading" data-testid="job-load-retry" @click="retryLoadJob">{{ t('common.retry') }}</v-btn>
        <v-btn variant="text" @click="backToJobs">{{ t('processing.title') }}</v-btn>
      </div>
    </div>

    <template v-if="job">
      <v-alert v-if="Array.isArray(job.jobConfigs?.productWarnings) && job.jobConfigs.productWarnings.length" type="warning" variant="tonal" class="ma-4">
        <div v-for="(warning,index) in job.jobConfigs.productWarnings" :key="index">{{ warning }}</div>
      </v-alert>
      <!-- 面包屑 -->
      <div class="page-breadcrumb">
        <button class="breadcrumb-back-btn" :aria-label="t('common.back')" @click="backToJobs">
          <v-icon icon="mdi-chevron-left" size="20" />
        </button>
        <button type="button" class="breadcrumb-item" @click="router.push('/workshop/files')">{{ t('nav.workshop') }}</button>
        <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
        <button type="button" class="breadcrumb-item" @click="backToJobs">{{ returnLabel }}</button>
        <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
        <span class="breadcrumb-current" :title="job.name||undefined">{{ processingRecordTitle(job.name) }}</span>
      </div>

      <!-- Job 标题和操作区 -->
      <div class="jd-card jd-header">
        <div class="jd-header-main">
          <div class="jd-title-line">
            <h1 class="jd-job-title" :title="job.name||undefined">{{ processingRecordTitle(job.name) || t('workshop.untitledJob') }}</h1>
            <span
              v-if="selectedRun"
              class="stb"
              :style="{
                background: getRunStatusConfig(selectedRun.displayStatus||selectedRun.status).hex + '22',
                color: getRunStatusConfig(selectedRun.displayStatus||selectedRun.status).hex,
                borderColor: getRunStatusConfig(selectedRun.displayStatus||selectedRun.status).hex + '44',
              }"
              :title="selectedRun.errorMessage || ''"
            >
              {{ t(`run.status.${selectedRun.displayStatus||selectedRun.status}`) }}
            </span>
          </div>
          <div v-if="job.triggerMode && job.triggerMode !== 'MANUAL'" class="jd-meta-row">
            <span class="text-caption text-disabled">
              {{ { CRON: t('run.trigger.CRON'), INTERVAL: t('run.trigger.INTERVAL'), WATCH: t('run.trigger.WATCH') }[job.triggerMode as string] || job.triggerMode }}
              <template v-if="job.triggerMode === 'CRON'"> · {{ job.cronExpression }}</template>
              <template v-if="job.triggerMode === 'INTERVAL' || job.triggerMode === 'WATCH'"> · {{ job.intervalSeconds }}s</template>
            </span>
          </div>
        </div>
        <div class="jd-header-actions">
          <v-tooltip location="bottom" max-width="340">
            <template #activator="{ props: tipProps }">
              <span v-bind="tipProps">
                <v-btn color="primary" prepend-icon="mdi-play" variant="tonal" size="small"
                  :disabled="runService_hasActiveRun()"
                  :loading="actionLoading === 'start'"
                  :title="runService_hasActiveRun() ? t('run.runConflict') : t('run.startNewScope')"
                  @click="doStartNewRun">
                  {{ t('run.startNew') }}
                </v-btn>
              </span>
            </template>
            {{ runService_hasActiveRun() ? t('run.runConflict') : t('run.startNewScope') }}
          </v-tooltip>
          <v-tooltip location="bottom" max-width="340">
            <template #activator="{ props: tipProps }">
              <span v-bind="tipProps">
                <v-btn color="warning" prepend-icon="mdi-play-circle-outline" variant="tonal" size="small"
                  :disabled="!canContinue" :loading="actionLoading === 'continue'"
                  :title="canContinue ? t('run.continueScope') : t('run.continueHint')"
                  @click="canContinue && doContinueFailedRun()">
                  {{ t('run.continueFailed') }}
                </v-btn>
              </span>
            </template>
            {{ canContinue ? t('run.continueScope') : t('run.continueHint') }}
          </v-tooltip>
          <v-tooltip v-if="job.triggerMode && job.triggerMode !== 'MANUAL'" location="bottom">
            <template #activator="{ props: tipProps }">
              <span v-bind="tipProps">
                <v-btn icon="mdi-stop-circle" size="small" variant="tonal" color="warning"
                  :disabled="job.status !== 'RUNNING'" :loading="actionLoading === 'stop'" @click="doStop" />
              </span>
            </template>
            {{ t('run.stopJobHint') }}
          </v-tooltip>
          <v-tooltip location="bottom" :disabled="!runService_hasActiveRun()">
            <template #activator="{ props: tipProps }">
              <span v-bind="tipProps">
                <v-btn icon="mdi-delete" size="small" variant="tonal" color="error"
                  :aria-label="t('common.delete')"
                  :disabled="runService_hasActiveRun()"
                  :loading="actionLoading === 'delete'" @click="doDelete" />
              </span>
            </template>
            {{ t('run.deleteDisabledActive') }}
          </v-tooltip>
        </div>
      </div>

      <!-- 主体：左运行历史 / 右选中 Run -->
      <div class="jd-body">
        <div class="jd-left">
          <div v-if="selectedRunId" class="jd-card jd-overview-card">
            <RunOverviewPanel
              :job-id="jobId"
              :run="selectedRun" :detail-loading="runDetailLoading" :detail-error="runDetailError"
              :background-error="backgroundError"
              :cancel-loading="cancelLoading"
              @cancel="openCancelDialog"
              @focus-files="focusFiles"
              @retry-detail="retryRunDetail"
            />
          </div>
          <div class="jd-card">
            <RunHistoryPanel
              :runs="runs" :total="runsTotal" :page="runsPage" :page-size="runsPageSize"
              :selected-run-id="selectedRunId" :loading="runsLoading" :error="runsError"
              @select="selectRun" @update:page="(p) => loadRuns(p)" @reload="loadRuns(runsPage)"
            />
          </div>
        </div>

        <div class="jd-right">
          <!-- 空 Run 状态（未选中指定 runId 且无历史运行时才展示） -->
          <div v-if="!runs.length && !runsLoading && !runsError && !selectedRunId" class="jd-card text-center py-10">
            <v-icon icon="mdi-play-box-outline" size="40" class="mb-3" />
            <div class="mb-1">{{ t('run.noRuns') }}</div>
            <div class="text-caption text-disabled mb-4">{{ t('run.noRunsHint') }}</div>
            <v-btn color="primary" variant="tonal" prepend-icon="mdi-play"
              :loading="actionLoading === 'start'" @click="doStartNewRun">
              {{ t('run.startNew') }}
            </v-btn>
          </div>

          <template v-else-if="selectedRunId">
            <!-- Run Task 列表（独立于运行概览展示，概览失败时仍可查看与操作） -->
            <section ref="taskSection" class="jd-card jd-task-card" tabindex="-1" aria-labelledby="run-files-heading">
              <h2 id="run-files-heading" class="jd-section-title">{{t('run.processedFiles')}}</h2>
              <v-alert v-if="runTasksError" type="error" variant="tonal" role="alert" data-testid="run-tasks-error">
                {{ runTasksError }}
                <v-btn variant="text" size="small" data-testid="run-tasks-retry" @click="loadRunTasks()">{{ t('common.retry') }}</v-btn>
              </v-alert>
              <RunTaskTable
                v-show="!runTasksError" :key="selectedRunId"
                :tasks="runTasks" :run-id="selectedRunId" :total="runTasksTotal" :page="runTasksPage" :page-size="runTasksPageSize"
                :loading="runTasksLoading" :filters="runTaskFilters" :retrying-task-id="retryingTaskId"
                :run-status="selectedRun?.status ?? null"
                @update:page="(p) => { runTasksPage = p; loadRunTasks() }"
                @update:page-size="(s) => { runTasksPageSize = s; runTasksPage = 1; loadRunTasks() }"
                @filter="(filters) => { runTaskFilters = filters; runTasksPage = 1; loadRunTasks() }"
                @retry="doRetryTask"
                @warnings-acknowledged="refreshWarningState"
                @open="openTask"
              />
            </section>
          </template>
        </div>
      </div>

      <!-- 取消 Run 确认对话框（DEV-06D.2） -->
      <RunCancelConfirmDialog
        v-model="cancelDialogOpen"
        :loading="cancelLoading"
        :run-id="selectedRunId || ''"
        :run-status="selectedRun?.status ?? null"
        :error="cancelError"
        @confirm="confirmCancelRun"
      />
    </template>
  </div>
</template>

<style scoped>
.jd-page { height: 100%; overflow: auto; padding: 16px 24px 24px; background: rgb(var(--v-theme-background)); }

.page-breadcrumb {
  display: flex; align-items: center; gap: 6px; margin-bottom: 16px;
  font-size: 13px; color: rgb(var(--v-theme-on-surface-variant));
}
.breadcrumb-back-btn {
  width: 32px; height: 32px; border-radius: 8px;
  background: rgb(var(--v-theme-surface-variant));
  border: 1px solid rgb(var(--v-theme-border-color));
  display: flex; align-items: center; justify-content: center;
  color: rgb(var(--v-theme-on-surface)); transition: all 0.2s;
  margin-right: 4px; cursor: pointer;
}
.breadcrumb-back-btn:hover { background: rgb(var(--v-theme-surface)); color: rgb(var(--v-theme-on-background)); }
.breadcrumb-item { cursor: pointer; transition: color 0.2s; background:none;border:0;padding:0;color:inherit;font:inherit;white-space:nowrap; }
.breadcrumb-item:hover { color: rgb(var(--v-theme-on-background)); }
.breadcrumb-sep { opacity: 0.35; }
.breadcrumb-current {
  color: rgb(var(--v-theme-on-background)); font-weight: 500;
  max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}

.jd-body { display:grid;grid-template-columns:272px minmax(0,1fr);gap:16px;align-items:start;margin-top:16px }
.jd-left { display:flex;flex-direction:column;gap:14px;min-width:0 }
.jd-right {min-width:0;display:flex;flex-direction:column;gap:14px}
@media(max-width:1000px){.jd-body{grid-template-columns:minmax(0,1fr)}.jd-left{order:2}.jd-right{order:1}}
.jd-overview-card,.jd-task-card{min-width:0}.jd-task-card{scroll-margin-block:16px}.jd-task-card:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:3px}.jd-section-title{font-family:inherit;font-size:15px;font-weight:600;margin:0 0 12px;color:rgb(var(--v-theme-on-surface))}

.jd-card {
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: 12px;
  padding: 18px 20px;
}

.jd-header { display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; padding: 14px 20px; }
.jd-header-main { min-width: 0; }
.jd-title-line { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.jd-header-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.jd-job-title { font-family: inherit; font-size: 20px; font-weight: 600; margin: 0; line-height: 1.3; overflow-wrap:anywhere; }
@media(max-width:650px){.jd-page{padding:16px}.jd-card{padding:16px;border-radius:12px}.jd-body{gap:14px}.breadcrumb-current{min-width:0;flex:1;max-width:none}}
.jd-meta-row { display: flex; align-items: center; gap: 8px; margin-top: 6px; font-size: 12px; }
.jd-error {
  font-size: 12px; color: rgb(var(--v-theme-error)); margin-top: 8px;
  padding: 6px 10px; background: rgba(var(--v-theme-error), 0.08);
  border-radius: 6px; word-break: break-all;
}

.stb {
  display: inline-flex; align-items: center; font-size: 11px; font-weight: 600;
  padding: 2px 8px; border-radius: 5px; border: 1px solid transparent;
  white-space: nowrap; cursor: default; line-height: 1.4;
}
.stb[title]:hover { cursor: help; }
</style>
