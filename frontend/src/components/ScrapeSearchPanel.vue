<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import InternetMetadataReviewPanel from './workshop/InternetMetadataReviewPanel.vue'
import BookSearchPublication from './BookSearchPublication.vue'
import MetadataAdoptionCompareDialog from './MetadataAdoptionCompareDialog.vue'
import { extractApiError, metadataSourceErrorKey, safeApiMessage } from '@/utils/apiError'
import { useI18n } from 'vue-i18n'
import { scrapeSearch, scrapeHybridSearch, scrapeArbitrationContext, scrapeResume, scrapeSources, scrapeApply, scrapeSourceArbitrations, scrapeSkipSource, getBookContentVersions, getAssetDetail, adoptBookMetadata, type MetadataAdoptionResult } from '@/api/endpoints'
import type { SourceArbitrationRowDto } from '@/api/endpoints'
import type { HybridSearchSourceOutcome, CheckedSourceSummary } from '@/api/types'
import { derivePanelState, skipCurrentThenResumeSteps, skipAllSteps, isConflict, type ArbitrationStep, type SourceArbitrationPanelState } from '@/utils/sourceArbitration'

/**
 * 来源裁决命令执行器。skip 命令由后端在事务提交后派发唯一一次 resume；
 * 此处绝不能重复调用 /resume。返回值：本次裁决是否以 202 排队续跑收尾
 * （FIX-01 三段：Run 仍活跃时决策已保存、执行结束由收割自动接手）。
 */
async function runArbitrationSteps(steps: ArbitrationStep[]): Promise<boolean> {
  if (!props.taskId) return false
  let queued = false
  for (const step of steps) {
    if (step.kind === 'skip-current') {
      const { data } = await scrapeSkipSource(props.taskId, {
        source: step.source,
        skipAll: false,
        dispatchMode: step.dispatchMode,
        expectedDecisionId: pendingDecisionId.value,
      })
      queued = queued || data?.queued === true
    } else if (step.kind === 'skip-all') {
      const { data } = await scrapeSkipSource(props.taskId, { skipAll: true, dispatchMode: step.dispatchMode, expectedDecisionId: pendingDecisionId.value })
      queued = queued || data?.queued === true
    }
  }
  return queued
}
import type { ScrapeSource, ScrapeSearchResult } from '@/api/types'
import { useToast } from '@/composables/useToast'
import {sourceLabel} from '@/utils/bookSourcePresentation'
import {bookSearchSeed} from '@/utils/bookSearchSeed'

const { t } = useI18n()

const props = defineProps<{
  taskId: string | undefined
  assetId: string | undefined
  contentVersionId?: string | null
  /** Pre-filled title */
  assetTitle?: string
  /** Pre-filled author string */
  authorStr?: string
  /** Current task status — used to decide if resume is needed after apply */
  taskStatus?: string
  lastCompletedNode?: string | null
  scrapeStatus?: string
}>()

const emit = defineEmits<{
  /** Emitted after a search result is applied and task data should be reloaded */
  applied: [result?: MetadataAdoptionResult]
  /** B04: emitted when a task arbitration decision is accepted by backend (immediate submitted/queued feedback) */
  'decision-submitted': [payload: { queued: boolean }]
}>()

const { toast } = useToast()
const readableSource=(source:string)=>searchSources.value.find(s=>s.source===source)?.label||sourceLabel(source)

// === Search state ===
const dialog = defineModel<boolean>('show', { default: false })
const searchSources = ref<ScrapeSource[]>([])
const selectedSource = ref('')
const selectedHybridSources = ref<string[]>([])
const hybridSourceOutcomes = ref<HybridSearchSourceOutcome[]>([])
const checkedSources = ref<CheckedSourceSummary[]>([])
const searchForm = ref<Record<string, string>>({})
const searchFields = ref<ScrapeSource['searchFields']>([])
const searchResults = ref<ScrapeSearchResult[]>([])
const searchLoading = ref(false)
const searchError = ref('')
const applyError = ref('')
const searchAttempted = ref(false)
const searchFormValid = computed(() => !!(searchForm.value.title?.trim() || searchForm.value.author?.trim() || Object.values(searchForm.value).some(value => !!value?.trim())))
const sharedSearchWarnings = computed(() => (searchResults.value[0]?.warnings ?? []).filter(warning => searchResults.value.every(result => result.warnings?.includes(warning))))
function defaultHybridSourceIds(): string[] {
  // 全局全关时保持零来源，绝不回退全选所有来源
  return searchSources.value.filter(s => s.enabledByDefault).map(s => s.source)
}
function toggleHybridSource(sourceId: string) {
  if (selectedHybridSources.value.includes(sourceId)) {
    selectedHybridSources.value = selectedHybridSources.value.filter(s => s !== sourceId)
  } else {
    selectedHybridSources.value = [...selectedHybridSources.value, sourceId]
  }
}
const adoptionTarget = ref<{ assetId: string; versionId: string; revision: number; logicalName: string } | null>(null)
const adoptionLoading = ref(false)
// 候选对照（版本资料编辑场景）：点卡片/按钮只打开对照，不立即写入
const compareOpen = ref(false)
const compareResult = ref<ScrapeSearchResult | null>(null)
let openSession = 0
/** 当前绑定版本／作品的既有来源关联。只用于回显与切换，打开绝不写入资料。 */
type BoundId = { source: string; identifier: string; url?: string | null }
const boundExternalIds = ref<BoundId[]>([])
const boundSourceMode = ref<'single' | 'multiple' | 'none'>('none')
const pendingArbitrationSource = ref<string | null>(null)
let sourceContextKey = ''
const ID_FIELD_KEYS = ['externalId', 'sourceId', 'bookId', 'id']

// === Arbitration state ===
const arbitrationDialog = defineModel<boolean>('showArbitration', { default: false })
/** PLUGIN-03B.2 九：显式面板状态机（不靠 pendingSource===null 猜测裁决类型） */
const panelState = ref<SourceArbitrationPanelState>({ kind: 'NO_SOURCE_ARBITRATION' })
const pendingSource = ref<string | null>(null)
const pendingDecisionId = ref<string>()
const arbitrationError = ref('')
const arbitrationReason = ref('')
const resumeAvailable = ref(false)

