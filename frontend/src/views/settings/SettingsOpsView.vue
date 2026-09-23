<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  getOpsJobs, getStorageNodeStats, createStorageMigrationJob,
  pauseOpsJob, resumeOpsJob, cancelOpsJob, retryOpsTask, getStorageNodes
} from '../../api/endpoints'
import { useToast } from '../../composables/useToast'
import type { StorageNodeStats, SysOpsJobDTO, SysOpsTaskDTO, StorageNode } from '../../api/types'
import { getOpsJobColor, getOpsJobLabel, getOpsTaskColor, getOpsTaskLabel } from '@/constants/status'
import { StorageProviderType } from '@/constants/media'

const { t } = useI18n()

const { toast } = useToast()

const jobs = ref<SysOpsJobDTO[]>([])
const stats = ref<StorageNodeStats[]>([])
const nodes = ref<StorageNode[]>([])
const loading = ref(false)
const expandedNodeId = ref<string | null>(null)

// ─── 任务弹框 ───
const taskDialogVisible = ref(false)
const taskDialogJobId = ref('')
const taskDialogJob = ref<SysOpsJobDTO | null>(null)
const taskDialogTasks = ref<SysOpsTaskDTO[]>([])
const taskDialogLoading = ref(false)
const taskPage = ref(1)
const taskPageSize = 20

// ─── 迁移弹框 ───
const migrateDialogVisible = ref(false)
const migrateSourceNodeId = ref('')
const migrateTargetNodeId = ref('')
const migrateScope = ref('ALL')
const migrateScopeOptions = [
  { title: computed(() => t('common.all')), value: 'ALL' },
  { title: computed(() => t('settings.migrationRangeFiles')), value: 'FILES_ONLY' },
  { title: computed(() => t('settings.migrationRangeAttachments')), value: 'ATTACHMENTS_ONLY' },
  { title: computed(() => t('settings.migrationByCategory', { cat: 'BOOK' })), value: 'CATEGORY:BOOK' },
  { title: computed(() => t('settings.migrationByCategory', { cat: 'VIDEO' })), value: 'CATEGORY:VIDEO' },
  { title: computed(() => t('settings.migrationByCategory', { cat: 'COMIC' })), value: 'CATEGORY:COMIC' },
]
const migrateValidation = ref<string | null>(null)
const migrateLoading = ref(false)

onMounted(() => {
  fetchJobs()
  fetchStats()
  fetchNodes()
})

async function fetchJobs() {
  loading.value = true
  try { const { data } = await getOpsJobs(); jobs.value = data } finally { loading.value = false }
}

async function fetchStats() {
  try { const { data } = await getStorageNodeStats(); stats.value = data } catch { /* */ }
}

async function fetchNodes() {
  try { const { data } = await getStorageNodes(); nodes.value = data } catch { /* */ }
}

// ─── 节点统计 ───
function getNodeStats(nodeId: string): StorageNodeStats | undefined {
  return stats.value.find(s => s.nodeId === nodeId)
}

function formatBytes(bytes: number): string {
  if (!bytes || bytes === 0) return '0 B'
  // Long.MAX_VALUE (MinIO 等"无限"容量) 显示为"无限"
  if (bytes >= Number.MAX_SAFE_INTEGER || bytes >= 9e18) return '∞'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB', 'PB', 'EB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  const safeI = Math.min(i, sizes.length - 1)
  return parseFloat((bytes / Math.pow(k, safeI)).toFixed(1)) + ' ' + sizes[safeI]
}

function getNodeName(nodeId: string): string {
  return nodes.value.find(n => n.id === nodeId)?.name || nodeId.slice(0, 8)
}

function capacityPercent(nodeId: string): number {
  const s = getNodeStats(nodeId)
  if (!s || !s.metrics || s.metrics.totalCapacity === 0) return 0
  return Math.round((s.metrics.usedCapacity / s.metrics.totalCapacity) * 100)
}

function capacityColor(nodeId: string): string {
  const pct = capacityPercent(nodeId)
  if (pct > 90) return 'error'
  if (pct > 75) return 'warning'
  return 'primary'
}

// ─── 节点关联的 Job ───
function getJobsForNode(nodeId: string): SysOpsJobDTO[] {
  return jobs.value.filter(j => {
    if (!j.payload) return false
    return j.payload.sourceNodeId === nodeId || j.payload.targetNodeId === nodeId
  })
}

