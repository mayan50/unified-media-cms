<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { NodeAttempt, PipelineTask } from '@/api/types'
import StatusIcon, { type StatusIconState } from '@/components/ui/StatusIcon.vue'
import PathText from '@/components/ui/PathText.vue'
import OcrPageMap from '@/components/ui/OcrPageMap.vue'
import NodeAttemptTimeline from './NodeAttemptTimeline.vue'
import { formatFileSize } from '@/utils/format'
import { isOpaqueNumericLocator } from '@/utils/locators'
import { isReadingNote, readWarningPages, failureStage, hasLegacyNoMetadataMatch, type OutcomeNotice } from '@/utils/taskOutcomeNotices'
import { taskProgress, stageElapsedText, type StageKey } from '@/utils/taskProgress'

const props = defineProps<{
  task: PipelineTask
  awaitingRetry?: boolean
  displayPages?: number | null
  savedReaderTarget?: Record<string, unknown> | undefined
  reviewNotices?: OutcomeNotice[]
  infoNotices?: OutcomeNotice[]
  coverFallbackDone?: boolean
  orphanError?: boolean
  pendingSyncGroup?: { id: string } | null
  comparisonState?: string | null
  oldOriginalKept?: boolean
  canKeepOldAndFinish?: boolean
  canContinueSavedKeepOld?: boolean
  canRetryOldCleanup?: boolean
  keepingOldOriginal?: boolean
  keepOldPendingDisplay?: 'SUBMITTED' | 'QUEUED' | null
  keepOldError?: string
  retrying?: boolean
  sourceWaiting?: boolean
  coverWaiting?: boolean
  metadataWaiting?: boolean
  pendingActive?: boolean
  nodeAttempts?: NodeAttempt[]
  nodeAttemptsLoading?: boolean
  nodeAttemptsError?: string
  returnToPath?: string
}>()

const emit = defineEmits<{
  retry: []
  keepOldAndFinish: []
  openSearch: []
  openArbitration: []
  openReaderPage: [page: number]
  retryNodeAttempts: []
}>()

const { t, te } = useI18n()

const result = computed(() => props.task.organizationOutcome)
const progress = computed(() => taskProgress(props.task))
const failed = computed(() => (!props.awaitingRetry ? failureStage(props.task) : null))
const oldOriginalReview = computed(() => result.value?.oldOriginalCleanupReview ?? null)
const stageCompleted = computed(() => (failed.value?.completedKeys ?? []).map(key => t(key)))
const correction = computed(() => result.value?.archiveStages?.archiveCorrection ?? null)
const correctionStatusKey = computed(() => {
  const status = correction.value?.status
  return status === 'COMPLETED' ? 'completed' : status === 'SKIPPED' ? 'skipped' : 'pending'
})

// ---- Resolved readable cloud directory paths ----
const targetNodeId = computed(() => {
  const stages = result.value?.archiveStages
  if (!stages) return ''
  return stages.originalTransfer?.targetNodeId || stages.workMetadata?.targetNodeId || stages.localIndex?.targetNodeId || ''
})
const resolvedDirs = ref<Record<string, string>>({})
function parentLocator(path: string) {
  const clean = path.replace(/\/+$/, '')
  const idx = clean.lastIndexOf('/')
  return idx > 0 ? clean.slice(0, idx) : ''
}
watch([() => result.value?.publication?.files, targetNodeId], ([files, nodeId]) => {
  if (!nodeId || !files?.length) return
  const parents = [...new Set(files.filter(f => f.path && isOpaqueNumericLocator(f.path)).map(f => parentLocator(f.path)).filter(Boolean))]
  if (!parents.length) return
  void import('@/utils/directoryDisplay').then(({ cachedDirectoryDisplay, resolveDirectoryDisplayPath }) => {
    for (const parent of parents) {
      const hit = cachedDirectoryDisplay(nodeId, parent)
      if (hit) { resolvedDirs.value = { ...resolvedDirs.value, [parent]: hit }; continue }
      void resolveDirectoryDisplayPath(nodeId, parent).then(dir => {
        if (dir) resolvedDirs.value = { ...resolvedDirs.value, [parent]: dir }
      })
    }
  }).catch(() => {})
}, { immediate: true })

function displaySavedPath(file: { role: string; path: string }) {
  const raw = file.path || ''
  if (!isOpaqueNumericLocator(raw)) return raw
  const parent = parentLocator(raw)
  const dir = parent ? resolvedDirs.value[parent] : undefined
  const originalName = props.task.resultSummary?.fileName || props.task.displayFileName || props.task.filePath?.split('/').pop() || ''
  if (dir) return file.role === 'ORIGINAL_SOURCE' && originalName ? `${dir}/${originalName}` : dir
  if (file.role === 'ORIGINAL_SOURCE' && originalName) return originalName
  return parent && !resolvedDirs.value[parent] ? t('common.loading') : t('resourceLibraries.directoryNameUnavailable')
}

// ---- Stage data helpers ----
const readWarnings = computed(() => result.value?.information?.readWarnings ?? [])
const readingInfo = computed(() => readWarnings.value.filter(isReadingNote))
const readingIssues = computed(() => readWarnings.value.filter(w => !readingInfo.value.includes(w)))
const warningPages = computed(() => readWarningPages(readingIssues.value))
const ocrTotalPages = computed(() => progress.value.pages?.total ?? props.displayPages ?? 0)
const isOcrRunning = computed(() => props.task.status === 'RUNNING' && Boolean(progress.value.pages))

const allSources = computed(() => result.value?.metadata?.sources ?? [])
const internetLookup = computed(() => {
  const metadata = result.value?.metadata
  return metadata?.internet && !['DISABLED', 'SOURCE_MATCHED'].includes(metadata.internet) ? metadata : null
})
const internetFields = computed(() => fieldList(internetLookup.value?.internetFields))
const hasInternetDiagnostics = computed(() => {
  const metadata = internetLookup.value
  return Boolean(metadata?.searches?.length || metadata?.details || metadata?.partialSearchFailure)
})
const hitOrErrorSources = computed(() => allSources.value.filter(s => s.status === 'FOUND' || s.status === 'ERROR' || s.partial))
const missedSources = computed(() => allSources.value.filter(s => s.status !== 'FOUND' && s.status !== 'ERROR' && !s.partial))
const showMissedSources = ref(false)

function stepInfo(key: StageKey) {
  return progress.value.steps.find(s => s.key === key)
}

function stepDuration(key: StageKey): string {
  const s = stepInfo(key)
  if (s?.elapsedSeconds === 0) return '<1 秒'
  const text = stageElapsedText(s?.elapsedSeconds ?? null)
  if (text) return text
  if (key === 'READ' && result.value?.startedAt && result.value?.information?.finishedAt) {
    return elapsedStr(result.value.startedAt, result.value.information.finishedAt)
  }
  if (key === 'LOOKUP' && result.value?.information?.finishedAt && result.value?.metadata?.finishedAt) {
    return elapsedStr(result.value.information.finishedAt, result.value.metadata.finishedAt)
  }
  if (key === 'ARCHIVE' && result.value?.metadata?.finishedAt && result.value?.finishedAt) {
    return elapsedStr(result.value.metadata.finishedAt, result.value.finishedAt)
  }
  return ''
}

