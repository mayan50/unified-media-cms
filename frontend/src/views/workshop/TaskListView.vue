<script setup lang="ts">
import { ref, onMounted, computed, nextTick } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getTasks, retryTask, deleteTask, acknowledgeTaskWarnings } from '../../api/endpoints'
import TaskWarningAction from '../../components/pipeline/TaskWarningAction.vue'
import {taskPresentationStatus} from '@/utils/taskReminders'
import {outcomeNotices,failureStage} from '@/utils/taskOutcomeNotices'
import {classifyReadFailure,extractApiError} from '@/utils/apiError'
import {readPageViewState,savePageViewState} from '@/utils/pageViewState'
import RecordDeletionDialog from '../../components/RecordDeletionDialog.vue'
import ReprocessDialog from '../../components/workshop/ReprocessDialog.vue'
import BookCoverArt from '@/components/library/BookCoverArt.vue'
import { formatDate as formatDateUtil, formatNumber as formatNumberUtil } from '../../utils/format'
import { getTaskStatusConfig } from '@/constants/status'
import { completionStatusLabel } from '@/utils/completionStatus'
import { useDictStore } from '@/stores/dict'
import type { PipelineTask, PipelineTaskListItem } from '../../api/types'

const { t: i18nT } = useI18n()

const router = useRouter()
const route = useRoute()
const dictStore = useDictStore()
const pageViewRef = ref<HTMLElement | null>(null)
const viewMode = ref<'card' | 'table'>('card')
const tasks = ref<PipelineTaskListItem[]>([])
const loading = ref(true)
const loadError = ref('')
const retryingIds = ref(new Set<string>())
const reprocessTaskId = ref<string | null>(null)
let fetchGeneration = 0
const page = ref(1); const totalItems = ref(0); const pageSize = 20
const searchKeyword = ref('')
const filterStatus = ref('')

function firstQuery(value: unknown): string {
  return Array.isArray(value) ? String(value[0] ?? '') : typeof value === 'string' ? value : ''
}

function restoreListStateFromRoute() {
  viewMode.value = firstQuery(route.query.view) === 'table' ? 'table' : 'card'
  searchKeyword.value = firstQuery(route.query.q)
  const status = firstQuery(route.query.status)
  filterStatus.value = status
  const parsedPage = Number.parseInt(firstQuery(route.query.page), 10)
  page.value = Number.isFinite(parsedPage) && parsedPage > 0 ? parsedPage : 1
}

function syncListRoute() {
  const query: Record<string, string> = {}
  if (searchKeyword.value?.trim()) query.q = searchKeyword.value.trim()
  if (filterStatus.value) query.status = filterStatus.value
  if (page.value > 1) query.page = String(page.value)
  if (viewMode.value === 'table') query.view = 'table'
  router.replace({ path: '/workshop/pipeline/tasks', query })
}

function setViewMode(mode: 'card' | 'table') {
  viewMode.value = mode
  syncListRoute()
}

// .page-view 本身不滚动；卡片模式滚 .page-cards，表格模式滚 .page-body。
const scroller = () => pageViewRef.value?.querySelector<HTMLElement>('.page-cards, .page-body') ?? null

function persistScrollPosition() {
  savePageViewState(`tasks:${route.fullPath}`, { scrollTop: scroller()?.scrollTop ?? 0 })
}

function restoreScrollPosition() {
  const saved = readPageViewState(`tasks:${route.fullPath}`)
  const scrollTop = typeof saved.scrollTop === 'number' && Number.isFinite(saved.scrollTop) && saved.scrollTop > 0 ? saved.scrollTop : 0
  if (scrollTop > 0) {
    void nextTick(() => {
      requestAnimationFrame(() => {
        const el = scroller()
        if (el) el.scrollTop = scrollTop
      })
    })
  }
}

function switchToBatchesMode() {
  const query: Record<string, string> = {}
  if (searchKeyword.value?.trim()) query.q = searchKeyword.value.trim()
  if (filterStatus.value) query.status = filterStatus.value
  if (viewMode.value === 'table') query.view = 'table'
  router.push({ path: '/workshop/pipeline/jobs', query })
}

function openTaskDetail(id: string) {
  persistScrollPosition()
  router.push({ path: `/workshop/pipeline/tasks/${id}`, query: { returnTo: route.fullPath } })
}

// Delete dialog
const deleteDialogVisible = ref(false)
const deleteTaskId = ref('')

