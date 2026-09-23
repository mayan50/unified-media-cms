<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getJob, getJobTasks, startJob, stopJob, resetJob, deleteJob, retryTask } from '../../api/endpoints'
import { usePipelineWs, type WsEvent } from '@/composables/usePipelineWs'
import { formatDate as formatDateUtil } from '../../utils/format'
import { getTaskStatusConfig } from '@/constants/status'
import type { PipelineJob, PipelineTask } from '../../api/types'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const jobId = route.params.id as string

const { connect: wsConnect } = usePipelineWs()

const job = ref<PipelineJob | null>(null)
const tasks = ref<PipelineTask[]>([])
const loading = ref(true)
const actionLoading = ref('')
const totalTasks = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)
const searchQuery = ref('')
const statusFilter = ref('')

const statusList = computed(() => [
  { title: t('common.all'), value: '' },
  { title: t('workshop.taskStatusPending'), value: 'PENDING' },
  { title: t('workshop.taskStatusRunning'), value: 'RUNNING' },
  { title: t('workshop.taskStatusSuccess'), value: 'SUCCESS' },
  { title: t('workshop.taskStatusFailed'), value: 'FAILED' },
  { title: t('workshop.taskStatusSkipped'), value: 'SKIPPED' },
])
function sc(s: string) { return getTaskStatusConfig(s) }

const nodeLabels = ref<Record<string, string>>({})
function nodeLabel(name: string) { return nodeLabels.value[name] || name }
function fmt(d: string) { return formatDateUtil(d, 'full') }
function fmtShort(d: string) {
  if (!d) return '-'
  return new Date(d).toLocaleString('zh-CN', { month:'2-digit', day:'2-digit', hour:'2-digit', minute:'2-digit' })
}

const stats = computed(() => {
  const all = tasks.value
  return {
    scanned: all.length,
    running: all.filter(t => t.status === 'RUNNING').length,
    success: all.filter(t => t.status === 'SUCCESS').length,
    failed: all.filter(t => t.status === 'FAILED').length,
  }
})

const filteredTasks = computed(() => {
  let list = tasks.value
  if (searchQuery.value) {
    const q = searchQuery.value.toLowerCase()
    list = list.filter(t => (t.filePath || '').toLowerCase().includes(q))
  }
  if (statusFilter.value) {
    list = list.filter(t => t.status === statusFilter.value)
  }
  return list
})

async function loadData() {
  loading.value = true
  try {
    const [jobRes, tasksRes] = await Promise.all([
      getJob(jobId),
      getJobTasks(jobId, currentPage.value, pageSize.value)
    ])
    job.value = jobRes.data
    tasks.value = tasksRes.data?.items || []
    totalTasks.value = tasksRes.data?.total || 0
    nodeLabels.value = tasksRes.data?.nodeLabels || {}
  } finally { loading.value = false }
}

async function doAction(action: string, fn: () => Promise<any>) {
  actionLoading.value = action
  try { await fn(); await loadData() }
  catch { /* toast later */ }
  finally { actionLoading.value = '' }
}

async function doRetryTask(taskId: string) {
  actionLoading.value = 'retry-' + taskId
  try { await retryTask(taskId); await loadData() }
  catch { /* ignore */ }
  finally { actionLoading.value = '' }
}

function connectWs() {
  wsConnect(`/topic/job/${jobId}`, (event: WsEvent) => {
    if (event.type === 'nodeLog' && event.taskId) {
      const task = tasks.value.find(x => x.id === event.taskId)
      if (task) task.lastCompletedNode = event.data?.nodeLabel || event.data?.nodeName
    } else if (event.type === 'taskStatusChanged' && event.taskId) {
      const task = tasks.value.find(x => x.id === event.taskId)
      if (task) task.status = event.status
    } else if (event.type === 'jobStatusChanged') {
      if (job.value) job.value.status = event.status
    } else if (event.type === 'logsCleared' && event.taskId) {
      const task = tasks.value.find(x => x.id === event.taskId)
      if (task) task.lastCompletedNode = t('workshop.waitingForRetry')
    } else if (event.type === 'scrapeStatusChanged' && event.taskId) {
      const task = tasks.value.find(x => x.id === event.taskId)
      if (task) task.scrapeStatus = event.scrapeStatus
    }
  })
}