// 过滤掉已内联归位到「查资料」书源行或「封面」行的附注，仅保留 OCR 归一化统计等未归属项
const findings = computed(() => result.value?.findings ?? [])
const hasStructuredFindings = computed(() => findings.value.length > 0)
const lookupWarnFindings = computed(() => {
  if (hasStructuredFindings.value) {
    return findings.value.filter(f => f.level === 'WARN' && f.stage === 'LOOKUP')
  }
  if (props.task.status === 'WARN' && hasLegacyNoMetadataMatch(result.value)) {
    return [{ level: 'WARN', category: 'METADATA', code: 'NO_METADATA_MATCH', stage: 'LOOKUP', summary: t('taskNotices.noMetadataMatch') }]
  }
  return []
})

const remainingInfoNotices = computed(() =>
  (props.infoNotices ?? []).filter(n =>
    !n.code.startsWith('sourceError:')
    && !n.code.startsWith('SOURCE_UNAVAILABLE:')
    && !(n.code === 'internetSupplement' && internetLookup.value)
    && !['coverFallback', 'coverGenerated', 'coverUnreadable', 'COVER_CANDIDATE_UNREADABLE'].includes(n.code),
  ),
)
const remainingNotesCount = computed(() => remainingInfoNotices.value.length + readingInfo.value.length)

function elapsedStr(start?: string, end?: string): string {
  if (!start || !end) return ''
  const ms = Date.parse(end) - Date.parse(start)
  if (!Number.isFinite(ms) || ms <= 0) return ''
  if (ms < 100) return '<0.1s'
  if (ms < 1000) return `${(ms / 1000).toFixed(1)}s`
  const sec = Math.round(ms / 1000)
  if (sec < 60) return `${sec}s`
  return `${Math.floor(sec / 60)}m ${sec % 60}s`
}

// ---- Workflow shape detection (avoid rendering phantom stages on convert-only / scan tasks) ----
const isLibraryScan = computed(() =>
  result.value?.current === 'LIBRARY_SCAN_LIBRARY' && Boolean(result.value?.result),
)
const convertedFiles = computed(() =>
  (result.value?.publication?.files ?? []).filter(f => f.role === 'CONVERTED_DOCUMENT'),
)
const isSingleStagePublish = computed(() =>
  !isLibraryScan.value
  && !result.value?.information
  && !result.value?.metadata
  && !result.value?.content
  && !result.value?.readingProgress
  && !['INFORMATION', 'METADATA', 'SAVE'].includes(result.value?.current || '')
  && !props.sourceWaiting
  && !props.coverWaiting
  && !props.metadataWaiting
  && result.value?.waiting?.kind !== 'DOCUMENT_PURPOSE'
  && !props.awaitingRetry
  && Boolean(result.value?.publication || Object.keys(result.value?.archiveStages ?? {}).length > 0),
)
const showReadStep = computed(() => !isLibraryScan.value && !isSingleStagePublish.value)
const showLookupStep = computed(() => !isLibraryScan.value && !isSingleStagePublish.value)
const archiveStepTitle = computed(() =>
  isSingleStagePublish.value && convertedFiles.value.length > 0 ? '格式转换与归档' : '归档入库',
)

function fieldList(fields: string[] = []) {
  return fields.map(f => te(`bookResults.fields.${f}`) ? t(`bookResults.fields.${f}`) : '').filter(Boolean).join('、')
}
function sourceStatusLabel(status: string) {
  return te(`bookResults.sources.${status}`) ? t(`bookResults.sources.${status}`) : t('bookResults.sources.UNKNOWN')
}
function providerName(provider: string) {
  return ({ 'brave-search': 'Brave Search', 'serpapi-search': 'SerpApi' } as Record<string, string>)[provider] || provider
}
function roleName(role: string) {
  return te(`bookResults.roles.${role}`) ? t(`bookResults.roles.${role}`) : t('bookResults.file')
}
function supplementStatus(status: string) {
  return te(`bookResults.supplementStates.${status}`) ? t(`bookResults.supplementStates.${status}`) : t('bookResults.supplementStates.UNKNOWN')
}

// ---- Stage states (ok / warn / fail / run / wait / todo) ----
const readState = computed<StatusIconState>(() => {
  if (props.awaitingRetry) return 'run'
  const s = stepInfo('READ')?.state
  if (props.task.status === 'FAILED' && !result.value?.information) return 'fail'
  if (s === 'active') return 'run'
  if (s === 'waiting' || result.value?.waiting?.kind === 'DOCUMENT_PURPOSE') return 'wait'
  const hasWarn = hasStructuredFindings.value
    ? findings.value.some(f => f.level === 'WARN' && f.stage === 'READ')
    : (readingIssues.value.length > 0 || result.value?.information?.assistanceFailed || ['FAILED', 'CONFLICT'].includes(result.value?.information?.assistance || ''))
  if (hasWarn) {
    return props.task.warning?.acknowledgedAt ? 'ok' : 'warn'
  }
  if (s === 'done' || result.value?.information) return 'ok'
  return 'todo'
})

const lookupState = computed<StatusIconState>(() => {
  if (props.awaitingRetry) return 'todo'
  const s = stepInfo('LOOKUP')?.state
  if (props.task.status === 'FAILED' && result.value?.information && !result.value?.metadata && !failed.value) return 'fail'
  if (props.sourceWaiting || props.coverWaiting || props.metadataWaiting) return 'wait'
  if (s === 'active') return 'run'
  if (s === 'waiting') return 'wait'
  const hasWarn = hasStructuredFindings.value
    ? findings.value.some(f => f.level === 'WARN' && f.stage === 'LOOKUP')
    : lookupWarnFindings.value.length > 0
  if (hasWarn && !props.task.warning?.acknowledgedAt) return 'warn'
  if (s === 'done' || result.value?.metadata) return 'ok'
  return 'todo'
})

const archiveState = computed<StatusIconState>(() => {
  if (props.awaitingRetry) return 'todo'
  const s = stepInfo('ARCHIVE')?.state
  const saveS = stepInfo('SAVE')?.state
  if (failed.value || (props.task.status === 'FAILED' && Boolean(result.value?.metadata))) return 'fail'
  if (props.pendingActive && result.value?.waiting?.kind === 'TARGET_CONFLICT') return 'wait'
  if (s === 'active' || saveS === 'active') return 'run'
  if (s === 'waiting') return 'wait'
  const hasWarn = hasStructuredFindings.value
    ? findings.value.some(f => f.level === 'WARN' && f.stage === 'ARCHIVE') || Boolean(props.pendingSyncGroup || props.oldOriginalKept)
    : Boolean(props.pendingSyncGroup || props.oldOriginalKept || (result.value?.publication?.failed ?? 0) > 0)
  if (hasWarn) {
    return props.task.warning?.acknowledgedAt ? 'ok' : 'warn'
  }
  if (s === 'done' || result.value?.content || (result.value?.publication?.files?.length ?? 0) > 0) return 'ok'
  return 'todo'
})