// ─── Selection ───
const selectedIds = ref<Set<string>>(new Set())
const selectedWarnings=ref(new Map<string,string>())
const acknowledging=ref(false)
function captureWarnings(){
  for(const task of tasks.value){
    if(selectedIds.value.has(task.id)&&task.status==='WARN'&&task.warning&&!task.warning.acknowledgedAt)selectedWarnings.value.set(task.id,task.warning.fingerprint)
    else selectedWarnings.value.delete(task.id)
  }
  for(const id of selectedWarnings.value.keys())if(!selectedIds.value.has(id))selectedWarnings.value.delete(id)
}
async function clearSelectedWarnings(){
 if(acknowledging.value||!selectedWarnings.value.size)return
 acknowledging.value=true
 const items=[...selectedWarnings.value].map(([taskId,fingerprint])=>({taskId,fingerprint}))
 try{
  const {data}=await acknowledgeTaskWarnings(items)
  showToast(i18nT('taskWarnings.clearedCount',{count:data.acknowledged}))
  items.forEach(item=>{selectedWarnings.value.delete(item.taskId);selectedIds.value.delete(item.taskId)})
  await fetchTasks()
 }catch(error){showToast(extractApiError(error,i18nT('taskWarnings.failed')).message,'error');await fetchTasks()}
 finally{acknowledging.value=false}
}
const selectMode = computed(() => selectedIds.value.size > 0)
const tableSelection = computed(() => [...selectedIds.value])

function setSelected(id: string, value: boolean) {
  if (value) selectedIds.value.add(id)
  else selectedIds.value.delete(id)
  captureWarnings()
}
function isSelected(id: string) { return selectedIds.value.has(id) }
function setTableSelection(values: readonly unknown[]) {
  const visible = new Set(tasks.value.map(task => task.id))
  const next = new Set([...selectedIds.value].filter(id => !visible.has(id)))
  for (const value of values) if (typeof value === 'string' && visible.has(value)) next.add(value)
  if (next.size === selectedIds.value.size && [...next].every(id => selectedIds.value.has(id))) return
  selectedIds.value = next
  captureWarnings()
}
function canSelectTask() { return !loading.value && !batchDeleting.value }

const isAllSelected = computed(() => tasks.value.length > 0 && tasks.value.every(t => selectedIds.value.has(t.id)))
const isPartialSelected = computed(() => !isAllSelected.value && tasks.value.some(t => selectedIds.value.has(t.id)))

function toggleSelectAll() {
  if (isAllSelected.value) { selectedIds.value.clear() }
  else { tasks.value.forEach(t => selectedIds.value.add(t.id)) }
  captureWarnings()
}
function clearSelection() { selectedIds.value.clear();selectedWarnings.value.clear() }

// ─── Batch actions ───
const batchMenu = ref(false)
const batchDeleting = ref(false)
const confirmBatchDeleteVisible = ref(false)

async function doBatchDelete() {
  if (batchDeleting.value) return
  batchDeleting.value = true
  try {
    const ids = Array.from(selectedIds.value)
    // 逐个删除（后端暂无批量删除 API）
    const results=await Promise.allSettled(ids.map(id => deleteTask(id, false, false)))
    const failed=ids.filter((_,index)=>results[index]?.status==='rejected')
    selectedIds.value=new Set(failed)
    showToast(failed.length?i18nT('workshop.partialDelete',{count:failed.length}):i18nT('toast.deleted'),failed.length?'error':'success')
    confirmBatchDeleteVisible.value = false
    fetchTasks()
  } catch { showToast(i18nT('toast.deleteFailed'), 'error') }
  finally { batchDeleting.value = false }
}

// Toast
const toastMsg = ref('')
const toastType = ref<'success' | 'error'>('success')
function showToast(msg: string, type: 'success' | 'error' = 'success') {
  toastMsg.value = msg; toastType.value = type
  setTimeout(() => { toastMsg.value = '' }, 3000)
}

const statusItems = computed(() => [{title:i18nT('taskListUi.allStatuses'),value:''},...dictStore.getOptions('PipelineTaskStatus').map(i => ({ title:getTaskStatusConfig(i.value).label, value:i.value }))])
function sc(s: string) { return getTaskStatusConfig(s) }
function fmt(d: string) { return formatDateUtil(d, 'short') }
function fmtFull(d: string) { return formatDateUtil(d, 'full') }
function formatNumber(n: number | null) { return formatNumberUtil(n) }

