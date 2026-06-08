<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { getStorageNodes, createStorageNode, updateStorageNode, deleteStorageNode, getStorageNodeStats, verifyBasePath, updateBasePath } from '../../api/modules'
import { useToast } from '../../composables/useToast'
import { useStorageWs } from '../../composables/useStorageWs'
import type { StorageNodeStats } from '../../api/types'

const { toast } = useToast()

const nodes = ref<any[]>([])
const stats = ref<StorageNodeStats[]>([])
const loading = ref(false)
const dialogVisible = ref(false)
const confirmVisible = ref(false)
const confirmId = ref('')
const confirmMsg = ref('')
const editId = ref<string | null>(null)
const form = ref({ name: '', providerType: 'LOCAL', isReadonly: false, autoSwitchThreshold: 5368709120 })
const thresholdValue = ref(5)        // 数值部分
const thresholdUnit = ref('GB')      // 单位部分
const thresholdUnits = ['MB', 'GB', 'TB', 'PB']
const localPath = ref('/')
const originalLocalPath = ref('/')  // 记录编辑前的 basePath，用于检测变更
const minioConf = ref({ endpoint: '', bucket: '', accessKey: '', secretKey: '' })

// basePath 探针校验
const basePathWarningVisible = ref(false)
const basePathProbeResult = ref<any>(null)
const pendingBasePathChange = ref<{ id: string; newPath: string } | null>(null)

// WS 实时容量更新
const { connect: connectWs, disconnect: disconnectWs } = useStorageWs()
const wsMetrics = ref<Record<string, any>>({})

onMounted(() => {
  fetchNodes()
  fetchStats()
  connectWs((data: any) => {
    if (data.type === 'storageStatsRefreshed' && data.data) {
      for (const item of data.data) {
        wsMetrics.value[item.nodeId] = item.metrics
      }
    }
  })
})
onUnmounted(() => disconnectWs())

async function fetchNodes() {
  loading.value = true
  try { const { data } = await getStorageNodes(); nodes.value = data } finally { loading.value = false }
}

async function fetchStats() {
  try { const { data } = await getStorageNodeStats(); stats.value = data } catch { /* */ }
}

function getNodeStats(nodeId: string): StorageNodeStats | undefined {
  return stats.value.find(s => s.nodeId === nodeId)
}

function getMetrics(nodeId: string) {
  return wsMetrics.value[nodeId] || getNodeStats(nodeId)?.metrics || { totalCapacity: 0, usedCapacity: 0, availableCapacity: 0 }
}

function formatBytes(bytes: number): string {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB', 'PB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return parseFloat((bytes / Math.pow(k, i)).toFixed(1)) + ' ' + sizes[i]
}

// ─── 阈值友好输入：数值 + 单位 互转字节 ───
function unitToBytes(unit: string): number {
  const m: Record<string, number> = { MB: 1024**2, GB: 1024**3, TB: 1024**4, PB: 1024**5 }
  return m[unit] || 1
}

function bytesToThresholdParts(bytes: number): { value: number; unit: string } {
  if (bytes <= 0) return { value: 0, unit: 'GB' }
  const units = ['MB', 'GB', 'TB', 'PB']
  for (let i = units.length - 1; i >= 0; i--) {
    const divisor = unitToBytes(units[i])
    if (bytes >= divisor) {
      return { value: parseFloat((bytes / divisor).toFixed(2)), unit: units[i] }
    }
  }
  return { value: parseFloat((bytes / unitToBytes('MB')).toFixed(0)), unit: 'MB' }
}

function thresholdPartsToBytes(value: number, unit: string): number {
  return Math.round(value * unitToBytes(unit))
}

function capacityPercent(nodeId: string): number {
  const m = getMetrics(nodeId)
  if (!m || m.totalCapacity === 0) return 0
  return Math.round((m.usedCapacity / m.totalCapacity) * 100)
}

function capacityColor(nodeId: string): string {
  const pct = capacityPercent(nodeId)
  if (pct > 90) return 'error'
  if (pct > 75) return 'warning'
  return 'primary'
}