// ---- 1-line summaries ----
const readSummary = computed(() => {
  if (isOcrRunning.value && progress.value.pages) {
    const { completed, total } = progress.value.pages
    return `OCR ${completed} / ${total} 页${warningPages.value.length ? ` · ${warningPages.value.length} 页提醒` : ''}`
  }
  const info = result.value?.information
  if (!info) return readState.value === 'run' ? '正在读取文件…' : '待读取'
  const parts = [
    info.format,
    info.bytes ? formatFileSize(info.bytes) : '',
    info.chapters ? `${info.chapters} 章` : '',
  ].filter(Boolean)
  if (warningPages.value.length) parts.push(`${warningPages.value.length} 页建议复核`)
  else if (readingIssues.value.length) parts.push(`${readingIssues.value.length} 条识别提醒`)
  return parts.join(' · ')
})

const lookupSummary = computed(() => {
  if (props.sourceWaiting) return '多个候选待确认，需要你选择'
  if (props.coverWaiting) return '封面待确认'
  if (props.metadataWaiting) return '书目资料待补充确认'
  if (lookupState.value === 'run') return '正在查询外部书源…'
  const meta = result.value?.metadata
  if (!meta) return '等待正文读取完成'
  const adopted = allSources.value.filter(s => s.status === 'FOUND' && (s.fields?.length ?? 0) > 0).map(s => s.name || s.source)
  const foundAny = allSources.value.filter(s => s.status === 'FOUND').map(s => s.name || s.source)
  const failedCount = allSources.value.filter(s => s.status === 'ERROR').length
  const parts: string[] = []
  if (adopted.length) parts.push(`采用 ${adopted.join('、')}`)
  else if (foundAny.length) parts.push(`找到 ${foundAny.join('、')}`)
  else if (meta.selected) parts.push('已使用指定书目')
  if (internetLookup.value?.internet) {
    parts.push(internetFields.value ? t('bookResults.internetPrepared', { fields: internetFields.value })
      : `${t('bookResults.internet')} · ${sourceStatusLabel(internetLookup.value.internet)}`)
  } else if (!parts.length) {
    if (!allSources.value.length) parts.push(t('bookResults.noLookup'))
    else if (!failedCount || failedCount < allSources.value.length) parts.push('未命中联网书源')
  }
  if (failedCount) parts.push(`${failedCount} 个来源失败`)
  if (props.coverFallbackDone) parts.push('已生成文字封面')
  return parts.join(' · ')
})

const archiveSummary = computed(() => {
  if (failed.value) {
    return `${t(failed.value.labelKey)}${failed.value.detail ? `：${failed.value.detail}` : ''}`
  }
  if (props.pendingActive && result.value?.waiting?.kind === 'TARGET_CONFLICT') return '目标位置存在同名文件，等待确认'
  if (archiveState.value === 'run') return '正在保存正文并写入目标存储…'
  if (isSingleStagePublish.value && convertedFiles.value.length > 0) {
    const names = convertedFiles.value.map(f => f.path.split('/').pop()).filter(Boolean)
    return names.length === 1 ? `已生成 ${names[0]}` : `已生成 ${convertedFiles.value.length} 个转换文件`
  }
  const parts: string[] = []
  if (result.value?.content?.chapters) parts.push(`正文 ${result.value.content.chapters} 章已入库`)
  const fileCount = result.value?.publication?.files?.length ?? 0
  if (fileCount) parts.push(`已归档 ${fileCount} 个文件`)
  if (props.pendingSyncGroup) parts.push('作品组清单待同步')
  if (props.oldOriginalKept) parts.push('已保留旧原件')
  return parts.length ? parts.join(' · ') : '等待前面步骤完成'
})

// ---- Smart default expansion: focus problem step when active/failed/waiting, expand executed steps when completed ----
const expanded = ref<Record<'read' | 'lookup' | 'archive', boolean>>({
  read: false,
  lookup: false,
  archive: false,
})

function computeAutoExpand() {
  const isActionTask = Boolean(
    props.task.status === 'RUNNING'
    || props.task.status === 'FAILED'
    || props.task.status === 'PENDING_ARBITRATION'
    || props.awaitingRetry
    || props.sourceWaiting
    || props.coverWaiting
    || props.metadataWaiting
    || props.pendingActive,
  )

  if (isActionTask) {
    expanded.value = {
      read: showReadStep.value && (
        ['run', 'fail', 'wait', 'warn'].includes(readState.value)
        || readingIssues.value.length > 0
        || (props.pendingActive && result.value?.waiting?.kind === 'DOCUMENT_PURPOSE')
      ),
      lookup: showLookupStep.value && (
        ['run', 'fail', 'wait', 'warn'].includes(lookupState.value)
        || Boolean(props.sourceWaiting || props.coverWaiting || props.metadataWaiting)
        || Boolean(props.reviewNotices?.some(n => n.code !== 'ocr'))
      ),
      archive: isSingleStagePublish.value
        || ['run', 'fail', 'wait', 'warn'].includes(archiveState.value)
        || Boolean(props.pendingSyncGroup || props.oldOriginalKept || props.orphanError || correction.value),
    }
    return
  }

  expanded.value = {
    read: showReadStep.value && Boolean(result.value?.information || readingIssues.value.length > 0),
    lookup: showLookupStep.value && Boolean(result.value?.metadata || allSources.value.length > 0 || props.reviewNotices?.length),
    archive: isSingleStagePublish.value
      || ['fail', 'wait', 'warn'].includes(archiveState.value)
      || Boolean(props.pendingSyncGroup || props.oldOriginalKept || props.orphanError || correction.value),
  }
}

watch(
  () => [
    props.task.id,
    props.task.status,
    readState.value,
    lookupState.value,
    archiveState.value,
    props.sourceWaiting,
    props.coverWaiting,
    props.metadataWaiting,
    props.pendingSyncGroup?.id,
  ],
  computeAutoExpand,
  { immediate: true },
)

function toggleStep(key: 'read' | 'lookup' | 'archive') {
  expanded.value[key] = !expanded.value[key]
}

function focusStep(key: 'read' | 'lookup' | 'archive') {
  expanded.value[key] = true
  const el = document.querySelector(`[data-flow-step="${key}"]`)
  el?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
}

// ---- Slide-over Run Log Drawer ----
const logDrawerOpen = ref(false)
function openLogs() {
  logDrawerOpen.value = true
}

const archiveStageEntries = computed(() => {
  const stages = result.value?.archiveStages ?? {}
  return Object.entries(stages).map(([key, val]) => ({
    key,
    status: val?.status ?? 'UNKNOWN',
    updatedAt: val?.updatedAt ?? '',
    error: val?.error ?? '',
  }))
})

defineExpose({ focusStep, openLogs })
</script>

