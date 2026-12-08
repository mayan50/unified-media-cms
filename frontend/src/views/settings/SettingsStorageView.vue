<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed, watch } from 'vue'
import { getStorageNodes, createStorageNode, updateStorageNode, deleteStorageNode, getStorageNodeStats, testStorageConnection } from '../../api/endpoints'
import { useToast } from '../../composables/useToast'
import { useStorageWs, type StorageWsEvent } from '../../composables/useStorageWs'
import type { StorageNode, StorageNodeRequest, StorageNodeStats, StorageMetrics, ConnectionTestResult, SecretFieldUpdate } from '../../api/types'
import { StorageProviderType } from '@/constants/media'
import { useI18n } from 'vue-i18n'
import { useDictStore } from '@/stores/dict'
import { extractApiError } from '../../utils/apiError'
import { pickCapacitySnapshot } from '../../utils/capacitySnapshot'
import { storageProviderIcon, storageProviderLabel } from '../../utils/storageNodes'
import PluginConfigurationFields,{type ConfigurationValue,type SecretUpdate} from '../../components/settings/PluginConfigurationFields.vue'
import ResourceLocationSettingsCard from '../../components/ResourceLocationSettingsCard.vue'
import StorageLoginDialog from '../../components/settings/StorageLoginDialog.vue'
import PathText from '@/components/ui/PathText.vue'
import api from '../../api'

const { t, locale } = useI18n()
const dictStore = useDictStore()
const providerTypeOptions = computed(() => dictStore.getOptions('StorageProviderType').map(i => ({ title: i.label, value: i.value })))
interface ProviderField {key:string;label:string;type:string;defaultValue?:string|null;sensitive:boolean;options?:string[]|null}
interface ProviderDefinition {type:string;configuration:{fields:ProviderField[];required:string[]};capabilities:string[];login?:{methods:string[];managedFields:string[];scanHint?:string|null}|null}
const providerDefinition=computed(()=>dictStore.getItem('StorageProviderType',form.value.providerType)?.ext?.storage as ProviderDefinition|undefined)
const rateLimitModeKey = 'rateLimitMode'
const fixedRateFields = [{ key: 'rateLimitSpacingMillis', label: 'interval', min: 1 }]
const slidingRateFields = [
  { key: 'rateLimitWindowSeconds', label: 'window', min: 1 },
  { key: 'rateLimitWindowMaxRequests', label: 'requests', min: 1 },
  { key: 'rateLimitMaxInFlight', label: 'inFlight', min: 1 },
]
const rateLimitKeys = new Set([rateLimitModeKey, ...[...fixedRateFields, ...slidingRateFields].map(field => field.key)])
const supportsRateLimit = computed(() => providerDefinition.value?.capabilities.includes('REQUEST_RATE_LIMIT') ?? false)
const ordinaryProviderFields = computed(() => providerDefinition.value?.configuration.fields.filter(field =>
  !field.sensitive && !providerDefinition.value?.login?.managedFields.includes(field.key)
  && !(supportsRateLimit.value && rateLimitKeys.has(field.key))) ?? [])
const loginOpened=ref(false),loginMethod=ref<'qr'|'cookie'>('qr'),loginTicket=ref(''),loginAccount=ref(''),loginExpired=ref(false)
let loginExpiryTimer:ReturnType<typeof setTimeout>|undefined
function resetLogin(){clearTimeout(loginExpiryTimer);if(loginTicket.value)void api.delete(`/storage-login/${loginTicket.value}`).catch(()=>undefined);loginTicket.value='';loginAccount.value='';loginExpired.value=false;loginOpened.value=false}
function openLogin(method:'qr'|'cookie'){loginMethod.value=method;loginOpened.value=true}
function loginComplete(value:{id:string;account:string;expiresAt:string}){
 resetLogin();loginTicket.value=value.id;loginAccount.value=value.account;loginExpired.value=false;
 loginExpiryTimer=setTimeout(()=>{loginExpired.value=true},Math.max(0,new Date(value.expiresAt).getTime()-Date.now()))
}
const hasStoredLogin=computed(()=>providerDefinition.value?.login?.managedFields.some(key=>credentialStates.value[key])??false)
const genericValues=ref<Record<string,ConfigurationValue>>({}),genericUpdates=ref<Record<string,SecretUpdate>>({})
const genericSecrets=computed(()=>providerDefinition.value?.configuration.fields.filter(f=>f.sensitive&&!providerDefinition.value?.login?.managedFields.includes(f.key)).map(f=>({key:f.key,label:f.label,configured:!!credentialStates.value[f.key],error:false,required:providerDefinition.value!.configuration.required.includes(f.key)}))??[])
function resetGeneric(values:Record<string,unknown>={}){
 const next:Record<string,ConfigurationValue>={}
 for(const field of providerDefinition.value?.configuration.fields??[]){
  if(field.sensitive)continue
  const value=values[field.key]??field.defaultValue
  if(value==null)continue
  next[field.key]=field.type==='number'?Number(value):field.type==='toggle'?value===true||value==='true':field.type==='multi_select'?(Array.isArray(value)?value.map(String):String(value).split(',').filter(Boolean)):String(value)
 }
 genericValues.value=next;genericUpdates.value={}
 if(providerDefinition.value&&!providerDefinition.value.capabilities.includes('WRITE'))form.value.isReadonly=true
}


