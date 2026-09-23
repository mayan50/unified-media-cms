<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { getStorageNodes, createStorageNode, updateStorageNode, deleteStorageNode, getStorageNodeStats, verifyBasePath, updateBasePath, testStorageConnection } from '../../api/endpoints'
import { useToast } from '../../composables/useToast'
import { useStorageWs, type StorageWsEvent } from '../../composables/useStorageWs'
import type { StorageNode, StorageNodeStats, PathProbeResult, ConnectionTestResult } from '../../api/types'
import { StorageProviderType, storageProviderTypeOptions } from '@/constants/media'
import { useI18n } from 'vue-i18n'

const { t } = useI18n()
const providerTypeOptions = computed(() => storageProviderTypeOptions())

const { toast } = useToast()

const nodes = ref<StorageNode[]>([])
const stats = ref<StorageNodeStats[]>([])
const loading = ref(false)
const dialogVisible = ref(false)
const confirmVisible = ref(false)
const confirmId = ref('')
const confirmMsg = ref('')
const editId = ref<string | null>(null)
const form = ref({ name: '', providerType: StorageProviderType.LOCAL, isReadonly: false, autoSwitchThreshold: 5368709120 })
const thresholdValue = ref(5)        // 数值部分
const thresholdUnit = ref('GB')      // 单位部分
const thresholdUnits = ['MB', 'GB', 'TB', 'PB']
const localPath = ref('/')
const originalLocalPath = ref('/')  // 记录编辑前的 basePath，用于检测变更
const s3Conf = ref({ endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' })
const webdavConf = ref({ url: '', username: '', password: '' })

// 测试连接状态
const testingNodeId = ref<string | null>(null)
const testResults = ref<Record<string, ConnectionTestResult>>({})

// basePath 探针校验
const basePathWarningVisible = ref(false)
const basePathProbeResult = ref<PathProbeResult | null>(null)
const pendingBasePathChange = ref<{ id: string; newPath: string } | null>(null)

// WS 实时容量更新
const { connect: connectWs, disconnect: disconnectWs } = useStorageWs()
const wsMetrics = ref<Record<string, any>>({})

onMounted(() => {
  fetchNodes()
  fetchStats()
  try {
    connectWs((data: StorageWsEvent) => {
      if (data.type === 'storageStatsRefreshed' && data.data) {
        for (const item of data.data) {
          wsMetrics.value[item.nodeId] = item.metrics
        }
      }
    })
  } catch {
    // WS 连接失败不应阻止数据加载
  }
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
  // Long.MAX_VALUE (MinIO 等"无限"容量) 显示为"无限"
  if (bytes >= Number.MAX_SAFE_INTEGER || bytes >= 9e18) return '∞'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB', 'TB', 'PB', 'EB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  const safeI = Math.min(i, sizes.length - 1)
  return parseFloat((bytes / Math.pow(k, safeI)).toFixed(1)) + ' ' + sizes[safeI]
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

function thresholdDisplay(node: StorageNode): string {
  const t = node.autoSwitchThreshold || 5368709120
  return formatBytes(t)
}

function hasFiles(nodeId: string): boolean {
  const s = getNodeStats(nodeId)
  if (!s) return false
  const totalFiles = (s.categoryStats?.reduce((sum, c) => sum + c.fileCount, 0) || 0)
    + (s.attachmentStats?.reduce((sum, c) => sum + c.count, 0) || 0)
  return totalFiles > 0
}

function openNew() {
  editId.value = null
  form.value = { name: '', providerType: StorageProviderType.LOCAL, isReadonly: false, autoSwitchThreshold: 5368709120 }
  thresholdValue.value = 5
  thresholdUnit.value = 'GB'
  localPath.value = '/'
  originalLocalPath.value = '/'
  s3Conf.value = { endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' }
  webdavConf.value = { url: '', username: '', password: '' }
  dialogVisible.value = true
}

function openEdit(n: StorageNode) {
  editId.value = n.id
  const threshold = n.autoSwitchThreshold || 5368709120
  form.value = { name: n.name, providerType: n.providerType, isReadonly: n.isReadonly, autoSwitchThreshold: threshold }
  const parts = bytesToThresholdParts(threshold)
  thresholdValue.value = parts.value
  thresholdUnit.value = parts.unit
  localPath.value = '/'
  originalLocalPath.value = '/'
  s3Conf.value = { endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' }
  webdavConf.value = { url: '', username: '', password: '' }

  if (n.providerType === StorageProviderType.LOCAL) {
    localPath.value = n.basePath || '/'
    originalLocalPath.value = n.basePath || '/'
  } else if (n.providerType === StorageProviderType.WEBDAV) {
    const c = typeof n.connectionConfig === 'string' ? JSON.parse(n.connectionConfig) : n.connectionConfig
    webdavConf.value = { url: c?.url || '', username: c?.username || '', password: c?.password || '' }
  } else {
    // S3 / MinIO
    const c = typeof n.connectionConfig === 'string' ? JSON.parse(n.connectionConfig) : n.connectionConfig
    s3Conf.value = { endpoint: c?.endpoint || '', region: c?.region || 'us-east-1', bucket: c?.bucket || '', accessKey: c?.accessKey || '', secretKey: c?.secretKey || '' }
  }
  dialogVisible.value = true
}

async function save() {
  // 将友好阈值转为字节数
  form.value.autoSwitchThreshold = thresholdPartsToBytes(thresholdValue.value, thresholdUnit.value)

  if (!editId.value) {
    // 新建
    const cfg = buildConnectionConfig()
    const payload = {
      name: form.value.name,
      providerType: form.value.providerType,
      connectionConfig: cfg,
      isReadonly: form.value.isReadonly,
      autoSwitchThreshold: form.value.autoSwitchThreshold,
      basePath: form.value.providerType === StorageProviderType.LOCAL ? localPath.value : null
    }
    try {
      await createStorageNode(payload)
      toast.success(t('toast.created'))
      dialogVisible.value = false
      fetchNodes()
      fetchStats()
    } catch { toast.error(t('toast.createFailed')) }
    return
  }

  // 编辑 — 检查 basePath 是否变更
  const basePathChanged = form.value.providerType === StorageProviderType.LOCAL && localPath.value !== originalLocalPath.value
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
        toast.error(data.errorMessage || t('toast.operationFailed'))
      }
    } catch (e: any) {
      const msg = e?.response?.data?.errorMessage || t('toast.operationFailed')
      toast.error(msg)
    }
    return
  }

  // 普通编辑（basePath 未变）
  await doSave()
}

async function doSave() {
  if (!editId.value) return
  const cfg = buildConnectionConfig()
  const payload = {
    name: form.value.name,
    providerType: form.value.providerType,
    connectionConfig: cfg,
    isReadonly: form.value.isReadonly,
    autoSwitchThreshold: form.value.autoSwitchThreshold,
    basePath: form.value.providerType === StorageProviderType.LOCAL ? localPath.value : null
  }
  try {
    await updateStorageNode(editId.value, payload)
    toast.success(t('toast.updated'))
    dialogVisible.value = false
    fetchNodes()
    fetchStats()
  } catch (e: any) {
    const msg = e?.response?.data?.message || t('toast.saveFailed')
    toast.error(msg)
  }
}

async function confirmBasePathChange() {
  if (!pendingBasePathChange.value) return
  try {
    await updateBasePath(pendingBasePathChange.value.id, pendingBasePathChange.value.newPath)
    toast.success(t('toast.basePathUpdated'))
    basePathWarningVisible.value = false
    dialogVisible.value = false
    fetchNodes()
    fetchStats()
  } catch { toast.error(t('toast.basePathUpdateFailed')) }
  pendingBasePathChange.value = null
}

function askDelete(id: string) {
  confirmId.value = id
  confirmMsg.value = t('settings.deleteStorageConfirm')
  confirmVisible.value = true
}

function buildConnectionConfig() {
  if (form.value.providerType === StorageProviderType.LOCAL) return {}
  if (form.value.providerType === StorageProviderType.WEBDAV) return { ...webdavConf.value }
  // S3 / MinIO
  return { ...s3Conf.value }
}

async function doDelete() {
  try {
    await deleteStorageNode(confirmId.value)
    toast.success(t('toast.deleted'))
    fetchNodes()
    fetchStats()
  } catch (e: any) {
    const msg = e?.response?.data?.message || t('toast.deleteFailed')
    toast.error(msg)
  }
  confirmVisible.value = false
}

async function doTestConnection(id: string) {
  testingNodeId.value = id
  try {
    const { data } = await testStorageConnection(id)
    testResults.value[id] = data
    if (data.success) {
      toast.success(t('settings.testConnectionSuccess', { message: data.message }))
    } else {
      toast.error(t('settings.testConnectionFailed', { message: data.message }))
    }
  } catch (e: any) {
    const msg = e?.response?.data?.message || t('settings.testConnectionError')
    toast.error(msg)
  } finally {
    testingNodeId.value = null
  }
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <h3>{{ t('settings.storage') }}</h3>
      <div class="page-toolbar-right">
        <v-btn variant="tonal" size="small" icon="mdi-refresh" @click="fetchNodes(); fetchStats()" :loading="loading" />
        <v-btn color="primary" size="small" prepend-icon="mdi-plus" @click="openNew">{{ t('common.create') }}</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <div class="page-cards">
      <div v-for="n in nodes" :key="n.id" class="page-card storage-card">
        <div class="page-card-top">
          <div>
            <div class="page-card-name">{{ n.name }}</div>
            <v-chip size="x-small" :color="n.providerType === StorageProviderType.LOCAL ? 'primary' : 'warning'" variant="tonal">{{ n.providerType }}</v-chip>
            <v-chip v-if="n.isReadonly" size="x-small" color="grey" variant="tonal" class="ml-1">{{ t('common.readonly') }}</v-chip>
            <v-chip v-if="n.isMaintaining" size="x-small" color="warning" variant="tonal" class="ml-1">{{ t('settings.maintaining') }}</v-chip>
          </div>
          <div class="page-card-actions">
            <v-btn icon="mdi-lan-connect" size="x-small" variant="tonal" color="success"
              :loading="testingNodeId === n.id"
              :title="t('settings.testConnection')"
              @click="doTestConnection(n.id)" />
            <v-btn icon="mdi-pencil" size="x-small" variant="tonal" color="primary" @click="openEdit(n)" :title="t('common.edit')" />
            <v-btn icon="mdi-delete" size="x-small" variant="tonal" color="error" @click="askDelete(n.id)" :title="t('common.delete')" />
          </div>
        </div>

        <!-- 容量进度条 -->
        <div class="storage-capacity">
          <div class="storage-capacity-header">
            <span class="storage-capacity-label">{{ t('settings.storageCapacity') }}</span>
            <span class="storage-capacity-value">{{ formatBytes(getMetrics(n.id).usedCapacity) }} / {{ formatBytes(getMetrics(n.id).totalCapacity) }}</span>
          </div>
          <v-progress-linear :model-value="capacityPercent(n.id)" :color="capacityColor(n.id)" height="8" rounded />
          <div class="storage-capacity-footer">
            <span>{{ t('settings.available') }} {{ formatBytes(getMetrics(n.id).availableCapacity) }}</span>
            <span>{{ capacityPercent(n.id) }}%</span>
          </div>
        </div>

        <!-- 自动切换阈值 -->
        <div class="storage-threshold">
          <div class="storage-threshold-label">{{ t('settings.autoSwitchThreshold') }}</div>
          <div class="storage-threshold-value">{{ thresholdDisplay(n) }}</div>
        </div>

        <!-- 存储路径 -->
        <code class="storage-path">{{ n.basePath || n.connectionConfig?.url || n.connectionConfig?.endpoint || '-' }}</code>

        <!-- 测试连接结果 -->
        <div v-if="testResults[n.id]" class="storage-test-result" :class="testResults[n.id].success ? 'test-success' : 'test-fail'">
          <v-icon :icon="testResults[n.id].success ? 'mdi-check-circle' : 'mdi-alert-circle'" size="14" />
          <span>{{ testResults[n.id].message }}</span>
        </div>
      </div>

      <div v-if="!nodes.length && !loading" class="text-caption text-disabled text-center py-8" style="grid-column:1/-1">{{ t('settings.noStorageNodes') }}</div>
    </div>

    <!-- 编辑/新建 Dialog -->
    <v-dialog v-model="dialogVisible" max-width="460">
      <v-card>
        <v-card-title>{{ editId ? t('settings.editStorageNode') : t('settings.createStorageNode') }}</v-card-title>
        <v-card-text>
          <v-text-field v-model="form.name" :label="t('common.name')" :placeholder="t('settings.storageNamePlaceholder')" class="mb-4" />
          <v-select v-model="form.providerType" :label="t('common.type')" :items="providerTypeOptions"
            :disabled="!!editId && hasFiles(editId)" class="mb-4"
            :hint="editId && hasFiles(editId) ? t('settings.typeCannotChange') : ''"
            :persistent-hint="!!editId && hasFiles(editId)" />
          <v-text-field v-if="form.providerType === StorageProviderType.LOCAL" v-model="localPath" :label="t('settings.rootPath')" placeholder="/" class="mb-4"
            :hint="editId && localPath !== originalLocalPath ? '⚠ ' + t('settings.basePathChangeWarning') : ''"
            :persistent-hint="!!editId && localPath !== originalLocalPath" />
          <!-- S3 / MinIO 配置 -->
          <template v-if="form.providerType === StorageProviderType.S3 || form.providerType === StorageProviderType.MINIO">
            <v-text-field v-model="s3Conf.endpoint" :label="t('settings.s3Endpoint')" :placeholder="t('settings.s3EndpointPlaceholder')" class="mb-4" />
            <v-text-field v-model="s3Conf.region" :label="t('settings.s3Region')" placeholder="us-east-1" class="mb-4" />
            <v-text-field v-model="s3Conf.bucket" :label="t('settings.s3Bucket')" class="mb-4" />
            <v-text-field v-model="s3Conf.accessKey" :label="t('settings.s3AccessKey')" class="mb-4" />
            <v-text-field v-model="s3Conf.secretKey" :label="t('settings.s3SecretKey')" type="password" class="mb-4" />
          </template>
          <!-- WebDAV 配置 -->
          <template v-if="form.providerType === StorageProviderType.WEBDAV">
            <v-text-field v-model="webdavConf.url" :label="t('settings.webdavUrl')" placeholder="https://dav.example.com/path" class="mb-4" />
            <v-text-field v-model="webdavConf.username" :label="t('settings.webdavUsername')" class="mb-4" />
            <v-text-field v-model="webdavConf.password" :label="t('settings.webdavPassword')" type="password" class="mb-4" />
          </template>
          <div class="ops-threshold-input">
            <v-text-field v-model.number="thresholdValue" :label="t('settings.autoSwitchThreshold')" type="number"
              :hint="t('settings.thresholdHint')" persistent-hint class="mb-4" style="flex:1" />
            <v-select v-model="thresholdUnit" :items="thresholdUnits" :label="t('settings.thresholdUnit')"
              density="compact" variant="outlined" style="max-width:90px;flex-shrink:0" class="mb-4 ml-2" />
          </div>
          <v-switch v-model="form.isReadonly" :label="t('common.readonly')" color="primary" />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="dialogVisible = false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="save">{{ editId ? t('common.update') : t('common.create') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- basePath 变更确认框 -->
    <v-dialog v-model="basePathWarningVisible" max-width="500" persistent>
      <v-card>
        <v-card-title class="text-warning">
          <v-icon icon="mdi-alert" color="warning" class="mr-2" />
          {{ t('settings.basePathChangeConfirm') }}
        </v-card-title>
        <v-card-text>
          <v-alert type="warning" variant="tonal" class="mb-3">
            {{ t('settings.basePathChangeWarning') }}
          </v-alert>
          <div class="text-body-2">
            <div>{{ t('settings.newPath') }}：<code>{{ pendingBasePathChange?.newPath }}</code></div>
            <div v-if="basePathProbeResult?.valid" class="mt-2 text-success">
              <v-icon icon="mdi-check-circle" size="16" color="success" /> {{ t('settings.probeSuccess') }}
            </div>
          </div>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="basePathWarningVisible = false; pendingBasePathChange = null">{{ t('common.cancel') }}</v-btn>
          <v-btn color="warning" @click="confirmBasePathChange">{{ t('settings.basePathChangeAction') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm Delete -->
    <v-dialog v-model="confirmVisible" max-width="400" persistent>
      <v-card>
        <v-card-title>{{ t('dialog.confirmDelete') }}</v-card-title>
        <v-card-text>{{ confirmMsg }}</v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="confirmVisible = false">{{ t('common.cancel') }}</v-btn><v-btn color="error" @click="doDelete">{{ t('common.delete') }}</v-btn></v-card-actions>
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

.storage-test-result {
  display: flex; align-items: center; gap: 6px;
  font-size: 11px; padding: 4px 8px; border-radius: 4px;
}
.storage-test-result.test-success { background: rgba(76,175,80,0.1); color: rgb(var(--v-theme-success)); }
.storage-test-result.test-fail { background: rgba(244,67,54,0.1); color: rgb(var(--v-theme-error)); }

.ops-threshold-input { display: flex; align-items: flex-start; }
</style>