onMounted(async () => { await loadData(); connectWs() })
</script>

<template>
  <div class="jd-page">
    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <template v-if="job">
      <!-- 面包屑 -->
      <div class="page-breadcrumb">
        <button class="breadcrumb-back-btn" @click="router.push('/workshop/pipeline/jobs')">
          <v-icon icon="mdi-chevron-left" size="20" />
        </button>
        <span class="breadcrumb-item" @click="router.push('/workshop/templates')">{{ t('nav.workshop') }}</span>
        <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
        <span class="breadcrumb-item" @click="router.push('/workshop/pipeline/jobs')">{{ t('nav.jobs') }}</span>
        <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
        <span class="breadcrumb-current">{{ job.name }}</span>
      </div>

      <div class="jd-body">
        <!-- ====== Left Sidebar (30%) ====== -->
        <div class="jd-left">
          <!-- Job Info -->
          <div class="jd-card">
            <h2 class="jd-job-title">{{ job.name || t('workshop.untitledJob') }}</h2>
            <div class="jd-meta-row">
              <span class="jd-meta-label">ID</span>
              <code class="jd-meta-val">{{ jobId?.substring(0, 8) }}</code>
            </div>
            <div class="jd-meta-row">
              <span class="jd-meta-label">{{ t('common.createdAt') }}</span>
              <span class="jd-meta-val">{{ fmt(job.createdAt) }}</span>
            </div>

            <div v-if="job.status === 'FAILED' && job.errorMessage" class="jd-error">{{ job.errorMessage }}</div>

            <!-- Action buttons -->
            <div class="jd-actions">
              <v-btn icon="mdi-refresh" size="small" variant="tonal" color="primary"
                :loading="actionLoading === 'start'"
                @click="doAction('start', () => startJob(jobId))" />
              <v-btn icon="mdi-stop-circle" size="small" variant="tonal" color="warning"
                :loading="actionLoading === 'stop'"
                :disabled="job.status !== 'RUNNING'"
                @click="doAction('stop', () => stopJob(jobId))" />
              <v-btn icon="mdi-delete" size="small" variant="tonal" color="error"
                :loading="actionLoading === 'delete'"
                @click="doAction('delete', () => deleteJob(jobId, { deleteAssets: false, deleteSourceFiles: false }))" />
              <span class="stb" :style="{ background: sc(job.status).color }" :title="job.errorMessage || ''">{{ sc(job.status).label }}</span>
            </div>
          </div>

          <!-- Stats Gauges -->
          <div class="jd-card">
            <div class="jd-card-title">{{ t('workshop.taskStats') }}</div>
            <div class="jd-gauges">
              <div class="jd-gauge">
                <v-progress-circular :model-value="stats.scanned" :max="Math.max(totalTasks, 1)" size="64" width="6" color="grey" bg-color="rgba(255,255,255,.06)">
                  {{ stats.scanned }}
                </v-progress-circular>
                <span class="jd-gauge-label">{{ t('workshop.scannedFiles') }}</span>
              </div>
              <div class="jd-gauge">
                <v-progress-circular :model-value="stats.running" :max="Math.max(totalTasks, 1)" size="64" width="6" color="warning" bg-color="rgba(255,255,255,.06)">
                  {{ stats.running }}
                </v-progress-circular>
                <span class="jd-gauge-label">{{ t('workshop.processing') }}</span>
              </div>
              <div class="jd-gauge">
                <v-progress-circular :model-value="stats.success" :max="Math.max(totalTasks, 1)" size="64" width="6" color="success" bg-color="rgba(255,255,255,.06)">
                  {{ stats.success }}
                </v-progress-circular>
                <span class="jd-gauge-label">{{ t('common.success') }}</span>
              </div>
              <div class="jd-gauge">
                <v-progress-circular :model-value="stats.failed" :max="Math.max(totalTasks, 1)" size="64" width="6" color="error" bg-color="rgba(255,255,255,.06)">
                  {{ stats.failed }}
                </v-progress-circular>
                <span class="jd-gauge-label">{{ t('common.failed') }}</span>
              </div>
            </div>
          </div>

          <!-- Properties -->
          <div class="jd-card">
            <div class="jd-card-title">{{ t('workshop.jobProperties') }}</div>
            <div class="jd-props">
              <div class="jd-prop-row"><span class="jd-prop-k">{{ t('workshop.inputDirectory') }}</span><span class="jd-prop-v mono">{{ job.inputPathText || '-' }}</span></div>
              <div class="jd-prop-row"><span class="jd-prop-k">{{ t('workshop.outputDirectory') }}</span><span class="jd-prop-v mono">{{ job.outputPathText || '-' }}</span></div>
              <div class="jd-prop-row"><span class="jd-prop-k">{{ t('workshop.startedAt') }}</span><span class="jd-prop-v">{{ fmt(job.createdAt) }}</span></div>
              <div class="jd-prop-row"><span class="jd-prop-k">{{ t('common.updatedAt') }}</span><span class="jd-prop-v">{{ fmt(job.updatedAt) }}</span></div>
            </div>
          </div>
        </div>

        <!-- ====== Right Main (70%) ====== -->
        <div class="jd-right">
          <!-- Filter Bar -->
          <div class="jd-card">
            <div class="jd-filter-bar">
              <v-text-field v-model="searchQuery" :label="t('workshop.searchFileName')" density="compact" hide-details clearable
                prepend-inner-icon="mdi-magnify" style="max-width: 260px" />
              <v-select v-model="statusFilter" :items="statusList" :label="t('common.status')" density="compact" hide-details style="max-width: 140px" />
              <v-spacer />
              <span class="text-caption text-disabled">{{ t('workshop.totalTasks', { count: totalTasks }) }}</span>
            </div>
          </div>

          <!-- Task Table -->
          <div class="jd-card mt-3">
            <v-table density="compact" hover>
              <thead>
                <tr>
                  <th class="jd-th">{{ t('common.status') }}</th>
                  <th class="jd-th">{{ t('assetDetail.fileName') }}</th>
                  <th class="jd-th">{{ t('workshop.currentNode') }}</th>
                  <th class="jd-th">{{ t('common.updatedAt') }}</th>
                  <th class="jd-th" style="width:60px">{{ t('common.action') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="task in filteredTasks" :key="task.id" class="jd-tr">
                  <td>
                    <span class="stb" :style="{ background: sc(task.status).color }" :title="task.errorMessage || ''">{{ sc(task.status).label }}</span>
                    <span v-if="task.scrapeStatus && task.scrapeStatus !== 'PENDING'" class="stb scrape-status">{{ task.scrapeStatus }}</span>
                  </td>
                  <td>
                    <a class="jd-task-link" @click="router.push(`/workshop/pipeline/tasks/${task.id}`)">
                      {{ task.filePath?.split('/').pop() || task.filePath || '-' }}
                    </a>
                  </td>
                  <td class="text-caption text-disabled">{{ nodeLabel(task.lastCompletedNode) || t('workshop.notStarted') }}</td>
                  <td class="text-caption text-disabled">{{ fmtShort(task.updatedAt) || fmtShort(task.createdAt) }}</td>
                  <td>
                    <v-btn v-if="task.status === 'PENDING_ARBITRATION'" icon="mdi-gavel" size="x-small" variant="text" color="warning"
                      @click="router.push(`/workshop/pipeline/tasks/${task.id}`)" />
                    <v-btn v-else-if="task.status === 'FAILED'" icon="mdi-refresh" size="x-small" variant="text" color="warning"
                      :loading="actionLoading === 'retry-' + task.id"
                      @click="doRetryTask(task.id)" />
                    <v-btn v-else icon="mdi-dots-vertical" size="x-small" variant="text"
                      @click="router.push(`/workshop/pipeline/tasks/${task.id}`)" />
                  </td>
                </tr>
                <tr v-if="!filteredTasks.length">
                  <td colspan="5" class="text-center py-6 text-disabled">{{ t('workshop.noTasks') }}</td>
                </tr>
              </tbody>
            </v-table>

            <!-- Pagination -->
            <div v-if="totalTasks > pageSize" class="jd-pagination">
              <v-pagination v-model="currentPage" :length="Math.ceil(totalTasks / pageSize)" :total-visible="7"
                density="compact" @update:model-value="loadData()" />
            </div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.jd-page { height: 100%; overflow: auto; padding: 16px 24px 24px; background: rgb(var(--v-theme-background)); }

/* 面包屑复用样式 */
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
.breadcrumb-item { cursor: pointer; transition: color 0.2s; }
.breadcrumb-item:hover { color: rgb(var(--v-theme-on-background)); }
.breadcrumb-sep { opacity: 0.35; }
.breadcrumb-current {
  color: rgb(var(--v-theme-on-background)); font-weight: 500;
  max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.jd-top { display: flex; align-items: center; margin-bottom: 16px; }

.jd-body { display: grid; grid-template-columns: 320px 1fr; gap: 16px; align-items: start; }
@media (max-width: 900px) { .jd-body { grid-template-columns: 1fr; } }

.jd-left { display: flex; flex-direction: column; gap: 16px; min-width: 0; }
.jd-right { min-width: 0; }

/* Cards */
.jd-card {
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-border-color));
  border-radius: 10px;
  padding: 16px;
}
.jd-card-title { font-size: 13px; font-weight: 600; margin-bottom: 12px; padding-bottom: 8px; border-bottom: 1px solid rgb(var(--v-border-color)); }

/* Job info */
.jd-job-title { font-size: 20px; font-weight: 700; margin: 0 0 12px; line-height: 1.3; }
.jd-meta-row { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; font-size: 12px; }
.jd-meta-label { color: var(--text-muted); min-width: 56px; }
.jd-meta-val { color: rgb(var(--v-theme-secondary)); }
.jd-meta-val.mono { font-family: 'JetBrains Mono', monospace; font-size: 11px; }
.jd-error { font-size: 12px; color: rgb(var(--v-theme-error)); margin-top: 8px; padding: 6px 10px; background: rgba(var(--v-theme-error), 0.08); border-radius: 6px; word-break: break-all; }
.jd-actions { display: flex; align-items: center; gap: 6px; margin-top: 14px; }

/* Stats gauges */
.jd-gauges { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; }
.jd-gauge { display: flex; flex-direction: column; align-items: center; gap: 6px; }
.jd-gauge-label { font-size: 10px; color: var(--text-muted); }

/* Props */
.jd-props { display: flex; flex-direction: column; gap: 6px; }
.jd-prop-row { display: flex; justify-content: space-between; align-items: flex-start; gap: 8px; font-size: 12px; }
.jd-prop-k { color: var(--text-muted); white-space: nowrap; }
.jd-prop-v { color: rgb(var(--v-theme-secondary)); text-align: right; word-break: break-all; }
.jd-prop-v.mono { font-family: 'JetBrains Mono', monospace; font-size: 11px; }

/* Filter bar */
.jd-filter-bar { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }

/* Table */
.jd-th { font-size: 11px; font-weight: 600; color: var(--text-muted); text-transform: uppercase; padding: 8px 10px !important; }
.jd-tr:hover { background: rgb(var(--v-theme-surface-variant)); }
.jd-task-link { color: rgb(var(--v-theme-primary)); cursor: pointer; font-size: 13px; text-decoration: none; }
.jd-task-link:hover { text-decoration: underline; }

/* Pagination */
.jd-pagination { display: flex; justify-content: flex-end; margin-top: 12px; }

/* Status badge */
.stb { display: inline-block; font-size: 10px; font-weight: 600; padding: 2px 8px; border-radius: 4px; color: var(--text-primary); white-space: nowrap; cursor: default; }
.stb[title]:hover { cursor: help; }
.stb.scrape-status { background: rgba(240,168,64,.2); color: var(--warning); font-size: 9px; margin-left: 4px; }
</style>