function thresholdDisplay(node: any): string {
  const t = node.autoSwitchThreshold || 5368709120
  return formatBytes(t)
}

function hasFiles(nodeId: string): boolean {
  const s = getNodeStats(nodeId)
  if (!s) return false
  const totalFiles = (s.categoryStats?.reduce((sum: number, c: any) => sum + c.fileCount, 0) || 0)
    + (s.attachmentStats?.reduce((sum: number, c: any) => sum + c.count, 0) || 0)
  return totalFiles > 0
}

function openNew() {
  editId.value = null
  form.value = { name: '', providerType: 'LOCAL', isReadonly: false, autoSwitchThreshold: 5368709120 }
  thresholdValue.value = 5
  thresholdUnit.value = 'GB'
  localPath.value = '/'
  originalLocalPath.value = '/'
  minioConf.value = { endpoint: '', bucket: '', accessKey: '', secretKey: '' }
  dialogVisible.value = true
}

function openEdit(n: any) {
  editId.value = n.id
  const threshold = n.autoSwitchThreshold || 5368709120
  form.value = { name: n.name, providerType: n.providerType, isReadonly: n.isReadonly, autoSwitchThreshold: threshold }
  const parts = bytesToThresholdParts(threshold)
  thresholdValue.value = parts.value
  thresholdUnit.value = parts.unit
  if (n.providerType === 'LOCAL') {
    localPath.value = n.basePath || '/'
    originalLocalPath.value = n.basePath || '/'
  } else {
    const c = typeof n.connectionConfig === 'string' ? JSON.parse(n.connectionConfig) : n.connectionConfig
    minioConf.value = { endpoint: c?.endpoint || '', bucket: c?.bucket || '', accessKey: c?.accessKey || '', secretKey: c?.secretKey || '' }
    localPath.value = '/'
    originalLocalPath.value = '/'
  }
  dialogVisible.value = true
}

async function save() {
  // 将友好阈值转为字节数
  form.value.autoSwitchThreshold = thresholdPartsToBytes(thresholdValue.value, thresholdUnit.value)

  if (!editId.value) {
    // 新建
    const cfg = form.value.providerType === 'LOCAL' ? {} : { ...minioConf.value }
    const payload = {
      name: form.value.name,
      providerType: form.value.providerType,
      connectionConfig: cfg,
      isReadonly: form.value.isReadonly,
      autoSwitchThreshold: form.value.autoSwitchThreshold,
      basePath: form.value.providerType === 'LOCAL' ? localPath.value : null
    }
    try {
      await createStorageNode(payload)
      toast.success('已创建')
      dialogVisible.value = false
      fetchNodes()
      fetchStats()
    } catch { toast.error('创建失败') }
    return
  }

  // 编辑 — 检查 basePath 是否变更
  const basePathChanged = form.value.providerType === 'LOCAL' && localPath.value !== originalLocalPath.value
  if (basePathChanged) {
    // 先做探针校验
    try {
      const { data } = await verifyBasePath(editId.value, localPath.value)
      if (data.valid) {
        // 校验通过，弹出确认框
        pendingBasePathChange.value = { id: editId.value, newPath: localPath.value }
        basePathProbeResult.value = data
        basePathWarningVisible.value = true
      } else {
        toast.error(data.errorMessage || '路径校验失败')
      }
    } catch (e: any) {
      const msg = e?.response?.data?.errorMessage || '路径校验失败'
      toast.error(msg)
    }
    return
  }

  // 普通编辑（basePath 未变）
  await doSave()
}

async function doSave() {
  if (!editId.value) return
  const cfg = form.value.providerType === 'LOCAL' ? {} : { ...minioConf.value }
  const payload = {
    name: form.value.name,
    providerType: form.value.providerType,
    connectionConfig: cfg,
    isReadonly: form.value.isReadonly,
    autoSwitchThreshold: form.value.autoSwitchThreshold,
    basePath: form.value.providerType === 'LOCAL' ? localPath.value : null
  }
  try {
    await updateStorageNode(editId.value, payload)
    toast.success('已更新')
    dialogVisible.value = false
    fetchNodes()
    fetchStats()
  } catch (e: any) {
    const msg = e?.response?.data?.message || '保存失败'
    toast.error(msg)
  }
}