function noticeTone(task: PipelineTaskListItem): 'error' | 'arbitration' | 'note' {
  const status = taskPresentationStatus(task)
  if (status === 'FAILED') return 'error'
  if (status === 'PENDING_ARBITRATION') return 'arbitration'
  return 'note'
}

function taskMetadata(task: PipelineTaskListItem) {
  const result=task.resultSummary
  const source=result || task.assetSummary
  return {
    title:source?.title || '', authors:result ? (result.authors||[]).join('、') : task.assetSummary?.authors || '',
    coverUrl:task.assetSummary?.coverUrl || '', rating:source?.rating || 0,
    wordCount:source?.wordCount || 0, completionStatus:source?.completionStatus || '',
  }
}

function getDisplayName(t: PipelineTaskListItem) {
  return taskMetadata(t)?.title || t.displayFileName || t.filePath?.split('/').pop() || i18nT('library.untitled')
}

/**
 * 列表只给简短原因：失败任务说实际环节，待裁决与警告说明具体条目数量。
 * 已确认过的警告按既有语义收起，不重复提示。
 */
function briefNotices(task: PipelineTaskListItem): string[] {
  if (task.status === 'WARN' && task.warning?.acknowledgedAt) return []
  const notices = outcomeNotices(task, i18nT).filter(notice => notice.severity === 'warning').map(notice => notice.text)
  const stage = failureStage(task)
  if (stage) notices.unshift(i18nT(stage.labelKey))
  else if (task.status === 'FAILED' && task.errorMessage) notices.push(task.errorMessage)
  return [...new Set(notices)]
}

function noticesTitle(task: PipelineTaskListItem): string {
  const notices = briefNotices(task)
  return notices.length ? notices.join('；') : (task.errorMessage || '')
}

async function fetchTasks() {
  const generation = ++fetchGeneration
  loading.value = true
  loadError.value = ''
  try {
    const params: Record<string, unknown> = { page: page.value, size: pageSize, sort: 'createdAt,desc' }
    if (searchKeyword.value) params.search = searchKeyword.value
    if (filterStatus.value) params.status = filterStatus.value
    const { data } = await getTasks(params)
    if (generation !== fetchGeneration) return
    tasks.value = data.items || []
    totalItems.value = data.total || 0
    if (page.value > totalPages.value) {
      page.value = totalPages.value
      syncListRoute()
      return await fetchTasks()
    }
    restoreScrollPosition()
  } catch (e) {
    if (generation === fetchGeneration) loadError.value = classifyReadFailure(e, i18nT, 'processing.loadFailed').message
  } finally { if (generation === fetchGeneration) loading.value = false }
}
onMounted(() => { restoreListStateFromRoute(); fetchTasks() })

function onSearch() { page.value = 1; syncListRoute(); fetchTasks() }
const totalPages = computed(() => Math.max(1, Math.ceil(totalItems.value / pageSize)))
function goPage(p: number) { page.value = p; syncListRoute(); fetchTasks() }
const hasListFilter = computed(() => Boolean(searchKeyword.value?.trim() || filterStatus.value))

function clearListFilters() {
  searchKeyword.value = ''
  filterStatus.value = ''
  page.value = 1
  syncListRoute()
  fetchTasks()
}

async function doRetry(t: PipelineTaskListItem, e?: Event) {
  e?.stopPropagation()
  if (retryingIds.value.has(t.id)) return
  retryingIds.value.add(t.id)
  try {
    if(['SUCCESS','WARN','CANCELLED','SKIPPED'].includes(t.status)) {
      // 终态任务打开既有“重新处理”弹窗选目标库/复用；非终态仍走冻结配置的原样重试。
      reprocessTaskId.value=t.id
    } else {
      await retryTask(t.id)
      showToast(i18nT('workshop.retryStarted'))
      await fetchTasks()
    }
  } catch (error) { showToast(extractApiError(error,i18nT('workshop.retryFailed')).message, 'error') }
  finally { retryingIds.value.delete(t.id) }
}

function retryLabel(t: PipelineTaskListItem) {
  return i18nT(['SUCCESS','WARN','CANCELLED','SKIPPED'].includes(t.status) ? 'run.reprocessTaskScope' : 'run.retryTaskScope')
}

function retryDisabled(t: PipelineTaskListItem) {
  return ['PENDING','QUEUED','RUNNING','PENDING_ARBITRATION'].includes(t.status) || retryingIds.value.has(t.id)
  }

