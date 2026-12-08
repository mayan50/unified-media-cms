<script setup lang="ts">
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getFileCaches, getFileCachePolicy, saveFileCachePolicy } from '../../api/endpoints'
import type { FileCachePage, FileCacheStatus, FileCacheSort, FileCachePolicy, CacheCleanupResult } from '../../api/types'
import { extractApiError } from '../../utils/apiError'
import { cacheBytes } from '../../utils/cache'
import CacheClearDialog from '../../components/cache/CacheClearDialog.vue'
import CacheCleanupFeedback from '../../components/cache/CacheCleanupFeedback.vue'
import MetadataCacheSettingsPanel from '../../components/cache/MetadataCacheSettingsPanel.vue'
import MetadataCacheManagementPanel from '../../components/cache/MetadataCacheManagementPanel.vue'
import LibraryMetadataCachePanel from '../../components/cache/LibraryMetadataCachePanel.vue'
import CapacityCachePanel from '../../components/cache/CapacityCachePanel.vue'
import SettingsSection from '../../components/settings/SettingsSection.vue'

const { t, locale } = useI18n(), route = useRoute(), router = useRouter()
const activeTab = computed(() => ['metadata', 'libraries', 'capacity'].includes(String(route.query.tab)) ? String(route.query.tab) : 'files')
/** 下层缓存记录清理成功后递增，让上面的策略/摘要面板重读连接状态与计数。 */
const metadataRefresh = ref(0)

// ── 文件缓存策略（合并自原独立缓存设置页，免于两页来回跳转） ──
const policyLoading = ref(false), policySaving = ref(false), policyLoaded = ref(false)
const policyError = ref(''), policySaved = ref(false)
const policyReadFailed = ref(false)
const enabled = ref(true), weekly = ref(true), capacityMiB = ref<string | number>(1024)
const baseline = ref<FileCachePolicy | null>(null)
const maxBytes = computed(() => Math.round(Number(capacityMiB.value) * 1024 * 1024))
const validCapacity = computed(() => Number.isSafeInteger(maxBytes.value) && maxBytes.value > 0 && maxBytes.value <= 1024 ** 4)
const policyDirty = computed(() => !!baseline.value && (
  baseline.value.enabled !== enabled.value
  || baseline.value.weeklyCleanupEnabled !== weekly.value
  || baseline.value.maxBytes !== maxBytes.value))

function applyPolicy(policy: FileCachePolicy) {
  baseline.value = policy
  enabled.value = policy.enabled
  weekly.value = policy.weeklyCleanupEnabled
  capacityMiB.value = policy.maxBytes / (1024 * 1024)
}
async function loadPolicy() {
  policyLoading.value = true; policyError.value = ''; policySaved.value = false; policyLoaded.value = false
  policyReadFailed.value = false
  try { applyPolicy((await getFileCachePolicy()).data); policyLoaded.value = true }
  catch (e: unknown) {
    policyReadFailed.value = true
    policyError.value = extractApiError(e, t('cache.loadSettingsFailed')).message
  }
  finally { policyLoading.value = false }
}
async function savePolicy() {
  if (!policyLoaded.value || policySaving.value || !validCapacity.value || !policyDirty.value) return
  policySaving.value = true; policyError.value = ''; policySaved.value = false
  try {
    applyPolicy((await saveFileCachePolicy({ enabled: enabled.value, maxBytes: maxBytes.value, weeklyCleanupEnabled: weekly.value })).data)
    policySaved.value = true
  } catch (e: unknown) { policyError.value = extractApiError(e, t('cache.saveFailed')).message }
  finally { policySaving.value = false }
}