function getActiveJobForNode(nodeId: string): SysOpsJobDTO | undefined {
  return getJobsForNode(nodeId).find(j => ['PENDING', 'RUNNING', 'PAUSED'].includes(j.status))
}

// ─── 状态标签（from constants/status）───
function statusColor(s: string) { return getOpsJobColor(s) }
function statusLabel(s: string) { return getOpsJobLabel(s) }
function taskStatusColor(s: string) { return getOpsTaskColor(s) }
function taskStatusLabel(s: string) { return getOpsTaskLabel(s) }
function progressOf(job: SysOpsJobDTO) {
  const total = job.totalCount || 0
  const done = job.successCount || 0
  if (total === 0) return 0
  return Math.round((done / total) * 100)
}

// ─── 展开/折叠节点 ───
function toggleNode(nodeId: string) {
  expandedNodeId.value = expandedNodeId.value === nodeId ? null : nodeId
}

// ─── 任务弹框 ───
async function openTaskDialog(jobId: string) {
  taskDialogJobId.value = jobId
  taskDialogJob.value = jobs.value.find(j => j.id === jobId)
  taskDialogTasks.value = []
  taskPage.value = 1
  taskDialogVisible.value = true
  await loadTasks()
}

async function loadTasks() {
  taskDialogLoading.value = true
  try {
    const { data } = await api.get(`/ops/jobs/${taskDialogJobId.value}/tasks`)
    taskDialogTasks.value = data || []
  } catch { taskDialogTasks.value = [] }
  finally { taskDialogLoading.value = false }
}

function getPaginatedTasks() {
  const start = (taskPage.value - 1) * taskPageSize
  return taskDialogTasks.value.slice(start, start + taskPageSize)
}

function getTotalTaskPages() {
  return Math.ceil(taskDialogTasks.value.length / taskPageSize)
}

// ─── Job 控制 ───
async function doPause(id: string) {
  try { await pauseOpsJob(id); toast.success(t('settings.paused')); fetchJobs() } catch { toast.error(t('settings.pauseFailed')) }
}
async function doResume(id: string) {
  try { await resumeOpsJob(id); toast.success(t('settings.resumed')); fetchJobs() } catch { toast.error(t('settings.resumeFailed')) }
}
async function doCancel(id: string) {
  try { await cancelOpsJob(id); toast.success(t('settings.cancelled')); fetchJobs() } catch { toast.error(t('settings.cancelFailed')) }
}
async function doRetry(taskId: string) {
  try { await retryOpsTask(taskId); toast.success(t('workshop.retrySuccess')); loadTasks(); fetchJobs() } catch { toast.error(t('workshop.retryFailed')) }
}

// ─── 迁移弹框 ───
function openMigrateDialog(sourceNodeId: string) {
  migrateSourceNodeId.value = sourceNodeId
  migrateTargetNodeId.value = ''
  migrateScope.value = 'ALL'
  migrateValidation.value = null
  migrateDialogVisible.value = true
}

function validateMigration() {
  if (!migrateSourceNodeId.value || !migrateTargetNodeId.value) {
    migrateValidation.value = t('settings.selectTargetNode')
    return false
  }
  if (migrateSourceNodeId.value === migrateTargetNodeId.value) {
    migrateValidation.value = t('settings.sourceTargetSame')
    return false
  }
  const target = stats.value.find(s => s.nodeId === migrateTargetNodeId.value)
  if (target && target.metrics && target.metrics.availableCapacity < 1024) {
    migrateValidation.value = t('settings.targetInsufficientSpace')
    return false
  }
  migrateValidation.value = null
  return true
}

async function doMigrate() {
  if (!validateMigration()) return
  migrateLoading.value = true
  try {
    await createStorageMigrationJob(migrateSourceNodeId.value, migrateTargetNodeId.value, migrateScope.value)
    toast.success(t('settings.migrationCreated'))
    migrateDialogVisible.value = false
    fetchJobs()
    fetchStats()
  } catch (e: any) {
    const msg = e?.response?.data?.message || t('toast.createFailed')
    toast.error(msg)
  } finally { migrateLoading.value = false }
}

const targetNodeOptions = computed(() => {
  return nodes.value.filter(n => n.id !== migrateSourceNodeId.value && !n.isReadonly && !n.isMaintaining)
})