function openDeleteDialog(id: string, e?: Event) {
  e?.stopPropagation()
  deleteTaskId.value = id
  deleteDialogVisible.value = true
}

async function onReprocessed(data: { jobId: string; runId: string }) {
  reprocessTaskId.value = null
  await router.push({ path: `/workshop/pipeline/jobs/${data.jobId}`, query: { runId: data.runId, returnTo: route.fullPath } })
}

// Table headers
const tableHeaders = [
  { title: i18nT('assetDetail.fileName'), key: 'filePath', minWidth: 220 },
  { title: i18nT('assetDetail.title'), key: 'title', minWidth: 160 },
  { title: i18nT('assetDetail.creators'), key: 'authors', minWidth: 120 },
  { title: i18nT('common.status'), key: 'status', width: 100 },
  { title: i18nT('common.updatedAt'), key: 'updatedAt', width: 140 },
  { title: i18nT('common.action'), key: 'actions', width: 120, align: 'end' as const, sortable: false },
]
</script>

<template>
  <div ref="pageViewRef" class="page-view">
    <div class="page-toolbar page-heading">
      <div class="page-toolbar-left">
        <h1>{{ i18nT('processing.title') }}</h1>
        <div class="records-mode-switch" role="tablist" :aria-label="i18nT('processing.title')">
          <v-btn size="small" variant="text" role="tab" aria-selected="false" data-testid="records-mode-batches" @click="switchToBatchesMode">{{ i18nT('processing.modeBatches') }}</v-btn>
          <v-btn size="small" variant="tonal" color="primary" role="tab" aria-selected="true" data-testid="records-mode-tasks">{{ i18nT('processing.modeTasks') }}</v-btn>
        </div>
        <div class="view-toggle ml-3">
          <v-btn icon="mdi-view-grid" size="small" :aria-label="i18nT('library.cardView')" :aria-pressed="viewMode==='card'" :variant="viewMode==='card'?'tonal':'plain'" :color="viewMode==='card'?'primary':undefined" @click="setViewMode('card')" />
          <v-btn icon="mdi-view-list" size="small" :aria-label="i18nT('library.tableView')" :aria-pressed="viewMode==='table'" :variant="viewMode==='table'?'tonal':'plain'" :color="viewMode==='table'?'primary':undefined" @click="setViewMode('table')" />
        </div>
        <v-text-field v-model="searchKeyword" :placeholder="i18nT('workshop.searchFileName')" prepend-inner-icon="mdi-magnify" density="compact" hide-details clearable style="width:200px" @keyup.enter="onSearch" @click:clear="onSearch" />
        <v-select v-model="filterStatus" :items="statusItems" :label="i18nT('common.status')" density="compact" hide-details style="width:160px" @update:model-value="onSearch" />
      </div>
      <div class="page-toolbar-right">
        <template v-if="selectMode">
          <v-checkbox
            :model-value="isAllSelected"
            :indeterminate="isPartialSelected"
            density="compact"
            hide-details
            color="primary"
            @click.stop="toggleSelectAll"
            :title="i18nT('common.all')"
            class="select-all-cb"
          />
          <span class="sel-count">{{ i18nT('library.selected', { count: selectedIds.size }) }}</span>
          <v-btn v-if="selectedWarnings.size" variant="text" size="small" color="warning" prepend-icon="mdi-check-circle-outline" :loading="acknowledging" @click="clearSelectedWarnings">{{i18nT('taskWarnings.clearSelected',{count:selectedWarnings.size})}}</v-btn>
          <v-menu v-model="batchMenu" :close-on-content-click="true">
            <template v-slot:activator="{ props }">
              <v-btn icon="mdi-dots-vertical" size="small" variant="tonal" v-bind="props" :aria-label="i18nT('libraryUi.batch')" />
            </template>
            <v-list density="compact" min-width="140">
              <v-list-item @click="confirmBatchDeleteVisible = true; batchMenu = false">
                <template v-slot:prepend><v-icon icon="mdi-delete" color="error" /></template>
                <v-list-item-title>{{ i18nT('library.batchDelete') }}</v-list-item-title>
              </v-list-item>
            </v-list>
          </v-menu>
        </template>
        <span class="text-caption text-disabled">{{ totalItems }} {{ i18nT('settings.items') }}</span>
        <v-btn icon="mdi-refresh" size="small" variant="text" :loading="loading" :aria-label="i18nT('common.refresh')" :title="i18nT('common.refresh')" @click="fetchTasks" />
        <v-btn size="small" variant="tonal" prepend-icon="mdi-folder-outline" @click="router.push('/workshop/files')">{{ i18nT('fileManager.title') }}</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />
    <v-alert v-if="loadError" type="error" variant="tonal" role="alert" class="ma-4" data-testid="tasks-load-error">
      {{ loadError }}
      <v-btn variant="text" :disabled="loading" data-testid="tasks-load-retry" @click="fetchTasks">{{ i18nT('common.retry') }}</v-btn>
    </v-alert>

    <!-- Card View -->
    <div v-if="!loadError && viewMode==='card'" class="page-cards">
      <article v-for="t in tasks" :key="t.id" class="page-card task-card" :class="{ 'task-card-selected': isSelected(t.id), 'task-card-arbitration': t.status === 'PENDING_ARBITRATION' }">
          <!-- Checkbox overlay: only visible on hover or when selected -->
          <div class="task-card-check" :class="{ 'task-card-check-visible': selectMode || isSelected(t.id) }">
            <v-checkbox
              :model-value="isSelected(t.id)"
              :disabled="loading || batchDeleting"
              density="compact" hide-details color="primary"
              class="task-card-cb"
              :aria-label="i18nT('fileManager.select',{name:getDisplayName(t)})"
              @click.stop
              @update:model-value="value => setSelected(t.id, Boolean(value))"
            />
          </div>
        <router-link class="task-card-inner" :to="{path:`/workshop/pipeline/tasks/${t.id}`,query:{returnTo:route.fullPath}}" @click="persistScrollPosition">
          <div class="task-card-cover">
            <BookCoverArt
              :src="taskMetadata(t)?.coverUrl || null"
              :title="getDisplayName(t)"
              :author="taskMetadata(t)?.authors || null"
              compact
              fit="cover"
            />
          </div>
          <div class="task-card-info">
            <div class="task-card-title-row">
              <span class="task-card-title" :title="getDisplayName(t)">{{ getDisplayName(t) }}</span>
            </div>
            <div v-if="taskMetadata(t)?.authors" class="task-card-authors">
              <v-icon icon="mdi-account-edit" size="13" />
              <span>{{ taskMetadata(t).authors }}</span>
            </div>
            <div class="task-card-meta-row">
              <span v-if="taskMetadata(t)?.rating" class="task-card-rating">
                <v-icon icon="mdi-star" size="13" color="warning" />
                {{ taskMetadata(t).rating }}
              </span>
              <span v-if="completionStatusLabel(taskMetadata(t)?.completionStatus, key => i18nT(key))" class="task-card-tag type">
                {{ completionStatusLabel(taskMetadata(t).completionStatus, key => i18nT(key)) }}
              </span>
              <span v-if="taskMetadata(t)?.wordCount" class="task-card-meta-item">
                {{ formatNumber(taskMetadata(t).wordCount) }}{{ i18nT('assetDetail.words') }}
              </span>
            </div>
            <div class="task-card-file" :title="t.displayFileName || t.filePath || undefined">
              <v-icon icon="mdi-file-document-outline" size="12" />
              <span>{{ t.displayFileName || t.filePath?.split('/').pop() || '-' }}</span>
            </div>
            <!-- 严格单行附注/错误条，彻底保持所有卡片等高；仅 FAILED 用红色，附注提醒用柔和提示色 -->
            <div v-if="briefNotices(t).length" class="task-card-notice" :class="`tone-${noticeTone(t)}`" :title="noticesTitle(t)">
              <v-icon
                :icon="noticeTone(t)==='error' ? 'mdi-alert-circle-outline' : noticeTone(t)==='arbitration' ? 'mdi-gavel' : 'mdi-information-outline'"
                size="13"
                class="flex-shrink-0"
              />
              <span class="task-card-notice-text">{{ briefNotices(t)[0] }}</span>
              <span v-if="briefNotices(t).length > 1" class="task-card-notice-more">+{{ briefNotices(t).length - 1 }}</span>
            </div>
          </div>
        </router-link>
        <div class="task-card-footer">
          <span
            class="stb"
            :style="{
              background: sc(taskPresentationStatus(t)).color + '22',
              color: sc(taskPresentationStatus(t)).color,
              borderColor: sc(taskPresentationStatus(t)).color + '44',
            }"
          >{{sc(taskPresentationStatus(t)).label}}</span>
          <span class="task-card-time" :title="formatDateUtil(t.updatedAt,'full')">{{fmt(t.updatedAt)}}</span>
        <div class="task-card-actions" @click.stop>
          <TaskWarningAction :task="t" compact @refresh="fetchTasks"/>
          <v-btn v-if="t.status === 'PENDING_ARBITRATION'" icon="mdi-gavel" size="x-small" variant="tonal" color="arbitration"
            @click="openTaskDetail(t.id)" :title="i18nT('workshop.arbitrate')" />
          <v-btn icon="mdi-refresh" size="x-small" variant="text"
            :disabled="retryDisabled(t)" :loading="retryingIds.has(t.id)" @click="doRetry(t, $event)" :title="retryLabel(t)" />
          <v-btn icon="mdi-delete" size="x-small" variant="text" color="error"
            @click="openDeleteDialog(t.id, $event)" :title="i18nT('common.delete')" />
        </div>
        </div>
      </article>
      <div v-if="!tasks.length && !loading" class="empty-action-state" style="grid-column:1/-1">
        <div class="text-caption text-disabled">
          {{ hasListFilter ? i18nT('workshop.noMatchingTasks') : i18nT('workshop.noTasksHint') }}
        </div>
        <v-btn v-if="hasListFilter" size="small" variant="tonal" @click="clearListFilters">{{ i18nT('workshop.clearFilters') }}</v-btn>
        <v-btn v-else size="small" color="primary" prepend-icon="mdi-format-list-bulleted" @click="router.push('/workshop/pipeline/jobs')">{{ i18nT('workshop.goToJobs') }}</v-btn>
      </div>
    </div>

    <!-- Table View -->
    <div v-else-if="!loadError" class="page-body">
      <div v-if="!tasks.length && !loading" class="empty-action-state">
        <div class="text-caption text-disabled">
          {{ hasListFilter ? i18nT('workshop.noMatchingTasks') : i18nT('workshop.noTasksHint') }}
        </div>
        <v-btn v-if="hasListFilter" size="small" variant="tonal" @click="clearListFilters">{{ i18nT('workshop.clearFilters') }}</v-btn>
        <v-btn v-else size="small" color="primary" prepend-icon="mdi-format-list-bulleted" @click="router.push('/workshop/pipeline/jobs')">{{ i18nT('workshop.goToJobs') }}</v-btn>
      </div>
      <div v-else class="page-table-wrap task-table-wrap">
        <v-data-table :items="tasks" :headers="tableHeaders" hover density="compact" :items-per-page="-1" hide-default-footer
          show-select item-value="id" select-strategy="page" :loading="loading" :item-selectable="canSelectTask" :model-value="tableSelection" @update:model-value="setTableSelection"
          @click:row="(_: any, row: any) => openTaskDetail(row.item.id)">
          <template #item.filePath="{ item }">
            <span class="task-table-file">{{ item.displayFileName || item.filePath?.split('/').pop() || '-' }}</span>
            <div v-if="briefNotices(item).length" class="task-table-reason" data-testid="task-table-reason" :title="noticesTitle(item)">{{ briefNotices(item).slice(0, 2).join('；') }}</div>
          </template>
          <template #item.title="{ item }">
            <span class="fw-medium">{{ taskMetadata(item)?.title || '-' }}</span>
          </template>
          <template #item.authors="{ item }">
            <span class="text-caption">{{ taskMetadata(item)?.authors || '-' }}</span>
          </template>
          <template #item.status="{ item }">
            <span
              class="stb"
              :style="{
                background: sc(taskPresentationStatus(item)).color + '22',
                color: sc(taskPresentationStatus(item)).color,
                borderColor: sc(taskPresentationStatus(item)).color + '44',
              }"
              :title="noticesTitle(item)"
            >{{ sc(taskPresentationStatus(item)).label }}</span>
          </template>
          <template #item.updatedAt="{ item }">
            <span class="text-caption task-table-time" :title="fmtFull(item.updatedAt)">{{ fmt(item.updatedAt) }}</span>
          </template>
          <template #item.actions="{ item }">
            <div class="task-table-actions" @click.stop>
              <span class="task-table-action-slot">
                <TaskWarningAction :task="item" compact @refresh="fetchTasks"/>
                <v-btn v-if="item.status === 'PENDING_ARBITRATION'" icon="mdi-gavel" size="x-small" variant="text" color="arbitration"
                  @click="openTaskDetail(item.id)" :title="i18nT('workshop.arbitrate')" />
              </span>
              <v-btn icon="mdi-refresh" size="x-small" variant="text"
                :disabled="retryDisabled(item)" :loading="retryingIds.has(item.id)" @click="doRetry(item, $event)" :title="retryLabel(item)" />
              <v-btn icon="mdi-delete-outline" size="x-small" variant="text" color="error"
                @click="openDeleteDialog(item.id, $event)" :title="i18nT('common.delete')" />
            </div>
          </template>
        </v-data-table>
      </div>
    </div>

    <!-- Pagination -->
    <div v-if="totalPages > 1" class="page-pager">
      <v-btn icon="mdi-chevron-left" size="small" variant="plain" :disabled="page<=1" @click="goPage(page-1)" />
      <span class="text-caption mx-2">{{ page }}/{{ totalPages }} ({{ totalItems }}{{ i18nT('settings.items') }})</span>
      <v-btn icon="mdi-chevron-right" size="small" variant="plain" :disabled="page>=totalPages" @click="goPage(page+1)" />
    </div>

    <RecordDeletionDialog v-model="deleteDialogVisible" kind="task" :record-id="deleteTaskId" @completed="fetchTasks"/>
    <ReprocessDialog :model-value="reprocessTaskId!==null"
                     :record-id="reprocessTaskId??''" kind="task"
                     @update:model-value="(open:boolean|null)=>{if(!open)reprocessTaskId=null}"
                     @submitted="onReprocessed"/>

    <!-- Batch Delete Dialog -->
    <v-dialog v-model="confirmBatchDeleteVisible" :persistent="batchDeleting" max-width="420">
      <v-card>
        <v-card-title>{{ i18nT('library.batchDelete') }}</v-card-title>
        <v-card-text>
          <p>{{ i18nT('workshop.batchDeleteTaskConfirm', { count: selectedIds.size }) }}</p>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" :disabled="batchDeleting" @click="confirmBatchDeleteVisible = false">{{ i18nT('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="batchDeleting" @click="doBatchDelete">{{ i18nT('dialog.confirmDelete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Toast -->
    <div v-if="toastMsg" class="rd-toast" :class="toastType">{{ toastMsg }}</div>
  </div>
