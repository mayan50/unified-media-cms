<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRouter } from 'vue-router'
import { getTasks, retryTask, deleteTask } from '../../api/modules'

const router = useRouter()
const viewMode = ref<'card' | 'table'>('card')
const tasks = ref<any[]>([])
const loading = ref(true)
const page = ref(1); const totalItems = ref(0); const pageSize = 20
const searchKeyword = ref('')
const filterStatus = ref<string[]>([])

// Delete dialog
const deleteDialogVisible = ref(false)
const deleteTaskId = ref('')
const deleteAssetOpt = ref(true)
const deleteSourceOpt = ref(false)

// Toast
const toastMsg = ref('')
const toastType = ref<'success' | 'error'>('success')
function showToast(msg: string, type: 'success' | 'error' = 'success') {
  toastMsg.value = msg; toastType.value = type
  setTimeout(() => { toastMsg.value = '' }, 3000)
}

const CFG: Record<string, { label: string; color: string }> = {
  PENDING: { label: '待执行', color: '#8e92a8' }, RUNNING: { label: '执行中', color: '#5b8def' },
  SUCCESS: { label: '成功', color: '#3dd68c' }, FAILED: { label: '失败', color: '#f06580' },
  PENDING_ARBITRATION: { label: '待裁决', color: '#f0a840' },
}
const statusItems = Object.entries(CFG).map(([v, c]) => ({ title: c.label, value: v }))
function sc(s: string) { return CFG[s] || { label: s, color: '#8e92a8' } }
function fmt(d: string) { if (!d) return '-'; return new Date(d).toLocaleDateString('zh-CN') }
function fmtFull(d: string) { if (!d) return '-'; return new Date(d).toLocaleString('zh-CN') }
function formatNumber(n: number | null) {
  if (n == null) return '-'
  if (n > 10000) return (n / 10000).toFixed(1) + '万'
  return n.toLocaleString()
}

const completionStatusLabel: Record<string, string> = {
  ongoing: '连载中', completed: '已完结',
}

function getCoverUrl(t: any) {
  if (t.assetSummary?.coverProxyUrl) return t.assetSummary.coverProxyUrl
  if (t.assetSummary?.coverUrl) return t.assetSummary.coverUrl
  const title = t.assetSummary?.title || t.filePath?.split('/').pop() || '?'
  const colors = ['#7c5cfc', '#e94560', '#3dd68c', '#f0a840', '#5b8def']
  const idx = title.charCodeAt(0) % colors.length
  return `https://placehold.co/60x84/${colors[idx].replace('#','')}/ffffff?text=${encodeURIComponent(title.substring(0,2))}&font=inter`
}

function getDisplayName(t: any) {
  return t.assetSummary?.title || t.filePath?.split('/').pop() || '未命名'
}