function updateArbitrationReason(rows: SourceArbitrationRowDto[] | null) {
  const row = ['SOURCE_PENDING','SOURCE_UNAVAILABLE'].includes(panelState.value.kind)
    ? rows?.find(row => row.status === 'PENDING' && row.source === pendingSource.value) : undefined
  arbitrationReason.value = safeApiMessage(row?.safeSummary, 200, '')
  if(row)arbitrationReason.value=arbitrationReason.value.replace('来源 '+row.source,'来源 '+(searchSources.value.find(source=>source.source===row.source)?.label||t('scrape.searchSource')))
  pendingDecisionId.value = row?.decisionId
}
/** 当前命令在途时防重复点击（每次点击只发一个命令请求） */
const commandInFlight = ref(false)
const commandUncertain = ref(false)
const canSkipSource = () => ['SOURCE_PENDING','SOURCE_UNAVAILABLE'].includes(panelState.value.kind) && !commandInFlight.value && !commandUncertain.value
const canOperateSource = () => panelState.value.kind === 'SOURCE_PENDING' && !commandInFlight.value && !commandUncertain.value
const autoMatchedCandidates = ref<ScrapeSearchResult[]>([])
const arbitrationCandidates = ref<ScrapeSearchResult[]>([])
const manualSearchExecuted = ref(false)
const arbitrationLoading = ref(false)
const internetReview = ref(false)
const hybridSearchExpanded = ref(false)
function sourceStatusLabel(status: string): string {
  const key = `bookResults.sources.${status}`
  const translated = t(key)
  return translated === key ? status : translated
}
function onInternetResolved(payload?: { queued?: boolean }) {
  if (payload?.queued) toast.info(t('internetReview.queuedSaved'))
  arbitrationDialog.value = false
  emit('decision-submitted', { queued: payload?.queued === true })
  emit('applied')
}
function candidateTitleDiffers(candidate: ScrapeSearchResult): boolean {
  const current = props.assetTitle?.trim()
  const cand = (candidate.assetDraft?.title || candidate.title || '').trim()
  return Boolean(current && cand && current !== cand)
}
function candidateAuthorDiffers(candidate: ScrapeSearchResult): boolean {
  const current = props.authorStr?.trim()
  const cand = (candidate.assetDraft?.pendingCreators?.AUTHOR || []).join('、').trim()
  return Boolean(current && cand && current !== cand)
}
const arbitrationSearchStatus = ref<'idle'|'loading'|'success'|'error'>('idle')
const arbitrationQuery = ref<{source:string;title:string;author:string}|null>(null)
const arbitrationReady=ref(false)
let arbitrationSession = 0, arbitrationRequest = 0
let initializingArbitration = false
function clearArbitrationSearch() {
  if (initializingArbitration) return
  ++arbitrationRequest
  arbitrationCandidates.value = []
  manualSearchExecuted.value = false
  arbitrationQuery.value = null
  if(arbitrationSearchStatus.value==='loading')arbitrationLoading.value=false
  arbitrationSearchStatus.value = 'idle'
  if(!commandUncertain.value&&(panelState.value.kind==='SOURCE_PENDING'||panelState.value.kind==='NO_SOURCE_ARBITRATION'))arbitrationError.value=''
}
watch([selectedSource,searchForm],clearArbitrationSearch,{deep:true,flush:'sync'})
const canSearchArbitration = computed(()=>arbitrationReady.value&&selectedHybridSources.value.length>0&&!arbitrationLoading.value&&!commandInFlight.value&&!commandUncertain.value&&searchFormValid.value&&!['SOURCE_UNAVAILABLE','SOURCE_INCONSISTENT'].includes(panelState.value.kind))
const canAdoptArbitration = computed(()=>canOperateSource()&&(autoMatchedCandidates.value.length>0||arbitrationSearchStatus.value==='success'))

// === Search methods ===

async function onOpen() {
  const session = ++openSession
  const contextKey = `${props.assetId ?? ''}:${props.contentVersionId ?? ''}:${props.taskId ?? ''}`
  // 上次选择只在同一作品／版本／任务内复用，换成别的作品时不再带到新上下文。
  const previousSource = sourceContextKey === contextKey ? selectedSource.value : ''
  sourceContextKey = contextKey
  boundExternalIds.value = []
  boundSourceMode.value = 'none'
  pendingArbitrationSource.value = null
  searchSources.value = []
  selectedSource.value = ''
  searchFields.value = []
  searchLoading.value = false
  searchResults.value = []
  searchAttempted.value = false
  searchError.value = ''
  applyError.value = ''
  adoptionTarget.value = null
  adoptionLoading.value = true
  const assetId = props.assetId
  try {
    if (assetId && (!props.taskId || props.contentVersionId)) {
      const { data } = await getBookContentVersions(assetId)
      if (session !== openSession || assetId !== props.assetId) return
      const version = props.contentVersionId ? data.find(v => v.id === props.contentVersionId) : data.find(v => v.selected)
      if (!version) searchError.value = t('scrape.adoptionVersionMissing')
      else {
        adoptionTarget.value = { assetId, versionId: version.id, revision: version.rowVersion, logicalName: version.logicalName }
        // 版本自己的外部标识才是「当前绑定版本的实际来源」；详情接口按 contentVersionId 投影。
        try {
          const detail = await getAssetDetail(assetId, version.id)
          if (session !== openSession || assetId !== props.assetId) return
          boundExternalIds.value = (detail.data.externalIds ?? []).map(e => ({ source: e.source, identifier: e.identifier, url: e.url }))
        } catch { /* 关联读取失败不阻断搜索；按无关联处理，不猜来源。 */ }
      }
    } else if (props.taskId) {
      const { data } = await scrapeSourceArbitrations(props.taskId)
      if (session !== openSession) return
      const pending = data.filter(row => row.status === 'PENDING')
      pendingDecisionId.value = pending.length === 1 ? pending[0]?.decisionId : undefined
      // 任务待裁决仍以 pending 来源为准，不被资料编辑的来源规则覆盖。
      if (pending.length === 1 && pending[0]?.source) pendingArbitrationSource.value = pending[0].source
      if (assetId) {
        try {
          const detail = await getAssetDetail(assetId)
          if (session !== openSession || assetId !== props.assetId) return
          boundExternalIds.value = (detail.data.externalIds ?? []).map(e => ({ source: e.source, identifier: e.identifier, url: e.url }))
        } catch { /* 同上：关联不可读时退回默认来源。 */ }
      }
    }
  } catch { if (session === openSession) searchError.value = t('scrape.adoptionVersionMissing') }
  finally { if (session === openSession) adoptionLoading.value = false }
  try {
    const { data } = await scrapeSources('Book')
    if (session !== openSession) return
    if(!Array.isArray(data))throw new Error('Invalid source catalog')
    searchSources.value = data || []
  } catch {
    if (session !== openSession) return
    searchError.value ||= t('scrape.sourcesLoadFailed')
  }
  if (searchSources.value.length > 0) {
    const available = new Set(searchSources.value.map(s => s.source))
    const associated = boundExternalIds.value.filter(e => available.has(e.source))
    const uniqueAssociated = [...new Set(associated.map(e => e.source))]
    if (pendingArbitrationSource.value) {
      boundSourceMode.value = 'none'
    } else if (uniqueAssociated.length === 1) {
      boundSourceMode.value = 'single'
    } else if (uniqueAssociated.length > 1) {
      boundSourceMode.value = 'multiple'
    }
    const preferred = (pendingArbitrationSource.value && available.has(pendingArbitrationSource.value) ? pendingArbitrationSource.value : '')
      || uniqueAssociated.find(source => source === previousSource)
      || (uniqueAssociated.length ? uniqueAssociated[0] : '')
      || searchSources.value.find(source => source.source === previousSource)?.source
      || searchSources.value[0].source
    selectSearchSource(preferred, false)
    selectedHybridSources.value = defaultHybridSourceIds()
  }
  hybridSourceOutcomes.value = []
  Object.assign(searchForm.value,bookSearchSeed(props.assetTitle,props.authorStr))
  applyBoundIdToForm()
}

/** 来源插件声明了 ID 检索字段时，复用既有来源 ID，避免同名搜索重新误认。 */
function applyBoundIdToForm() {
  const field = searchFields.value.find(f => ID_FIELD_KEYS.includes(f.key) || f.type === 'ID')
  if (!field) return
  const linked = boundExternalIds.value.find(e => e.source === selectedSource.value)
  if (linked?.identifier) searchForm.value[field.key] = linked.identifier
}
/** 面板内显式切回某个已关联来源（不写资料，只改本次搜索上下文）。 */
function selectBoundSource(source: string) { selectSearchSource(source); applyBoundIdToForm() }
const boundSourcesForSwitch = computed(() => {
  const available = new Set(searchSources.value.map(s => s.source))
  return [...new Set(boundExternalIds.value.filter(e => available.has(e.source)).map(e => e.source))]
})
const linkedIdForSelected = computed(() => boundExternalIds.value.find(e => e.source === selectedSource.value) ?? null)
const hasIdSearchField = computed(() => searchFields.value.some(f => ID_FIELD_KEYS.includes(f.key) || f.type === 'ID'))