</template>

<style scoped>
.records-mode-switch{display:inline-flex;gap:4px;margin-left:8px;padding:3px;border-radius:10px;background:rgb(var(--v-theme-surface-variant));border:1px solid rgb(var(--v-theme-border-color))}
.task-card { transition: border-color .18s ease, box-shadow .18s ease, transform .18s ease; display:flex;flex-direction:column;gap:12px;position:relative;min-width:0;padding:16px;height:100%;border-radius:14px;background:rgb(var(--v-theme-surface));border:1px solid rgb(var(--v-theme-border-color));box-shadow:0 2px 10px rgba(0,0,0,.06); }
.page-cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,330px),1fr));gap:16px;align-items:stretch}
.task-card:hover { border-color: rgba(var(--v-theme-primary), .55); box-shadow: 0 10px 24px rgba(0,0,0,.15); transform: translateY(-2px); }
.task-card-selected { outline: 2px solid rgb(var(--v-theme-primary)); }
.task-card-arbitration { border-left: 3px solid rgb(var(--v-theme-arbitration)); }

/* Checkbox overlay: only visible on hover or when selected */
.task-card-check {
  position: absolute; top: 8px; right: 8px; z-index: 2;
  opacity: 0; transition: opacity .15s;
  background: rgb(var(--v-theme-surface-variant)); border: 1px solid rgb(var(--v-theme-border-color)); border-radius: 6px;
}
.task-card:hover .task-card-check,.task-card:focus-within .task-card-check,
.task-card-check-visible { opacity: 1; }
.task-card-cb { margin: 0 !important; padding: 0 !important; }
.task-card-cb :deep(.v-selection-control) { min-height: 26px !important; height: 26px !important; }
.task-card-cb :deep(.v-selection-control__input) { width: 20px !important; height: 20px !important; }
.task-card-cb :deep(.v-selection-control__input .v-icon) { font-size: 18px !important; }