<template>
  <section class="td-flow-wrap" data-testid="book-processing-results">
    <div class="td-sec-head">
      <h2 class="td-sec-title">处理流程</h2>
      <button type="button" class="td-log-trigger" data-testid="task-open-logs" @click="openLogs">
        <v-icon icon="mdi-text-box-outline" size="14" />
        <span>运行日志<template v-if="task.currentAttemptNo"> · 第 {{ task.currentAttemptNo }} 轮</template></span>
      </button>
    </div>

    <!-- 历史任务（无 organizationOutcome）：保持既有 NodeAttemptTimeline 契约 -->
    <div v-if="!result" class="td-flow td-flow-legacy" data-testid="node-attempt-timeline">
      <div class="td-legacy-head">{{ t('bookResults.historical') }}</div>
      <v-alert v-if="nodeAttemptsError" type="error" variant="tonal" role="alert" class="ma-4" data-testid="node-attempts-error">
        {{ nodeAttemptsError }}
        <v-btn size="small" variant="text" :loading="nodeAttemptsLoading" data-testid="node-attempts-retry" @click="emit('retryNodeAttempts')">{{ t('common.retry') }}</v-btn>
      </v-alert>
      <v-progress-linear v-else-if="nodeAttemptsLoading && !(nodeAttempts?.length)" indeterminate color="primary" />
      <div v-else class="pa-4">
        <NodeAttemptTimeline
          compact
          :attempts="(nodeAttempts || []).map(a => ({ ...a, retryable: false }))"
          :task-status="task.status"
        />
      </div>
    </div>

    <!-- 标准单本处理流水线（合并进度与过程，按真实执行阶段渲染，不摆空步骤） -->
    <div v-else class="td-flow" :class="{ 'is-acked': task.warning?.acknowledgedAt }" data-testid="task-progress-steps">
      <!-- 资源库扫描任务专属视图 -->
      <div v-if="isLibraryScan && result.result" class="td-step is-ok is-open" data-testid="library-scan-progress" aria-live="polite">
        <div class="td-step-head">
          <StatusIcon :state="task.status === 'RUNNING' ? 'run' : task.status === 'FAILED' ? 'fail' : 'ok'" />
          <span class="td-step-name">{{ t('resourceLibraries.scanPackageTitle') }}</span>
        </div>
        <div class="td-step-body">
          <div class="d-flex flex-wrap ga-3 mb-2 text-body-2">
            <span v-for="key in (['scanned','manifests','restored','skipped','missing','failed'] as const)" :key="key">
              {{ t(`resourceLibraries.scanCounts.${key}`) }} <strong>{{ result.result[key] ?? 0 }}</strong>
            </span>
          </div>
          <p v-for="(count, type) in result.result.types" :key="type" class="td-muted-note">{{ type }} · {{ count }}</p>
          <p v-for="error in result.result.errors" :key="error" class="td-error-note">{{ error }}</p>
        </div>
      </div>

      <!-- STEP 1: 读取与 OCR -->
      <div v-if="showReadStep" class="td-step" :class="[`is-${readState}`, { 'is-open': expanded.read }]" data-flow-step="read" data-stage="READ" :data-state="stepInfo('READ')?.state || 'todo'">
        <button type="button" class="td-step-head" :aria-expanded="expanded.read" @click="toggleStep('read')">
          <StatusIcon :state="readState" />
          <span class="td-step-name">读取正文</span>
          <span class="td-step-sum">{{ readSummary }}</span>
          <span v-if="stepDuration('READ')" class="td-step-dur" data-testid="task-progress-stage-elapsed">{{ stepDuration('READ') }}</span>
          <v-icon icon="mdi-chevron-right" size="16" class="td-step-chev" />
        </button>
        <div v-if="expanded.read" class="td-step-body">
          <!-- 文档用途待确认面板 -->
          <slot name="purpose-panel" />

          <!-- OCR 页面方块图（严格最多 100 格分桶） -->
          <OcrPageMap
            v-if="ocrTotalPages > 0 && (isOcrRunning || warningPages.length > 0 || result.information?.format === 'PDF')"
            :total-pages="ocrTotalPages"
            :completed-pages="progress.pages?.completed ?? null"
            :warning-pages="warningPages"
            :running="isOcrRunning"
            :max-cells="100"
            :clickable="Boolean(savedReaderTarget)"
            class="mb-3"
            @select-page="p => emit('openReaderPage', p)"
          />

          <!-- OCR 运行页数（兼容 task-progress-pages 契约） -->
          <div v-if="progress.pages" class="td-ocr-live-text" data-testid="task-progress-pages">
            已识别 {{ progress.pages.completed }} / {{ progress.pages.total }} 页
          </div>

          <!-- OCR 建议复核提醒块 -->
          <div v-if="readingIssues.length" class="td-callout is-warn" data-testid="task-ocr-detail">
            <div class="td-callout-title">
              <v-icon icon="mdi-alert-outline" size="15" />
              <span>
                {{ t('taskNotices.ocrDetailTitle', { count: readingIssues.length }) }}
                <template v-if="warningPages.length"> · {{ t('taskNotices.ocrPages', { pages: warningPages.join('、') }) }}</template>
              </span>
            </div>
            <p v-for="(w, idx) in readingIssues" :key="idx" class="td-callout-line">{{ w }}</p>
            <div v-if="savedReaderTarget && warningPages.length" class="td-callout-actions">
              <v-btn size="x-small" variant="tonal" prepend-icon="mdi-open-in-new" @click="emit('openReaderPage', warningPages[0]!)">
                在阅读器打开第 {{ warningPages[0] }} 页
              </v-btn>
            </div>
          </div>

          <!-- 常规文件提取增量信息（格式体积已在标题行展示，不重复） -->
          <dl v-if="result.information && (result.information.fields?.length || (result.information.assistance && te(`bookResults.aiStates.${result.information.assistance}`)))" class="td-kv mt-2">
            <template v-if="result.information.fields?.length">
              <dt>提取字段</dt>
              <dd>{{ fieldList(result.information.fields) }}</dd>
            </template>
            <template v-if="result.information.assistance && te(`bookResults.aiStates.${result.information.assistance}`)">
              <dt>身份识别</dt>
              <dd :class="{ 'text-warning': ['FAILED', 'CONFLICT'].includes(result.information.assistance) }">
                {{ t(`bookResults.aiStates.${result.information.assistance}`) }}
              </dd>
            </template>
          </dl>

          <!-- 文本归一化等纯信息统计 -->
          <p v-for="(note, idx) in readingInfo" :key="idx" class="td-muted-note mt-2">{{ note }}</p>
        </div>
      </div>

      <!-- STEP 2: 查资料与核对 -->
      <div v-if="showLookupStep" class="td-step" :class="[`is-${lookupState}`, { 'is-open': expanded.lookup }]" data-flow-step="lookup" data-stage="LOOKUP" :data-state="stepInfo('LOOKUP')?.state || 'todo'">
        <button type="button" class="td-step-head" :aria-expanded="expanded.lookup" @click="toggleStep('lookup')">
          <StatusIcon :state="lookupState" />
          <span class="td-step-name">查资料</span>
          <span class="td-step-sum">{{ lookupSummary }}</span>
          <span v-if="stepDuration('LOOKUP')" class="td-step-dur" data-testid="task-progress-stage-elapsed">{{ stepDuration('LOOKUP') }}</span>
          <v-icon icon="mdi-chevron-right" size="16" class="td-step-chev" />
        </button>
        <div v-if="expanded.lookup" class="td-step-body">
          <!-- 待裁决 / 待确认真实面板 -->
          <div v-if="sourceWaiting" class="td-callout is-warn mb-3">
            <div class="td-callout-title">
              <v-icon icon="mdi-gavel" size="15" />
              <span>存在多个书源候选，需要你确认作品身份</span>
            </div>
            <div class="td-callout-actions">
              <v-btn size="small" color="primary" variant="flat" prepend-icon="mdi-gavel" @click="emit('openArbitration')">选择匹配候选</v-btn>
              <v-btn size="small" variant="tonal" prepend-icon="mdi-magnify" @click="emit('openSearch')">手动搜索书源</v-btn>
            </div>
          </div>
          <p v-if="coverWaiting" class="td-muted-note mb-2" data-testid="task-cover-waiting">{{ t('taskDetail.coverWaitingHint') }}</p>
          <p v-if="metadataWaiting" class="td-muted-note mb-2" data-testid="task-metadata-waiting">{{ t('taskDetail.metadataWaitingHint') }}</p>
          <slot name="lookup-panels" />

          <!-- 本阶段作品级警告（如未命中外部资料兜底入库、必填字段缺失）；确认后降级为弱提示仍保留原原因可溯 -->
          <div v-if="lookupWarnFindings.length" class="td-callout mb-3" :class="task.warning?.acknowledgedAt ? 'is-info' : 'is-warn'" data-testid="task-lookup-warnings">
            <div v-for="finding in lookupWarnFindings" :key="finding.code" class="td-callout-title">
              <v-icon :icon="task.warning?.acknowledgedAt ? 'mdi-check-circle-outline' : 'mdi-alert-outline'" size="15" />
              <span>{{ finding.summary }}<template v-if="task.warning?.acknowledgedAt">（已确认）</template></span>
            </div>
          </div>

          <!-- 命中与异常来源列表（状态与失败原因紧跟书源名，不在超宽屏甩到最右；未命中默认折叠降噪） -->
          <div v-if="hitOrErrorSources.length" class="td-rows">
            <div v-for="src in hitOrErrorSources" :key="src.source" class="td-row td-row-inline">
              <StatusIcon :state="src.status === 'ERROR' ? 'fail' : src.partial ? 'warn' : 'ok'" :size="14" />
              <div class="td-row-main">
                <strong>{{ src.name || src.source }}</strong>
                <span class="td-src-badge" :class="src.status === 'ERROR' ? 'is-error' : src.partial ? 'is-warn' : 'is-ok'">
                  {{ src.partial ? t('bookResults.partialSource') : sourceStatusLabel(src.status) }}
                </span>
                <span v-if="src.status === 'ERROR' && src.summary" class="td-row-err">{{ src.summary }}</span>
                <span v-else-if="src.fields?.length" class="td-row-sub">提供：{{ fieldList(src.fields) }}</span>
                <span v-else-if="src.partial" class="td-row-sub">{{ t('bookResults.partialSourceDetail') }}</span>
              </div>
            </div>
          </div>

          <div v-if="missedSources.length" class="td-missed-wrap">
            <button type="button" class="td-more-btn" @click="showMissedSources = !showMissedSources">
              <v-icon :icon="showMissedSources ? 'mdi-chevron-down' : 'mdi-plus'" size="14" />
              <span>{{ showMissedSources ? '收起未命中来源' : `${missedSources.length} 个未命中来源（${missedSources.map(s => s.name || s.source).join('、')}）` }}</span>
            </button>
            <div v-if="showMissedSources" class="td-rows mt-1">
              <div v-for="src in missedSources" :key="src.source" class="td-row td-row-inline is-muted">
                <StatusIcon state="todo" :size="13" />
                <div class="td-row-main">
                  <span>{{ src.name || src.source }}</span>
                  <span class="td-row-sub">{{ sourceStatusLabel(src.status) }}</span>
                </div>
              </div>
            </div>
          </div>

          <div v-if="internetLookup?.internet" class="td-rows mt-2" data-testid="task-internet-lookup">
            <div class="td-row">
              <StatusIcon :state="internetLookup.internet === 'ERROR' ? 'fail' : internetFields ? 'ok' : 'todo'" :size="14" />
              <div class="td-row-main">
                <span>{{ t('bookResults.internet') }} · {{ sourceStatusLabel(internetLookup.internet) }}</span>
                <span v-if="internetFields" class="td-row-sub">{{ t('bookResults.internetPrepared', { fields: internetFields }) }}</span>
                <span v-if="internetLookup.internetFailure && te(`internetExtraction.errors.${internetLookup.internetFailure}`)" class="td-row-err">
                  {{ t(`internetExtraction.errors.${internetLookup.internetFailure}`) }}
                </span>
              </div>
            </div>
            <details v-if="hasInternetDiagnostics" class="td-missed-wrap">
              <summary class="td-more-btn">{{ t('internetMetadata.attempts') }}</summary>
              <p v-for="(search, index) in internetLookup.searches" :key="index" class="td-muted-note">
                {{ t('bookResults.searchCount', { provider: providerName(search.provider), count: search.count }) }}
                <template v-if="!['FOUND', 'EMPTY'].includes(search.status)">
                  · {{ te(`internetMetadata.status.${search.status}`) ? t(`internetMetadata.status.${search.status}`) : sourceStatusLabel('ERROR') }}
                </template>
              </p>
              <template v-if="internetLookup.details">
                <p v-if="internetLookup.details.unavailable" class="td-muted-note">{{ t('bookResults.detailsUnavailable') }}</p>
                <p v-if="internetLookup.details.attempted > internetLookup.details.failed" class="td-muted-note">
                  {{ t('bookResults.detailsChecked', { count: internetLookup.details.attempted - internetLookup.details.failed }) }}
                </p>
                <p v-if="internetLookup.details.failed" class="td-muted-note">{{ t('bookResults.detailsFailed', { count: internetLookup.details.failed }) }}</p>
                <p v-if="internetLookup.details.covers" class="td-muted-note">{{ t('bookResults.detailCovers', { count: internetLookup.details.covers }) }}</p>
              </template>
              <p v-if="internetLookup.partialSearchFailure" class="td-muted-note">{{ t('bookResults.partialSearch') }}</p>
            </details>
          </div>

          <!-- 扩展补充 -->
          <div v-if="result.metadata?.supplements?.length" class="td-rows mt-2">
            <div v-for="(ext, idx) in result.metadata.supplements" :key="idx" class="td-row">
              <StatusIcon :state="ext.status === 'FAILED' ? 'warn' : 'ok'" :size="14" />
              <div class="td-row-main">
                <span>{{ ext.name || ext.extension }}</span>
                <span v-if="ext.fields?.length" class="td-row-sub">补充：{{ fieldList(ext.fields) }}</span>
              </div>
              <span class="td-row-meta">{{ ext.status === 'FAILED' ? t('bookResults.supplementFailed') : supplementStatus(ext.status) }}</span>
            </div>
          </div>

          <!-- 封面回退说明 -->
          <p v-if="coverFallbackDone" class="td-muted-note mt-2" data-testid="task-cover-fallback">
            {{ t('taskNotices.coverFallbackDone') }}
          </p>

          <!-- 其他需关注提醒（兼容 task-notices 契约；已归位到 lookupWarnFindings 的项不重复显示） -->
          <ul v-if="reviewNotices?.filter(n => !lookupWarnFindings.some(f => f.code === n.code)).length" class="td-notice-ul mt-2" data-testid="task-notices">
            <li v-for="n in reviewNotices.filter(item => !lookupWarnFindings.some(f => f.code === item.code))" :key="n.code">{{ n.text }}</li>
          </ul>
        </div>
      </div>

      <!-- STEP 3: 归档与入库（单步转换任务显示为「格式转换与归档」） -->
      <div v-if="!isLibraryScan" class="td-step" :class="[`is-${archiveState}`, { 'is-open': expanded.archive }]" data-flow-step="archive" data-stage="ARCHIVE" :data-state="stepInfo('ARCHIVE')?.state || 'todo'">
        <button type="button" class="td-step-head" :aria-expanded="expanded.archive" @click="toggleStep('archive')">
          <StatusIcon :state="archiveState" />
          <span class="td-step-name">{{ archiveStepTitle }}</span>
          <span class="td-step-sum">{{ archiveSummary }}</span>
          <span v-if="stepDuration('ARCHIVE')" class="td-step-dur" data-testid="task-progress-stage-elapsed">{{ stepDuration('ARCHIVE') }}</span>
          <v-icon icon="mdi-chevron-right" size="16" class="td-step-chev" />
        </button>
        <div v-if="expanded.archive" class="td-step-body">
          <!-- 同名目标冲突裁决面板 -->
          <slot name="conflict-panel" />

          <!-- 失败诊断与恢复操作 -->
          <div v-if="failed" class="td-callout is-fail mb-3" data-testid="task-failure-stage">
            <div class="td-callout-title">
              <v-icon icon="mdi-alert-circle-outline" size="15" />
              <span>{{ t('taskNotices.stageTitle') }}：{{ t(failed.labelKey) }}</span>
            </div>
            <p v-if="failed.detail" class="td-callout-line" data-testid="task-failure-reason">
              {{ t('taskNotices.stageReason', { reason: failed.detail }) }}
            </p>
            <p v-if="stageCompleted.length" class="td-callout-line is-muted" data-testid="task-failure-completed">
              {{ t('taskNotices.stageCompleted', { steps: stageCompleted.join('、') }) }}
            </p>
            <div v-if="failed.stage === 'oldOriginalCleanup' && oldOriginalReview?.items?.length" class="td-old-list" data-testid="task-old-original-items">
              <p class="td-callout-line"><strong>{{ t('taskNotices.oldOriginalAffectedTitle') }}</strong></p>
              <ul>
                <li v-for="item in oldOriginalReview.items" :key="item.assetFileId">
                  <span class="mono">{{ item.remotePath }}</span> · {{ item.reason }}
                </li>
              </ul>
            </div>
            <v-alert v-if="keepOldError && !keepOldPendingDisplay && failed.stage === 'oldOriginalCleanup'" type="error" variant="tonal" density="compact" class="my-2" role="alert" data-testid="task-keep-old-error">
              {{ keepOldError }}
            </v-alert>
            <template v-if="keepOldPendingDisplay && failed.stage === 'oldOriginalCleanup'" />
            <template v-else-if="canKeepOldAndFinish">
              <p class="td-callout-line is-muted" data-testid="task-old-original-scope-hint">{{ t('taskNotices.oldOriginalKeepScopeHint') }}</p>
              <div class="td-callout-actions">
                <v-btn size="small" color="warning" variant="tonal" prepend-icon="mdi-check-circle-outline" :loading="keepingOldOriginal" data-testid="task-keep-old-and-finish" @click="emit('keepOldAndFinish')">
                  {{ t('taskNotices.oldOriginalKeepAction') }}
                </v-btn>
              </div>
            </template>
            <template v-else-if="canContinueSavedKeepOld">
              <p class="td-callout-line is-muted" data-testid="task-keep-old-saved-hint">{{ t('taskNotices.oldOriginalKeepSavedHint') }}</p>
              <div class="td-callout-actions">
                <v-btn size="small" color="primary" variant="tonal" prepend-icon="mdi-play-circle-outline" :loading="keepingOldOriginal" data-testid="task-keep-old-continue" @click="emit('keepOldAndFinish')">
                  {{ t('taskNotices.oldOriginalKeepContinueAction') }}
                </v-btn>
              </div>
            </template>
            <template v-else-if="canRetryOldCleanup">
              <p class="td-callout-line is-muted" data-testid="task-old-original-transient-hint">{{ t('taskNotices.oldOriginalTransientHint') }}</p>
              <div class="td-callout-actions">
                <v-btn size="small" color="primary" variant="tonal" prepend-icon="mdi-refresh" :loading="retrying" data-testid="task-retry-cleanup" @click="emit('retry')">
                  {{ t('taskNotices.oldOriginalRetryCleanup') }}
                </v-btn>
              </div>
            </template>
            <div v-else class="td-callout-actions">
              <v-btn size="small" variant="tonal" prepend-icon="mdi-refresh" :loading="retrying" @click="emit('retry')">{{ t('common.retry') }}</v-btn>
              <v-btn size="small" variant="text" @click="openLogs">查看运行日志</v-btn>
            </div>
          </div>

          <p v-else-if="orphanError && task.errorMessage" class="td-callout is-fail mb-3" data-testid="task-orphan-error">
            {{ task.errorMessage }}
          </p>

          <!-- 保留旧原件回执 -->
          <div v-if="oldOriginalKept && oldOriginalReview?.items?.length" class="td-callout is-warn mb-3" data-testid="task-old-original-retained">
            <div class="td-callout-title">{{ t('taskNotices.oldOriginalRetainedTitle') }}</div>
            <ul class="td-old-ul">
              <li v-for="item in oldOriginalReview.items" :key="item.assetFileId">
                <span class="mono">{{ item.remotePath }}</span> · {{ item.reason }}
              </li>
            </ul>
            <ul v-if="reviewNotices?.length" class="td-notice-ul mt-1" data-testid="task-notices">
              <li v-for="n in reviewNotices" :key="n.code">{{ n.text }}</li>
            </ul>
          </div>

          <!-- 作品组待同步提示 -->
          <div v-if="pendingSyncGroup" class="td-callout is-info mb-3" data-testid="task-sync-pending">
            <div class="td-callout-title">{{ t('taskNotices.syncTitle') }}</div>
            <p class="td-callout-line">
              <span v-if="comparisonState === 'NO_COMPARABLE'">{{ t('taskNotices.syncNoComparable') }}</span>
              {{ t('taskNotices.syncPending') }}
            </p>
            <div class="td-callout-actions">
              <v-btn size="x-small" variant="tonal" prepend-icon="mdi-sync" data-testid="task-sync-open"
                :to="{ path: `/resource-libraries/collections/${pendingSyncGroup.id}`, query: { returnTo: returnToPath } }">
                {{ t('taskNotices.syncOpen') }}
              </v-btn>
            </div>
          </div>

          <!-- 已落盘文件清单 -->
          <div v-if="result.publication?.files?.length || result.content" class="td-rows">
            <div v-if="result.content" class="td-row">
              <StatusIcon state="ok" :size="14" />
              <div class="td-row-main">正文入库 · {{ result.content.chapters }} 章目录已保存</div>
              <span class="td-row-meta">已完成</span>
            </div>
            <div v-for="(file, idx) in result.publication?.files" :key="idx" class="td-row saved-file">
              <StatusIcon state="ok" :size="14" />
              <div class="td-row-main td-row-path">
                <span class="td-file-role">{{ roleName(file.role) }}</span>
                <PathText :path="displaySavedPath(file)" :copy-value="file.path" />
              </div>
              <span class="td-row-meta">已写入</span>
            </div>
          </div>

          <div v-if="correction" class="td-callout mt-2" :class="correction.status === 'COMPLETED' ? 'is-info' : 'is-warn'" :data-status="correction.status" data-testid="archive-correction">
            <div class="td-callout-title">
              <span>{{ t(`bookResults.correction.${correctionStatusKey}`) }}</span>
              <span v-if="correction.error" class="td-callout-line is-muted"> · {{ correction.error }}</span>
            </div>
          </div>

          <p v-if="result.archiveStages?.originalTransfer?.status === 'SKIPPED'" class="td-muted-note mt-2" data-testid="original-transfer-skipped">
            {{ t('bookResults.originalSkipped') }}<span v-if="result.archiveStages.originalTransfer.error"> · {{ result.archiveStages.originalTransfer.error }}</span>
          </p>
          <p v-for="(fItem, idx) in result.publication?.failures" :key="idx" class="td-error-note mt-2" data-testid="publication-failure">
            {{ t('bookResults.failureRole', { role: roleName(fItem.role), reason: fItem.reason || '' }) }}
          </p>
        </div>
      </div>
    </div>

    <!-- 仅在存在未归属到具体步骤的附注（如 OCR 归一化统计）时渲染，避免与「查资料」重复 -->
    <details v-if="remainingNotesCount > 0 && !awaitingRetry" class="td-notes-bar" data-testid="task-info-notes">
      <summary>
        <v-icon icon="mdi-information-outline" size="14" />
        <span>其他附注（{{ remainingNotesCount }} 条）</span>
        <v-icon icon="mdi-chevron-down" size="15" />
      </summary>
      <div class="td-notes-content">
        <p v-for="n in remainingInfoNotices" :key="n.code">{{ n.text }}</p>
        <p v-for="(note, idx) in readingInfo" :key="idx">{{ note }}</p>
      </div>
    </details>

    <!-- 右侧滑出运行日志抽屉（手机端底部弹出） -->
    <teleport to="body">
      <div v-if="logDrawerOpen" class="td-drawer-scrim" @click="logDrawerOpen = false" />
      <aside v-if="logDrawerOpen" class="td-drawer" role="dialog" aria-label="运行日志" data-testid="task-log-drawer">
        <header class="td-drawer-head">
          <div>
            <h3>运行日志</h3>
            <span class="td-drawer-sub">第 {{ task.currentAttemptNo || 1 }} 轮 · {{ task.status }}</span>
          </div>
          <v-btn icon="mdi-close" variant="text" size="small" aria-label="关闭" @click="logDrawerOpen = false" />
        </header>
        <div class="td-drawer-body">
          <div v-if="archiveStageEntries.length" class="td-drawer-sec">
            <div class="td-drawer-sec-title">归档阶段状态</div>
            <div v-for="entry in archiveStageEntries" :key="entry.key" class="td-log-row">
              <StatusIcon :state="entry.status === 'FAILED' ? 'fail' : entry.status === 'PENDING' ? 'todo' : 'ok'" :size="14" />
              <div class="td-log-row-main">
                <div class="td-log-row-name">{{ te(`progress.archiveStage.${entry.key}`) ? t(`progress.archiveStage.${entry.key}`) : entry.key }}</div>
                <div class="mono td-log-row-meta">{{ entry.key }} · {{ entry.status }}</div>
                <pre v-if="entry.error" class="td-log-err">{{ entry.error }}</pre>
              </div>
            </div>
          </div>

          <div v-if="task.errorMessage" class="td-drawer-sec">
            <div class="td-drawer-sec-title">服务端错误信息</div>
            <pre class="td-log-err">{{ task.errorMessage }}</pre>
          </div>

          <div v-if="!result && nodeAttempts?.length" class="td-drawer-sec">
            <div class="td-drawer-sec-title">历史节点记录</div>
            <NodeAttemptTimeline compact :attempts="nodeAttempts.map(a => ({ ...a, retryable: false }))" :task-status="task.status" />
          </div>

          <div class="td-drawer-sec" data-testid="task-diagnostics">
            <div class="td-drawer-sec-title">追踪标识</div>
            <dl class="td-kv">
              <dt>任务 ID</dt><dd class="mono">{{ task.id }}</dd>
              <template v-if="task.jobId"><dt>作业 ID</dt><dd class="mono">{{ task.jobId }}</dd></template>
              <template v-if="task.runId"><dt>运行 ID</dt><dd class="mono">{{ task.runId }}</dd></template>
              <template v-if="result?.startedAt"><dt>开始时间</dt><dd class="mono">{{ result.startedAt }}</dd></template>
              <template v-if="result?.finishedAt"><dt>结束时间</dt><dd class="mono">{{ result.finishedAt }}</dd></template>
            </dl>
          </div>
        </div>
      </aside>
    </teleport>
  </section>
