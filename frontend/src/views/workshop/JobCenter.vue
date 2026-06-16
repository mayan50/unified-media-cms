<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { useJobStore } from '../../stores/job'
import { getStorageNodes, getJobs, getTemplates, createJob, startJob, continueJob, stopJob, resetJob, deleteJob, updateJob, getJobTasks } from '../../api/endpoints'
import type { PipelineJob, Template } from '../../api/types'
import StoragePathSelector from '../../components/StoragePathSelector.vue'
import { useToast } from '../../composables/useToast'
import { getJobStatusConfig, JobStatus } from '@/constants/status'
import { useDictStore } from '@/stores/dict'
import { SourceFileAction, sourceFileActionOptions } from '@/constants/media'

const { t } = useI18n()

const sourceFileActionItems = computed(() => sourceFileActionOptions())
const dictStore = useDictStore()

const { toast } = useToast()
const jobStore = useJobStore()
const router = useRouter()

// State
const viewMode = ref<'card' | 'table'>('card')
const searchKeyword = ref('')
const filterStatus = ref<string[]>([])
const filterTemplate = ref('')
const templateOptions = ref<Template[]>([])
const loading = ref(false)

// Pagination
const page = ref(1)
const pageSize = 20

// Dialogs
const newTaskDialogVisible = ref(false)
const editDialogVisible = ref(false)
const deleteDialogVisible = ref(false)
const editTaskId = ref('')
const editTaskName = ref('')
const editInputPath = ref<StoragePathValue>({ storage_node_id: '', path: '' })
const editOutputPath = ref<StoragePathValue>({ storage_node_id: '', path: '' })
const deleteJobId = ref('')

// ─── Selection ───
const selectedIds = ref<Set<string>>(new Set())
const selectMode = computed(() => selectedIds.value.size > 0)

function toggleSelect(id: string, e?: MouseEvent) {
  if (e) { e.stopPropagation(); e.preventDefault() }
  if (selectedIds.value.has(id)) selectedIds.value.delete(id)
  else selectedIds.value.add(id)
}
function isSelected(id: string) { return selectedIds.value.has(id) }

const isAllSelected = computed(() => pagedJobs.value.length > 0 && pagedJobs.value.every(j => selectedIds.value.has(j.id)))
const isPartialSelected = computed(() => !isAllSelected.value && pagedJobs.value.some(j => selectedIds.value.has(j.id)))

function toggleSelectAll() {
  if (isAllSelected.value) { selectedIds.value.clear() }
  else { pagedJobs.value.forEach(j => selectedIds.value.add(j.id)) }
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
    await Promise.all(ids.map(id => deleteJob(id)))
    toast.success(t('library.deleteNAssets', { count: ids.length }))
    selectedIds.value.clear()
    confirmBatchDeleteVisible.value = false
    fetchJobs()
  } catch { toast.error(t('toast.deleteFailed')) }
  finally { batchDeleting.value = false }
}

interface StoragePathValue { storage_node_id: string; path: string }
const newTaskForm = ref({
  name: '', templateId: '' as string | undefined,
  inputPath: { storage_node_id: '', path: '' } as StoragePathValue,
  outputPath: { storage_node_id: '', path: '' } as StoragePathValue,
  sourceFileAction: SourceFileAction.NONE as string,
})

const statusItems = computed(() => {
  const items = dictStore.getOptions('PipelineTaskStatus').map(i => ({ title: i.label, value: i.value }))
  // Job 独有 COMPLETED 状态，追加到筛选选项
  if (!items.find(i => i.value === 'COMPLETED')) {
    items.push({ title: computed(() => t('workshop.taskStatusSuccess')), value: 'COMPLETED' })
  }
  return items
})

function sc(s: string) { return getJobStatusConfig(s) }
function formatTime(d: string) {
  if (!d) return '-'
  const diff = Date.now() - new Date(d).getTime()
  if (diff < 60000) return t('workshop.justNow')
  if (diff < 3600000) return Math.floor(diff / 60000) + 'm'
  if (diff < 86400000) return Math.floor(diff / 3600000) + 'h'
  return new Date(d).toLocaleDateString('zh-CN')
}

const totalItems = ref(0)