.task-card-inner { display: flex; gap: 14px; flex: 1; color:inherit;text-decoration:none;min-width:0; }
.task-card-inner:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:5px;border-radius:6px}
.task-card-cover {
  flex-shrink: 0; width: 58px; height: 82px; border-radius: 7px; overflow: hidden; box-shadow: 0 4px 12px rgba(0,0,0,.22);
}

.task-card-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 5px; }
.task-card-title-row { display: flex; align-items: center; gap: 8px; }
.task-card-title { font-family:inherit;font-size:15px;font-weight:600;overflow:hidden;white-space:nowrap;text-overflow:ellipsis;line-height:1.4;flex:1; }
.task-card-notice {
  display: inline-flex; align-items: center; gap: 5px; max-width: 100%;
  font-size: 11.5px; line-height: 1.4; padding: 3px 8px; border-radius: 6px; margin-top: 2px;
}
.task-card-notice.tone-note {
  background: rgba(var(--v-theme-on-surface), .05);
  color: rgb(var(--v-theme-on-surface-variant));
}
.task-card-notice.tone-arbitration {
  background: rgba(var(--v-theme-warning), .12);
  color: rgb(var(--v-theme-warning));
}
.task-card-notice.tone-error {
  background: rgba(var(--v-theme-error), .12);
  color: rgb(var(--v-theme-error));
}
.task-card-notice-text { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; min-width: 0; flex: 1; }
.task-card-notice-more { flex-shrink: 0; font-size: 10.5px; font-weight: 600; opacity: .75; }
.task-card-footer{display:flex;gap:10px;align-items:center;min-width:0;padding-top:10px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));margin-top:auto}.task-card-footer .task-card-time{flex:1}