function getTargetName(job: SysOpsJobDTO): string {
  if (!job.payload?.targetNodeId) return '-'
  return getNodeName(job.payload.targetNodeId)
}

// ─── 计算节点上的总数据 ───
function totalFileCount(nodeId: string): number {
  const s = getNodeStats(nodeId)
  if (!s) return 0
  return (s.categoryStats?.reduce((sum, c) => sum + c.fileCount, 0) || 0)
    + (s.attachmentStats?.reduce((sum, c) => sum + c.count, 0) || 0)
}
function totalDataSize(nodeId: string): number {
  const s = getNodeStats(nodeId)
  if (!s) return 0
  return (s.categoryStats?.reduce((sum, c) => sum + c.totalSize, 0) || 0)
    + (s.attachmentStats?.reduce((sum, c) => sum + c.totalSize, 0) || 0)
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <h3>{{ t('settings.ops') }}</h3>
      <div class="page-toolbar-right">
        <v-btn variant="tonal" size="small" icon="mdi-refresh" @click="fetchJobs(); fetchStats()" :loading="loading" />
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <!-- ═══ 存储节点列表 ═══ -->
    <div class="page-cards">
      <div v-for="n in nodes" :key="n.id" class="ops-node-card" :class="{ 'ops-node-expanded': expandedNodeId === n.id }">
        
        <!-- 节点头部 -->
        <div class="ops-node-top" @click="toggleNode(n.id)">
          <div class="ops-node-info">
            <v-icon :color="n.providerType === StorageProviderType.LOCAL ? 'primary' : 'warning'" size="20">
              {{ n.providerType === StorageProviderType.LOCAL ? 'mdi-harddisk' : 'mdi-cloud-outline' }}
            </v-icon>
            <div>
              <div class="ops-node-name">{{ n.name }}</div>
              <div class="ops-node-sub">
                <v-chip v-if="n.isMaintaining" size="x-small" color="warning" variant="tonal">{{ t('settings.maintaining') }}</v-chip>
                <v-chip v-if="n.isReadonly" size="x-small" color="grey" variant="tonal">{{ t('common.readonly') }}</v-chip>
                <span class="ops-node-size" v-if="totalFileCount(n.id) > 0">
                  {{ totalFileCount(n.id) }} {{ t('settings.files') }} · {{ formatBytes(totalDataSize(n.id)) }}
                </span>
              </div>
            </div>
          </div>
          <v-btn :icon="expandedNodeId === n.id ? 'mdi-chevron-up' : 'mdi-chevron-down'" size="small" variant="plain" />
        </div>

        <!-- 容量条 -->
        <div v-if="getNodeStats(n.id)?.metrics" class="ops-capacity">
          <div class="ops-capacity-header">
            <span class="ops-capacity-label">{{ t('settings.storageCapacity') }}</span>
            <span class="ops-capacity-value">
              {{ formatBytes(getNodeStats(n.id)!.metrics.usedCapacity) }} / {{ formatBytes(getNodeStats(n.id)!.metrics.totalCapacity) }}
            </span>
          </div>
          <v-progress-linear :model-value="capacityPercent(n.id)" :color="capacityColor(n.id)" height="6" rounded />
          <div class="ops-capacity-footer">
            <span>{{ t('settings.available') }} {{ formatBytes(getNodeStats(n.id)!.metrics.availableCapacity) }}</span>
            <span>{{ capacityPercent(n.id) }}%</span>
          </div>
        </div>

        <!-- 活跃迁移进度 -->
        <div v-if="getActiveJobForNode(n.id)" class="ops-active-job">
          <div class="ops-active-header">
            <span class="ops-active-label">
              <v-icon icon="mdi-swap-horizontal" size="14" color="info" class="mr-1" />
              {{ t('settings.migrateTo') }} {{ getTargetName(getActiveJobForNode(n.id)) }}
            </span>
            <v-chip size="x-small" :color="statusColor(getActiveJobForNode(n.id).status)" variant="tonal">
              {{ statusLabel(getActiveJobForNode(n.id).status) }}
            </v-chip>
          </div>
          <v-progress-linear :model-value="progressOf(getActiveJobForNode(n.id))"
            :color="statusColor(getActiveJobForNode(n.id).status)" height="6" rounded class="mt-1" />
          <div class="ops-active-footer">
            <span>{{ getActiveJobForNode(n.id).successCount || 0 }} / {{ getActiveJobForNode(n.id).totalCount || 0 }}</span>
            <div class="ops-active-controls">
              <v-btn v-if="getActiveJobForNode(n.id).status === 'RUNNING'" size="x-small" variant="tonal" color="warning"
                prepend-icon="mdi-pause" @click.stop="doPause(getActiveJobForNode(n.id).id)">{{ t('workshop.stopJob') }}</v-btn>
              <v-btn v-if="getActiveJobForNode(n.id).status === 'PAUSED'" size="x-small" variant="tonal" color="primary"
                prepend-icon="mdi-play" @click.stop="doResume(getActiveJobForNode(n.id).id)">{{ t('settings.resume') }}</v-btn>
              <v-btn size="x-small" variant="tonal" color="error"
                prepend-icon="mdi-stop" @click.stop="doCancel(getActiveJobForNode(n.id).id)">{{ t('common.cancel') }}</v-btn>
            </div>
          </div>
        </div>

        <!-- 展开后：数据分布 + 操作按钮 + 历史 Job -->
        <div v-if="expandedNodeId === n.id" class="ops-node-detail">

          <!-- 数据分布统计 -->
          <div v-if="getNodeStats(n.id)" class="ops-stats-section">
            <div class="ops-section-label">{{ t('settings.dataDistribution') }}</div>
            <div class="ops-stats-grid">
              <div v-for="c in getNodeStats(n.id)!.categoryStats" :key="'f-'+c.mediaType" class="ops-stat-item">
                <span class="ops-stat-cat">{{ c.mediaType }}</span>
                <span class="ops-stat-val">{{ c.fileCount }} {{ t('settings.files') }} · {{ formatBytes(c.totalSize) }}</span>
              </div>
              <div v-for="a in getNodeStats(n.id)!.attachmentStats" :key="'a-'+a.role" class="ops-stat-item">
                <span class="ops-stat-cat">{{ a.role }}</span>
                <span class="ops-stat-val">{{ a.count }} {{ t('settings.items') }} · {{ formatBytes(a.totalSize) }}</span>
              </div>
              <div v-if="getNodeStats(n.id)!.trashPendingCount > 0" class="ops-stat-item ops-stat-trash">
                <span class="ops-stat-cat">{{ t('settings.trashPending') }}</span>
                <span class="ops-stat-val">{{ getNodeStats(n.id)!.trashPendingCount }} {{ t('settings.items') }} · {{ formatBytes(getNodeStats(n.id)!.trashPendingSize) }}</span>
              </div>
            </div>
            <div v-if="!getNodeStats(n.id)!.categoryStats?.length && !getNodeStats(n.id)!.attachmentStats?.length"
              class="ops-stat-empty">{{ t('common.noData') }}</div>
          </div>

          <!-- 操作按钮 -->
          <div class="ops-actions-bar">
            <v-btn v-if="!n.isReadonly && !n.isMaintaining" color="primary" size="small" variant="tonal"
              prepend-icon="mdi-swap-horizontal" @click="openMigrateDialog(n.id)">{{ t('settings.startMigration') }}</v-btn>
          </div>

          <!-- 历史 Job 列表 -->
          <div v-if="getJobsForNode(n.id).length" class="ops-jobs-section">
            <div class="ops-section-label">{{ t('settings.migrationRecords') }}</div>
            <div v-for="job in getJobsForNode(n.id)" :key="job.id" class="ops-job-item">
              <div class="ops-job-info">
                <v-icon :color="statusColor(job.status)" size="16"
                  :icon="job.status === 'RUNNING' ? 'mdi-loading mdi-spin' : job.status === 'COMPLETED' ? 'mdi-check-circle' : job.status === 'FAILED' ? 'mdi-alert-circle' : job.status === 'PAUSED' ? 'mdi-pause-circle' : 'mdi-circle-outline'" />
                <span class="ops-job-target">{{ getTargetName(job) }}</span>
                <v-chip size="x-small" :color="statusColor(job.status)" variant="tonal">{{ statusLabel(job.status) }}</v-chip>
                <span class="ops-job-progress">{{ job.successCount || 0 }}/{{ job.totalCount || 0 }}</span>
              </div>
              <v-btn size="x-small" variant="tonal" color="primary" prepend-icon="mdi-format-list-bulleted"
                @click.stop="openTaskDialog(job.id)">{{ t('settings.viewTasks') }}</v-btn>
            </div>
          </div>
        </div>
      </div>

      <div v-if="!nodes.length && !loading" class="ops-empty">
        <v-icon icon="mdi-harddisk-off" size="48" color="grey" />
        <div class="text-caption text-disabled mt-2">{{ t('settings.noStorageNodes') }}</div>
      </div>
    </div>

    <!-- ═══ 迁移弹框 ═══ -->
    <v-dialog v-model="migrateDialogVisible" max-width="480" persistent>
      <v-card>
        <v-card-title>{{ t('settings.startMigration') }}</v-card-title>
        <v-card-text>
          <div class="mb-3 text-body-2 text-secondary">
            {{ t('settings.migrationSource') }}：<strong>{{ getNodeName(migrateSourceNodeId) }}</strong>
          </div>
          <v-select v-model="migrateTargetNodeId" :items="targetNodeOptions" item-title="name" item-value="id"
            :label="t('settings.targetNode')" density="compact" variant="outlined" class="mb-3" />
          <v-select v-model="migrateScope" :items="migrateScopeOptions" item-title="title" item-value="value"
            :label="t('settings.migrationRange')" density="compact" variant="outlined" class="mb-3" />
          <div v-if="migrateValidation" class="text-error text-caption mb-2">{{ migrateValidation }}</div>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="migrateDialogVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="primary" @click="doMigrate" :loading="migrateLoading" :disabled="!migrateTargetNodeId">{{ t('settings.startMigration') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- ═══ 任务弹框 ═══ -->
    <v-dialog v-model="taskDialogVisible" max-width="700">
      <v-card>
        <v-card-title>
          <div class="ops-task-dialog-title">
            <span>{{ t('nav.tasks') }}</span>
            <v-chip v-if="taskDialogJob" size="small" :color="statusColor(taskDialogJob.status)" variant="tonal">
              {{ statusLabel(taskDialogJob.status) }}
            </v-chip>
          </div>
          <div v-if="taskDialogJob" class="ops-task-dialog-sub">
            {{ t('settings.migrateTo') }} {{ getTargetName(taskDialogJob) }} · {{ taskDialogJob.successCount || 0 }}/{{ taskDialogJob.totalCount || 0 }}
          </div>
        </v-card-title>
        <v-card-text>
          <v-progress-linear v-if="taskDialogLoading" indeterminate color="primary" class="mb-3" />
          
          <div v-for="task in getPaginatedTasks()" :key="task.id" class="ops-task-row">
            <div class="ops-task-left">
              <v-icon :color="taskStatusColor(task.status)" size="16"
                :icon="task.status === 'COMPLETED' ? 'mdi-check-circle' : task.status === 'FAILED' ? 'mdi-alert-circle' : task.status === 'RUNNING' ? 'mdi-loading mdi-spin' : task.status === 'CANCELLED' ? 'mdi-cancel' : 'mdi-circle-outline'" />
              <span class="ops-task-key">{{ task.taskKey }}</span>
            </div>
            <div class="ops-task-right">
              <span class="ops-task-status">{{ taskStatusLabel(task.status) }}</span>
              <v-btn v-if="task.status === 'FAILED'" size="x-small" variant="tonal" color="warning" @click="doRetry(task.id)">{{ t('workshop.retryJob') }}</v-btn>
              <v-tooltip v-if="task.errorMessage" :text="task.errorMessage" location="bottom">
                <template #activator="{ props }">
                  <v-icon icon="mdi-information-outline" size="14" color="error" v-bind="props" />
                </template>
              </v-tooltip>
            </div>
          </div>

          <div v-if="!taskDialogTasks.length && !taskDialogLoading" class="ops-task-empty">{{ t('settings.noSubTasks') }}</div>
        </v-card-text>
        <v-card-actions>
          <div class="ops-task-pagination">
            <v-btn size="x-small" variant="tonal" :disabled="taskPage <= 1" @click="taskPage--">{{ t('common.prev') }}</v-btn>
            <span class="ops-task-page">{{ taskPage }} / {{ getTotalTaskPages() || 1 }}</span>
            <v-btn size="x-small" variant="tonal" :disabled="taskPage >= getTotalTaskPages()" @click="taskPage++">{{ t('common.next') }}</v-btn>
          </div>
          <v-spacer />
          <v-btn variant="text" @click="taskDialogVisible = false">{{ t('common.close') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
/* ─── 节点卡片 ─── */
.ops-node-card {
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-surface-variant));
  border-radius: 10px;
  padding: 16px;
  transition: border-color 0.2s;
}
.ops-node-card:hover { border-color: rgb(var(--v-theme-primary), 0.3); }
.ops-node-card.ops-node-expanded { border-color: rgb(var(--v-theme-primary), 0.5); }

.ops-node-top { display: flex; justify-content: space-between; align-items: center; cursor: pointer; }
.ops-node-info { display: flex; align-items: center; gap: 12px; }
.ops-node-name { font-size: 14px; font-weight: 600; }
.ops-node-sub { display: flex; gap: 4px; align-items: center; margin-top: 2px; flex-wrap: wrap; }
.ops-node-size { font-size: 11px; color: rgb(var(--v-theme-secondary)); }

/* ─── 容量条 ─── */
.ops-capacity { margin-top: 10px; }
.ops-capacity-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 4px; }
.ops-capacity-label { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.ops-capacity-value { font-size: 12px; font-weight: 500; }
.ops-capacity-footer { display: flex; justify-content: space-between; font-size: 11px; color: rgb(var(--v-theme-secondary)); margin-top: 4px; }

/* ─── 活跃迁移 ─── */
.ops-active-job { margin-top: 10px; padding: 10px; background: rgb(var(--v-theme-background)); border-radius: 8px; }
.ops-active-header { display: flex; justify-content: space-between; align-items: center; }
.ops-active-label { font-size: 12px; display: flex; align-items: center; }
.ops-active-footer { display: flex; justify-content: space-between; align-items: center; margin-top: 6px; font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.ops-active-controls { display: flex; gap: 4px; }

/* ─── 节点展开详情 ─── */
.ops-node-detail { margin-top: 12px; border-top: 1px solid rgb(var(--v-theme-surface-variant)); padding-top: 12px; }
.ops-section-label { font-size: 12px; font-weight: 600; color: rgb(var(--v-theme-secondary)); margin-bottom: 8px; }

/* ─── 数据分布 ─── */
.ops-stats-section { margin-bottom: 12px; }
.ops-stats-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 4px 16px; }
.ops-stat-item { display: flex; justify-content: space-between; font-size: 12px; padding: 3px 0; }
.ops-stat-cat { color: rgb(var(--v-theme-secondary)); }
.ops-stat-val { font-weight: 500; }
.ops-stat-trash { color: rgb(var(--v-theme-warning)); }
.ops-stat-empty { font-size: 12px; color: rgb(var(--v-theme-secondary)); text-align: center; padding: 4px 0; }

/* ─── 操作栏 ─── */
.ops-actions-bar { margin-bottom: 12px; display: flex; gap: 8px; }

/* ─── Job 列表 ─── */
.ops-jobs-section { }
.ops-job-item {
  display: flex; justify-content: space-between; align-items: center;
  padding: 8px 10px; background: rgb(var(--v-theme-background));
  border-radius: 6px; margin-bottom: 4px;
}
.ops-job-info { display: flex; align-items: center; gap: 8px; }
.ops-job-target { font-size: 13px; font-weight: 500; }
.ops-job-progress { font-size: 11px; color: rgb(var(--v-theme-secondary)); }

/* ─── 任务弹框 ─── */
.ops-task-dialog-title { display: flex; align-items: center; gap: 8px; }
.ops-task-dialog-sub { font-size: 12px; color: rgb(var(--v-theme-secondary)); margin-top: 2px; font-weight: 400; }

.ops-task-row { display: flex; justify-content: space-between; align-items: center; padding: 6px 4px; border-bottom: 1px solid rgb(var(--v-theme-surface-variant)); }
.ops-task-row:last-child { border-bottom: none; }
.ops-task-left { display: flex; align-items: center; gap: 8px; min-width: 0; flex: 1; }
.ops-task-key { font-size: 12px; font-family: 'JetBrains Mono', monospace; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ops-task-right { display: flex; align-items: center; gap: 8px; flex-shrink: 0; }
.ops-task-status { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.ops-task-empty { font-size: 12px; color: rgb(var(--v-theme-secondary)); padding: 12px 0; text-align: center; }

.ops-task-pagination { display: flex; align-items: center; gap: 8px; }
.ops-task-page { font-size: 12px; color: rgb(var(--v-theme-secondary)); }

/* ─── 空状态 ─── */
.ops-empty { grid-column: 1 / -1; display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 48px 0; }
</style>