async function fetchJobs() {
  loading.value = true
  try {
    const params: Record<string, unknown> = { page: page.value, size: pageSize, sort: 'createdAt,desc' }
    if (searchKeyword.value) params.search = searchKeyword.value
    if (filterStatus.value.length) params.status = filterStatus.value[0]
    const { data } = await getJobs(params)
    jobStore.jobs = data.items || []
    totalItems.value = data.total || 0
  } finally { loading.value = false }
}

onMounted(async () => {
  try {
    const [_, tplRes] = await Promise.all([fetchJobs(), getTemplates()])
    templateOptions.value = tplRes.data
  } catch { loading.value = false }
})

function onSearch() { page.value = 1; fetchJobs() }
const totalPages = computed(() => Math.max(1, Math.ceil(totalItems.value / pageSize)))
const pagedJobs = computed(() => jobStore.jobs || [])

// New job
const templateNeeds = computed(() => {
  const tpl = templateOptions.value.find(t => t.id === newTaskForm.value.templateId)
  if (!tpl || !tpl.graphPayload) return { needsInput: false, needsOutput: false }
  const nodes = tpl.graphPayload?.nodes || []
  return { needsInput: nodes.some(n => n.name === 'FileSnifferNode'), needsOutput: nodes.some(n => n.name === 'ArchiveNode') }
})

async function submitNewTask() {
  const needs = templateNeeds.value
  if (needs.needsInput && !newTaskForm.value.inputPath.path) { toast.warning(t('workshop.inputPathRequired')); return }
  if (needs.needsOutput && !newTaskForm.value.outputPath.path) { toast.warning(t('workshop.outputPathRequired')); return }
  try {
    const fp = newTaskForm.value
    await createJob({ name: fp.name || undefined, templateId: fp.templateId || undefined, inputPath: fp.inputPath.path ? fp.inputPath : undefined, outputPath: fp.outputPath.path ? fp.outputPath : undefined, sourceFileAction: fp.sourceFileAction || SourceFileAction.NONE })
    newTaskDialogVisible.value = false; toast.success(t('workshop.jobCreated'))
    newTaskForm.value = { name: '', templateId: undefined, inputPath: { storage_node_id: '', path: '' }, outputPath: { storage_node_id: '', path: '' }, sourceFileAction: SourceFileAction.NONE }
    fetchJobs()
  } catch { toast.error(t('toast.createFailed')) }
}

// Actions
async function handleStart(id: string) { try { await startJob(id); toast.success(t('workshop.started')); fetchJobs() } catch { toast.error(t('common.failed')) } }
async function handleContinue(id: string) { try { await continueJob(id); toast.success(t('workshop.continued')); fetchJobs() } catch { toast.error(t('common.failed')) } }
async function handleStop(id: string) { try { await stopJob(id); toast.success(t('workshop.stopped')); fetchJobs() } catch { toast.error(t('common.failed')) } }
async function handleReset(id: string) { try { await resetJob(id); toast.success(t('workshop.reset')); fetchJobs() } catch { toast.error(t('common.failed')) } }
async function handleRerun(id: string) {
  try {
    await resetJob(id)
    await startJob(id)
    toast.success(t('workshop.started'))
    fetchJobs()
  } catch { toast.error(t('common.failed')) }
}
function openEditDialog(j: PipelineJob) {
  editTaskId.value = j.id; editTaskName.value = j.name || ''
  editInputPath.value = { storage_node_id: j.inputStorageNodeId || '', path: j.inputPathText || '' }
  editOutputPath.value = { storage_node_id: j.outputStorageNodeId || '', path: j.outputPathText || '' }
  editDialogVisible.value = true
}
async function handleSaveEdit() {
  if (!editTaskName.value.trim()) { toast.warning(t('workshop.nameRequired')); return }
  try {
    await updateJob(editTaskId.value, {
      name: editTaskName.value.trim(),
      inputPathText: editInputPath.value.path?.trim() || null,
      outputPathText: editOutputPath.value.path?.trim() || null,
      inputStorageNodeId: editInputPath.value.storage_node_id || null,
      outputStorageNodeId: editOutputPath.value.storage_node_id || null,
    })
    editDialogVisible.value = false; toast.success(t('toast.updated')); fetchJobs()
  } catch { toast.error(t('toast.updateFailed')) }
}
function openDeleteDialog(id: string) { deleteJobId.value = id; deleteDialogVisible.value = true }
async function handleDelete() { try { await deleteJob(deleteJobId.value); deleteDialogVisible.value = false; toast.success(t('toast.deleted')); fetchJobs() } catch { toast.error(t('toast.deleteFailed')) } }