.task-card-authors { font-size: 12px; color: rgb(var(--v-theme-secondary)); display: flex; align-items: center; gap: 3px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.task-card-meta-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }
.task-card-rating { display: inline-flex; align-items: center; gap: 2px; color: var(--rating); font-weight: 600; }
.task-card-tag {
  font-size: 10px; font-weight: 600; padding: 1px 7px; border-radius: 3px;
  background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-secondary));
  border: 1px solid rgb(var(--v-theme-border-color));
  display: inline-flex; align-items: center;
}
.task-card-tag.type { background: rgba(var(--v-theme-primary),.12); color: rgb(var(--v-theme-primary)); border-color: rgba(var(--v-theme-primary),.3); }
.task-card-meta-item { color: rgb(var(--v-theme-secondary)); font-size: 12px; }
.task-card-placeholder { color: rgb(var(--v-theme-secondary)); opacity: .65; font-size: inherit; }

.task-card-file { font-size: 11px; color: rgb(var(--v-theme-secondary)); display: flex; align-items: center; gap: 3px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-family: 'JetBrains Mono', monospace; }
.task-card-time { font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); }

.task-card-actions { display: flex;gap:2px;align-items:center; }

.stb { display: inline-flex; align-items: center; font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 5px; border: 1px solid transparent; line-height: 1.35; white-space: nowrap; cursor: default; }
.stb[title]:hover { cursor: help; }