async function confirmBasePathChange() {
  if (!pendingBasePathChange.value) return
  try {
    await updateBasePath(pendingBasePathChange.value.id, pendingBasePathChange.value.newPath)
    toast.success('基础路径已更新')
    basePathWarningVisible.value = false
    dialogVisible.value = false
    fetchNodes()
    fetchStats()
  } catch { toast.error('更新基础路径失败') }
  pendingBasePathChange.value = null
}

function askDelete(id: string) {
  confirmId.value = id
  confirmMsg.value = '确定删除此存储节点？删除后不可恢复。'
  confirmVisible.value = true
}

async function doDelete() {
  try {
    await deleteStorageNode(confirmId.value)
    toast.success('已删除')
    fetchNodes()
    fetchStats()
  } catch (e: any) {
    const msg = e?.response?.data?.message || '删除失败'
    toast.error(msg)
  }
  confirmVisible.value = false
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <h3>存储节点</h3>
      <div class="page-toolbar-right">
        <v-btn variant="tonal" size="small" icon="mdi-refresh" @click="fetchNodes(); fetchStats()" :loading="loading" />
        <v-btn color="primary" size="small" prepend-icon="mdi-plus" @click="openNew">新建</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <div class="page-cards">
      <div v-for="n in nodes" :key="n.id" class="page-card storage-card">
        <div class="page-card-top">
          <div>
            <div class="page-card-name">{{ n.name }}</div>
            <v-chip size="x-small" :color="n.providerType === 'LOCAL' ? 'primary' : 'warning'" variant="tonal">{{ n.providerType }}</v-chip>
            <v-chip v-if="n.isReadonly" size="x-small" color="grey" variant="tonal" class="ml-1">只读</v-chip>
            <v-chip v-if="n.isMaintaining" size="x-small" color="warning" variant="tonal" class="ml-1">维护中</v-chip>
          </div>
          <div class="page-card-actions">
            <v-btn icon="mdi-pencil" size="x-small" variant="tonal" color="primary" @click="openEdit(n)" title="修改" />
            <v-btn icon="mdi-delete" size="x-small" variant="tonal" color="error" @click="askDelete(n.id)" title="删除" />
          </div>
        </div>

        <!-- 容量进度条 -->
        <div class="storage-capacity">
          <div class="storage-capacity-header">
            <span class="storage-capacity-label">存储容量</span>
            <span class="storage-capacity-value">{{ formatBytes(getMetrics(n.id).usedCapacity) }} / {{ formatBytes(getMetrics(n.id).totalCapacity) }}</span>
          </div>
          <v-progress-linear :model-value="capacityPercent(n.id)" :color="capacityColor(n.id)" height="8" rounded />
          <div class="storage-capacity-footer">
            <span>可用 {{ formatBytes(getMetrics(n.id).availableCapacity) }}</span>
            <span>{{ capacityPercent(n.id) }}%</span>
          </div>
        </div>

        <!-- 自动切换阈值 -->
        <div class="storage-threshold">
          <div class="storage-threshold-label">自动切换阈值</div>
          <div class="storage-threshold-value">{{ thresholdDisplay(n) }}</div>
        </div>

        <!-- 存储路径 -->
        <code class="storage-path">{{ n.basePath || n.connectionConfig?.endpoint || '-' }}</code>
      </div>

      <div v-if="!nodes.length && !loading" class="text-caption text-disabled text-center py-8" style="grid-column:1/-1">暂无存储节点</div>
    </div>

    <!-- 编辑/新建 Dialog -->
    <v-dialog v-model="dialogVisible" max-width="460">
      <v-card>
        <v-card-title>{{ editId ? '编辑存储节点' : '新建存储节点' }}</v-card-title>
        <v-card-text>
          <v-text-field v-model="form.name" label="名称" placeholder="如：本地 NAS 盘" class="mb-4" />
          <v-select v-model="form.providerType" label="类型" :items="['LOCAL', 'MINIO', 'S3']"
            :disabled="!!editId && hasFiles(editId)" class="mb-4"
            :hint="editId && hasFiles(editId) ? '有文件的节点不可修改类型' : ''"
            :persistent-hint="!!editId && hasFiles(editId)" />
          <v-text-field v-if="form.providerType === 'LOCAL'" v-model="localPath" label="根路径" placeholder="/" class="mb-4"
            :hint="editId && localPath !== originalLocalPath ? '⚠ 修改基础路径不会移动物理文件！保存前将校验新路径' : ''"
            :persistent-hint="!!editId && localPath !== originalLocalPath" />
          <template v-if="form.providerType !== 'LOCAL'">
            <v-text-field v-model="minioConf.endpoint" label="Endpoint" placeholder="http://localhost:9000" class="mb-4" />
            <v-text-field v-model="minioConf.bucket" label="Bucket" class="mb-4" />
            <v-text-field v-model="minioConf.accessKey" label="Access Key" class="mb-4" />
            <v-text-field v-model="minioConf.secretKey" label="Secret Key" type="password" class="mb-4" />
          </template>
          <div class="ops-threshold-input">
            <v-text-field v-model.number="thresholdValue" label="自动切换阈值" type="number"
              hint="剩余容量低于此值时自动切换到其他节点" persistent-hint class="mb-4" style="flex:1" />
            <v-select v-model="thresholdUnit" :items="thresholdUnits" label="单位"
              density="compact" variant="outlined" style="max-width:90px;flex-shrink:0" class="mb-4 ml-2" />
          </div>
          <v-switch v-model="form.isReadonly" label="只读" color="primary" />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="dialogVisible = false">取消</v-btn><v-btn color="primary" @click="save">{{ editId ? '更新' : '创建' }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- basePath 变更确认框 -->
    <v-dialog v-model="basePathWarningVisible" max-width="500" persistent>
      <v-card>
        <v-card-title class="text-warning">
          <v-icon icon="mdi-alert" color="warning" class="mr-2" />
          基础路径变更确认
        </v-card-title>
        <v-card-text>
          <v-alert type="warning" variant="tonal" class="mb-3">
            修改基础路径不会移动物理文件！请确保底层文件已通过 OS 移动至新路径，否则所有相关资产将无法访问。
          </v-alert>
          <div class="text-body-2">
            <div>新路径：<code>{{ pendingBasePathChange?.newPath }}</code></div>
            <div v-if="basePathProbeResult?.valid" class="mt-2 text-success">
              <v-icon icon="mdi-check-circle" size="16" color="success" /> 探针校验通过：抽样的文件在新路径下均存在
            </div>
          </div>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="basePathWarningVisible = false; pendingBasePathChange = null">取消</v-btn>
          <v-btn color="warning" @click="confirmBasePathChange">确认修改</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm Delete -->
    <v-dialog v-model="confirmVisible" max-width="400" persistent>
      <v-card>
        <v-card-title>确认删除</v-card-title>
        <v-card-text>{{ confirmMsg }}</v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="confirmVisible = false">取消</v-btn><v-btn color="error" @click="doDelete">删除</v-btn></v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.storage-card { display: flex; flex-direction: column; gap: 10px; }

.storage-capacity { display: flex; flex-direction: column; gap: 4px; }
.storage-capacity-header { display: flex; justify-content: space-between; align-items: center; }
.storage-capacity-label { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.storage-capacity-value { font-size: 12px; font-weight: 500; }
.storage-capacity-footer { display: flex; justify-content: space-between; font-size: 11px; color: rgb(var(--v-theme-secondary)); }

.storage-threshold { display: flex; justify-content: space-between; align-items: center; padding: 6px 8px; background: rgb(var(--v-theme-surface-variant)); border-radius: 6px; }
.storage-threshold-label { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.storage-threshold-value { font-size: 12px; font-weight: 600; }

.storage-path { font-size: 10px; font-family: 'JetBrains Mono', monospace; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.ops-threshold-input { display: flex; align-items: flex-start; }
</style>
