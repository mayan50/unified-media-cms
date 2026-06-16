<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { getTasks, retryTask, deleteTask } from '../../api/endpoints'
import { formatDate as formatDateUtil, formatNumber as formatNumberUtil, getPlaceholderCoverUrl } from '../../utils/format'
import { completionStatusLabel, getTaskStatusConfig } from '@/constants/status'
import { useDictStore } from '@/stores/dict'
import type { PipelineTask } from '../../api/types'

const { t: i18nT } = useI18n()

const router = useRouter()
const dictStore = useDictStore()
const viewMode = ref<'card' | 'table'>('card')
const tasks = ref<PipelineTask[]>([])
const loading = ref(true)
const page = ref(1); const totalItems = ref(0); const pageSize = 20
const searchKeyword = ref('')
const filterStatus = ref<string[]>([])

// Delete dialog
const deleteDialogVisible = ref(false)
const deleteTaskId = ref('')
const deleteAssetOpt = ref(true)
const deleteSourceOpt = ref(false)

// ─── Selection ───
const selectedIds = ref<Set<string>>(new Set())
const selectMode = computed(() => selectedIds.value.size > 0)

function toggleSelect(id: string, e?: MouseEvent) {
  if (e) { e.stopPropagation(); e.preventDefault() }
  if (selectedIds.value.has(id)) selectedIds.value.delete(id)
  else selectedIds.value.add(id)
}
function isSelected(id: string) { return selectedIds.value.has(id) }

const isAllSelected = computed(() => tasks.value.length > 0 && tasks.value.every(t => selectedIds.value.has(t.id)))
const isPartialSelected = computed(() => !isAllSelected.value && tasks.value.some(t => selectedIds.value.has(t.id)))

function toggleSelectAll() {
  if (isAllSelected.value) { selectedIds.value.clear() }
  else { tasks.value.forEach(t => selectedIds.value.add(t.id)) }
}
function clearSelection() { selectedIds.value.clear() }

// ─── Batch actions ───
const batchMenu = ref(false)
const batchDeleting = ref(false)
const confirmBatchDeleteVisible = ref(false)