</template>

<style scoped>
.td-flow-wrap { min-width: 0; }
.td-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 0 0 10px;
}
.td-sec-title {
  margin: 0;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.05em;
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-log-trigger {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 500;
  color: rgb(var(--v-theme-on-surface-variant));
  background: transparent;
  border: 0;
  padding: 4px 8px;
  border-radius: 6px;
  cursor: pointer;
  transition: background-color 0.15s, color 0.15s;
}
.td-log-trigger:hover {
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: rgb(var(--v-theme-on-surface));
}

.td-flow {
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: var(--radius-lg, 12px);
  background: rgb(var(--v-theme-surface));
  overflow: hidden;
}
.td-legacy-head {
  padding: 12px 16px 0;
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.td-step + .td-step {
  border-top: 1px solid rgb(var(--v-theme-border-color));
}
.td-step-head {
  width: 100%;
  min-height: 50px;
  padding: 10px 16px;
  display: grid;
  grid-template-columns: 20px 84px minmax(0, 1fr) auto 16px;
  gap: 12px;
  align-items: center;
  text-align: left;
  background: transparent;
  border: 0;
  color: inherit;
  cursor: pointer;
  position: relative;
  transition: background-color 0.14s;
}
.td-step-head:hover {
  background: rgba(var(--v-theme-on-surface), 0.035);
}
.td-step-head::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 2.5px;
  background: transparent;
}
.td-step.is-run .td-step-head::before { background: rgb(var(--v-theme-primary)); }
.td-step.is-wait .td-step-head::before,
.td-step.is-warn .td-step-head::before { background: rgb(var(--v-theme-warning)); }
.td-step.is-fail .td-step-head::before { background: rgb(var(--v-theme-error)); }
.td-flow.is-acked .td-step.is-warn .td-step-head::before { background: transparent; }

.td-step-name {
  font-size: 13.5px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
  white-space: nowrap;
}
.td-step.is-todo .td-step-name {
  color: rgb(var(--v-theme-on-surface-variant));
  font-weight: 500;
}
.td-step-sum {
  font-size: 13px;
  color: rgb(var(--v-theme-on-surface-variant));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.td-step.is-fail .td-step-sum { color: rgb(var(--v-theme-error)); }
.td-step.is-wait .td-step-sum { color: rgb(var(--v-theme-warning)); }
.td-step-dur {
  font-family: var(--font-mono, monospace);
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.td-step-chev {
  color: rgb(var(--v-theme-on-surface-variant));
  transition: transform 0.16s ease;
}
.td-step.is-open .td-step-chev {
  transform: rotate(90deg);
}

.td-step-body {
  padding: 4px 18px 18px 48px;
}

.td-kv {
  display: grid;
  grid-template-columns: 76px minmax(0, 1fr);
  gap: 6px 14px;
  margin: 0;
  font-size: 13px;
}
.td-kv dt { color: rgb(var(--v-theme-on-surface-variant)); }
.td-kv dd { margin: 0; color: rgb(var(--v-theme-on-surface)); min-width: 0; overflow-wrap: anywhere; }

.td-rows { display: flex; flex-direction: column; }
.td-row {
  display: grid;
  grid-template-columns: 16px minmax(0, 1fr) auto;
  gap: 10px;
  align-items: center;
  padding: 7px 0;
  font-size: 13px;
}
.td-row.td-row-inline {
  grid-template-columns: 16px minmax(0, 1fr);
  align-items: start;
}
.td-row.td-row-inline > :first-child { margin-top: 3px; }
.td-row + .td-row { border-top: 1px dashed rgba(var(--v-theme-border-color), 0.7); }
.td-row.is-muted { opacity: 0.72; }
.td-row-main { min-width: 0; display: flex; align-items: baseline; flex-wrap: wrap; gap: 4px 8px; }
.td-row-path { align-items: center; flex-wrap: nowrap; }
.td-file-role { flex: none; font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); min-width: 56px; }
.td-row-sub { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); min-width: 0; overflow-wrap: anywhere; }
.td-row-err { font-size: 12px; color: rgb(var(--v-theme-error)); opacity: 0.9; line-height: 1.5; min-width: 0; overflow-wrap: anywhere; }
.td-src-badge {
  display: inline-flex;
  align-items: center;
  font-size: 11px;
  font-weight: 550;
  padding: 0 6px;
  height: 18px;
  border-radius: 4px;
  white-space: nowrap;
}
.td-src-badge.is-ok { background: rgba(var(--v-theme-on-surface), 0.06); color: rgb(var(--v-theme-on-surface-variant)); }
.td-src-badge.is-warn { background: rgba(var(--v-theme-warning), 0.14); color: rgb(var(--v-theme-warning)); }
.td-src-badge.is-error { background: rgba(var(--v-theme-error), 0.14); color: rgb(var(--v-theme-error)); }
.td-row-meta { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); white-space: nowrap; }
.td-row-meta.is-error { color: rgb(var(--v-theme-error)); }