const tableHeaders = [
  { title: t('workshop.jobName'), key: 'name', minWidth: 160 },
  { title: t('common.status'), key: 'status', width: 90 },
  { title: t('common.updatedAt'), key: 'createdAt', width: 100 },
  { title: t('common.action'), key: 'actions', width: 200, align: 'center' as const, sortable: false },
]
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <div class="page-toolbar-left">
        <h3>{{ t('workshop.jobs') }}</h3>
        <div class="view-toggle ml-3">
          <v-btn icon="mdi-view-grid" size="small" :variant="viewMode === 'card' ? 'tonal' : 'plain'" :color="viewMode === 'card' ? 'primary' : undefined" @click="viewMode = 'card'" />
          <v-btn icon="mdi-view-list" size="small" :variant="viewMode === 'table' ? 'tonal' : 'plain'" :color="viewMode === 'table' ? 'primary' : undefined" @click="viewMode = 'table'" />
        </div>
        <v-text-field v-model="searchKeyword" :placeholder="t('workshop.searchJobName')" prepend-inner-icon="mdi-magnify" density="compact" hide-details clearable style="width:200px" @keyup.enter="onSearch" @click:clear="onSearch" />
        <v-select v-model="filterStatus" :items="statusItems" multiple chips :placeholder="t('common.status')" density="compact" hide-details clearable style="width:160px" @update:model-value="onSearch" />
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
          :title="t('common.all')"
          class="select-all-cb"
        />
        <template v-if="selectMode">
          <span class="sel-count">{{ t('library.selected', { count: selectedIds.size }) }}</span>
          <v-menu v-model="batchMenu" :close-on-content-click="true">
            <template v-slot:activator="{ props }">
              <v-btn icon="mdi-dots-vertical" size="small" variant="tonal" v-bind="props" />
            </template>
            <v-list density="compact" min-width="140">
              <v-list-item @click="confirmBatchDeleteVisible = true; batchMenu = false">
                <template v-slot:prepend><v-icon icon="mdi-delete" color="error" /></template>
                <v-list-item-title>{{ t('library.batchDelete') }}</v-list-item-title>
              </v-list-item>
            </v-list>
          </v-menu>
        </template>
        <v-btn color="primary" prepend-icon="mdi-plus" @click="newTaskDialogVisible = true">{{ t('workshop.createJob') }}</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <!-- Card View -->
    <div v-if="viewMode === 'card'" class="page-cards">
      <div v-for="job in pagedJobs" :key="job.id" class="page-card job-card" @click="router.push(`/workshop/pipeline/jobs/${job.id}`)">
        <div class="page-card-top">
          <div class="job-card-title-row-left">
            <v-checkbox
              :model-value="isSelected(job.id)"
              density="compact" hide-details color="primary"
              class="job-select-cb"
              @click.stop="(e: any) => toggleSelect(job.id, e as MouseEvent)"
            />
            <div>
            <div class="page-card-name">{{ job.name || t('workshop.untitledJob') }}</div>
            <code class="job-card-id">{{ job.id?.substring(0, 8) }}</code>
          </div>
          </div>
          <span class="status-badge" :style="{ color: sc(job.status).color, background: sc(job.status).bg }" :title="job.errorMessage || ''">{{ sc(job.status).label }}</span>
        </div>
        <div class="job-card-meta"><span>{{ formatTime(job.createdAt) }}</span></div>
        <div v-if="job.status === 'FAILED' && job.errorMessage" class="job-card-error" :title="job.errorMessage">{{ job.errorMessage }}</div>
        <div class="job-card-actions" @click.stop>
          <v-btn v-if="job.status !== 'RUNNING'" icon="mdi-pencil" size="x-small" variant="tonal" color="primary" @click="openEditDialog(job)" :title="t('common.edit')" />
          <v-btn v-if="job.status === 'PENDING' || job.status === 'QUEUED'" icon="mdi-play" size="x-small" variant="tonal" color="success" @click="handleStart(job.id)" :title="t('workshop.startJob')" />
          <v-btn v-if="job.status === 'RUNNING'" icon="mdi-play-circle" size="x-small" variant="tonal" color="info" @click="handleContinue(job.id)" :title="t('workshop.continueJob')" />
          <v-btn v-if="job.status === 'COMPLETED' || job.status === 'FAILED'" icon="mdi-refresh" size="x-small" variant="tonal" color="success" @click="handleRerun(job.id)" :title="t('workshop.rerun')" />
          <v-btn v-if="job.status !== 'RUNNING'" icon="mdi-restart" size="x-small" variant="tonal" color="warning" @click="handleReset(job.id)" :title="t('workshop.resetJob')" />
          <v-btn v-if="job.status === 'RUNNING'" icon="mdi-stop" size="x-small" variant="tonal" color="error" @click="handleStop(job.id)" :title="t('workshop.stopJob')" />
          <v-btn v-if="job.status !== 'RUNNING'" icon="mdi-delete" size="x-small" variant="tonal" color="error" @click="openDeleteDialog(job.id)" :title="t('common.delete')" />
        </div>
      </div>
      <div v-if="!pagedJobs.length && !loading" class="text-caption text-disabled text-center py-10" style="grid-column:1/-1">{{ t('workshop.noJobs') }}</div>
    </div>

    <!-- Table View -->
    <div v-else class="page-body">
      <div class="page-table-wrap">
        <v-data-table :items="pagedJobs" :headers="tableHeaders" hover density="compact" @click:row="(_, row: any) => router.push(`/workshop/pipeline/jobs/${row.item.id}`)">
          <template #item.name="{ item }"><span class="fw-medium">{{ item.name || t('workshop.untitledJob') }}</span></template>
          <template #item.status="{ item }"><span class="status-badge" :style="{ color: sc(item.status).color, background: sc(item.status).bg }" :title="item.errorMessage || ''">{{ sc(item.status).label }}</span></template>
          <template #item.createdAt="{ item }"><span class="text-caption">{{ formatTime(item.createdAt) }}</span></template>
          <template #item.actions="{ item }">
            <div class="d-flex ga-1" @click.stop>
              <v-btn v-if="item.status !== 'RUNNING'" icon="mdi-pencil" size="x-small" variant="plain" color="primary" @click="openEditDialog(item)" :title="t('common.edit')" />
              <v-btn v-if="item.status === 'PENDING' || item.status === 'QUEUED'" icon="mdi-play" size="x-small" variant="plain" color="success" @click="handleStart(item.id)" :title="t('workshop.startJob')" />
              <v-btn v-if="item.status === 'RUNNING'" icon="mdi-stop" size="x-small" variant="plain" color="error" @click="handleStop(item.id)" :title="t('workshop.stopJob')" />
              <v-btn v-if="item.status === 'COMPLETED' || item.status === 'FAILED'" icon="mdi-refresh" size="x-small" variant="plain" color="success" @click="handleRerun(item.id)" :title="t('workshop.rerun')" />
              <v-btn v-if="item.status !== 'RUNNING'" icon="mdi-delete" size="x-small" variant="plain" color="error" @click="openDeleteDialog(item.id)" :title="t('common.delete')" />
            </div>
          </template>
        </v-data-table>
      </div>
    </div>

    <!-- Pagination -->
    <div v-if="totalPages > 1" class="page-pager">
      <v-btn icon="mdi-chevron-left" size="small" variant="plain" :disabled="page <= 1" @click="page--; fetchJobs()" />
      <span class="text-caption mx-2">{{ page }} / {{ totalPages }} ({{ totalItems }}{{ t('settings.items') }})</span>
      <v-btn icon="mdi-chevron-right" size="small" variant="plain" :disabled="page >= totalPages" @click="page++; fetchJobs()" />
    </div>

    <!-- New Job Dialog -->
    <v-dialog v-model="newTaskDialogVisible" max-width="520">
      <v-card><v-card-title>{{ t('workshop.createJob') }}</v-card-title>
        <v-card-text class="d-flex flex-column" style="gap: 16px">
          <v-text-field v-model="newTaskForm.name" :label="t('workshop.jobName')" :placeholder="t('workshop.jobNamePlaceholder')" />
          <v-select v-model="newTaskForm.templateId" :items="templateOptions.map(t => ({ title: t.name, value: t.id }))" :label="t('nav.templates')" :placeholder="t('workshop.selectTemplate')" clearable />
          <StoragePathSelector v-model="newTaskForm.inputPath" :label="templateNeeds.needsInput ? t('workshop.inputDirectory') + ' *' : t('workshop.inputDirectory')" selectable-type="both" />
          <StoragePathSelector v-model="newTaskForm.outputPath" :label="templateNeeds.needsOutput ? t('workshop.outputDirectory') + ' *' : t('workshop.outputDirectory')" selectable-type="directory" />
          <v-select v-model="newTaskForm.sourceFileAction" :items="sourceFileActionItems" item-title="title" item-value="value" :label="t('workshop.sourceFileAction')" />
          <div v-if="sourceFileActionItems.find(o => o.value === newTaskForm.sourceFileAction)" class="text-caption text-medium-emphasis ml-1" style="margin-top: -8px">
            {{ sourceFileActionItems.find(o => o.value === newTaskForm.sourceFileAction)!.desc }}
          </div>
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="newTaskDialogVisible = false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="submitNewTask">{{ t('workshop.createJob') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Edit Dialog -->
    <v-dialog v-model="editDialogVisible" max-width="480">
      <v-card><v-card-title>{{ t('workshop.editJob') }}</v-card-title>
        <v-card-text class="d-flex flex-column" style="gap: 16px">
          <v-text-field v-model="editTaskName" :label="t('workshop.jobName')" density="compact" hide-details />
          <StoragePathSelector v-model="editInputPath" :label="t('workshop.inputDirectory')" selectable-type="both" />
          <StoragePathSelector v-model="editOutputPath" :label="t('workshop.outputDirectory')" selectable-type="directory" />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="editDialogVisible = false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="handleSaveEdit">{{ t('common.save') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Delete Dialog -->
    <v-dialog v-model="deleteDialogVisible" max-width="400" persistent>
      <v-card><v-card-title>{{ t('workshop.deleteJob') }}</v-card-title>
        <v-card-text>{{ t('workshop.deleteJobConfirm') }}</v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="deleteDialogVisible = false">{{ t('common.cancel') }}</v-btn><v-btn color="error" @click="handleDelete">{{ t('common.delete') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Batch Delete Dialog -->
    <v-dialog v-model="confirmBatchDeleteVisible" max-width="420">
      <v-card>
        <v-card-title>{{ t('library.batchDelete') }}</v-card-title>
        <v-card-text>
          <p>{{ t('workshop.batchDeleteJobConfirm', { count: selectedIds.size }) }}</p>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmBatchDeleteVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="batchDeleting" @click="doBatchDelete">{{ t('common.delete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.job-card { cursor: pointer; transition: border-color .15s; display: flex; flex-direction: column; gap: 10px; }
.job-card:hover { border-color: rgb(var(--v-theme-primary)); }
.job-card-id { font-size: 10px; color: rgb(var(--v-theme-secondary)); font-family: 'JetBrains Mono', monospace; }
.job-card-meta { font-size: 12px; color: rgb(var(--v-theme-secondary)); }
.job-card-actions { display: flex; gap: 4px; justify-content: flex-end; padding-top: 6px; border-top: 1px solid rgb(var(--v-border-color)); }
.status-badge { display: inline-block; font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 4px; white-space: nowrap; cursor: default; }
.status-badge[title]:hover { cursor: help; }
.job-card-error { font-size: 11px; color: rgb(var(--v-theme-error)); margin-top: 4px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.fw-medium { font-weight: 500; }

/* Selection */
.select-all-cb, .job-select-cb { flex-shrink: 0; }
.job-card-title-row-left { display: flex; align-items: center; gap: 8px; }
.sel-count { font-size: 12px; color: rgb(var(--v-theme-primary)); font-weight: 600; white-space: nowrap; }
</style>