function selectSearchSource(source: string,clearPrevious = true) {
  searchResults.value = []
  searchAttempted.value = false
  if(clearPrevious)searchError.value = ''
  arbitrationCandidates.value = []
  selectedSource.value = source
  const src = searchSources.value.find(s => s.source === source)
  searchFields.value = src?.searchFields || []
  const newForm: Record<string, string> = {}
  for (const f of searchFields.value) {
    newForm[f.key] = searchForm.value[f.key] || ''
  }
  if (props.assetTitle && newForm.title === undefined) newForm.title = props.assetTitle
  searchForm.value = newForm
}

async function searchByBoundId() {
  const linked = linkedIdForSelected.value
  if (!linked?.identifier || !selectedSource.value || commandInFlight.value || searchLoading.value) return
  const session = openSession
  searchLoading.value = true
  searchAttempted.value = true
  searchError.value = ''
  applyError.value = ''
  searchResults.value = []
  hybridSourceOutcomes.value = []
  try {
    const { data } = await scrapeHybridSearch({
      sources: [selectedSource.value],
      mediaType: 'Book',
      externalId: linked.identifier,
      query: linked.identifier,
    })
    if (session !== openSession) return
    searchResults.value = data?.results || []
    hybridSourceOutcomes.value = data?.sourceOutcomes || []
    if (searchResults.value.length === 0) {
      searchError.value = t('scrape.noResults')
    }
  } catch (e: unknown) {
    if (session !== openSession) return
    searchError.value = backendErrorMessage(e) ?? t('scrape.searchFailed')
  } finally {
    if (session === openSession) searchLoading.value = false
  }
}

async function doSearch() {
  if (!selectedHybridSources.value.length || commandInFlight.value || searchLoading.value || !searchFormValid.value) return
  const session = openSession
  searchLoading.value = true
  searchAttempted.value = true
  searchError.value = ''
  applyError.value = ''
  searchResults.value = []
  hybridSourceOutcomes.value = []
  const explicitIdField = ID_FIELD_KEYS.map(k => searchForm.value[k]?.trim()).find(Boolean)
  try {
    const { data } = await scrapeHybridSearch({
      sources: selectedHybridSources.value,
      mediaType: 'Book',
      title: searchForm.value.title || searchForm.value.query || '',
      author: searchForm.value.author || '',
      query: searchForm.value.query || searchForm.value.title || '',
      ...(explicitIdField ? { externalId: explicitIdField } : {}),
    })
    if (session !== openSession) return
    searchResults.value = data?.results || []
    hybridSourceOutcomes.value = data?.sourceOutcomes || []
    if (searchResults.value.length === 0) {
      searchError.value = t('scrape.noResults')
    }
  } catch (e: unknown) {
    if (session !== openSession) return
    searchError.value = backendErrorMessage(e) ?? t('scrape.searchFailed')
  } finally {
    if (session === openSession) searchLoading.value = false
  }
}

function openCompare(result: ScrapeSearchResult) {
  if (!adoptionTarget.value) return
  compareResult.value = result
  compareOpen.value = true
}

/**
 * 版本资料编辑场景：点卡片只打开对照，按字段勾选后确认才写入。
 * 任务场景（无版本绑定）沿用 scrapeApply 的任务裁决语义，不混用两种采用。
 */
function applySearchResult(result: ScrapeSearchResult) {
  if (!props.assetId || commandInFlight.value) return
  if ((!props.taskId || props.contentVersionId) && !adoptionTarget.value) return
  if (adoptionTarget.value) { openCompare(result); return }
  void applyTaskSearchResult(result)
}

async function applyTaskSearchResult(result: ScrapeSearchResult) {
  const assetId = props.assetId
  if (!assetId) return
  commandInFlight.value = true
  applyError.value = ''
  try {
    await scrapeApply(assetId, props.taskId || undefined, result, result.source || selectedSource.value, pendingDecisionId.value)
    toast.success(t('scrape.resultsApplied'))
    dialog.value = false
    emit('applied')
    // /apply commits and dispatches resume on the server, exactly once.
  } catch (error: unknown) {
    // Keep the failure next to the attempted command, not only in an expiring toast.
    // A timeout is not proof of rollback; never replay the write automatically.
    applyError.value = backendErrorMessage(error) ?? t('scrape.applyFailed')
  } finally { commandInFlight.value = false }
}

function onCompareAdopted(adopted: MetadataAdoptionResult) {
  toast.success(t('scrape.resultsApplied'))
  dialog.value = false
  emit('applied', adopted)
}

// === Arbitration methods ===

/** 仲裁面板首次打开：加载搜索源、预填表单、自动搜索 */
async function onArbitrationOpen() {
  const session=++arbitrationSession
  const targetTaskId = props.taskId
  clearArbitrationSearch()
  arbitrationReady.value=false
  resumeAvailable.value=false
  panelState.value={kind:'NO_SOURCE_ARBITRATION'}
  pendingSource.value=null;pendingDecisionId.value=undefined
  arbitrationError.value=''
  internetReview.value = false
  autoMatchedCandidates.value = []
  arbitrationCandidates.value = []
  manualSearchExecuted.value = false
  arbitrationReason.value = ''
  arbitrationLoading.value = true
  try {
    // 1. PLUGIN-03B.1 五.1：读取类型化来源裁决状态，选中后端记录的当前 PENDING source
    let arbitrationRows: SourceArbitrationRowDto[] | null = null
    let sourcesForState: Array<{ source: string }> = []
    if (targetTaskId) {
      try {
        const { data: rows } = await scrapeSourceArbitrations(targetTaskId)
        if(session!==arbitrationSession || targetTaskId !== props.taskId)return
        if(!Array.isArray(rows))throw new Error(t('scrape.sourceInconsistent'))
        arbitrationRows = rows
        if(rows.filter(row=>row.status==='PENDING').length===1&&rows.some(row=>row.status==='PENDING'&&row.source==='internet-metadata')){
          internetReview.value=true
        }
      } catch { if(session===arbitrationSession && targetTaskId === props.taskId)arbitrationError.value=t('scrape.sourceInconsistent');return }
    }

    resumeAvailable.value=!!arbitrationRows?.length && arbitrationRows.every(row=>['RESOLVED','SKIPPED'].includes(row.status))
    if(resumeAvailable.value)return
    panelState.value=derivePanelState(arbitrationRows,[])
    pendingSource.value=panelState.value.kind==='SOURCE_UNAVAILABLE'?panelState.value.pendingSource:null
    updateArbitrationReason(arbitrationRows)
    // 2. 加载搜索源
    try{
      const { data: sources } = await scrapeSources('Book')
      if(session!==arbitrationSession || targetTaskId !== props.taskId)return
      if(!Array.isArray(sources))throw new Error('Invalid source catalog')
      searchSources.value=sources
    }catch{if(session===arbitrationSession && targetTaskId === props.taskId)arbitrationError.value=t('scrape.sourcesLoadFailed');return}
    if (searchSources.value.length === 0) {
      arbitrationError.value=t('scrape.sourcesLoadFailed')
      return
    }
    sourcesForState = internetReview.value
      ? [...searchSources.value, { source: 'internet-metadata' }]
      : searchSources.value
    // PLUGIN-03B.2 九：显式状态机推导
    panelState.value = derivePanelState(arbitrationRows, sourcesForState)
    arbitrationError.value = ''
    if (panelState.value.kind === 'SOURCE_PENDING') {
      pendingSource.value = panelState.value.source
    } else if (panelState.value.kind === 'SOURCE_UNAVAILABLE') {
      pendingSource.value = panelState.value.pendingSource
      arbitrationError.value = t('scrape.sourceUnavailable')
      arbitrationLoading.value = false
      return
    } else if (panelState.value.kind === 'SOURCE_INCONSISTENT') {
      pendingSource.value = null
      arbitrationError.value = t('scrape.sourceInconsistent')
      arbitrationLoading.value = false
      return
    } else {
      pendingSource.value = null
    }
    updateArbitrationReason(arbitrationRows)
    arbitrationReady.value=true
    // SOURCE_PENDING：自动选中 PENDING 来源（不是列表第一项）
    const source = searchSources.value.find(sc => sc.source === pendingSource.value)
      ?? searchSources.value[0]

    // 3. 读取本次自动整理已核对的候选、来源和冲突点，直接生成可采用列表，不在打开时自动重搜
    initializingArbitration = true
    checkedSources.value = []
    let existingCandidates: ScrapeSearchResult[] = []
    if (targetTaskId) {
      try {
        const { data: ctx } = await scrapeArbitrationContext(targetTaskId)
        if (session !== arbitrationSession || targetTaskId !== props.taskId) return
        checkedSources.value = Array.isArray(ctx?.checkedSources) ? ctx.checkedSources : []
        existingCandidates = (Array.isArray(ctx?.candidates) ? ctx.candidates : [])
          .filter((c: ScrapeSearchResult) => !!c?.source && !!c?.externalId && !!(c?.assetDraft?.title || c?.title))
      } catch { /* 已有安全摘要继续展示，不阻断手动混合搜索 */ }
    }
    // 4. 预填表单与默认混合搜索来源（严格按全局已勾选来源预选；全局全关则保持零来源）
    Object.assign(searchForm.value,bookSearchSeed(props.assetTitle,props.authorStr))

    selectSearchSource(source.source)
    selectedHybridSources.value = defaultHybridSourceIds()
    autoMatchedCandidates.value = existingCandidates
    hybridSearchExpanded.value = !internetReview.value && existingCandidates.length === 0
    arbitrationCandidates.value = []
    manualSearchExecuted.value = false
    arbitrationSearchStatus.value = 'idle'
    initializingArbitration = false
  } catch (e: unknown) {
    initializingArbitration = false
    if(session!==arbitrationSession || targetTaskId !== props.taskId)return
    arbitrationCandidates.value = []
    arbitrationError.value = backendErrorMessage(e) ?? t('scrape.searchFailed')
  } finally {
    initializingArbitration = false
    if(session===arbitrationSession && targetTaskId === props.taskId && arbitrationSearchStatus.value!=='loading')arbitrationLoading.value = false
  }
}