const { toast } = useToast()

const nodes = ref<StorageNode[]>([])
const resourceLocationCard = ref<{ load: () => Promise<void> } | null>(null)
const stats = ref<StorageNodeStats[]>([])
const loading = ref(false)
const loadError = ref('')
const providerLoadError=ref('')
async function refreshProviders(){providerLoadError.value='';await dictStore.refresh();if(!dictStore.loaded)providerLoadError.value=t('settings.storageProviderLoadFailed')}
const statsLoading = ref(false)
const statsLoaded = ref(false)
const statsError = ref('')
const dialogVisible = ref(false)
const confirmVisible = ref(false)
const confirmId = ref('')
const confirmMsg = ref('')
const editId = ref<string | null>(null)
const originalProviderType = ref<string | null>(null)
const saving = ref(false)
const saveError = ref('')
const form = ref<{ name: string; providerType: string; isReadonly: boolean; autoSwitchThreshold: number }>({ name: '', providerType: StorageProviderType.LOCAL, isReadonly: false, autoSwitchThreshold: 5368709120 })
const thresholdValue = ref(5)        // 数值部分
const thresholdUnit = ref('GB')      // 单位部分
const thresholdUnits = ['MB', 'GB', 'TB', 'PB']
const s3Conf = ref({ endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' })
const webdavConf = ref({ url: '', username: '', password: '' })
const credentialStates = ref<Record<string, boolean>>({})
const clearWebdavPasswordRequested = ref(false)
const clearCredentialConfirmVisible = ref(false)

// 测试连接状态
const testingNodeId = ref<string | null>(null)
const testResults = ref<Record<string, ConnectionTestResult>>({})

// WS 实时容量更新
const { connect: connectWs, disconnect: disconnectWs } = useStorageWs()
const wsMetrics = ref<Record<string, StorageMetrics>>({})

onMounted(() => {
  refreshProviders()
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
onUnmounted(() => {disconnectWs();resetLogin()})

watch(dialogVisible,visible=>{if(!visible){genericUpdates.value={};genericValues.value={};resetLogin()}})

watch(() => form.value.providerType, () => {
  // provider 切换时不允许把当前表单里的临时凭据带到另一个 provider。
  resetLogin()
  s3Conf.value = { endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' }
  webdavConf.value = { url: '', username: '', password: '' }
  credentialStates.value = {}
  clearWebdavPasswordRequested.value = false
  resetGeneric()
}, { flush: 'sync' })

async function fetchNodes() {
  if (loading.value) return
  loading.value = true
  loadError.value = ''
  try { const { data } = await getStorageNodes(); nodes.value = data }
  catch (e: unknown) { loadError.value = extractApiError(e, t('settings.storageLoadFailed')).message }
  finally { loading.value = false }
}

/** refresh=true 由手动刷新触发，绕过后端5分钟展示缓存重新探测。 */
async function fetchStats(refresh = false) {
  if (statsLoading.value) return
  statsLoading.value = true; statsError.value = ''
  // 已有结果时保留 statsLoaded，后台刷新不把已知节点状态临时降级。
  if (!stats.value.length) statsLoaded.value = false
  try { const { data } = await getStorageNodeStats(refresh); stats.value = data; statsLoaded.value = true }
  catch (e: unknown) { statsError.value = extractApiError(e, t('settings.storageStatsLoadFailed')).message }
  finally { statsLoading.value = false }
}

function getNodeStats(nodeId: string): StorageNodeStats | undefined {
  return stats.value.find(s => s.nodeId === nodeId)
}

/** HTTP 与 WS 共享同一份容量结果；取采集时间较新的一份。同一次成功采集时以刷新失败标记优先，
 *  手动刷新失败不会被先前到达的 WS 成功快照盖回（真实采集时间仍保留）。 */
function getMetrics(nodeId: string) {
  const chosen = pickCapacitySnapshot(wsMetrics.value[nodeId], getNodeStats(nodeId)?.metrics)
  return chosen || { totalCapacity: -1, usedCapacity: -1, availableCapacity: -1 }
}

function formatCapturedAt(value?: number): string {
  if (!value) return ''
  return new Date(value).toLocaleTimeString(locale.value === 'zh' ? 'zh-CN' : 'en-US', {
    hour: '2-digit', minute: '2-digit',
  })
}

function formatBytes(bytes: number): string {
  if (bytes < 0) return '—'
  if (bytes === 0) return '0 B'
  // Long.MAX_VALUE (MinIO 等"无限"容量) 显示为"无限"
  if (bytes >= 9e18) return '∞'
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

function capacityRows(nodeId: string): Array<StorageMetrics & {path?: string}> {
  const value=getMetrics(nodeId)
  return value.directories?.length ? value.directories : [value]
}
function capacityState(metrics: StorageMetrics): string {
  if(statsLoading.value&&!metrics.state)return t('settings.capacityLoading')
  if(statsError.value&&!metrics.state)return t('settings.capacityFailed')
  return t('settings.'+(({FAILED:'capacityFailed',NO_DIRECTORY:'capacityNoDirectory',UNSUPPORTED:'capacityUnsupported'} as Record<string,string>)[metrics.state||'']||'capacityUnknown'))
}

/**
 * 采集时间只在真正成功采集过之后才成立：失败且从未成功时后端给的是本次尝试时间，
 * 不能当作“更新于”展示，否则等于伪造成功时刻（失败原因由容量状态一列说明）。
 */
function capacityCapturedAt(nodeId: string): string {
  if (!capacityRows(nodeId).some(hasKnownCapacity)) return ''
  return formatCapturedAt(getMetrics(nodeId).capturedAt)
}

function hasKnownCapacity(m: StorageMetrics): boolean {
  return m.totalCapacity >= 0 && m.usedCapacity >= 0 && m.availableCapacity >= 0
}

function capacityPercent(m: StorageMetrics): number {
  if (m.totalCapacity <= 0) return 0
  return Math.round((m.usedCapacity / m.totalCapacity) * 100)
}

function capacityColor(m: StorageMetrics): string {
  const pct = capacityPercent(m)
  if (pct > 90) return 'error'
  if (pct > 75) return 'warning'
  return 'primary'
}

function thresholdDisplay(node: StorageNode): string {
  const t = node.autoSwitchThreshold ?? 5368709120
  return formatBytes(t)
}

function showProviderChip(n: StorageNode): boolean {
  const label = storageProviderLabel(n.providerType, t).trim()
  return Boolean(label && n.name.trim().toLowerCase() !== label.toLowerCase())
}

function isLocalEndpointPath(n: StorageNode): boolean {
  const val = nodeEndpointLabel(n)
  return val.startsWith('/') && val.length > 1
}

function nodeEndpointLabel(n: StorageNode): string {
  const firstPath = capacityRows(n.id).find(m => m.path)?.path
  if (firstPath) return firstPath
  if (typeof n.connectionConfig.url === 'string' && n.connectionConfig.url) return n.connectionConfig.url
  if (typeof n.connectionConfig.endpoint === 'string' && n.connectionConfig.endpoint) return n.connectionConfig.endpoint
  if (n.connectionConfig.accountId) return t('storageLogin.account', { account: n.connectionConfig.accountId })
  return '—'
}

function hasFiles(nodeId: string): boolean {
  const s = getNodeStats(nodeId)
  if (!s) return false
  const totalFiles = (s.categoryStats?.reduce((sum, c) => sum + c.fileCount, 0) || 0)
    + (s.attachmentStats?.reduce((sum, c) => sum + c.count, 0) || 0)
  return totalFiles > 0
}

function openNew() {
  saveError.value = ''
  editId.value = null
  originalProviderType.value = null
  form.value = { name: '', providerType: StorageProviderType.LOCAL, isReadonly: false, autoSwitchThreshold: 5368709120 }
  thresholdValue.value = 5
  thresholdUnit.value = 'GB'
  s3Conf.value = { endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' }
  webdavConf.value = { url: '', username: '', password: '' }
  credentialStates.value = {}
  clearWebdavPasswordRequested.value = false
  resetGeneric()
  dialogVisible.value = true
}

function openEdit(n: StorageNode) {
  saveError.value = ''
  editId.value = n.id
  originalProviderType.value = n.providerType
  const threshold = n.autoSwitchThreshold ?? 5368709120
  form.value = { name: n.name, providerType: n.providerType, isReadonly: n.isReadonly, autoSwitchThreshold: threshold }
  const parts = bytesToThresholdParts(threshold)
  thresholdValue.value = parts.value
  thresholdUnit.value = parts.unit
  s3Conf.value = { endpoint: '', region: 'us-east-1', bucket: '', accessKey: '', secretKey: '' }
  webdavConf.value = { url: '', username: '', password: '' }
  credentialStates.value = { ...(n.credentialStates || {}) }
  clearWebdavPasswordRequested.value = false

  if (n.providerType === StorageProviderType.WEBDAV) {
    const c = (n.connectionConfig || {}) as Record<string, string>
    webdavConf.value = { url: c.url || '', username: c.username || '', password: '' }
  } else if (n.providerType === StorageProviderType.S3 || n.providerType === StorageProviderType.MINIO) {
    // S3 / MinIO
    const c = (n.connectionConfig || {}) as Record<string, string>
    s3Conf.value = { endpoint: c.endpoint || '', region: c.region || 'us-east-1', bucket: c.bucket || '', accessKey: '', secretKey: '' }
  }
  resetGeneric(n.connectionConfig || {})
  dialogVisible.value = true
}

function supportsLogin(node:StorageNode) {
  return !!(dictStore.getItem('StorageProviderType',node.providerType)?.ext?.storage as ProviderDefinition|undefined)?.login
}

async function save() {
  if (saving.value) return
  form.value.autoSwitchThreshold = thresholdPartsToBytes(thresholdValue.value, thresholdUnit.value)
  const id = editId.value
  saving.value = true
  saveError.value = ''
  try {
    const payload = buildStoragePayload()
    if (id) await updateStorageNode(id, payload)
    else await createStorageNode(payload)
    toast.success(t(id ? 'toast.updated' : 'toast.created'))
    dialogVisible.value = false
    await Promise.all([fetchNodes(), fetchStats(true)])
  } catch (e: unknown) {
    saveError.value = extractApiError(e, t(id ? 'toast.saveFailed' : 'toast.createFailed')).message
  } finally {
    saving.value = false
  }
}

function askDelete(id: string) {
  confirmId.value = id
  confirmMsg.value = t('settings.deleteStorageConfirm')
  confirmVisible.value = true
}

function buildConnectionConfig(): Record<string, unknown> {
  if(providerDefinition.value)return {...genericValues.value}
  if (form.value.providerType === StorageProviderType.LOCAL) return {}
  if (form.value.providerType === StorageProviderType.WEBDAV) {
    return { url: webdavConf.value.url, username: webdavConf.value.username }
  }
  return {
    endpoint: s3Conf.value.endpoint,
    region: s3Conf.value.region,
    bucket: s3Conf.value.bucket,
  }
}

function buildCredentialUpdates(): Record<string, SecretFieldUpdate> {
  if(providerDefinition.value){
    const result:Record<string,SecretFieldUpdate>={}
    for(const field of providerDefinition.value.configuration.fields.filter(f=>f.sensitive)){
      const update=genericUpdates.value[field.key]
      if(update?.action==='REPLACE'&&update.value)result[field.key]={action:'REPLACE',value:update.value}
      else if(update?.action==='CLEAR')result[field.key]={action:'CLEAR'}
      else if(editId.value&&originalProviderType.value===form.value.providerType)result[field.key]={action:'KEEP'}
    }
    return result
  }
  const creating = !editId.value
  const providerChanged = !!editId.value && originalProviderType.value !== form.value.providerType
  if (form.value.providerType === StorageProviderType.LOCAL) return {}

  if (form.value.providerType === StorageProviderType.WEBDAV) {
    if (clearWebdavPasswordRequested.value) return { password: { action: 'CLEAR' } }
    if (webdavConf.value.password) {
      return { password: { action: 'REPLACE', value: webdavConf.value.password } }
    }
    return creating || providerChanged ? {} : { password: { action: 'KEEP' } }
  }

  const updates: Record<string, SecretFieldUpdate> = {}
  if (s3Conf.value.accessKey) updates.accessKey = { action: 'REPLACE', value: s3Conf.value.accessKey }
  else if (!creating && !providerChanged) updates.accessKey = { action: 'KEEP' }
  if (s3Conf.value.secretKey) updates.secretKey = { action: 'REPLACE', value: s3Conf.value.secretKey }
  else if (!creating && !providerChanged) updates.secretKey = { action: 'KEEP' }
  return updates
}

function buildStoragePayload(): StorageNodeRequest {
  return {
    name: form.value.name,
    providerType: form.value.providerType,
    connectionConfig: buildConnectionConfig(),
    credentialUpdates: buildCredentialUpdates(),
    isReadonly: form.value.isReadonly,
    autoSwitchThreshold: form.value.autoSwitchThreshold,
    ...(loginTicket.value?{loginTicket:loginTicket.value}:{}),
  }
}

function requestClearWebdavPassword() {
  if (saving.value) return
  clearCredentialConfirmVisible.value = true
}

function confirmClearWebdavPassword() {
  clearWebdavPasswordRequested.value = true
  webdavConf.value.password = ''
  clearCredentialConfirmVisible.value = false
}

async function doDelete() {
  try {
    await deleteStorageNode(confirmId.value)
    toast.success(t('toast.deleted'))
    fetchNodes()
    fetchStats(true)
  } catch (e: unknown) {
    toast.error(extractApiError(e, t('toast.deleteFailed')).message)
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
  } catch (e: unknown) {
    toast.error(extractApiError(e, t('settings.testConnectionError')).message)
  } finally {
    testingNodeId.value = null
  }
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar page-heading">
      <h1>{{ t('settings.storage') }}</h1>
      <div class="page-toolbar-right">
        <v-btn variant="tonal" size="small" prepend-icon="mdi-refresh" @click="refreshProviders(); fetchNodes(); fetchStats(true); resourceLocationCard?.load()" :loading="loading || statsLoading">{{ t('common.refresh') }}</v-btn>
        <v-btn color="primary" variant="flat" prepend-icon="mdi-plus" :disabled="!dictStore.loaded" @click="openNew">{{ t('common.create') }}</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />
    <div class="storage-body">
    <v-alert v-if="providerLoadError" type="error" variant="tonal" class="storage-feedback">{{providerLoadError}}<v-btn variant="text" @click="refreshProviders">{{t('common.retry')}}</v-btn></v-alert>
    <v-alert v-if="loadError" type="error" variant="tonal" density="compact" class="storage-feedback" data-test="storage-load-error">
      {{ loadError }}
      <template #append><v-btn variant="text" size="small" :loading="loading" @click="fetchNodes">{{ t('common.retry') }}</v-btn></template>
    </v-alert>
    <v-alert v-if="statsError && nodes.length" type="warning" variant="tonal" density="compact" class="storage-feedback" data-test="storage-stats-error">
      {{ statsError }}
      <template #append><v-btn variant="text" size="small" :loading="statsLoading" @click="fetchStats(true)">{{ t('common.retry') }}</v-btn></template>
    </v-alert>

    <div class="page-cards">
      <div v-for="n in nodes" :key="n.id" class="page-card storage-card">
        <!-- 1. 固定高度头部：名称 + 类型徽章 + 单行路径/账号副标题（保证下方容量条全部水平齐平） -->
        <div class="storage-card-head">
          <div class="storage-head-title-row">
            <div class="storage-title-inline">
              <v-icon :icon="storageProviderIcon(n.providerType)" size="17" :color="n.providerType === StorageProviderType.LOCAL ? 'primary' : 'info'" class="flex-shrink-0" />
              <div class="page-card-name" :title="n.name">{{ n.name }}</div>
            </div>
            <div v-if="showProviderChip(n) || n.isReadonly || n.providerAvailable===false || n.isMaintaining" class="d-flex align-center flex-wrap ga-1">
              <v-chip v-if="showProviderChip(n)" size="x-small" :color="n.providerType === StorageProviderType.LOCAL ? 'primary' : 'info'" variant="tonal">
                {{ storageProviderLabel(n.providerType, t) }}
              </v-chip>
              <v-chip v-if="n.isReadonly" size="x-small" color="warning" variant="tonal">{{ t('common.readonly') }}</v-chip>
              <v-chip v-if="n.providerAvailable===false" size="x-small" color="error" variant="tonal">{{t('settings.storageProviderUnavailable')}}</v-chip>
              <v-chip v-if="n.isMaintaining" size="x-small" color="warning" variant="tonal">{{ t('settings.maintaining') }}</v-chip>
            </div>
          </div>
          <div v-if="isLocalEndpointPath(n)" class="storage-subtitle-path">
            <PathText :path="nodeEndpointLabel(n)" />
          </div>
          <div v-else class="storage-subtitle" :title="nodeEndpointLabel(n)">{{ nodeEndpointLabel(n) }}</div>
        </div>

        <div class="storage-capacity-box">
          <div v-for="(metrics,index) in capacityRows(n.id)" :key="metrics.path||index" class="storage-capacity">
            <div class="storage-capacity-header">
              <span class="storage-capacity-label">{{ t('settings.storageCapacity') }}</span>
              <span class="storage-capacity-value">{{ formatBytes(metrics.usedCapacity) }} / {{ formatBytes(metrics.totalCapacity) }}</span>
            </div>
            <v-progress-linear
              v-if="hasKnownCapacity(metrics)"
              :model-value="capacityPercent(metrics)"
              :color="capacityColor(metrics)"
              :bg-opacity="0.18"
              height="8"
              rounded
            />
            <div v-else class="storage-capacity-gap" aria-hidden="true" />
            <div class="storage-capacity-footer">
              <span>{{ t('settings.available') }} {{ formatBytes(metrics.availableCapacity) }}</span>
              <span>{{ hasKnownCapacity(metrics) ? `${capacityPercent(metrics)}%` : capacityState(metrics) }}</span>
            </div>
          </div>
          <div class="storage-capacity-updated" data-testid="storage-capacity-updated">
            <template v-if="capacityCapturedAt(n.id)">
              {{ t('settings.capacityUpdatedAt', { time: capacityCapturedAt(n.id) }) }}
              <span v-if="getMetrics(n.id).stale" class="text-warning">· {{ t('settings.capacityStale') }}</span>
            </template>
            <template v-else>&nbsp;</template>
          </div>
        </div>

        <!-- 3. 统一底行指标（自动切换阈值 / 只读说明） -->
        <div class="storage-threshold">
          <div class="storage-threshold-label">{{ n.isReadonly ? '写入策略' : t('settings.autoSwitchThreshold') }}</div>
          <div class="storage-threshold-value">{{ n.isReadonly ? '只读 · 不自动写入' : thresholdDisplay(n) }}</div>
        </div>

        <!-- 测试连接结果 -->
        <div v-if="testResults[n.id]" class="storage-test-result" :class="testResults[n.id].success ? 'test-success' : 'test-fail'">
          <v-icon :icon="testResults[n.id].success ? 'mdi-check-circle' : 'mdi-alert-circle'" size="14" />
          <span>{{ testResults[n.id].message }}</span>
        </div>

        <!-- 4. 固定底栏操作区 -->
        <div class="storage-card-footer">
          <v-btn size="small" variant="tonal" color="primary" prepend-icon="mdi-cog-outline"
            :disabled="n.providerAvailable===false" @click="openEdit(n)">
            {{ t('storageLogin.manage') }}
          </v-btn>
          <v-btn size="small" variant="text" prepend-icon="mdi-lan-connect"
            :loading="testingNodeId === n.id" :disabled="n.providerAvailable===false"
            @click="doTestConnection(n.id)">
            {{ t('settings.testConnection') }}
          </v-btn>
          <v-spacer />
          <v-btn size="small" variant="text" color="error" @click="askDelete(n.id)">
            {{ t('common.delete') }}
          </v-btn>
        </div>
      </div>

      <div v-if="!nodes.length && !loading && !loadError" class="text-caption text-medium-emphasis text-center py-8" style="grid-column:1/-1">{{ t('settings.noStorageNodes') }}</div>
    </div>

    <ResourceLocationSettingsCard ref="resourceLocationCard" />
    </div>

    <!-- 编辑/新建 Dialog -->
    <v-dialog v-model="dialogVisible" max-width="460" :persistent="saving">
      <v-card>
        <v-card-title>{{ editId ? t('settings.editStorageNode') : t('settings.createStorageNode') }}</v-card-title>
        <v-card-text>
          <v-form :disabled="saving">
          <v-text-field v-model="form.name" :label="t('common.name')" :placeholder="t('settings.storageNamePlaceholder')" class="mb-4" />
          <v-select v-model="form.providerType" :label="t('common.type')" :items="providerTypeOptions" item-title="title" item-value="value"
            :disabled="saving || (!!editId && (!statsLoaded || hasFiles(editId)))" class="mb-4"
            :hint="editId && !statsLoaded ? t('settings.storageUsageUnknown') : (editId && hasFiles(editId) ? t('settings.typeCannotChange') : '')"
            :persistent-hint="!!editId && (!statsLoaded || hasFiles(editId))" />
          <v-alert v-if="form.providerType === StorageProviderType.LOCAL" variant="tonal" class="mb-4">{{ t('settings.localConnectionScope') }}</v-alert>
          <PluginConfigurationFields v-if="providerDefinition&&dialogVisible" :key="form.providerType" :fields="ordinaryProviderFields" :values="genericValues" :secrets="genericSecrets" :updates="genericUpdates" :required="providerDefinition.configuration.required" :disabled="saving"
            @value="(key,value)=>genericValues[key]=value" @secret="(key,value)=>genericUpdates[key]=value"/>
          <div v-if="providerDefinition?.login" class="storage-login-card mb-4">
            <div class="d-flex align-center ga-2 flex-wrap">
              <v-icon :color="loginExpired?'warning':(loginTicket||hasStoredLogin?'success':'grey')" size="20">mdi-account-circle-outline</v-icon>
              <span>{{loginExpired?t('storageLogin.expired'):(loginTicket?t('storageLogin.pending',{account:loginAccount}):(hasStoredLogin?t('storageLogin.saved',{account:genericValues.accountId}):t('storageLogin.notLoggedIn')))}}</span>
            </div>
            <div class="d-flex ga-2 mt-3 flex-wrap">
              <v-btn v-if="providerDefinition.login.methods.includes('qr')" variant="tonal" color="primary" prepend-icon="mdi-qrcode-scan" :disabled="saving" @click="openLogin('qr')">{{t(hasStoredLogin?'storageLogin.reauthorize':'storageLogin.scan')}}</v-btn>
              <v-btn v-if="providerDefinition.login.methods.includes('cookie')" variant="text" :disabled="saving" @click="openLogin('cookie')">{{t('storageLogin.cookie')}}</v-btn>
            </div>
            <p v-if="editId" class="text-caption text-medium-emphasis mt-2">{{t('storageLogin.accountScope')}}</p>
          </div>
          <section v-if="supportsRateLimit" class="mb-4" aria-labelledby="storage-rate-limit-title">
            <h3 id="storage-rate-limit-title" class="text-subtitle-2 mb-3">{{ t('storageRateLimit.title') }}</h3>
            <div class="storage-rate-limit-fields">
              <v-select v-model="genericValues[rateLimitModeKey]" :label="t('storageRateLimit.mode')"
                :items="[{ title: t('storageRateLimit.fixed'), value: 'fixed' }, { title: t('storageRateLimit.sliding'), value: 'sliding' }]"
                density="compact" variant="outlined" hide-details />
              <v-text-field v-for="field in genericValues[rateLimitModeKey] === 'sliding' ? slidingRateFields : fixedRateFields"
                :key="field.key" :label="t(`storageRateLimit.${field.label}`)" type="number" :min="field.min" step="1"
                :model-value="String(genericValues[field.key] ?? '')"
                density="compact" variant="outlined" hide-details
                @update:model-value="value => genericValues[field.key] = value === '' ? '' : Number(value)" />
            </div>
          </section>
          <!-- Compatibility for old dictionary responses; installed providers use the declared schema above. -->
          <template v-if="!providerDefinition && (form.providerType === StorageProviderType.S3 || form.providerType === StorageProviderType.MINIO)">
            <v-text-field v-model="s3Conf.endpoint" :label="t('settings.s3Endpoint')" :placeholder="t('settings.s3EndpointPlaceholder')" class="mb-4" />
            <v-text-field v-model="s3Conf.region" :label="t('settings.s3Region')" placeholder="us-east-1" class="mb-4" />
            <v-text-field v-model="s3Conf.bucket" :label="t('settings.s3Bucket')" class="mb-4" />
            <div v-if="editId && originalProviderType === form.providerType" class="d-flex ga-2 mb-2">
              <v-chip size="small" :color="credentialStates.accessKey ? 'success' : 'warning'" variant="tonal">
                {{ t('settings.credentialState', { name: t('settings.s3AccessKey'), state: credentialStates.accessKey ? t('settings.configured') : t('settings.notConfigured') }) }}
              </v-chip>
              <v-chip size="small" :color="credentialStates.secretKey ? 'success' : 'warning'" variant="tonal">
                {{ t('settings.credentialState', { name: t('settings.s3SecretKey'), state: credentialStates.secretKey ? t('settings.configured') : t('settings.notConfigured') }) }}
              </v-chip>
            </div>
            <v-text-field
              v-model="s3Conf.accessKey"
              :label="t('settings.s3AccessKey')"
              autocomplete="new-password"
              :hint="editId && originalProviderType === form.providerType && credentialStates.accessKey ? t('settings.credentialKeepHint') : t('settings.credentialRequiredHint')"
              persistent-hint class="mb-4"
            />
            <v-text-field
              v-model="s3Conf.secretKey"
              :label="t('settings.s3SecretKey')"
              type="password" autocomplete="new-password"
              :hint="editId && originalProviderType === form.providerType && credentialStates.secretKey ? t('settings.credentialKeepHint') : t('settings.credentialRequiredHint')"
              persistent-hint class="mb-4"
            />
          </template>
          <!-- WebDAV 配置 -->
          <template v-if="!providerDefinition && form.providerType === StorageProviderType.WEBDAV">
            <v-text-field v-model="webdavConf.url" :label="t('settings.webdavUrl')" placeholder="https://dav.example.com/path" class="mb-4" />
            <v-text-field v-model="webdavConf.username" :label="t('settings.webdavUsername')" class="mb-4" />
            <div v-if="editId && originalProviderType === form.providerType" class="d-flex align-center ga-2 mb-2">
              <v-chip
                size="small"
                :color="clearWebdavPasswordRequested ? 'warning' : (credentialStates.password ? 'success' : 'default')"
                variant="tonal"
              >
                {{ clearWebdavPasswordRequested
                  ? t('settings.credentialClearPending')
                  : (credentialStates.password ? t('settings.configured') : t('settings.notConfigured')) }}
              </v-chip>
              <v-btn
                v-if="credentialStates.password && !clearWebdavPasswordRequested"
                size="x-small" variant="text" color="error"
                :disabled="saving"
                @click="requestClearWebdavPassword"
              >
                {{ t('settings.clearCredential') }}
              </v-btn>
            </div>
            <v-text-field
              v-model="webdavConf.password"
              :label="t('settings.webdavPassword')"
              type="password" autocomplete="new-password"
              :hint="credentialStates.password && !clearWebdavPasswordRequested ? t('settings.credentialKeepHint') : t('settings.credentialReplaceHint')"
              persistent-hint class="mb-4"
            />
          </template>
          <div class="ops-threshold-input">
            <v-text-field v-model.number="thresholdValue" :label="t('settings.autoSwitchThreshold')" type="number"
              :hint="t('settings.thresholdHint')" persistent-hint class="mb-4" style="flex:1" />
            <v-select v-model="thresholdUnit" :items="thresholdUnits" :label="t('settings.thresholdUnit')"
              density="compact" variant="outlined" style="max-width:90px;flex-shrink:0" class="mb-4 ml-2" />
          </div>
          <v-chip v-if="providerDefinition&&!providerDefinition.capabilities.includes('WRITE')" size="small" prepend-icon="mdi-lock-outline" variant="tonal">{{t('common.readonly')}}</v-chip>
          <v-switch v-else v-model="form.isReadonly" :label="t('common.readonly')" color="primary" />
          </v-form>
        </v-card-text>
        <v-alert v-if="saveError" role="alert" type="error" variant="tonal" density="compact" class="flex-grow-0 flex-shrink-0 mx-4 mb-2">{{ saveError }}</v-alert>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" :disabled="saving" @click="dialogVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="primary" :loading="saving" :disabled="saving || loginExpired || (!!providerDefinition?.login&&!loginTicket&&!hasStoredLogin)" @click="save">{{ editId ? t('common.update') : t('common.create') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <v-dialog v-model="clearCredentialConfirmVisible" max-width="420" persistent>
      <v-card>
        <v-card-title>{{ t('settings.clearCredential') }}</v-card-title>
        <v-card-text>{{ t('settings.clearWebdavPasswordConfirm') }}</v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="clearCredentialConfirmVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" @click="confirmClearWebdavPassword">{{ t('settings.clearCredential') }}</v-btn>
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
  <StorageLoginDialog v-model="loginOpened" :provider-type="form.providerType" :node-id="editId" :method="loginMethod" :scan-hint="providerDefinition?.login?.scanHint" @authorized="loginComplete"/>
</template>

<style scoped>
.storage-login-card{padding:12px;border:1px solid rgba(var(--v-theme-on-surface),.12);border-radius:10px}

.storage-body { flex: 1; min-height: 0; overflow-y: auto; }
.storage-body .page-cards { flex: none; overflow: visible; padding-top: 0; grid-template-columns: repeat(auto-fill, minmax(min(100%, 300px), 1fr)); }
.storage-feedback { margin: 0 24px 16px; }
.storage-feedback :deep(.v-alert__content) { color:rgb(var(--v-theme-on-surface)); }
@media (max-width:600px) { .storage-body .page-cards { padding: 0 16px 16px; } .storage-feedback { margin: 0 16px 16px; } }
.storage-card { display: flex; flex-direction: column; gap: 12px; height: 100%; }
.storage-card-head { display: flex; flex-direction: column; gap: 6px; min-height: 58px; }
.storage-head-title-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
.storage-title-inline { display: inline-flex; align-items: center; gap: 7px; min-width: 0; flex: 1; }
.storage-subtitle-path { min-height: 20px; display: flex; align-items: center; font-size: 11.5px; color: rgb(var(--v-theme-on-surface-variant)); }
.storage-subtitle {
  font-size: 11.5px; font-family: var(--font-mono, monospace);
  color: rgb(var(--v-theme-on-surface-variant)); opacity: .78;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  height: 20px; line-height: 20px;
}
.storage-capacity-box { display: flex; flex-direction: column; gap: 6px; }
.storage-capacity { display: flex; flex-direction: column; gap: 6px; }
.storage-capacity-gap { height: 8px; }
.storage-capacity-header { display: flex; justify-content: space-between; align-items: center; }
.storage-capacity-label { font-size: 11.5px; color: rgb(var(--v-theme-on-surface-variant)); }
.storage-capacity-value { font-size: 12.5px; font-weight: 600; font-variant-numeric: tabular-nums; }
.storage-capacity-footer { display: flex; justify-content: space-between; font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); font-variant-numeric: tabular-nums; }
.storage-capacity-updated { font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); opacity: .8; min-height: 16px; line-height: 16px; }

.storage-threshold { display: flex; justify-content: space-between; align-items: center; padding: 6px 0 0; border-top: 1px dashed rgb(var(--v-theme-border-color)); }
.storage-threshold-label { font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); }
.storage-rate-limit-fields { display: flex; flex-direction: column; gap: 14px; }
.storage-threshold-value { font-size: 12px; font-weight: 600; }

.storage-card-footer {
  display: flex; align-items: center; gap: 6px; flex-wrap: wrap;
  margin-top: auto; padding-top: 8px;
  border-top: 1px solid rgb(var(--v-theme-border-color));
}

.storage-path { font-size: 10px; font-family: 'JetBrains Mono', monospace; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.storage-test-result {
  display: flex; align-items: center; gap: 6px;
  font-size: 11px; padding: 4px 8px; border-radius: 4px;
}
.storage-test-result.test-success { background: rgba(var(--v-theme-success),0.1); color: rgb(var(--v-theme-success)); }
.storage-test-result.test-fail { background: rgba(var(--v-theme-error),0.1); color: rgb(var(--v-theme-error)); }

.ops-threshold-input { display: flex; align-items: flex-start; gap: 8px; }
</style>