/* Table */
.task-table-wrap :deep(th) { white-space: nowrap; }
.task-table-file { font-family: var(--font-mono, monospace); font-size: 12px; }
.task-table-reason { font-size: 11px; color: rgb(var(--v-theme-warning)); margin-top: 2px; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow-wrap: anywhere; }
.task-table-time { font-variant-numeric: tabular-nums; white-space: nowrap; color: rgb(var(--v-theme-on-surface-variant)); }
.task-table-actions { display: inline-grid; grid-template-columns: 28px 28px 28px; gap: 2px; align-items: center; justify-content: end; }
.task-table-action-slot { width: 28px; min-height: 28px; display: inline-flex; align-items: center; justify-content: center; }
.task-card-more { color: rgb(var(--v-theme-on-surface-variant)); }

/* Toast */
.rd-toast { position: fixed; bottom: 24px; left: 50%; transform: translateX(-50%); padding: 10px 24px; border-radius: 8px; font-size: 13px; font-weight: 500; z-index: 9999; color: var(--text-primary); }
.rd-toast.success { background: var(--success); }
.rd-toast.error { background: var(--danger); }

/* Selection */
.select-all-cb, .task-select-cb { flex-shrink: 0; }
.sel-count { font-size: 12px; color: rgb(var(--v-theme-primary)); font-weight: 600; white-space: nowrap; }
.page-toolbar-right { display: flex; align-items: center; gap: 8px; }
.task-card-authors,.task-card-file,.task-card-meta-item{color:rgb(var(--v-theme-on-surface-variant))}
</style>