/** 仲裁面板重新搜索：只搜索，不重置表单（保留用户手动编辑的 author 等） */
async function doArbitrationSearch() {
  if (!canSearchArbitration.value) return
  await searchArbitration(arbitrationSession)
}
async function searchArbitration(session:number) {
  const request=++arbitrationRequest
  const targetTaskId = props.taskId
  const sources=[...selectedHybridSources.value],form={...searchForm.value}
  arbitrationLoading.value = true
  arbitrationSearchStatus.value='loading'
  arbitrationQuery.value={source:sources.join(','),title:form.title||form.query||'',author:form.author||''}
  arbitrationCandidates.value = []
  manualSearchExecuted.value = true
  hybridSourceOutcomes.value = []
  arbitrationError.value = ''
  try {
    const { data } = await scrapeHybridSearch({
      sources,
      mediaType: 'Book',
      title: form.title || form.query || '',
      author: form.author || '',
      query: form.query || form.title || '',
    })
    if(session!==arbitrationSession||request!==arbitrationRequest||targetTaskId!==props.taskId)return
    if(!Array.isArray(data?.results))throw new Error(t('scrape.searchFailed'))
    arbitrationCandidates.value = data.results
    hybridSourceOutcomes.value = data.sourceOutcomes || []
    arbitrationSearchStatus.value='success'
  } catch (e: unknown) {
    if(session!==arbitrationSession||request!==arbitrationRequest||targetTaskId!==props.taskId)return
    arbitrationCandidates.value = []
    arbitrationSearchStatus.value='error'
    arbitrationError.value = backendErrorMessage(e) ?? t('scrape.searchFailed')
  } finally {
    if(session===arbitrationSession&&request===arbitrationRequest&&targetTaskId===props.taskId)arbitrationLoading.value = false
  }
}

async function selectArbitrationCandidate(candidate: ScrapeSearchResult) {
  if (!props.assetId || !canAdoptArbitration.value || !candidate.source) return
  const targetTaskId = props.taskId
  const decision = { id: pendingDecisionId.value, source: pendingSource.value }
  commandInFlight.value=true
  arbitrationError.value=''
  try {
    const { data } = await scrapeApply(props.assetId, targetTaskId || undefined, candidate, candidate.source, pendingDecisionId.value)
    if (targetTaskId !== props.taskId) return
    const queued = data?.queued === true
    if (queued) toast.info(t('scrape.savedQueued'))
    else toast.success(t('scrape.candidateSelected'))
    arbitrationDialog.value = false
    emit('decision-submitted', { queued })
    emit('applied')
    // /scrape/apply 已在服务端事务提交后派发一次 resume，禁止客户端重复恢复。
  } catch (e: unknown) {
    if (targetTaskId !== props.taskId) return
    await reconcileDecisionFailure(e, decision, 'scrape.selectFailed')
  } finally { if (targetTaskId === props.taskId) commandInFlight.value=false }
}

/** PLUGIN-03B.1 五.3：跳过当前来源 —— 先显式 skip，成功后才能 resume */
async function skipArbitration() {
  if (!props.taskId || !canSkipSource()) return
  const targetTaskId = props.taskId
  const decision = { id: pendingDecisionId.value, source: pendingSource.value }
  commandInFlight.value = true
  arbitrationError.value = ''
  try {
    // fail closed：无唯一 PENDING 来源 → 拒绝（不自动 resume）
    const steps = skipCurrentThenResumeSteps(pendingSource.value)
    if (!steps) {
      arbitrationError.value = t('scrape.sourceInconsistent')
      return
    }
    const queued = await runArbitrationSteps(steps)
    if (targetTaskId !== props.taskId) return
    if (queued) toast.info(t('scrape.savedQueued'))
    else toast.success(t('scrape.sourceSkipped'))
    arbitrationDialog.value = false
    emit('decision-submitted', { queued })
    emit('applied')
  } catch (e: unknown) {
    if (targetTaskId !== props.taskId) return
    await reconcileDecisionFailure(e, decision, 'scrape.resumeFailed')
  } finally {
    if (targetTaskId === props.taskId) commandInFlight.value = false
  }
}

/** PLUGIN-03B.1 五.4：跳过全部来源 —— 显式 {skipAll:true}，成功后 resume（后端权威校验） */
async function skipAllSources() {
  if (!props.taskId || !canSkipSource()) return
  const targetTaskId = props.taskId
  const decision = { id: pendingDecisionId.value, source: pendingSource.value }
  commandInFlight.value = true
  arbitrationError.value = ''
  try {
    const queued = await runArbitrationSteps(skipAllSteps())
    if (targetTaskId !== props.taskId) return
    if (queued) toast.info(t('scrape.savedQueued'))
    else toast.success(t('scrape.allSourcesSkipped'))
    arbitrationDialog.value = false
    emit('decision-submitted', { queued })
    emit('applied')
  } catch (e: unknown) {
    if (targetTaskId !== props.taskId) return
    await reconcileDecisionFailure(e, decision, 'scrape.resumeFailed')
  } finally {
    if (targetTaskId === props.taskId) commandInFlight.value = false
  }
}

async function resumeCommittedDecision() {
  if(!props.taskId||!resumeAvailable.value||commandInFlight.value)return
  const targetTaskId = props.taskId
  commandInFlight.value=true
  arbitrationError.value=''
  try {
    const res = await scrapeResume(targetTaskId)
    if (targetTaskId !== props.taskId) return
    const queued = (res.data as { queued?: boolean } | undefined)?.queued === true
    arbitrationDialog.value=false
    emit('decision-submitted', { queued })
    emit('applied')
  }
  catch(error){ if (targetTaskId === props.taskId) arbitrationError.value=backendErrorMessage(error)??t('scrape.resumeFailed') }
  finally{ if (targetTaskId === props.taskId) commandInFlight.value=false }
}