// ── 文件缓存记录 ──
const statuses: FileCacheStatus[] = ['all', 'available', 'inUse', 'pending']
const sorts: FileCacheSort[] = ['recent', 'oldest', 'name', 'size']
function storedSize() { try { return Number(localStorage.getItem('cache.pageSize')) } catch { return 20 } }
const allowedSizes = [20, 50, 100]
const params = computed(() => {
  const q = route.query
  const rawPage = Number(q.page), rawSize = Number(q.size ?? storedSize())
  return {
    search: typeof q.q === 'string' ? q.q.slice(0, 255) : '',
    page: Number.isSafeInteger(rawPage) && rawPage > 0 ? rawPage : 1,
    pageSize: allowedSizes.includes(rawSize) ? rawSize : 20,
    status: statuses.includes(q.status as FileCacheStatus) ? q.status as FileCacheStatus : 'all' as FileCacheStatus,
    sort: sorts.includes(q.sort as FileCacheSort) ? q.sort as FileCacheSort : 'recent' as FileCacheSort,
  }
})
const draftSearch = ref(''), loading = ref(false), error = ref('')
const data = ref<FileCachePage | null>(null), selected = ref<string[]>([])
const clearOpen = ref(false), clearIds = ref<string[] | undefined>(), cleanup = ref<CacheCleanupResult | null>(null)
const inspectedRow = ref<FileCachePage['items'][number] | null>(null)
const copiedName = ref(false)
function cacheFileBadge(name: string): { icon: string; ext: string; tone: string; isImage: boolean } {
  const m = name.match(/\.([a-z0-9]{2,6})(?:[?#].*)?$/i)
  const ext = (m?.[1] || '').toUpperCase()
  if (['JPG', 'JPEG', 'PNG', 'WEBP', 'GIF', 'AVIF'].includes(ext)) return { icon: 'mdi-image-outline', ext, tone: 'is-info', isImage: true }
  if (ext === 'PDF') return { icon: 'mdi-file-pdf-box', ext, tone: 'is-error', isImage: false }
  if (ext === 'EPUB' || ext === 'MOBI' || ext === 'AZW3') return { icon: 'mdi-book-open-variant', ext, tone: 'is-primary', isImage: false }
  if (ext === 'TXT') return { icon: 'mdi-file-document-outline', ext, tone: 'is-success', isImage: false }
  if (['ZIP', 'CBZ', 'RAR', '7Z'].includes(ext)) return { icon: 'mdi-folder-zip-outline', ext, tone: 'is-warning', isImage: false }
  return { icon: 'mdi-cached', ext: ext || 'CACHE', tone: 'is-muted', isImage: false }
}
function relativeAge(ts: number): string {
  if (!ts) return '—'
  const diffSec = Math.max(0, Math.round((Date.now() - ts) / 1000))
  if (diffSec < 60) return `${diffSec} 秒前`
  if (diffSec < 3600) return `${Math.floor(diffSec / 60)} 分钟前`
  if (diffSec < 86400) return `${Math.floor(diffSec / 3600)} 小时前`
  return `${Math.floor(diffSec / 86400)} 天前`
}
async function copyCacheName(value: string) {
  try {
    await navigator.clipboard.writeText(value)
    copiedName.value = true
    setTimeout(() => { copiedName.value = false }, 1800)
  } catch { /* ignore clipboard failure */ }
}
let requestSeq = 0, searchTimer: ReturnType<typeof setTimeout> | undefined
const pages = computed(() => Math.max(1, Math.ceil((data.value?.total ?? 0) / params.value.pageSize)))
const rows = computed(() => data.value?.items ?? [])
const allSelected = computed(() => rows.value.length > 0 && rows.value.every(r => selected.value.includes(r.id)))
const statusOptions = computed(() => statuses.map(value => ({ value, title: t(`cache.filter_${value}`) })))
const sortOptions = computed(() => sorts.map(value => ({ value, title: t(`cache.sort_${value}`) })))
async function update(values: Record<string, string | number | undefined>) {
  await router.replace({ path: route.path, query: { ...route.query, ...values } })
}
function search(value: string | null) {
  draftSearch.value = value ?? ''; clearTimeout(searchTimer)
  searchTimer = setTimeout(() => { void update({ q: draftSearch.value.trim() || undefined, page: 1 }) }, 250)
}
function filter(value: FileCacheStatus) { clearTimeout(searchTimer); void update({ status: value, q: draftSearch.value.trim() || undefined, page: 1 }) }
function globalFilter(value: FileCacheStatus) {
  clearTimeout(searchTimer); draftSearch.value = ''; void update({ status: value, q: undefined, page: 1 })
}
function sort(value: FileCacheSort) {
  clearTimeout(searchTimer); void update({ sort: value, q: draftSearch.value.trim() || undefined, page: 1 })
}
function size(value: number) {
  try { localStorage.setItem('cache.pageSize', String(value)) } catch { /* 偏好存储不可用不影响操作。 */ }
  clearTimeout(searchTimer); void update({ size: value, q: draftSearch.value.trim() || undefined, page: 1 })
}
async function load() {
  const seq = ++requestSeq; loading.value = true; error.value = ''; selected.value = []
  try {
    const response = (await getFileCaches(params.value)).data
    if (seq !== requestSeq) return
    const lastPage = Math.max(1, Math.ceil(response.total / params.value.pageSize))
    if (params.value.page > lastPage) { await update({ page: lastPage }); return }
    data.value = response
  } catch (e: unknown) { if (seq === requestSeq) { data.value = null; error.value = extractApiError(e, t('cache.loadFailed')).message } }
  finally { if (seq === requestSeq) loading.value = false }
}
function toggle(id: string, value: boolean | null) {
  selected.value = value ? [...new Set([...selected.value, id])] : selected.value.filter(v => v !== id)
}
function toggleAll(value: boolean | null) { selected.value = value ? rows.value.map(r => r.id) : [] }
function askClear(ids?: string[]) { clearIds.value = ids ? [...ids] : undefined; clearOpen.value = true }
async function cleared(result: CacheCleanupResult) { cleanup.value = result; selected.value = []; await load() }
function usedAt(value: number) {
  if (!value) return '—'
  return new Date(value).toLocaleString(locale.value === 'zh' ? 'zh-CN' : 'en-US')
}
/** 窄屏把最近使用时间折到文件名下方，用短格式，避免长日期挤掉文件名。 */
function usedAtShort(value: number) {
  if (!value) return '—'
  const date = new Date(value), pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}
/** 折叠 64 位 SHA-256 哈希段，避免缓存文件名刷屏工程串，悬停 title 仍保留原名。 */
function displayCacheName(name: string): string {
  return name.replace(/[0-9a-f]{24,}/gi, m => `${m.slice(0, 8)}…${m.slice(-4)}`)
}
watch(() => [activeTab.value, route.query.q, route.query.page, route.query.size, route.query.status, route.query.sort], () => {
  if (activeTab.value !== 'files') return
  clearTimeout(searchTimer); draftSearch.value = params.value.search; void load()
  if (!policyLoaded.value && !policyLoading.value) void loadPolicy()
}, { immediate: true })
onBeforeUnmount(() => { ++requestSeq; clearTimeout(searchTimer) })
</script>

<template>
  <div class="page-view cache-management">
    <header class="page-toolbar page-heading">
      <div class="page-toolbar-left"><h1>{{ t('cache.managementTitle') }}</h1></div>
      <v-btn v-if="activeTab === 'files'" variant="tonal" prepend-icon="mdi-refresh" :disabled="loading || clearOpen" @click="load">{{ t('common.refresh') }}</v-btn>
    </header>
    <div class="page-body management-body">
      <v-tabs :model-value="activeTab" @update:model-value="router.replace({query:{...route.query,tab:String($event)}})" color="primary" show-arrows class="mb-6 cache-tabs">
        <v-tab value="files">{{ t('cache.files') }}</v-tab>
        <v-tab value="metadata">{{ t('metadataCache.title') }}</v-tab>
        <v-tab value="libraries">{{ t('libraryCache.tab') }}</v-tab>
        <v-tab value="capacity">{{ t('capacityCache.tab') }}</v-tab>
      </v-tabs>

      <template v-if="activeTab === 'metadata'">
        <MetadataCacheSettingsPanel :refresh-key="metadataRefresh" />
        <MetadataCacheManagementPanel @cleared="metadataRefresh++" />
      </template>
      <LibraryMetadataCachePanel v-else-if="activeTab === 'libraries'" />
      <CapacityCachePanel v-else-if="activeTab === 'capacity'" />
      <template v-else>
        <SettingsSection :title="t('cache.filePolicyTitle')" :description="t('cache.fileScope')" class="mb-5" data-testid="file-cache-policy">
          <v-progress-linear v-if="policyLoading" indeterminate color="primary" class="mb-3" />
          <v-alert v-if="policyError" type="error" variant="tonal" density="compact" class="mb-3" role="alert">
            {{ policyError }}
            <template v-if="policyReadFailed" #append><v-btn variant="text" size="small" :disabled="policyLoading" @click="loadPolicy">{{ t('cache.readCurrentSettings') }}</v-btn></template>
          </v-alert>
          <v-alert v-if="policySaved && !policyDirty" type="success" variant="tonal" density="compact" class="mb-3" role="status">{{ t('cache.settingsSaved') }}</v-alert>
          <fieldset :disabled="policyLoading || policySaving || !policyLoaded" class="policy-grid">
            <v-switch v-model="enabled" :label="t('cache.enableFiles')" color="primary" density="compact" hide-details :disabled="policyLoading || policySaving || !policyLoaded" data-testid="file-cache-enabled" />
            <v-switch v-model="weekly" :label="t('cache.weekly')" color="primary" density="compact" hide-details :disabled="policyLoading || policySaving || !policyLoaded" data-testid="file-cache-weekly" />
            <v-text-field v-model="capacityMiB" type="number" :label="t('cache.capacity')" suffix="MiB"
              variant="outlined" density="compact" :disabled="policyLoading || policySaving || !policyLoaded"
              :error-messages="policyLoaded && !validCapacity ? t('cache.capacityInvalid') : []"
              :hint="t('cache.capacityHint')" persistent-hint data-testid="file-cache-capacity" class="capacity-input" />
            <v-btn class="policy-save-btn" color="primary" size="small" :loading="policySaving" :disabled="!policyLoaded || policyLoading || !policyDirty || !validCapacity" @click="savePolicy">
              {{ t(policyError && !policyReadFailed ? 'cache.retrySave' : 'cache.saveSettings') }}
            </v-btn>
          </fieldset>
          <v-alert v-if="policyLoaded && baseline?.enabled && !enabled" type="info" variant="tonal" density="compact" class="mt-3">{{ t('cache.disableHint') }}</v-alert>
        </SettingsSection>

        <div v-if="data" class="cache-stats" data-testid="cache-summary">
          <button class="stat-card" @click="globalFilter('all')">
            <div class="stat-icon is-primary"><v-icon icon="mdi-cached" size="20" /></div>
            <div class="stat-copy">
              <span>{{ t('cache.total') }}</span>
              <strong>{{ data.summary.count }} <small>{{ t('cache.items') }} · {{ cacheBytes(data.summary.byteSize) }}</small></strong>
            </div>
          </button>
          <button class="stat-card" @click="globalFilter('inUse')">
            <div class="stat-icon is-info"><v-icon icon="mdi-lock-outline" size="20" /></div>
            <div class="stat-copy">
              <span>{{ t('cache.inUse') }}</span>
              <strong>{{ data.summary.inUse }} <small>{{ t('cache.inUseHint') }}</small></strong>
            </div>
          </button>
          <button class="stat-card" @click="globalFilter('pending')">
            <div class="stat-icon is-warning"><v-icon icon="mdi-clock-alert-outline" size="20" /></div>
            <div class="stat-copy">
              <span>{{ t('cache.pending') }}</span>
              <strong>{{ data.summary.pending }} <small>{{ t('cache.pendingHint') }}</small></strong>
            </div>
          </button>
        </div>
        <CacheCleanupFeedback :result="cleanup" />
        <section class="records-panel">
          <div class="record-tools">
            <v-text-field :model-value="draftSearch" @update:model-value="search" :label="t('cache.search')" maxlength="255" prepend-inner-icon="mdi-magnify" clearable hide-details density="compact" data-testid="cache-search" />
            <v-select :model-value="params.status" @update:model-value="filter" :items="statusOptions" :label="t('cache.status')" hide-details density="compact" data-testid="cache-status" />
            <v-select :model-value="params.sort" @update:model-value="sort" :items="sortOptions" :label="t('cache.sort')" hide-details density="compact" data-testid="cache-sort" />
            <v-btn variant="outlined" :disabled="loading || !data?.summary.count || clearOpen" @click="askClear()">{{ t('cache.clearAll') }}</v-btn>
          </div>
          <p class="clear-scope" data-testid="cache-clear-scope">{{ t('cache.clearScope') }}</p>
          <div v-if="selected.length" class="selection-bar" data-testid="cache-selection-bar">
            <span>{{ t('cache.selected', { count: selected.length }) }}</span>
            <v-btn size="small" color="primary" prepend-icon="mdi-delete-outline" :disabled="loading || clearOpen" @click="askClear(selected)">{{ t('cache.clearSelected') }}</v-btn>
            <v-btn size="small" variant="text" @click="selected = []">{{ t('cache.cancelSelection') }}</v-btn>
          </div>
          <v-progress-linear v-if="loading" indeterminate color="primary" />
          <v-alert v-if="error" type="error" variant="tonal" class="ma-5" role="alert">{{ error }}<v-btn variant="text" @click="load">{{ t('common.refresh') }}</v-btn></v-alert>
          <div v-else-if="!loading && !rows.length" class="cache-empty">
            <v-icon icon="mdi-cached" size="38" color="primary" /><h2>{{ params.search || params.status !== 'all' ? t('cache.noMatches') : t('cache.empty') }}</h2>
            <p>{{ params.search || params.status !== 'all' ? t('cache.noMatchesHint') : t('cache.emptyHint') }}</p>
          </div>
          <div v-else class="table-scroll" :aria-busy="loading">
            <v-table class="cache-table">
              <thead><tr>
                <th><v-checkbox-btn :model-value="allSelected" :indeterminate="!!selected.length && !allSelected" :disabled="loading || clearOpen" :aria-label="t('cache.selectPage')" @update:model-value="toggleAll" /></th>
                <th>{{ t('cache.fileName') }}</th><th class="col-size">{{ t('cache.size') }}</th><th class="col-used">{{ t('cache.lastUsed') }}</th><th>{{ t('cache.status') }}</th><th>{{ t('common.action') }}</th>
              </tr></thead>
              <tbody><tr v-for="row in rows" :key="row.id" :data-testid="`cache-row-${row.id}`" class="cache-row-clickable" @click="inspectedRow = row">
                <td @click.stop><v-checkbox-btn :model-value="selected.includes(row.id)" :disabled="loading || clearOpen" :aria-label="t('cache.selectFile', { name: row.displayName })" @update:model-value="toggle(row.id, $event)" /></td>
                <td class="file-name" :title="row.displayName"><div class="file-name-inner"><span class="cache-type-icon" :class="cacheFileBadge(row.displayName).tone"><v-icon :icon="cacheFileBadge(row.displayName).icon" size="16" /></span><div class="file-name-stack"><div class="file-name-row"><span class="file-name-text">{{ displayCacheName(row.displayName) }}</span><span class="cache-ext-chip">{{ cacheFileBadge(row.displayName).ext }}</span></div><span class="file-meta-mobile">{{ cacheBytes(row.byteSize) }} · {{ relativeAge(row.lastUsedAt) }}</span></div></div></td>
                <td class="col-size">{{ cacheBytes(row.byteSize) }}</td><td class="col-used" :title="usedAt(row.lastUsedAt)">{{ relativeAge(row.lastUsedAt) }}</td>
                <td><v-chip :color="row.invalidated ? 'warning' : row.inUse ? 'primary' : 'success'" size="small" variant="tonal">{{ t(row.invalidated ? 'cache.pending' : row.inUse ? 'cache.inUse' : 'cache.available') }}</v-chip></td>
                <td @click.stop><div class="d-flex align-center ga-1"><v-btn icon="mdi-eye-outline" variant="text" size="x-small" aria-label="查看详情" title="查看详情" @click="inspectedRow = row" /><v-btn variant="text" size="small" :disabled="loading || clearOpen" :aria-label="t('cache.clearFile', { name: row.displayName })" @click="askClear([row.id])">{{ t('cache.clearOne') }}</v-btn></div></td>
              </tr></tbody>
            </v-table>
          </div>
          <footer v-if="(data?.total ?? 0) > 0" class="records-footer">
            <span>{{ t('cache.matchingTotal', { count: data?.total ?? 0 }) }}</span>
            <v-select :model-value="params.pageSize" @update:model-value="size" :items="allowedSizes" :label="t('cache.pageSize')" hide-details density="compact" data-testid="cache-page-size" />
            <v-pagination v-if="pages > 1" :model-value="params.page" @update:model-value="update({ page: $event })" :length="pages" :total-visible="3" density="compact" :disabled="loading" />
          </footer>
        </section>
        <p class="scope-note"><v-icon icon="mdi-shield-check-outline" size="16" />{{ t('cache.clearProtection') }}</p>
      </template>
    </div>
    <CacheClearDialog v-model="clearOpen" :ids="clearIds" @cleared="cleared" />

    <!-- 文件缓存条目详情弹窗 -->
    <v-dialog :model-value="!!inspectedRow" max-width="560" @update:model-value="v => { if (!v) inspectedRow = null }">
      <v-card v-if="inspectedRow">
        <v-card-title class="d-flex align-center ga-2">
          <v-icon :icon="cacheFileBadge(inspectedRow.displayName).icon" color="primary" size="20" />
          <span>缓存文件详情</span>
          <v-spacer />
          <v-btn icon="mdi-close" size="small" variant="text" @click="inspectedRow = null" />
        </v-card-title>
        <v-card-text>
          <div class="cache-detail-grid">
            <div class="cache-detail-item full">
              <span class="cache-detail-k">完整名称 / 标识</span>
              <div class="d-flex align-center ga-2">
                <code class="cache-detail-mono">{{ inspectedRow.displayName }}</code>
                <v-btn size="x-small" variant="tonal" :prepend-icon="copiedName ? 'mdi-check' : 'mdi-content-copy'" @click="copyCacheName(inspectedRow.displayName)">
                  {{ copiedName ? '已复制' : '复制' }}
                </v-btn>
              </div>
            </div>
            <div class="cache-detail-item">
              <span class="cache-detail-k">推断类型</span>
              <strong>{{ cacheFileBadge(inspectedRow.displayName).ext }}</strong>
            </div>
            <div class="cache-detail-item">
              <span class="cache-detail-k">占用体积</span>
              <strong>{{ cacheBytes(inspectedRow.byteSize) }} ({{ inspectedRow.byteSize.toLocaleString() }} B)</strong>
            </div>
            <div class="cache-detail-item">
              <span class="cache-detail-k">最近使用</span>
              <strong>{{ usedAt(inspectedRow.lastUsedAt) }}（{{ relativeAge(inspectedRow.lastUsedAt) }}）</strong>
            </div>
            <div class="cache-detail-item">
              <span class="cache-detail-k">当前状态</span>
              <v-chip :color="inspectedRow.invalidated ? 'warning' : inspectedRow.inUse ? 'primary' : 'success'" size="small" variant="tonal">
                {{ t(inspectedRow.invalidated ? 'cache.pending' : inspectedRow.inUse ? 'cache.inUse' : 'cache.available') }}
              </v-chip>
            </div>
          </div>
          <v-alert v-if="cacheFileBadge(inspectedRow.displayName).isImage" type="info" variant="tonal" density="compact" class="mt-4">
            当前文件缓存仅保存元信息索引，暂未开放原始缓存二进制直读预览接口；清理后会在下次浏览时自动重建。
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="inspectedRow = null">{{ t('common.close') }}</v-btn>
          <v-btn color="error" variant="tonal" prepend-icon="mdi-delete-outline" :disabled="inspectedRow.inUse" @click="const id = inspectedRow.id; inspectedRow = null; askClear([id])">
            {{ t('cache.clearOne') }}
          </v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.management-body { width:100%; padding-bottom: 24px; }
/* 页签归入与标题、内容面板同一条内容列：不再用 max-width:100% 撑满滚动区。 */
.cache-tabs { max-width: var(--settings-content-width, 1440px); }
.policy-grid { border: 0; padding: 0; margin: 0; display: grid; grid-template-columns: auto auto minmax(180px, 240px) auto; align-items: start; gap: 12px 24px; }
.policy-save-btn { margin-top: 6px; justify-self: start; }
.scope-note { color: rgba(var(--v-theme-on-surface), .65); line-height: 1.7; margin: 18px 0 8px; font-size: 13px; display: flex; gap: 8px; align-items: start; }
.cache-stats { display: grid; grid-template-columns: repeat(3, 1fr); gap: 14px; margin-bottom: 18px; }
.stat-card { text-align: left; border: 1px solid rgb(var(--v-theme-border-color)); border-radius: 14px; padding: 14px 16px; background: rgb(var(--v-theme-surface)); display: flex; align-items: center; gap: 12px; cursor: pointer; transition: border-color .15s, transform .15s; }
.stat-card:hover { border-color: rgba(var(--v-theme-primary), .55); transform: translateY(-1px); }
.stat-icon { width: 40px; height: 40px; border-radius: 11px; display: grid; place-items: center; flex-shrink: 0; }
.stat-icon.is-primary { background: rgba(var(--v-theme-primary), .14); color: rgb(var(--v-theme-primary)); }
.stat-icon.is-info { background: rgba(var(--v-theme-info), .14); color: rgb(var(--v-theme-info)); }
.stat-icon.is-warning { background: rgba(var(--v-theme-warning), .14); color: rgb(var(--v-theme-warning)); }
.stat-copy { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.stat-copy span { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); }
.stat-copy strong { font-size: 19px; font-weight: 700; font-variant-numeric: tabular-nums; }
.stat-copy small { font-size: 12px; font-weight: 400; color: rgb(var(--v-theme-on-surface-variant)); }
.cache-row-clickable { cursor: pointer; }
.cache-type-icon { width: 28px; height: 28px; border-radius: 7px; display: grid; place-items: center; flex-shrink: 0; }
.cache-type-icon.is-primary { background: rgba(var(--v-theme-primary), .14); color: rgb(var(--v-theme-primary)); }
.cache-type-icon.is-info { background: rgba(var(--v-theme-info), .14); color: rgb(var(--v-theme-info)); }
.cache-type-icon.is-success { background: rgba(var(--v-theme-success), .14); color: rgb(var(--v-theme-success)); }
.cache-type-icon.is-warning { background: rgba(var(--v-theme-warning), .14); color: rgb(var(--v-theme-warning)); }
.cache-type-icon.is-error { background: rgba(var(--v-theme-error), .14); color: rgb(var(--v-theme-error)); }
.cache-type-icon.is-muted { background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant)); }
.file-name-row { display: flex; align-items: center; gap: 8px; min-width: 0; }
.cache-ext-chip { font-size: 10px; font-weight: 600; padding: 1px 6px; border-radius: 4px; background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant)); flex-shrink: 0; }
.cache-detail-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px 18px; }
.cache-detail-item { display: flex; flex-direction: column; align-items: flex-start; gap: 4px; font-size: 13px; }
.cache-detail-item.full { grid-column: 1 / -1; align-items: stretch; }
.cache-detail-k { font-size: 11.5px; color: rgb(var(--v-theme-on-surface-variant)); }
.cache-detail-mono { font-family: var(--font-mono, monospace); font-size: 12px; overflow-wrap: anywhere; flex: 1; padding: 6px 10px; border-radius: 8px; background: rgb(var(--v-theme-surface-variant)); }
.records-panel { margin-top: 18px; border: 1px solid rgba(var(--v-border-color), .4); border-radius: 14px; background: rgb(var(--v-theme-surface)); overflow: hidden; }
.record-tools { display: grid; grid-template-columns: minmax(160px, 1fr) 150px 160px auto; align-items: center; gap: 10px; padding: 16px 18px; }
.clear-scope { margin: 0; padding: 0 18px 12px; font-size: 12px; line-height: 1.5; color: rgba(var(--v-theme-on-surface), .6); }
.selection-bar { display: flex; align-items: center; gap: 14px; padding: 10px 18px; background: rgba(var(--v-theme-primary), .08); }
.table-scroll { overflow-x: auto; max-width: 100%; } .cache-table { width: 100%; }
.cache-table :deep(table) { width: 100%; table-layout: fixed; }
.cache-table :deep(th:first-child) { width: 48px; }
.cache-table :deep(th:nth-child(3)) { width: 108px; }
.cache-table :deep(th:nth-child(4)) { width: 116px; }
.cache-table :deep(th:nth-child(5)) { width: 96px; }
.cache-table :deep(th:nth-child(6)) { width: 112px; }
.cache-table :deep(td.col-size), .cache-table :deep(td.col-used) { white-space: nowrap; }
.file-name-inner { display: flex; align-items: center; gap: 8px; min-width: 0; width: 100%; }
.file-name-stack { display: flex; flex-direction: column; min-width: 0; flex: 1; }
.file-name-text { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-meta-mobile { display: none; font-size: 11px; line-height: 1.4; color: rgba(var(--v-theme-on-surface), .6); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.records-footer { display: flex; align-items: center; justify-content: end; gap: 16px; padding: 14px 18px; border-top: 1px solid rgba(var(--v-border-color), .4); }
.records-footer > span { margin-right: auto; font-size: 13px; color: rgba(var(--v-theme-on-surface), .65); }
.records-footer :deep(.v-select) { flex: 0 0 100px; }
.cache-empty { padding: 48px 20px; text-align: center; } .cache-empty h2 { font-size: 16px; margin: 12px 0 6px; } .cache-empty p { color: rgba(var(--v-theme-on-surface), .65); font-size: 13px; }
@media (max-width: 850px) { .policy-grid { grid-template-columns: 1fr 1fr; } .capacity-input { grid-column: 1 / -1; max-width: 260px; } .record-tools { grid-template-columns: 1fr 1fr; } .cache-stats { gap: 10px; } .stat-card { padding: 14px; } }
@media (max-width: 600px) { .management-body { padding: 14px 12px; } .policy-grid { grid-template-columns: 1fr; gap: 8px; } .cache-stats { grid-template-columns: 1fr; } .stat-card { display: grid; grid-template-columns: 1fr auto; align-items: center; } .stat-card span:last-child { grid-column: 1 / -1; } .record-tools { padding: 12px; } .record-tools :deep(.v-text-field) { grid-column: 1 / -1; } .clear-scope { padding: 0 12px 10px; } .col-size, .col-used { display: none; } .file-meta-mobile { display: block; } .cache-table :deep(th), .cache-table :deep(td) { padding: 0 6px !important; } .cache-table :deep(th:first-child) { width: 38px; } .cache-table :deep(th:nth-child(5)) { width: 74px; } .cache-table :deep(th:nth-child(6)) { width: 56px; } .records-footer { gap: 10px; flex-wrap: wrap; padding: 12px; } .records-footer :deep(.v-pagination) { width: 100%; } .selection-bar { flex-wrap: wrap; gap: 8px; } }
</style>