.td-missed-wrap { margin-top: 6px; }
.td-more-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 12.5px;
  cursor: pointer;
}
.td-more-btn:hover { color: rgb(var(--v-theme-on-surface)); }

.td-callout {
  padding: 12px 14px;
  border-radius: var(--radius-md, 8px);
  font-size: 13px;
  line-height: 1.6;
}
.td-callout.is-warn { background: rgba(var(--v-theme-warning), 0.1); border: 1px solid rgba(var(--v-theme-warning), 0.25); }
.td-callout.is-fail { background: rgba(var(--v-theme-error), 0.1); border: 1px solid rgba(var(--v-theme-error), 0.28); }
.td-callout.is-info { background: rgba(var(--v-theme-info), 0.1); border: 1px solid rgba(var(--v-theme-info), 0.25); }
.td-callout-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
  margin-bottom: 4px;
}
.td-callout.is-warn .td-callout-title { color: rgb(var(--v-theme-warning)); }
.td-callout.is-fail .td-callout-title { color: rgb(var(--v-theme-error)); }
.td-callout.is-info .td-callout-title { color: rgb(var(--v-theme-info)); }
.td-callout-line { margin: 2px 0; font-size: 12.5px; color: rgb(var(--v-theme-on-surface)); overflow-wrap: anywhere; }
.td-callout-line.is-muted { color: rgb(var(--v-theme-on-surface-variant)); }
.td-callout-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }

.td-ocr-live-text { font-size: 12px; color: rgb(var(--v-theme-primary)); font-variant-numeric: tabular-nums; margin-bottom: 8px; }
.td-muted-note { margin: 0; font-size: 12.5px; color: rgb(var(--v-theme-on-surface-variant)); line-height: 1.6; }
.td-error-note { margin: 0; font-size: 12.5px; color: rgb(var(--v-theme-error)); line-height: 1.6; }
.td-notice-ul, .td-old-ul, .td-old-list ul { margin: 4px 0 0; padding-left: 18px; font-size: 12.5px; line-height: 1.65; }
.mono { font-family: var(--font-mono, monospace); font-size: 12px; }

.td-notes-bar {
  margin-top: 12px;
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: var(--radius-md, 8px);
  background: rgba(var(--v-theme-surface), 0.65);
  padding: 8px 14px;
}
.td-notes-bar > summary {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  color: rgb(var(--v-theme-on-surface-variant));
  cursor: pointer;
  list-style: none;
}
.td-notes-bar > summary::-webkit-details-marker { display: none; }
.td-notes-content {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid rgb(var(--v-theme-border-color));
  font-size: 12.5px;
  color: rgb(var(--v-theme-on-surface-variant));
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.td-notes-content p { margin: 0; line-height: 1.6; }

/* Slide-over Log Drawer */
.td-drawer-scrim {
  position: fixed;
  inset: 0;
  z-index: 2100;
  background: rgba(0, 0, 0, 0.48);
}
.td-drawer {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  width: min(540px, 100vw);
  z-index: 2101;
  background: rgb(var(--v-theme-surface));
  border-left: 1px solid rgb(var(--v-theme-border-color));
  display: flex;
  flex-direction: column;
  box-shadow: -12px 0 36px rgba(0, 0, 0, 0.35);
}
.td-drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 20px;
  border-bottom: 1px solid rgb(var(--v-theme-border-color));
}
.td-drawer-head h3 { margin: 0; font-size: 15px; font-weight: 600; }
.td-drawer-sub { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); }
.td-drawer-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px 20px 28px;
  display: flex;
  flex-direction: column;
  gap: 20px;
}
.td-drawer-sec-title {
  font-size: 12px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface-variant));
  margin-bottom: 10px;
}
.td-log-row {
  display: grid;
  grid-template-columns: 16px minmax(0, 1fr);
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px solid rgba(var(--v-theme-border-color), 0.7);
  align-items: start;
}
.td-log-row-name { font-size: 13px; color: rgb(var(--v-theme-on-surface)); }
.td-log-row-meta { font-size: 11.5px; color: rgb(var(--v-theme-on-surface-variant)); }
.td-log-err {
  margin: 6px 0 0;
  padding: 10px 12px;
  border-radius: 6px;
  background: rgb(var(--v-theme-background));
  border: 1px solid rgba(var(--v-theme-error), 0.3);
  color: rgb(var(--v-theme-error));
  font-family: var(--font-mono, monospace);
  font-size: 11.5px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
}

@media (max-width: 720px) {
  .td-step-head { grid-template-columns: 18px 72px minmax(0, 1fr) 16px; gap: 8px; padding: 10px 12px; }
  .td-step-dur { display: none; }
  .td-step-body { padding: 4px 12px 14px 36px; }
  .td-drawer {
    top: auto;
    left: 0;
    right: 0;
    width: 100%;
    height: 78dvh;
    border-left: 0;
    border-top: 1px solid rgb(var(--v-theme-border-color));
    border-radius: 16px 16px 0 0;
  }
}
</style>