/** A lost response does not roll back a committed choice. Reconcile, never replay the write. */
async function reconcileDecisionFailure(e: unknown, decision: { id?: string; source: string | null }, fallback: string) {
  const targetTaskId = props.taskId
  const status = extractApiError(e, '').status
  const uncertain = !metadataSourceErrorKey(e) && (status === null || status >= 500)
  if (!targetTaskId || (!isConflict(e) && !uncertain)) {
    const msg = backendErrorMessage(e) ?? t(fallback)
    arbitrationError.value = msg
    toast.error(msg)
    return
  }
  // A read may race the still-running request. Unless it proves completion,
  // disable writes for this session rather than inviting a duplicate command.
  commandUncertain.value = uncertain
  try {
    const { data: rows } = await scrapeSourceArbitrations(targetTaskId)
    if (targetTaskId !== props.taskId) return
    const original = rows.find(row => decision.id ? row.decisionId === decision.id : row.source === decision.source)
    if (original && ['RESOLVED', 'SKIPPED'].includes(original.status)) {
      if((e as {response?:{data?:{dispatchAccepted?:boolean}}}).response?.data?.dispatchAccepted===false){await onArbitrationOpen();return}
      arbitrationDialog.value = false
      emit('decision-submitted', { queued: false })
      emit('applied')
      toast.info(t('scrape.decisionProcessed'))
      return
    }
    panelState.value = derivePanelState(rows, searchSources.value)
    pendingSource.value = panelState.value.kind === 'SOURCE_PENDING' ? panelState.value.source
      : panelState.value.kind === 'SOURCE_UNAVAILABLE' ? panelState.value.pendingSource : null
    arbitrationError.value = panelState.value.kind === 'SOURCE_INCONSISTENT' ? t('scrape.sourceInconsistent') : ''
    updateArbitrationReason(rows)
    arbitrationError.value = uncertain ? t('scrape.decisionUncertain') : backendErrorMessage(e) ?? t(fallback)
  } catch {
    if (targetTaskId !== props.taskId) return
    commandUncertain.value = true
    pendingSource.value = null
    arbitrationReason.value = ''
    arbitrationError.value = t('scrape.decisionUncertain')
  }
}

/** 类型守卫：提取后端错误消息（替代 e:any） */
function backendErrorMessage(e: unknown): string | null {
  const key = metadataSourceErrorKey(e)
  return key ? t(key) : extractApiError(e, '').message || null
}

// Load arbitration candidates when dialog opens
watch(arbitrationDialog, (val) => {
  if (val) { commandUncertain.value = false; onArbitrationOpen() }
  else {++arbitrationSession;clearArbitrationSearch();arbitrationLoading.value=false;arbitrationReady.value=false}
})
watch(()=>props.taskStatus,status=>{if(status&&status!=='PENDING_ARBITRATION')arbitrationDialog.value=false})
watch(()=>props.taskId,()=>{if(arbitrationDialog.value)void onArbitrationOpen()})

// Load search sources when dialog opens
watch(dialog, (val) => { if (val) onOpen(); else { ++openSession } }, { immediate: true })
// 作品／版本／任务在面板打开期间变化时重新取上下文，避免上一版本的来源串到新版本。
watch(() => [props.assetId, props.contentVersionId, props.taskId], () => { if (dialog.value) void onOpen() })

// Expose for parent to trigger arbitration load
defineExpose({ onArbitrationOpen })
</script>

