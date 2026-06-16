<script setup lang="ts">
import { ref, computed, onMounted, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getTaskDetail, getJob, getJobTasks, retryTask, deleteTask } from '../../api/endpoints'
import { formatDate as formatDateUtil, formatNumber as formatNumberUtil, getPlaceholderCoverUrl } from '../../utils/format'
import NodeLogTimeline, { type NodeLogEntry } from '../../components/NodeLogTimeline.vue'
import TaskDeleteDialog from '../../components/TaskDeleteDialog.vue'
import ScrapeSearchPanel from '../../components/ScrapeSearchPanel.vue'
import AssetEditDialog from '../../components/AssetEditDialog.vue'
import { usePipelineWs, type WsEvent } from '@/composables/usePipelineWs'
import { useAssetEdit } from '@/composables/useAssetEdit'
import { useToast } from '@/composables/useToast'
import { CreatorRole } from '@/constants/creator-role'
import { getTaskStatusConfig, getScrapeStatusConfig, completionStatusLabel } from '@/constants/status'
import type { TaskDetailResponse, PipelineJob, PipelineTask } from '../../api/types'

const { t } = useI18n()

const route = useRoute()
const router = useRouter()
const { connect: wsConnect, disconnect: wsDisconnect } = usePipelineWs()
const { toast } = useToast()

// === Asset edit composable (shared with AssetDetailView) ===
const {
  editDialog, editSaving, editForm,
  editTags, editCategories, editAuthors, editTranslators, editExternalIds,
  authorSearch, translatorSearch, editLocked, externalIdSources,
  allLanguages, allCreators, allTags, allCategories, creatorNameItems,
  loadRefData, openEditDialog, saveEdit,
  addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
} = useAssetEdit()

// === Task data ===
const task = ref<TaskDetailResponse | null>(null)
const asset = ref<TaskDetailResponse['asset']>(null)
const bookDetail = ref<TaskDetailResponse['bookDetail']>(null)
const creators = ref<TaskDetailResponse['creators']>([])
const externalIds = ref<TaskDetailResponse['externalIds']>([])
const currentTags = ref<string[]>([])
const currentCategories = ref<string[]>([])
const nodeLogs = ref<NodeLogEntry[]>([])
const job = ref<PipelineJob | null>(null)
const relatedTasks = ref<PipelineTask[]>([])
const loading = ref(true)
const retrying = ref(false)
const deleting = ref(false)
const err = ref('')
const summaryExpanded = ref(false)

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
const allJobTasks = computed(() => {
  return [...relatedTasks.value].sort((a, b) => new Date(a.createdAt).getTime() - new Date(b.createdAt).getTime())
})
const currentIndex = computed(() => allJobTasks.value.findIndex(t => t.id === task.value?.id))
const prevTask = computed(() => currentIndex.value > 0 ? allJobTasks.value[currentIndex.value - 1] : null)
const nextTask = computed(() => currentIndex.value < allJobTasks.value.length - 1 ? allJobTasks.value[currentIndex.value + 1] : null)

// === Helper functions ===
function fmt(d: string) { return formatDateUtil(d, 'full') }
function extSourceLabel(s: string) { return extSourceLabels[s] || s }
function truncateFileName(name: string, maxLen = 20) {
  if (!name || name.length <= maxLen) return name
  return name.substring(0, maxLen - 3) + '...'
}
function taskDisplayName(t: PipelineTask) {
  return t?.filePath?.split('/').pop() || t?.filePath || '-'
}
function formatNumber(n: number | null) { return formatNumberUtil(n) }

function getCoverUrl() {
  if (asset.value?.coverUrl) return asset.value.coverUrl
  const title = asset.value?.title || task.value?.filePath?.split('/').pop() || '?'
  return getPlaceholderCoverUrl(title)
}

function getTitle() {
  return asset.value?.title || task.value?.filePath?.split('/').pop() || t('library.untitled')
}