async function fetchTasks() {
  loading.value = true
  try {
    const params: any = { page: page.value, size: pageSize, sort: 'createdAt,desc' }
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

async function doRetry(t: any, e?: Event) {
  e?.stopPropagation()
  try { await retryTask(t.id); showToast('已重新提交执行'); fetchTasks() }
  catch { showToast('重试失败', 'error') }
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
    showToast('删除成功')
    fetchTasks()
  } catch { showToast('删除失败', 'error') }
}

// Table headers
const tableHeaders = [
  { title: '文件', key: 'filePath', minWidth: 160 },
  { title: '标题', key: 'title', minWidth: 120 },
  { title: '作者', key: 'authors', minWidth: 100 },
  { title: '评分', key: 'rating', width: 70 },
  { title: '状态', key: 'status', width: 90 },
  { title: '时间', key: 'createdAt', width: 100 },
  { title: '操作', key: 'actions', width: 100, align: 'center' as const, sortable: false },
]
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <div class="page-toolbar-left">
        <h3>任务记录</h3>
        <div class="view-toggle ml-3">
          <v-btn icon="mdi-view-grid" size="small" :variant="viewMode==='card'?'tonal':'plain'" :color="viewMode==='card'?'primary':undefined" @click="viewMode='card'" />
          <v-btn icon="mdi-view-list" size="small" :variant="viewMode==='table'?'tonal':'plain'" :color="viewMode==='table'?'primary':undefined" @click="viewMode='table'" />
        </div>
        <v-text-field v-model="searchKeyword" placeholder="搜索文件名" prepend-inner-icon="mdi-magnify" density="compact" hide-details clearable style="width:200px" @keyup.enter="onSearch" @click:clear="onSearch" />
        <v-select v-model="filterStatus" :items="statusItems" multiple chips placeholder="状态" density="compact" hide-details clearable style="width:140px" @update:model-value="onSearch" />
      </div>
      <span class="text-caption text-disabled">{{ totalItems }} 条</span>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <!-- Card View -->
    <div v-if="viewMode==='card'" class="page-cards">
      <div v-for="t in tasks" :key="t.id" class="page-card task-card" @click="router.push(`/workshop/pipeline/tasks/${t.id}`)">
        <div class="task-card-inner">
          <div class="task-card-cover">
            <img :src="getCoverUrl(t)" :alt="getDisplayName(t)" referrerpolicy="no-referrer" />
          </div>
          <div class="task-card-info">
            <div class="task-card-title-row">
              <span class="task-card-title">{{ getDisplayName(t) }}</span>
              <span class="stb" :style="{ background: sc(t.status).color }">{{ sc(t.status).label }}</span>
            </div>
            <div class="task-card-authors">
              <v-icon icon="mdi-account-edit" size="13" color="secondary" />
              <template v-if="t.assetSummary?.authors">{{ t.assetSummary.authors }}</template>
              <span v-else class="task-card-placeholder">佚名</span>
            </div>
            <div class="task-card-meta-row">
              <span class="task-card-rating">
                <v-icon icon="mdi-star" size="13" :color="t.assetSummary?.rating ? '#f0a840' : 'secondary'" />
                <template v-if="t.assetSummary?.rating">{{ t.assetSummary.rating }}</template>
                <span v-else class="task-card-placeholder task-card-tag">未评</span>
              </span>
              <span class="task-card-tag type">
                <template v-if="t.assetSummary?.completionStatus">{{ completionStatusLabel[t.assetSummary.completionStatus] || t.assetSummary.completionStatus }}</template>
                <span v-else class="task-card-placeholder">未知</span>
              </span>
              <span class="task-card-tag">
                <template v-if="t.assetSummary?.language">{{ t.assetSummary.language }}</template>
                <span v-else class="task-card-placeholder">未知</span>
              </span>
              <span class="task-card-meta-item">
                <template v-if="t.assetSummary?.wordCount">{{ formatNumber(t.assetSummary.wordCount) }}字</template>
                <span v-else class="task-card-placeholder">未知</span>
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
            :disabled="t.status === 'RUNNING'" @click="doRetry(t, $event)" title="重试" />
          <v-btn icon="mdi-delete" size="x-small" variant="tonal" color="error"
            @click="openDeleteDialog(t.id, $event)" title="删除" />
        </div>
      </div>
      <div v-if="!tasks.length && !loading" class="text-caption text-disabled text-center py-10" style="grid-column:1/-1">暂无记录</div>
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
              <v-icon icon="mdi-star" size="12" color="#f0a840" /> {{ item.assetSummary.rating }}
            </span>
            <span v-else class="text-disabled">-</span>
          </template>
          <template #item.status="{ item }">
            <span class="stb" :style="{ background: sc(item.status).color }">{{ sc(item.status).label }}</span>
          </template>
          <template #item.createdAt="{ item }">
            <span class="text-caption">{{ fmt(item.createdAt) }}</span>
          </template>
          <template #item.actions="{ item }">
            <div class="d-flex ga-1" @click.stop>
              <v-btn icon="mdi-refresh" size="x-small" variant="plain" color="warning"
                :disabled="item.status === 'RUNNING'" @click="doRetry(item, $event)" title="重试" />
              <v-btn icon="mdi-delete" size="x-small" variant="plain" color="error"
                @click="openDeleteDialog(item.id, $event)" title="删除" />
            </div>
          </template>
        </v-data-table>
      </div>
    </div>

    <!-- Pagination -->
    <div v-if="totalPages > 1" class="page-pager">
      <v-btn icon="mdi-chevron-left" size="small" variant="plain" :disabled="page<=1" @click="goPage(page-1)" />
      <span class="text-caption mx-2">{{ page }}/{{ totalPages }} ({{ totalItems }}项)</span>
      <v-btn icon="mdi-chevron-right" size="small" variant="plain" :disabled="page>=totalPages" @click="goPage(page+1)" />
    </div>

    <!-- Delete Dialog -->
    <v-dialog v-model="deleteDialogVisible" max-width="420">
      <v-card>
        <v-card-title>确认删除</v-card-title>
        <v-card-text>
          <p class="mb-4">此操作将删除该任务记录。是否同时删除关联数据？</p>
          <v-checkbox v-model="deleteAssetOpt" label="同时删除关联资产及文件" density="compact" hide-details class="mb-2" />
          <v-checkbox v-model="deleteSourceOpt" label="同时删除源文件" density="compact" hide-details />
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="deleteDialogVisible = false">取消</v-btn>
          <v-btn color="error" @click="handleDelete">确认删除</v-btn>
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
.task-card-rating { display: inline-flex; align-items: center; gap: 2px; color: #f0a840; font-weight: 600; }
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

.stb { display: inline-block; font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 4px; color: #fff; }

/* Table */
.task-table-file { font-family: 'JetBrains Mono', monospace; font-size: 12px; }
.task-table-rating { display: inline-flex; align-items: center; gap: 2px; font-size: 12px; color: #f0a840; font-weight: 600; }

/* Toast */
.rd-toast { position: fixed; bottom: 24px; left: 50%; transform: translateX(-50%); padding: 10px 24px; border-radius: 8px; font-size: 13px; font-weight: 500; z-index: 9999; color: #fff; }
.rd-toast.success { background: #3dd68c; }
.rd-toast.error { background: #f06580; }
</style>