<template>
  <!-- Search Panel Dialog -->
  <v-dialog v-model="dialog" max-width="640" scrollable :persistent="commandInFlight">
    <v-card>
      <v-card-title>
        <v-icon icon="mdi-magnify" class="mr-2" />{{ t('scrape.searchMetadata') }}
      </v-card-title>
      <v-card-text class="pa-4">
        <v-progress-linear v-if="adoptionLoading" indeterminate color="primary" class="mb-3" />
        <v-progress-linear v-if="commandInFlight" indeterminate color="primary" class="mb-3" />
        <v-alert v-if="applyError" type="error" variant="tonal" class="mb-3" role="alert">{{ applyError }}</v-alert>
        <template v-if="adoptionTarget">
          <div class="text-caption text-medium-emphasis mb-4">{{ assetTitle }}</div>
        </template>
        <!-- 当前绑定版本／作品的既有来源关联：只读回显，打开不写资料 -->
        <div v-if="boundSourceMode!=='none'" class="bound-source mb-3" data-testid="scrape-bound-source">
          <div class="bound-source-head"><strong>{{t('scrape.boundSource')}}</strong><span class="bound-source-label">{{readableSource(selectedSource)}}</span></div>
          <p class="bound-source-hint">{{boundSourceMode==='multiple'?t('scrape.boundSourceMultiple'):t('scrape.boundSourceHint')}}</p>
          <div v-if="boundSourcesForSwitch.length>1" class="bound-source-chips">
            <button v-for="source in boundSourcesForSwitch" :key="source" type="button"
              :class="{active:source===selectedSource}" :data-testid="`scrape-bound-${source}`" @click="selectBoundSource(source)">{{readableSource(source)}}</button>
          </div>
          <div v-if="linkedIdForSelected" class="bound-source-id">
            <span>{{t('scrape.linkedExternalId')}}: {{linkedIdForSelected.identifier}}</span>
            <v-btn size="x-small" variant="text" data-testid="scrape-search-by-bound-id" :disabled="commandInFlight || searchLoading" @click="searchByBoundId()">{{t('scrape.searchByExistingId')}}</v-btn>
          </div>
        </div>
        <p v-else-if="!adoptionLoading&&!pendingArbitrationSource" class="bound-source-none mb-3">{{t('scrape.boundSourceNone')}}</p>
        <!-- 混合搜索临时来源选择（不写全局配置） -->
        <div class="hybrid-sources mb-3" data-testid="hybrid-search-sources">
          <div class="hybrid-sources-label">{{ t('scrape.hybridSearch') }}</div>
          <p class="hybrid-sources-hint">{{ t('scrape.hybridSourcesHint') }}</p>
          <div class="hybrid-source-chips">
            <v-chip
              v-for="src in searchSources"
              :key="src.source"
              size="small"
              :color="selectedHybridSources.includes(src.source) ? 'primary' : undefined"
              :variant="selectedHybridSources.includes(src.source) ? 'tonal' : 'outlined'"
              :disabled="commandInFlight || searchLoading"
              :data-testid="`hybrid-source-${src.source}`"
              @click="toggleHybridSource(src.source)"
            >
              <v-icon :icon="selectedHybridSources.includes(src.source) ? 'mdi-check' : 'mdi-plus'" size="14" class="mr-1" />
              {{ src.label }}
            </v-chip>
          </div>
        </div>

        <!-- 标题与作者查询框 -->
        <div class="mb-3">
          <v-text-field v-model="searchForm.title" :label="t('assetDetail.title')" density="compact" hide-details
            :disabled="commandInFlight || searchLoading" @keydown.enter.prevent="doSearch" />
        </div>
        <div class="mb-3">
          <v-text-field v-model="searchForm.author" :label="t('assetDetail.creators')" density="compact" hide-details
            :disabled="commandInFlight || searchLoading" @keydown.enter.prevent="doSearch" />
        </div>

        <v-btn color="primary" block :loading="searchLoading" @click="doSearch"
          :disabled="!selectedHybridSources.length || commandInFlight || !searchFormValid" class="mb-4" data-testid="hybrid-search-submit">
          <v-icon icon="mdi-magnify" class="mr-1" />{{ t('scrape.hybridSearch') }}
        </v-btn>

        <div v-if="hybridSourceOutcomes.length" class="hybrid-outcomes mb-3" data-testid="hybrid-search-outcomes">
          <span v-for="o in hybridSourceOutcomes" :key="o.source" class="hybrid-outcome-chip" :class="o.status.toLowerCase()">
            {{ o.label }}: {{ o.status === 'ERROR' ? (o.error || t('common.failed')) : o.count }}
          </span>
        </div>

        <v-alert v-if="searchError" type="warning" variant="tonal" density="compact" class="mb-3">{{ searchError }}</v-alert>

        <!-- No results hint: try AI -->
        <div v-if="searchAttempted && !searchLoading && searchResults.length === 0 && !searchError" class="text-center py-4">
          <div class="text-disabled text-caption mb-2">{{ t('scrape.noResultsHint') }}</div>
        </div>

        <!-- Search results -->
        <div v-if="searchResults.length" class="search-results">
          <v-alert v-for="notice in sharedSearchWarnings" :key="notice" type="info" variant="tonal" density="compact">{{ safeApiMessage(notice,200,t('scrape.detailIncomplete')) }}</v-alert>
          <div v-for="(r, idx) in searchResults" :key="idx" class="search-result-card" @click="applySearchResult(r)">
            <div class="search-result-info">
              <div class="search-result-title">{{ r.assetDraft?.title || r.title || '-' }}</div>
              <p v-if="r.warnings?.some(warning=>!sharedSearchWarnings.includes(warning))" class="text-caption text-warning mt-2">
                {{ safeApiMessage(r.warnings.filter(warning=>!sharedSearchWarnings.includes(warning)).join('；'),200,t('scrape.detailIncomplete')) }}
              </p>
              <div v-if="r.assetDraft?.pendingCreators?.AUTHOR?.length" class="search-result-author">
                {{ r.assetDraft.pendingCreators.AUTHOR.join('、') }}
              </div>
              <BookSearchPublication :result="r" />
              <div v-if="r.assetDraft?.summary" class="search-result-summary">{{ r.assetDraft.summary.substring(0, 100) }}{{ r.assetDraft.summary.length > 100 ? '...' : '' }}</div>
              <div class="search-result-meta">
                <span v-if="r.source" class="search-result-source">{{ readableSource(r.source) }}</span>
                <span v-if="r.externalId" class="search-result-extid">ID: {{ r.externalId }}</span>
              </div>
              <div v-if="r.assetDraft?.pendingCategoryNames?.length" class="search-result-categories">
                <span v-for="cat in r.assetDraft.pendingCategoryNames.slice(0, 4)" :key="cat" class="search-result-cat">{{ cat }}</span>
              </div>
              <div v-if="r.assetDraft?.pendingTagNames?.length" class="search-result-tags">
                <span v-for="tag in r.assetDraft.pendingTagNames.slice(0, 5)" :key="tag" class="search-result-tag">#{{ tag }}</span>
              </div>
            </div>
            <v-btn size="small" variant="tonal" color="primary" :disabled="commandInFlight || adoptionLoading || ((!taskId || !!contentVersionId) && !adoptionTarget)" @click.stop="applySearchResult(r)">{{ adoptionTarget ? t('metadataCompare.compare') : t('scrape.apply') }}</v-btn>
          </div>
        </div>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn variant="text" :disabled="commandInFlight" @click="dialog = false">{{ t('common.close') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>

  <!-- 候选对照（版本资料编辑场景；任务裁决不使用此弹窗） -->
  <MetadataAdoptionCompareDialog
    v-model:show="compareOpen"
    v-if="adoptionTarget && compareResult"
    :asset-id="adoptionTarget.assetId"
    :version-id="adoptionTarget.versionId"
    :expected-row-version="adoptionTarget.revision"
    :result="compareResult"
    :asset-title="assetTitle"
    @adopted="onCompareAdopted"
  />

  <!-- Arbitration Panel Dialog -->
  <v-dialog v-model="arbitrationDialog" max-width="760" scrollable :persistent="commandInFlight">
    <v-card>
      <v-card-title>
        <v-icon icon="mdi-gavel" class="mr-2" />{{ t('workshop.selectResult') }}
        <span v-if="assetTitle" class="text-body-2 text-disabled ml-2">「{{ assetTitle }}」</span>
      </v-card-title>
      <v-card-text class="pa-4">
        <div v-if="internetReview && taskId" class="mb-3">
          <InternetMetadataReviewPanel :task-id="taskId" :asset-title="assetTitle" embedded :disabled="commandInFlight || commandUncertain" @busy="commandInFlight=$event" @close="arbitrationDialog=false" @dispatch-failed="internetReview=false;resumeAvailable=true" @resolved="onInternetResolved"/>
        </div>
        <v-alert v-if="resumeAvailable" type="info" variant="tonal" density="compact" class="mb-3">{{t('scrape.resumeCommittedHint')}}</v-alert>
        <v-progress-linear v-if="arbitrationLoading" indeterminate color="primary" class="mb-3" />

        <!-- PLUGIN-03B.2 九：裁决状态错误（UNAVAILABLE/INCONSISTENT）—— 展示后端状态，禁用修改操作 -->
        <v-alert v-if="arbitrationError" type="warning" density="compact" class="mb-3" role="alert" data-testid="source-arbitration-error">
          {{ arbitrationError }}
        </v-alert>

        <!-- 首屏快速对照：当前文件识别到的书名/作者，便于与下方候选直观比对 -->
        <div v-if="!internetReview && (assetTitle || authorStr)" class="arb-current-bar mb-3" data-testid="arbitration-current-context">
          <span class="arb-current-label">{{ t('run.arbitrationFlow.currentRecognition') }}</span>
          <strong class="arb-current-title">{{ assetTitle || '—' }}</strong>
          <span v-if="authorStr" class="arb-current-author">· {{ authorStr }}</span>
        </div>

        <v-alert v-if="arbitrationReason && !internetReview" type="info" variant="tonal"
          density="compact" class="mb-3" data-test="source-arbitration-reason">
          <div class="font-weight-medium">{{ t('scrape.arbitrationHistory') }}</div>
          {{ arbitrationReason }}
        </v-alert>

        <!-- 自动匹配候选：仅展示本次自动整理阶段已核对的可采用候选，零自动补搜 -->
        <div v-if="autoMatchedCandidates.length" class="mb-3" data-testid="arbitration-auto-candidates">
          <div class="checked-sources-title mb-2">自动匹配候选（{{ autoMatchedCandidates.length }}）</div>
          <div class="search-results">
            <div v-for="(c, idx) in autoMatchedCandidates" :key="'auto-' + idx" class="search-result-card">
              <div class="search-result-info">
                <div class="search-result-title">
                  {{ c.assetDraft?.title || c.title || '-' }}
                  <span v-if="candidateTitleDiffers(c)" class="arb-diff-chip">{{ t('run.arbitrationFlow.differsBadge') }}</span>
                </div>
                <div v-if="c.extraData?.conflictReason" class="text-caption text-warning mb-1" data-testid="auto-candidate-conflict">
                  {{ c.extraData.conflictReason }}
                </div>
                <div v-if="c.assetDraft?.pendingCreators?.AUTHOR?.length" class="search-result-author">
                  {{ c.assetDraft.pendingCreators.AUTHOR.join('、') }}
                  <span v-if="candidateAuthorDiffers(c)" class="arb-diff-chip">{{ t('run.arbitrationFlow.differsBadge') }}</span>
                </div>
                <BookSearchPublication :result="c" />
                <div v-if="c.assetDraft?.summary" class="search-result-summary">{{ c.assetDraft.summary.substring(0, 120) }}{{ c.assetDraft.summary.length > 120 ? '...' : '' }}</div>
                <div class="search-result-meta">
                  <span v-if="c.source" class="search-result-source">{{ readableSource(c.source) }}</span>
                  <span v-if="c.externalId" class="search-result-extid">ID: {{ c.externalId }}</span>
                </div>
              </div>
              <v-btn size="small" variant="tonal" color="success" :disabled="!canAdoptArbitration||!c.source||!c.externalId" data-testid="arbitration-adopt-btn" @click="selectArbitrationCandidate(c)">{{ c.source && pendingSource && c.source !== pendingSource ? t('scrape.crossSourceAdopt') : t('scrape.selectThis') }}</v-btn>
            </div>
          </div>
        </div>

        <!-- 自动查询历史：默认折叠，状态翻译为可读中英文，避免 4 行 NOT_FOUND 挤占首屏 -->
        <details v-if="checkedSources.length" class="checked-sources-disclosure mb-3" data-testid="arbitration-checked-sources">
          <summary>{{ t('scrape.checkedHistoryToggle', { count: checkedSources.length }) }}</summary>
          <div class="checked-sources-list">
            <div v-for="item in checkedSources" :key="item.source" class="checked-source-row">
              <div class="checked-source-head">
                <strong>{{ item.name || readableSource(item.source) }}</strong>
                <span class="checked-source-status">{{ sourceStatusLabel(item.status) }}</span>
                <span v-if="item.matchReasonText" class="checked-source-reason">{{ item.matchReasonText }}</span>
              </div>
              <div v-if="item.matchedTitle" class="text-caption">
                {{ item.matchedTitle }}<span v-if="item.matchedAuthor"> · {{ item.matchedAuthor }}</span>
              </div>
              <div v-else-if="item.recommendations?.length" class="text-caption text-medium-emphasis">
                {{ item.recommendations.join(' / ') }}
              </div>
              <div v-else-if="item.summary" class="text-caption text-medium-emphasis">{{ item.summary }}</div>
            </div>
          </div>
        </details>

        <!-- 混合搜索入口：已有候选/联网复核时默认收起为单一清晰按钮，按需展开，开窗绝不自动重搜 -->
        <div v-if="!hybridSearchExpanded && (internetReview || autoMatchedCandidates.length > 0)" class="hybrid-toggle-row">
          <v-btn size="small" variant="tonal" prepend-icon="mdi-magnify" data-testid="arbitration-open-hybrid" @click="hybridSearchExpanded = true">
            {{ t('scrape.openHybridSearch') }}
          </v-btn>
        </div>

        <div v-if="hybridSearchExpanded" class="hybrid-search-block">
          <div v-if="internetReview || autoMatchedCandidates.length > 0" class="d-flex align-center justify-space-between mb-2">
            <span class="hybrid-sources-label">{{ t('scrape.hybridSearch') }}</span>
            <v-btn size="x-small" variant="text" @click="hybridSearchExpanded = false">{{ t('scrape.hideHybridSearch') }}</v-btn>
          </div>
          <!-- 混合搜索临时来源选择（不写全局配置） -->
          <div class="hybrid-sources mb-3" data-testid="arbitration-hybrid-sources">
            <div v-if="!(internetReview || autoMatchedCandidates.length > 0)" class="hybrid-sources-label">{{ t('scrape.hybridSearch') }}</div>
            <p class="hybrid-sources-hint">{{ t('scrape.hybridSourcesHint') }}</p>
            <div class="hybrid-source-chips">
              <v-chip
                v-for="src in searchSources"
                :key="src.source"
                size="small"
                :color="selectedHybridSources.includes(src.source) ? 'primary' : undefined"
                :variant="selectedHybridSources.includes(src.source) ? 'tonal' : 'outlined'"
                :disabled="!arbitrationReady || arbitrationLoading || commandInFlight"
                :data-testid="`arb-hybrid-source-${src.source}`"
                @click="toggleHybridSource(src.source)"
              >
                <v-icon :icon="selectedHybridSources.includes(src.source) ? 'mdi-check' : 'mdi-plus'" size="14" class="mr-1" />
                {{ src.label }}
              </v-chip>
            </div>
          </div>

          <!-- 标题与作者查询框 -->
          <div class="mb-3">
            <v-text-field v-model="searchForm.title" :label="t('assetDetail.title')" density="compact" hide-details
              :disabled="arbitrationLoading || commandInFlight" @keydown.enter.prevent="doArbitrationSearch()" />
          </div>
          <div class="mb-3">
            <v-text-field v-model="searchForm.author" :label="t('assetDetail.creators')" density="compact" hide-details
              :disabled="arbitrationLoading || commandInFlight" @keydown.enter.prevent="doArbitrationSearch()" />
          </div>

          <v-btn color="primary" block :loading="arbitrationLoading" @click="doArbitrationSearch()"
            :disabled="!canSearchArbitration" class="mb-4" data-testid="arbitration-hybrid-submit">
            <v-icon icon="mdi-magnify" class="mr-1" />{{ t('scrape.hybridSearch') }}
          </v-btn>

          <div v-if="hybridSourceOutcomes.length" class="hybrid-outcomes mb-3" data-testid="arbitration-hybrid-outcomes">
            <span v-for="o in hybridSourceOutcomes" :key="o.source" class="hybrid-outcome-chip" :class="o.status.toLowerCase()">
              {{ o.label }}: {{ o.status === 'ERROR' ? (o.error || t('common.failed')) : o.count }}
            </span>
          </div>

          <div v-if="manualSearchExecuted" data-testid="arbitration-search-results">
            <div class="checked-sources-title mb-2">本次搜索结果（{{ arbitrationCandidates.length }}）</div>
            <p v-if="arbitrationQuery" class="text-caption text-medium-emphasis mb-3" data-test="arbitration-query">{{t('scrape.currentQuery',{source:readableSource(arbitrationQuery.source),title:arbitrationQuery.title,author:arbitrationQuery.author||'—'})}}</p>
            <p v-if="arbitrationSearchStatus==='success'" role="status" class="mb-3" data-test="arbitration-result-count">{{t('scrape.currentCandidateCount',{count:arbitrationCandidates.length})}}</p>
            <div v-if="arbitrationSearchStatus==='success' && arbitrationCandidates.length === 0" class="text-center text-medium-emphasis py-4">
              {{ t('scrape.currentSearchEmpty') }}
            </div>
            <div v-if="arbitrationCandidates.length" class="search-results">
              <div v-for="(c, idx) in arbitrationCandidates" :key="'manual-' + idx" class="search-result-card">
                <div class="search-result-info">
                  <div class="search-result-title">{{ c.assetDraft?.title || c.title || '-' }}</div>
                  <p v-if="c.warnings?.length" class="text-caption text-warning mt-2">
                    {{ safeApiMessage(c.warnings.join('；'),200,t('scrape.detailIncomplete')) }}
                  </p>
                  <div v-if="c.assetDraft?.pendingCreators?.AUTHOR?.length" class="search-result-author">
                    {{ c.assetDraft.pendingCreators.AUTHOR.join('、') }}
                  </div>
                  <BookSearchPublication :result="c" />
                  <div v-if="c.assetDraft?.summary" class="search-result-summary">{{ c.assetDraft.summary.substring(0, 120) }}{{ c.assetDraft.summary.length > 120 ? '...' : '' }}</div>
                  <div class="search-result-meta">
                    <span v-if="c.source" class="search-result-source">{{ readableSource(c.source) }}</span>
                    <span v-if="c.externalId" class="search-result-extid">ID: {{ c.externalId }}</span>
                  </div>
                  <div v-if="c.assetDraft?.pendingCategoryNames?.length" class="search-result-categories">
                    <span v-for="cat in c.assetDraft.pendingCategoryNames.slice(0, 4)" :key="cat" class="search-result-cat">{{ cat }}</span>
                  </div>
                  <div v-if="c.assetDraft?.pendingTagNames?.length" class="search-result-tags">
                    <span v-for="tag in c.assetDraft.pendingTagNames.slice(0, 5)" :key="tag" class="search-result-tag">#{{ tag }}</span>
                  </div>
                </div>
                <v-btn size="small" variant="tonal" color="success" :disabled="!canAdoptArbitration||!c.source||!c.externalId" data-testid="arbitration-search-adopt-btn" @click="selectArbitrationCandidate(c)">{{ c.source && pendingSource && c.source !== pendingSource ? t('scrape.crossSourceAdopt') : t('scrape.selectThis') }}</v-btn>
              </div>
            </div>
          </div>
          <div v-else-if="!autoMatchedCandidates.length&&!internetReview&&!arbitrationLoading&&!arbitrationError" class="text-center text-medium-emphasis py-6">{{t('scrape.searchCandidatesPrompt')}}</div>
        </div>
      </v-card-text>
      <p v-if="!internetReview" class="text-caption text-medium-emphasis px-6 pb-2">{{t('scrape.skipScopeHint')}}</p>
      <v-card-actions>
        <v-btn v-if="resumeAvailable" color="primary" :loading="commandInFlight" @click="resumeCommittedDecision">{{t('scrape.resumeCommitted')}}</v-btn>
        <v-btn v-if="!internetReview&&!resumeAvailable" variant="text" :disabled="!canSkipSource()" @click="skipArbitration">{{ t('scrape.skipArbitration') }}</v-btn>
        <v-btn v-if="!internetReview&&!resumeAvailable" variant="text" :disabled="!canSkipSource()" @click="skipAllSources">{{ t('scrape.skipAllSources') }}</v-btn>
        <v-spacer />
        <v-btn variant="text" :disabled="commandInFlight" @click="arbitrationDialog = false">{{ t('common.close') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.bound-source{padding:10px 12px;border-radius:6px;background:rgba(var(--v-theme-primary),.07);border:1px solid rgba(var(--v-theme-primary),.18)}
.bound-source-head{display:flex;align-items:center;justify-content:space-between;gap:10px;font-size:12px}
.bound-source-label{font-size:12px;color:rgb(var(--v-theme-primary));font-weight:600}
.bound-source-hint,.bound-source-none{margin:6px 0 0;font-size:11px;line-height:1.5;color:rgb(var(--v-theme-on-surface-variant))}
.bound-source-none{color:rgb(var(--v-theme-on-surface-variant))}
.bound-source-chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:8px}
.bound-source-chips button{padding:2px 8px;border:1px solid rgba(var(--v-theme-on-surface),.2);border-radius:12px;background:transparent;color:rgb(var(--v-theme-on-surface));font-size:11px;cursor:pointer}
.bound-source-chips button.active{border-color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.14)}
.bound-source-id{display:flex;align-items:center;flex-wrap:wrap;gap:6px;margin-top:6px;font-size:11px;color:rgb(var(--v-theme-on-surface-variant))}
.search-results { display: flex; flex-direction: column; gap: 8px; }
.search-result-card {
  display: flex; align-items: center; justify-content: space-between; gap: 16px;
  padding: 12px; border: 1px solid rgb(var(--v-theme-border-color)); border-radius: 8px;
  cursor: pointer; transition: background .15s, border-color .15s;
}
.search-result-card:hover { background: rgb(var(--v-theme-surface-variant)); border-color: rgb(var(--v-theme-primary)); }
.search-result-info { flex: 1; min-width: 0; }
@media(max-width:480px) {
  .search-result-card { flex-wrap: wrap; gap: 10px; }
  .search-result-info { flex-basis: 100%; }
  .search-result-card > .v-btn { margin-left: auto; }
}
.search-result-title { font-size: 14px; font-weight: 600; margin-bottom: 4px; }
.search-result-author { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); margin-bottom: 4px; }
.search-result-summary { font-size: 12px; color: rgb(var(--v-theme-secondary)); margin-bottom: 6px; line-height: 1.4; }
.search-result-meta { display: flex; gap: 8px; margin-bottom: 4px; }
.search-result-source { font-size: 11px; padding: 1px 6px; border-radius: 3px; background: rgba(var(--v-theme-primary),.12); color: rgb(var(--v-theme-primary)); }
.search-result-extid { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.search-result-categories { display: flex; gap: 4px; flex-wrap: wrap; margin-bottom: 4px; }
.search-result-cat { font-size: 10px; padding: 1px 8px; border-radius: 10px; background: rgba(var(--v-theme-primary),.08); color: rgb(var(--v-theme-primary)); border: 1px solid rgba(var(--v-theme-primary),.2); }
.search-result-tags { display: flex; gap: 4px; flex-wrap: wrap; }
.search-result-tag { font-size: 10px; padding: 1px 6px; border-radius: 3px; background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-secondary)); }
.hybrid-sources { padding: 10px 12px; border: 1px solid rgb(var(--v-theme-border-color)); border-radius: 8px; }
.hybrid-sources-label { font-size: 13px; font-weight: 600; }
.hybrid-sources-hint { margin: 4px 0 8px; font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); }
.hybrid-source-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.hybrid-outcomes { display: flex; flex-wrap: wrap; gap: 6px; }
.hybrid-outcome-chip { font-size: 11px; padding: 2px 8px; border-radius: 999px; background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant)); }
.hybrid-outcome-chip.found { background: rgba(var(--v-theme-success), .14); color: rgb(var(--v-theme-success)); }
.hybrid-outcome-chip.error { background: rgba(var(--v-theme-error), .14); color: rgb(var(--v-theme-error)); }
.checked-sources-disclosure { padding: 8px 12px; border: 1px solid rgb(var(--v-theme-border-color)); border-radius: 8px; }
.checked-sources-disclosure > summary { cursor: pointer; font-size: 12.5px; font-weight: 500; color: rgb(var(--v-theme-on-surface-variant)); user-select: none; }
.checked-sources-list { margin-top: 8px; }
.hybrid-toggle-row { display: flex; align-items: center; }
.hybrid-search-block { margin-top: 8px; padding-top: 10px; border-top: 1px solid rgb(var(--v-theme-border-color)); }
.checked-sources-title { font-size: 12px; font-weight: 600; margin-bottom: 6px; }
.checked-source-row { padding: 6px 0; border-top: 1px solid rgba(var(--v-border-color), var(--v-border-opacity)); }
.checked-source-row:first-of-type { border-top: 0; padding-top: 0; }
.checked-source-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }
.checked-source-status { font-size: 10px; padding: 1px 6px; border-radius: 4px; background: rgb(var(--v-theme-surface-variant)); }
.checked-source-reason { font-size: 11px; color: rgb(var(--v-theme-warning)); }
.arb-current-bar { display: flex; align-items: baseline; flex-wrap: wrap; gap: 6px; padding: 8px 12px; border-radius: 8px; background: rgba(var(--v-theme-on-surface), .04); border: 1px solid rgb(var(--v-theme-border-color)); font-size: 13px; }
.arb-current-label { font-size: 11px; font-weight: 600; color: rgb(var(--v-theme-on-surface-variant)); }
.arb-current-title { font-weight: 600; color: rgb(var(--v-theme-on-surface)); }
.arb-current-author { color: rgb(var(--v-theme-on-surface-variant)); }
.arb-diff-chip { display: inline-block; margin-left: 6px; padding: 0 6px; border-radius: 999px; font-size: 10px; font-weight: 600; background: rgba(var(--v-theme-warning), .18); color: rgb(var(--v-theme-warning)); vertical-align: middle; }
</style>