async function doBatchDelete() {
  batchDeleting.value = true
  try {
    const ids = Array.from(selectedIds.value)
    // 逐个删除（后端暂无批量删除 API）
    await Promise.all(ids.map(id => deleteTask(id, true, false)))
    showToast(i18nT('library.deleteNAssets', { count: ids.length }))
    selectedIds.value.clear()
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

const statusItems = computed(() => dictStore.getOptions('PipelineTaskStatus').map(i => ({ title: i.label, value: i.value })))
function sc(s: string) { return getTaskStatusConfig(s) }
function fmt(d: string) { return formatDateUtil(d, 'short') }
function fmtFull(d: string) { return formatDateUtil(d, 'full') }
function formatNumber(n: number | null) { return formatNumberUtil(n) }

function getCoverUrl(t: PipelineTask) {
  if (t.assetSummary?.coverProxyUrl) return t.assetSummary.coverProxyUrl
  if (t.assetSummary?.coverUrl) return t.assetSummary.coverUrl
  const title = t.assetSummary?.title || t.filePath?.split('/').pop() || '?'
  return getPlaceholderCoverUrl(title, 60, 84)
}

function getDisplayName(t: PipelineTask) {
  return t.assetSummary?.title || t.filePath?.split('/').pop() || i18nT('library.untitled')
}

async function fetchTasks() {
  loading.value = true
  try {
    const params: Record<string, unknown> = { page: page.value, size: pageSize, sort: 'createdAt,desc' }
    if (searchKeyword.value) params.search = searchKeyword.value
    if (filterStatus.value.length) params.status = filterStatus.value[0]
    const { data } = await getTasks(params)
    tasks.value = data.items || []
    totalItems.value = data.total || 0
  } finally { loading.value = false }
}
onMounted(fetchTasks)

function onSearch() { page.value = 1; fetchTasks() }
const totalPages = computed(() => Math.max(1, Math.ceil(totalItems.value / pageSize)))
function goPage(p: number) { page.value = p; fetchTasks() }

async function doRetry(t: PipelineTask, e?: Event) {
  e?.stopPropagation()
  try { await retryTask(t.id); showToast(i18nT('workshop.retrySuccess')); fetchTasks() }
  catch { showToast(i18nT('workshop.retryFailed'), 'error') }
}

function openDeleteDialog(id: string, e?: Event) {
  e?.stopPropagation()
  deleteTaskId.value = id
  deleteAssetOpt.value = true
  deleteSourceOpt.value = false
  deleteDialogVisible.value = true
}

async function handleDelete() {
  try {
    await deleteTask(deleteTaskId.value, deleteAssetOpt.value, deleteSourceOpt.value)
    deleteDialogVisible.value = false
    showToast(i18nT('toast.deleted'))
    fetchTasks()
  } catch { showToast(i18nT('toast.deleteFailed'), 'error') }
}

// Table headers
const tableHeaders = [
  { title: i18nT('assetDetail.fileName'), key: 'filePath', minWidth: 160 },
  { title: i18nT('assetDetail.title'), key: 'title', minWidth: 120 },
  { title: i18nT('assetDetail.creators'), key: 'authors', minWidth: 100 },
  { title: i18nT('assetDetail.rating'), key: 'rating', width: 70 },
  { title: i18nT('common.status'), key: 'status', width: 90 },
  { title: i18nT('common.updatedAt'), key: 'createdAt', width: 100 },
  { title: i18nT('common.action'), key: 'actions', width: 100, align: 'center' as const, sortable: false },
]
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <div class="page-toolbar-left">
        <h3>{{ i18nT('workshop.tasks') }}</h3>
        <div class="view-toggle ml-3">
          <v-btn icon="mdi-view-grid" size="small" :variant="viewMode==='card'?'tonal':'plain'" :color="viewMode==='card'?'primary':undefined" @click="viewMode='card'" />
          <v-btn icon="mdi-view-list" size="small" :variant="viewMode==='table'?'tonal':'plain'" :color="viewMode==='table'?'primary':undefined" @click="viewMode='table'" />
        </div>
        <v-text-field v-model="searchKeyword" :placeholder="i18nT('workshop.searchFileName')" prepend-inner-icon="mdi-magnify" density="compact" hide-details clearable style="width:200px" @keyup.enter="onSearch" @click:clear="onSearch" />
        <v-select v-model="filterStatus" :items="statusItems" multiple chips :placeholder="i18nT('common.status')" density="compact" hide-details clearable style="width:140px" @update:model-value="onSearch" />
      </div>
      <div class="page-toolbar-right">
        <!-- 全选 + 批量操作 -->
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
        <template v-if="selectMode">
          <span class="sel-count">{{ i18nT('library.selected', { count: selectedIds.size }) }}</span>
          <v-menu v-model="batchMenu" :close-on-content-click="true">
            <template v-slot:activator="{ props }">
              <v-btn icon="mdi-dots-vertical" size="small" variant="tonal" v-bind="props" />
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
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <!-- Card View -->
    <div v-if="viewMode==='card'" class="page-cards">
      <div v-for="t in tasks" :key="t.id" class="page-card task-card" @click="router.push(`/workshop/pipeline/tasks/${t.id}`)">
        <div class="task-card-inner">
          <v-checkbox
            :model-value="isSelected(t.id)"
            density="compact" hide-details color="primary"
            class="task-select-cb"
            @click.stop="(e: any) => toggleSelect(t.id, e as MouseEvent)"
          />
          <div class="task-card-cover">
            <img :src="getCoverUrl(t)" :alt="getDisplayName(t)" referrerpolicy="no-referrer" />
          </div>
          <div class="task-card-info">
            <div class="task-card-title-row">
              <span class="task-card-title">{{ getDisplayName(t) }}</span>
              <span class="stb" :style="{ background: sc(t.status).color }" :title="t.errorMessage || ''">{{ sc(t.status).label }}</span>
            </div>
            <div class="task-card-authors">
              <v-icon icon="mdi-account-edit" size="13" color="secondary" />
              <template v-if="t.assetSummary?.authors">{{ t.assetSummary.authors }}</template>
              <span v-else class="task-card-placeholder">{{ i18nT('library.anonymous') }}</span>
            </div>
            <div class="task-card-meta-row">
              <span class="task-card-rating">
                <v-icon icon="mdi-star" size="13" :color="t.assetSummary?.rating ? 'warning' : 'secondary'" />
                <template v-if="t.assetSummary?.rating">{{ t.assetSummary.rating }}</template>
                <span v-else class="task-card-placeholder task-card-tag">{{ i18nT('assetDetail.noRating') }}</span>
              </span>
              <span class="task-card-tag type">
                <template v-if="t.assetSummary?.completionStatus">{{ completionStatusLabel[t.assetSummary.completionStatus] || t.assetSummary.completionStatus }}</template>
                <span v-else class="task-card-placeholder">-</span>
              </span>
              <span class="task-card-tag">
                <template v-if="t.assetSummary?.language">{{ t.assetSummary.language }}</template>
                <span v-else class="task-card-placeholder">-</span>
              </span>
              <span class="task-card-meta-item">
                <template v-if="t.assetSummary?.wordCount">{{ formatNumber(t.assetSummary.wordCount) }}{{ i18nT('assetDetail.words') }}</template>
                <span v-else class="task-card-placeholder">-</span>
              </span>
            </div>
            <div class="task-card-file">
              <v-icon icon="mdi-file-document-outline" size="13" color="secondary" />
              {{ t.filePath?.split('/').pop() || '-' }}
            </div>
            <div class="task-card-time">{{ fmt(t.createdAt) }}</div>
          </div>
        </div>
        <div class="task-card-actions" @click.stop>
          <v-btn icon="mdi-refresh" size="x-small" variant="tonal" color="warning"
            :disabled="t.status === 'RUNNING'" @click="doRetry(t, $event)" :title="i18nT('workshop.retryJob')" />
          <v-btn icon="mdi-delete" size="x-small" variant="tonal" color="error"
            @click="openDeleteDialog(t.id, $event)" :title="i18nT('common.delete')" />
        </div>
      </div>
      <div v-if="!tasks.length && !loading" class="text-caption text-disabled text-center py-10" style="grid-column:1/-1">{{ i18nT('common.noData') }}</div>
    </div>

    <!-- Table View -->
    <div v-else class="page-body">
      <div class="page-table-wrap">
        <v-data-table :items="tasks" :headers="tableHeaders" hover density="compact"
          @click:row="(_: any, row: any) => router.push(`/workshop/pipeline/tasks/${row.item.id}`)">
          <template #item.filePath="{ item }">
            <span class="task-table-file">{{ item.filePath?.split('/').pop() || '-' }}</span>
          </template>
          <template #item.title="{ item }">
            <span class="fw-medium">{{ item.assetSummary?.title || '-' }}</span>
          </template>
          <template #item.authors="{ item }">
            <span class="text-caption">{{ item.assetSummary?.authors || '-' }}</span>
          </template>
          <template #item.rating="{ item }">
            <span v-if="item.assetSummary?.rating" class="task-table-rating">
              <v-icon icon="mdi-star" size="12" color="warning" /> {{ item.assetSummary.rating }}
            </span>
            <span v-else class="text-disabled">-</span>
          </template>
          <template #item.status="{ item }">
            <span class="stb" :style="{ background: sc(item.status).color }" :title="item.errorMessage || ''">{{ sc(item.status).label }}</span>
          </template>
          <template #item.createdAt="{ item }">
            <span class="text-caption">{{ fmt(item.createdAt) }}</span>
          </template>
          <template #item.actions="{ item }">
            <div class="d-flex ga-1" @click.stop>
              <v-btn icon="mdi-refresh" size="x-small" variant="plain" color="warning"
                :disabled="item.status === 'RUNNING'" @click="doRetry(item, $event)" :title="i18nT('workshop.retryJob')" />
              <v-btn icon="mdi-delete" size="x-small" variant="plain" color="error"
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

    <!-- Delete Dialog -->
    <v-dialog v-model="deleteDialogVisible" max-width="420">
      <v-card>
        <v-card-title>{{ i18nT('dialog.confirmDelete') }}</v-card-title>
        <v-card-text>
          <p class="mb-4">{{ i18nT('workshop.deleteTaskConfirmMessage') }}</p>
          <v-checkbox v-model="deleteAssetOpt" :label="i18nT('workshop.deleteAssetOpt')" density="compact" hide-details class="mb-2" />
          <v-checkbox v-model="deleteSourceOpt" :label="i18nT('workshop.deleteSourceOpt')" density="compact" hide-details />
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="deleteDialogVisible = false">{{ i18nT('common.cancel') }}</v-btn>
          <v-btn color="error" @click="handleDelete">{{ i18nT('dialog.confirmDelete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Batch Delete Dialog -->
    <v-dialog v-model="confirmBatchDeleteVisible" max-width="420">
      <v-card>
        <v-card-title>{{ i18nT('library.batchDelete') }}</v-card-title>
        <v-card-text>
          <p>{{ i18nT('workshop.batchDeleteTaskConfirm', { count: selectedIds.size }) }}</p>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmBatchDeleteVisible = false">{{ i18nT('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="batchDeleting" @click="doBatchDelete">{{ i18nT('dialog.confirmDelete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Toast -->
    <div v-if="toastMsg" class="rd-toast" :class="toastType">{{ toastMsg }}</div>
  </div>
</template>

<style scoped>
.task-card { cursor: pointer; transition: border-color .15s; display: flex; flex-direction: column; gap: 12px; }
.task-card:hover { border-color: rgb(var(--v-theme-primary)); }

.task-card-inner { display: flex; gap: 14px; min-height: 67px; }
.task-card-cover {
  flex-shrink: 0; width: 48px; height: 67px; border-radius: 6px; overflow: hidden;
  box-shadow: 0 2px 8px rgba(0,0,0,.12);
}
.task-card-cover img { width: 100%; height: 100%; object-fit: cover; display: block; }

.task-card-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 4px; justify-content: space-between; }
.task-card-title-row { display: flex; align-items: center; gap: 8px; }
.task-card-title { font-size: 14px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }

.task-card-authors { font-size: 12px; color: rgb(var(--v-theme-secondary)); display: flex; align-items: center; gap: 3px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.task-card-meta-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }
.task-card-rating { display: inline-flex; align-items: center; gap: 2px; color: var(--rating); font-weight: 600; }
.task-card-tag {
  font-size: 10px; font-weight: 600; padding: 1px 7px; border-radius: 3px;
  background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-secondary));
  border: 1px solid rgb(var(--v-border-color));
  display: inline-flex; align-items: center;
}
.task-card-tag.type { background: rgba(124,92,252,.12); color: rgb(var(--v-theme-primary)); border-color: rgba(124,92,252,.3); }
.task-card-meta-item { color: rgb(var(--v-theme-secondary)); font-size: 12px; }
.task-card-placeholder { color: rgb(var(--v-theme-secondary)); opacity: .65; font-size: inherit; }

.task-card-file { font-size: 11px; color: rgb(var(--v-theme-secondary)); display: flex; align-items: center; gap: 3px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-family: 'JetBrains Mono', monospace; }
.task-card-time { font-size: 11px; color: rgb(var(--v-theme-secondary)); opacity: .7; }

.task-card-actions { display: flex; gap: 6px; justify-content: flex-end; padding-top: 4px; border-top: 1px solid rgb(var(--v-border-color)); }

.stb { display: inline-block; font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 4px; color: var(--text-primary); cursor: default; }
.stb[title]:hover { cursor: help; }

/* Table */
.task-table-file { font-family: 'JetBrains Mono', monospace; font-size: 12px; }
.task-table-rating { display: inline-flex; align-items: center; gap: 2px; font-size: 12px; color: var(--rating); font-weight: 600; }

/* Toast */
.rd-toast { position: fixed; bottom: 24px; left: 50%; transform: translateX(-50%); padding: 10px 24px; border-radius: 8px; font-size: 13px; font-weight: 500; z-index: 9999; color: var(--text-primary); }
.rd-toast.success { background: var(--success); }
.rd-toast.error { background: var(--danger); }

/* Selection */
.select-all-cb, .task-select-cb { flex-shrink: 0; }
.sel-count { font-size: 12px; color: rgb(var(--v-theme-primary)); font-weight: 600; white-space: nowrap; }
.page-toolbar-right { display: flex; align-items: center; gap: 8px; }
</style>