// === Detail fields for left column ===
interface DetailField { key: string; label: string; value: unknown }
const alwaysShowKeys = new Set(['title','author','publishedDate','publisher','language','completionStatus'])
const detailFields = computed<DetailField[]>(() => {
  const bd = bookDetail.value
  const a = asset.value
  const authorStr = creators.value
    .filter(c => !c.role || c.role === CreatorRole.AUTHOR)
    .map(c => c.name).join('、') || null
  const fields: DetailField[] = [
    { key: 'title',          label: t('assetDetail.title'),      value: a?.title },
    { key: 'author',         label: t('assetDetail.creators'),      value: authorStr },
    { key: 'publishedDate',  label: t('assetDetail.publishDate'),  value: bd?.publishedDate?.substring(0,7) || '' },
    { key: 'publisher',      label: t('assetDetail.publisher'),    value: bd?.publisher },
    { key: 'language',       label: t('assetDetail.language'),      value: bd?.language },
    { key: 'completionStatus', label: t('assetDetail.completionStatus'), value: completionStatusLabel[bd?.completionStatus || ''] || bd?.completionStatus },
    { key: 'subtitle',       label: t('taskDetail.subtitle'),    value: bd?.subtitle },
    ...externalIds.value.map(x => ({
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
  return fields.filter(f => alwaysShowKeys.has(f.key) || (f.value != null && f.value !== ''))
})

// === Edit helpers (bridge between useAssetEdit and this view) ===
function handleOpenEditDialog() {
  openEditDialog({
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

// === Task actions ===
async function doRetry() {
  retrying.value = true
  try {
    await retryTask(route.params.id as string)
    toast.info(t('workshop.retryStarted'))
    // 轮询等任务到达终态（SUCCESS / FAILED / PENDING_ARBITRATION / SKIPPED）
    const terminalStatuses = ['SUCCESS', 'FAILED', 'PENDING_ARBITRATION', 'SKIPPED']
    for (let i = 0; i < 30; i++) {
      await new Promise(r => setTimeout(r, 1000))
      try {
        const { data } = await getTaskDetail(route.params.id as string)
        applyTaskData(data)
        if (terminalStatuses.includes(task.value?.status || '')) break
      } catch { /* keep polling */ }
    }
    // 终态提示
    if (task.value?.status === 'FAILED') {
      toast.error(task.value.errorMessage || t('workshop.retryFailed'))
    } else if (task.value?.status === 'SUCCESS') {
      toast.success(t('workshop.retrySuccess'))
    }
  } catch { toast.error(t('workshop.retryFailed')) }
  finally { retrying.value = false }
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

// === Search & Arbitration callbacks ===
const authorStr = computed(() =>
  creators.value
    .filter(c => !c.role || c.role === CreatorRole.AUTHOR)
    .map(c => c.name).join(' ')
)

async function onSearchApplied() {
  // Reload task detail after search result applied
  try {
    const { data } = await getTaskDetail(route.params.id as string)
    applyTaskData(data)
  } catch { /* reload failed, user can manually refresh */ }
}

// === Data loading ===
function applyTaskData(data: TaskDetailResponse) {
  task.value = data.task
  asset.value = data.asset
  bookDetail.value = data.bookDetail
  creators.value = data.creators || []
  externalIds.value = data.externalIds || []
  currentTags.value = (data.tags || []).map(t => t.name)
  currentCategories.value = (data.categories || []).map(c => c.name)
  nodeLogs.value = data.nodeLogs || []
}

// 确保编辑对话框状态干净（单例 composable 在页面切换时可能残留旧状态）
editDialog.value = false

onMounted(() => loadTask(route.params.id as string))
onBeforeUnmount(() => wsDisconnect())

watch(() => route.params.id, (newId) => {
  if (newId) loadTask(newId as string)
})

// Watch for PENDING_ARBITRATION status → auto-show arbitration panel
watch(() => task.value?.scrapeStatus, (val) => {
  if (val === 'MULTI_RESULT' && task.value?.status === 'PENDING_ARBITRATION') {
    showArbitrationPanel.value = true
  }
})

async function loadTask(taskId: string) {
  loading.value = true
  err.value = ''
  task.value = null
  asset.value = null
  bookDetail.value = null
  creators.value = []
  externalIds.value = []
  currentTags.value = []
  currentCategories.value = []
  nodeLogs.value = []
  wsDisconnect()

  try {
    const { data } = await getTaskDetail(taskId)
    applyTaskData(data)

    if (data.task?.jobId) {
      try {
        const [jobRes, tasksRes] = await Promise.all([
          getJob(data.task.jobId),
          getJobTasks(data.task.jobId, 1, 100)
        ])
        job.value = jobRes.data
        relatedTasks.value = tasksRes.data?.items || []
      } catch { /* optional */ }
    }

    // Auto-show arbitration panel if needed
    if (data.task?.scrapeStatus === 'MULTI_RESULT' && data.task?.status === 'PENDING_ARBITRATION') {
      showArbitrationPanel.value = true
    }
  } catch (e: any) {
    err.value = e?.response?.status === 404 ? t('workshop.notFound') : e?.message || t('workshop.loadFailed')
  } finally { loading.value = false }
  connectWs(taskId)
}

function connectWs(taskId: string) {
  wsConnect(`/topic/task/${taskId}`, (event: WsEvent) => {
    if (event.type === 'logsCleared') {
      nodeLogs.value = []
    } else if (event.type === 'nodeLog' && event.data) {
      const log = event.data as NodeLogEntry
      if (!nodeLogs.value.some(l => l.id === log.id)) {
        nodeLogs.value.push(log)
      }
    } else if (event.type === 'statusChanged') {
      if (task.value) {
        task.value.status = event.status
        task.value.errorMessage = event.errorMessage || null
      }
    } else if (event.type === 'scrapeStatusChanged') {
      if (task.value) task.value.scrapeStatus = event.scrapeStatus
    }
  })
}

// Load ref data on mount
loadRefData()
</script>

<template>
  <div class="rd-page">
    <!-- 面包屑 -->
    <div class="page-breadcrumb">
      <button class="breadcrumb-back-btn" @click="router.push('/workshop/pipeline/tasks')">
        <v-icon icon="mdi-chevron-left" size="20" />
      </button>
      <span class="breadcrumb-item" @click="router.push('/workshop/templates')">{{ t('nav.workshop') }}</span>
      <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
      <span class="breadcrumb-item" @click="router.push('/workshop/pipeline/tasks')">{{ t('nav.tasks') }}</span>
      <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
      <span class="breadcrumb-current">{{ truncateFileName(task?.filePath || '') }}</span>
    </div>

    <!-- 任务切换 -->
    <div v-if="allJobTasks.length > 1" class="rd-nav-row">
      <v-btn size="small" variant="text" :disabled="!prevTask"
        @click="prevTask && router.push(`/workshop/pipeline/tasks/${prevTask.id}`)">
        <v-icon icon="mdi-chevron-left" size="18" class="mr-1" />
        <span class="nav-task-name">{{ truncateFileName(taskDisplayName(prevTask)) }}</span>
      </v-btn>
      <v-btn size="small" variant="text" :disabled="!nextTask"
        @click="nextTask && router.push(`/workshop/pipeline/tasks/${nextTask.id}`)">
        <span class="nav-task-name">{{ truncateFileName(taskDisplayName(nextTask)) }}</span>
        <v-icon icon="mdi-chevron-right" size="18" class="ml-1" />
      </v-btn>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />
    <div v-if="err" class="text-center py-8 text-disabled">{{ err }}</div>

    <template v-if="task">
      <!-- ====== Header ====== -->
      <div class="rd-hero">
        <div class="rd-cover">
          <img :src="getCoverUrl()" :alt="getTitle()" referrerpolicy="no-referrer" />
        </div>
        <div class="rd-meta">
          <h1 class="rd-title">{{ getTitle() }}</h1>

          <div v-if="creators.length" class="rd-creators mb-2">
            <span v-if="creators.find((c:any) => !c.role || c.role===CreatorRole.AUTHOR)" class="rd-creator-item">
              <v-icon icon="mdi-account-edit" size="14" color="secondary" />
              {{ creators.filter((c:any) => !c.role || c.role===CreatorRole.AUTHOR).map((c:any) => c.name).join('、') }}
            </span>
            <span v-if="creators.find((c:any) => c.role===CreatorRole.TRANSLATOR)" class="rd-creator-item">
              <v-icon icon="mdi-translate" size="14" color="secondary" />
              {{ creators.filter((c:any) => c.role===CreatorRole.TRANSLATOR).map((c:any) => c.name).join('、') }} {{ t('taskDetail.translated') }}
            </span>
          </div>

          <!-- Action buttons + status -->
          <div class="rd-actions">
            <v-btn icon="mdi-pencil" size="small" variant="tonal" color="primary"
              :disabled="!task.assetId" @click="handleOpenEditDialog" />
            <v-btn icon="mdi-magnify" size="small" variant="tonal" color="info"
              :disabled="!task.assetId" @click="showSearchPanel = true" />
            <v-btn v-if="task.status === 'PENDING_ARBITRATION'" icon="mdi-gavel" size="small" variant="tonal" color="warning"
              @click="showArbitrationPanel = true" />
            <v-btn icon="mdi-refresh" size="small" variant="tonal" color="warning"
              :disabled="task.status === 'RUNNING'" :loading="retrying" @click="doRetry" />
            <v-btn icon="mdi-delete" size="small" variant="tonal" color="error"
              :loading="deleting" @click="deleteDialog = true" />
            <span class="stb" :style="{ background: ts(task.status).color }" :title="task.errorMessage || ''">{{ ts(task.status).label }}</span>
            <span v-if="task.scrapeStatus && task.scrapeStatus !== 'PENDING'" class="stb scrape-status"
              :class="task.scrapeStatus">{{ ss(task.scrapeStatus).label }}</span>
          </div>

          <!-- Metadata row -->
          <div class="rd-metas">
            <span v-if="bookDetail?.rating" class="rd-meta-item">
              <v-icon icon="mdi-star" size="14" color="warning" /> {{ bookDetail.rating }}
            </span>
            <span v-if="bookDetail?.publishedDate" class="rd-meta-item">{{ bookDetail.publishedDate }}</span>
            <span v-if="bookDetail?.pages" class="rd-meta-item">{{ bookDetail.pages }}{{ t('assetDetail.pages') }}</span>
            <span v-if="bookDetail?.wordCount" class="rd-meta-item">{{ formatNumber(bookDetail.wordCount) }}{{ t('assetDetail.words') }}</span>
            <span v-if="bookDetail?.publisher" class="rd-meta-item">{{ bookDetail.publisher }}</span>
          </div>

          <!-- Tags -->
          <div v-if="bookDetail?.completionStatus || bookDetail?.language" class="rd-tags">
            <span v-if="bookDetail?.language" class="rd-tag">{{ bookDetail.language }}</span>
            <span v-if="bookDetail?.completionStatus" class="rd-tag type">
              {{ completionStatusLabel[bookDetail.completionStatus] || bookDetail.completionStatus }}
            </span>
            <span v-if="asset?.mediaType" class="rd-tag type">{{ asset.mediaType }}</span>
          </div>

          <!-- Summary -->
          <div v-if="asset?.summary" class="rd-summary-wrap">
            <p class="rd-summary" :class="{ clamped: !summaryExpanded && asset.summary.length > 200 }">{{ asset.summary }}</p>
            <span v-if="asset.summary.length > 200" class="rd-summary-toggle" @click="summaryExpanded = !summaryExpanded">
              {{ summaryExpanded ? t('taskDetail.collapse') : t('taskDetail.expandAll') }}
            </span>
          </div>
        </div>
      </div>

      <!-- ====== Bottom Two-Column ====== -->
      <div class="rd-body">
        <!-- Left: Detailed Data -->
        <div class="rd-left">
          <div class="rd-card">
            <div class="rd-card-title">{{ t('taskDetail.detailedData') }}</div>
            <div v-if="detailFields.length" class="rd-detail-list">
              <div v-for="f in detailFields" :key="f.key" class="rd-detail-row">
                <span class="rd-detail-label">{{ f.label }}</span>
                <span class="rd-detail-value">{{ f.value || '-' }}</span>
              </div>
            </div>
            <div v-else class="rd-empty">{{ t('taskDetail.noDetailedData') }}</div>
          </div>

          <!-- Task info card -->
          <div class="rd-card mt-4">
            <div class="rd-card-title">{{ t('workshop.taskInfo') }}</div>
            <div class="rd-detail-list">
              <div class="rd-detail-row">
                <span class="rd-detail-label">{{ t('workshop.filePath') }}</span>
                <span class="rd-detail-value mono">{{ task.filePath || '-' }}</span>
              </div>
              <div class="rd-detail-row">
                <span class="rd-detail-label">{{ t('common.createdAt') }}</span>
                <span class="rd-detail-value">{{ fmt(task.createdAt) }}</span>
              </div>
              <div class="rd-detail-row">
                <span class="rd-detail-label">{{ t('common.updatedAt') }}</span>
                <span class="rd-detail-value">{{ fmt(task.updatedAt) }}</span>
              </div>
              <div v-if="job" class="rd-detail-row">
                <span class="rd-detail-label">{{ t('taskDetail.parentJob') }}</span>
                <span class="rd-detail-value">{{ job.name }}</span>
              </div>
              <div v-if="task.errorMessage" class="rd-detail-row">
                <span class="rd-detail-label">{{ t('workshop.errorMessage') }}</span>
                <span class="rd-detail-value err">{{ task.errorMessage }}</span>
              </div>
            </div>
          </div>
        </div>

        <!-- Right: Node Execution Log -->
        <div class="rd-right">
          <div class="rd-card">
            <div class="rd-card-title">{{ t('workshop.nodeLogs') }}</div>
            <NodeLogTimeline :node-logs="nodeLogs" />
          </div>
        </div>
      </div>
    </template>

    <!-- Edit Dialog -->
    <AssetEditDialog
      @save="handleSaveEdit"
    />

    <!-- Search & Arbitration Panels -->
    <ScrapeSearchPanel
      v-model:show="showSearchPanel"
      v-model:show-arbitration="showArbitrationPanel"
      :task-id="task?.id"
      :asset-id="task?.assetId"
      :asset-title="asset?.title"
      :author-str="authorStr"
      :task-status="task?.status"
      :last-completed-node="task?.lastCompletedNode"
      :scrape-status="task?.scrapeStatus"
      @applied="onSearchApplied"
    />

    <!-- Delete Dialog -->
    <TaskDeleteDialog
      v-model="deleteDialog"
      :loading="deleting"
      @confirm="doDelete"
    />
  </div>
</template>

<style scoped>
.rd-page { height: 100%; overflow: auto; padding: 16px 24px 24px; }
.rd-nav-row { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; justify-content: flex-end; }
.nav-task-name { max-width: 120px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; }

/* 面包屑复用样式 */
.page-breadcrumb {
  display: flex; align-items: center; gap: 6px; margin-bottom: 12px;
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
.breadcrumb-item { cursor: pointer; transition: color 0.2s; }
.breadcrumb-item:hover { color: rgb(var(--v-theme-on-background)); }
.breadcrumb-sep { opacity: 0.35; }
.breadcrumb-current {
  color: rgb(var(--v-theme-on-background)); font-weight: 500;
  max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}

/* ====== Header ====== */
.rd-hero {
  display: flex;
  align-items: flex-start;
  gap: 24px;
  padding: 20px;
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-border-color));
  border-radius: 12px;
  margin-bottom: 16px;
}
.rd-cover {
  flex-shrink: 0;
  width: 160px;
  border-radius: 8px;
  overflow: hidden;
  box-shadow: 0 4px 12px rgba(0,0,0,.15);
}
.rd-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  aspect-ratio: 2/3;
  display: block;
}
.rd-meta { flex: 1; min-width: 0; }
.rd-title { font-size: 22px; font-weight: 700; margin: 0 0 12px; line-height: 1.2; }

.rd-actions { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }

.rd-metas { display: flex; align-items: center; gap: 12px; margin-bottom: 10px; flex-wrap: wrap; font-size: 13px; color: rgb(var(--v-theme-secondary)); }
.rd-meta-item { display: inline-flex; align-items: center; gap: 3px; }

.rd-tags { display: flex; gap: 6px; margin-bottom: 12px; flex-wrap: wrap; }
.rd-tag {
  font-size: 11px; font-weight: 600; padding: 3px 10px; border-radius: 4px;
  background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-secondary));
  border: 1px solid rgb(var(--v-border-color));
}
.rd-tag.type { background: rgba(124,92,252,.12); color: rgb(var(--v-theme-primary)); border-color: rgba(124,92,252,.3); }

.rd-summary { color: rgb(var(--v-theme-secondary)); font-size: 13px; line-height: 1.7; margin: 0 0 4px; word-break: break-word; }
.rd-summary.clamped { display: -webkit-box; -webkit-line-clamp: 4; -webkit-box-orient: vertical; overflow: hidden; }
.rd-summary-toggle { font-size: 12px; color: rgb(var(--v-theme-primary)); cursor: pointer; user-select: none; }
.rd-summary-toggle:hover { text-decoration: underline; }

.rd-creators { display: flex; gap: 8px; flex-wrap: wrap; }
.rd-creator-item { display: inline-flex; align-items: center; gap: 4px; font-size: 13px; color: rgb(var(--v-theme-secondary)); }

/* ====== Two-Column ====== */
.rd-body { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; }
@media (max-width: 800px) { .rd-body { grid-template-columns: 1fr; } }
.rd-left, .rd-right { min-width: 0; }

/* ====== Cards ====== */
.rd-card { background: rgb(var(--v-theme-surface)); border: 1px solid rgb(var(--v-border-color)); border-radius: 10px; padding: 16px; }
.rd-card-title { font-size: 14px; font-weight: 600; margin-bottom: 12px; padding-bottom: 10px; border-bottom: 1px solid rgb(var(--v-border-color)); }
.rd-empty { text-align: center; padding: 20px; color: rgb(var(--v-theme-secondary)); font-size: 13px; }

/* ====== Detail rows ====== */
.rd-detail-list { display: flex; flex-direction: column; gap: 4px; }
.rd-detail-row {
  display: flex; align-items: center; gap: 10px;
  padding: 7px 10px; border-radius: 6px; font-size: 13px;
  transition: background .12s;
}
.rd-detail-row:hover { background: rgb(var(--v-theme-surface-variant)); }
.rd-detail-label { color: rgb(var(--v-theme-secondary)); flex-shrink: 0; min-width: 70px; }
.rd-detail-value { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rd-detail-value.mono { font-family: 'JetBrains Mono', monospace; font-size: 11px; }
.rd-detail-value.err { color: rgb(var(--v-theme-error)); }

/* Status badge */
.stb { display: inline-block; font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 4px; color: var(--text-primary); cursor: default; }
.stb[title]:hover { cursor: help; }
.stb.scrape-status { background: rgba(240,168,64,.2); color: var(--warning); font-size: 10px; margin-left: 4px; }
</style>
