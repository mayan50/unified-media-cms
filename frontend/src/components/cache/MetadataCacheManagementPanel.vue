<script setup lang="ts">
import { computed, ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { getMetadataCaches, getOrganizerCapabilities } from '../../api/endpoints'
import type { MetadataCachePage, CacheCleanupResult } from '../../api/types'
import { extractApiError } from '../../utils/apiError'
import { cacheBytes } from '../../utils/cache'
import CacheClearDialog from './CacheClearDialog.vue'
import CacheCleanupFeedback from './CacheCleanupFeedback.vue'
import MetadataCacheDiagnosisDialog from './MetadataCacheDiagnosisDialog.vue'
const { t, te, locale } = useI18n(), route = useRoute(), router = useRouter()
const emit = defineEmits<{ cleared: [CacheCleanupResult] }>()
const data = ref<MetadataCachePage | null>(null), loading = ref(false), error = ref(''), searchText = ref('')
const installedSourceNames = ref<Record<string, string>>({})
const selected = ref<string[]>([]), clearIds = ref<string[] | undefined>(), clearSource = ref<string | undefined>(), clearOpen = ref(false), result = ref<CacheCleanupResult | null>(null)
/** 清理入口必须说清范围：所选条目、当前来源，还是全库。 */
const clearScopeLabel = computed(() => {
  if (selected.value.length) return t('metadataCache.clearSelectedScope', { count: selected.value.length })
  if (params.value.source) return t('metadataCache.clearSource', { source: sourceLabel(params.value.source) })
  return t('metadataCache.clearAll')
})
const diagnosisId = ref<string | undefined>(), diagnosisOpen = ref(false)
let seq = 0, timer: ReturnType<typeof setTimeout> | undefined
function storedSize() { try { return Number(localStorage.getItem('metadataCache.pageSize')) } catch { return 20 } }
const params = computed(() => {
  const q = route.query, page = Number(q.mp), size = Number(q.ms ?? storedSize())
  return { search: typeof q.mq === 'string' ? q.mq.slice(0,255) : '', kind: ['search','detail'].includes(String(q.mk)) ? String(q.mk) : 'all',
    source: typeof q.msrc === 'string' ? q.msrc.slice(0,64) : '',
    sort: ['recent','oldest','name'].includes(String(q.mo)) ? String(q.mo) : 'recent', page: Number.isSafeInteger(page) && page > 0 ? page : 1, pageSize: [20,50,100].includes(size) ? size : 20 }
})
const pages = computed(() => Math.max(1, Math.ceil((data.value?.total ?? 0) / params.value.pageSize)))
const allSelected = computed(() => !!data.value?.items.length && data.value.items.every(row => selected.value.includes(row.id)))
const kindOptions = computed(() => ['all','search','detail'].map(value => ({ value, title: t(`metadataCache.kind_${value}`) })))
const sortOptions = computed(() => ['recent','oldest','name'].map(value => ({ value, title: t(`metadataCache.sort_${value}`) })))
function sourceLabel(value: string) {
  if (installedSourceNames.value[value]) return installedSourceNames.value[value]
  const key = `metadataCache.source_${value}`
  return te(key) ? t(key) : value
}
onMounted(() => {
  void getOrganizerCapabilities().then(({ data: caps }) => {
    const map: Record<string, string> = {}
    for (const cap of caps ?? []) {
      if (cap.group && cap.group !== 'metadata') continue
      const suffix = cap.id.split('.').pop()
      if (suffix && cap.name) map[suffix] = cap.name
    }
    installedSourceNames.value = map
  }).catch(() => { /* 非必要展示名称，失败时回退词条或原始标识 */ })
})
const sourceOptions = computed(() => [{ value: '', title: t('metadataCache.source_all') }, ...(data.value?.sources ?? []).map(value => ({ value, title: sourceLabel(value) }))])
async function update(value: Record<string,string | number | undefined>) { await router.replace({ query: { ...route.query, tab: 'metadata', ...value } }) }
function search(value: string | null) { searchText.value = value ?? ''; clearTimeout(timer); timer = setTimeout(() => { void update({mq: searchText.value.trim() || undefined, mp: 1}) }, 250) }
function filter(value: Record<string,string | number | undefined>) { clearTimeout(timer); void update({...value, mq: searchText.value.trim() || undefined, mp: 1}) }
function size(value: number) { try { localStorage.setItem('metadataCache.pageSize', String(value)) } catch { /* 非必要偏好。 */ } filter({ms:value}) }
async function load() {
  const current = ++seq; loading.value = true; error.value = ''; selected.value = []
  try {
    const response = (await getMetadataCaches(params.value)).data
    if (seq !== current) return
    const lastPage = Math.max(1, Math.ceil(response.total / params.value.pageSize))
    if (params.value.page > lastPage) { await update({mp:lastPage}); return }
    data.value = response
  } catch(e:unknown) { if (seq === current) { data.value = null; error.value = extractApiError(e,t('metadataCache.loadFailed')).message } }
  finally { if (seq === current) loading.value = false }
}
function choose(id: string, yes: boolean | null) { selected.value = yes ? [...new Set([...selected.value,id])] : selected.value.filter(v=>v!==id) }
function ask(ids?:string[]) { clearIds.value = ids ? [...ids] : undefined; clearSource.value = ids ? undefined : (params.value.source || undefined); clearOpen.value = true }
function diagnose(id:string) { diagnosisId.value = id; diagnosisOpen.value = true }
async function cleared(value:CacheCleanupResult) { result.value = value; await load(); emit('cleared', value) }
function time(value:number) { return new Date(value).toLocaleString(locale.value === 'zh' ? 'zh-CN':'en-US') }
watch(params, () => { clearTimeout(timer); searchText.value = params.value.search; void load() }, {immediate:true})
onBeforeUnmount(() => { ++seq; clearTimeout(timer) })
</script>
<template>
  <div class="metadata-management" data-testid="metadata-cache-management">
    <section class="intro"><h2 class="text-h6">{{ t('metadataCache.recordsTitle') }}</h2><p>{{ t('metadataCache.managementIntro') }}</p></section>
    <v-alert v-if="data && data.connectionStatus !== 'available'" type="info" variant="tonal" class="mb-4">{{ t(`metadataCache.connection_${data.connectionStatus}`) }}</v-alert>
    <CacheCleanupFeedback :result="result" kind="metadata" class="mb-4" />
    <section class="records">
      <div class="tools">
        <v-text-field :model-value="searchText" @update:model-value="search" :label="t('metadataCache.search')" maxlength="255" clearable hide-details data-testid="metadata-cache-search" />
        <v-select :model-value="params.kind" :items="kindOptions" @update:model-value="filter({mk:$event})" :label="t('metadataCache.kind')" hide-details />
        <v-select :model-value="params.source" :items="sourceOptions" @update:model-value="filter({msrc:$event || undefined})" :label="t('metadataCache.sourceFilter')" hide-details data-testid="metadata-cache-source-filter" />
        <v-select :model-value="params.sort" :items="sortOptions" @update:model-value="filter({mo:$event})" :label="t('cache.sort')" hide-details />
        <v-btn variant="outlined" data-testid="metadata-cache-clear-all" :disabled="loading || clearOpen || data?.connectionStatus !== 'available'" @click="selected.length ? ask(selected) : ask()">{{ clearScopeLabel }}</v-btn>
        <v-btn variant="tonal" :disabled="loading || clearOpen" @click="load">{{ t('common.refresh') }}</v-btn>
      </div>
      <div v-if="selected.length" class="selected" data-testid="metadata-cache-selection"><span>{{ t('cache.selected',{count:selected.length}) }}</span><v-btn variant="text" @click="selected=[]">{{ t('cache.cancelSelection') }}</v-btn></div>
      <v-progress-linear v-if="loading" indeterminate color="primary" />
      <v-alert v-if="error" type="error" variant="tonal" class="ma-4">{{ error }}<v-btn variant="text" @click="load">{{ t('common.refresh') }}</v-btn></v-alert>
      <div v-else-if="!loading && data?.connectionStatus === 'available' && !data.items.length" class="empty"><v-icon icon="mdi-database-outline" size="36" /><h2>{{ t('metadataCache.empty') }}</h2><p>{{ t('metadataCache.emptyHint') }}</p></div>
      <div v-else-if="data?.connectionStatus === 'available'" class="scroll"><v-table>
        <thead><tr><th><v-checkbox-btn :model-value="allSelected" :indeterminate="!!selected.length && !allSelected" :aria-label="t('cache.selectPage')" :disabled="loading || clearOpen" @update:model-value="selected=$event ? (data?.items.map(r=>r.id) ?? []) : []" /></th><th>{{ t('metadataCache.name') }}</th><th>{{ t('metadataCache.source') }}</th><th>{{ t('metadataCache.kind') }}</th><th>{{ t('cache.size') }}</th><th>{{ t('metadataCache.expires') }}</th><th>{{ t('common.action') }}</th></tr></thead>
        <tbody><tr v-for="row in data?.items" :key="row.id" style="cursor:pointer" @click="diagnose(row.id)"><td @click.stop><v-checkbox-btn :model-value="selected.includes(row.id)" :aria-label="t('cache.selectFile',{name:row.label})" :disabled="loading || clearOpen" @update:model-value="choose(row.id,$event)" /></td><td class="name">{{ row.label }}</td><td>{{ sourceLabel(row.source) }}</td><td><v-chip size="small" color="primary">{{ t(`metadataCache.kind_${row.kind}`) }}</v-chip></td><td>{{ cacheBytes(row.byteSize) }}</td><td>{{ time(row.expiresAt) }}</td><td @click.stop><v-btn variant="text" size="small" prepend-icon="mdi-eye-outline" :disabled="loading || clearOpen" @click="diagnose(row.id)">详情</v-btn><v-btn variant="text" size="small" :aria-label="t('cache.clearFile',{name:row.label})" :disabled="loading || clearOpen" @click="ask([row.id])">{{ t('cache.clearOne') }}</v-btn></td></tr></tbody>
      </v-table></div>
      <footer v-if="!loading && !error && data?.connectionStatus === 'available'"><span>{{ t('cache.matchingTotal',{count:data.total}) }}</span><v-select :model-value="params.pageSize" :items="[20,50,100]" @update:model-value="size" :label="t('cache.pageSize')" hide-details density="compact" /><v-pagination v-if="pages > 1" :model-value="params.page" @update:model-value="update({mp:$event})" :length="pages" :total-visible="3" density="compact" :disabled="loading" /></footer>
    </section>
    <p class="protection">{{ t('metadataCache.protection') }}</p>
    <CacheClearDialog v-model="clearOpen" :ids="clearIds" :source="clearSource" :source-name="clearSource ? sourceLabel(clearSource) : undefined" kind="metadata" @cleared="cleared" />
    <MetadataCacheDiagnosisDialog v-model="diagnosisOpen" :id="diagnosisId" />
  </div>
</template>
<style scoped>
.intro { margin-bottom:24px; } h1 { font-size:26px; margin-bottom:10px; } p { color:rgba(var(--v-theme-on-surface),.65); line-height:1.7; }
.records { border:1px solid rgba(var(--v-border-color),.4); border-radius:16px; background:rgb(var(--v-theme-surface)); overflow:hidden; }
.tools { display:flex; flex-wrap:wrap; gap:10px; padding:16px 20px; align-items:center; }
.tools > :deep(.v-text-field) { flex:1 1 200px; min-width:180px; }
.tools > :deep(.v-select) { flex:0 1 148px; min-width:128px; }
.selected { display:flex; gap:12px; align-items:center; padding:12px 20px; background:rgba(var(--v-theme-primary),.08); }
.scroll { overflow-x:auto; } .scroll :deep(table) { min-width:800px; } .name { max-width:280px; overflow-wrap:anywhere; }
.empty { text-align:center; padding:48px 20px; } .empty h2 { font-size:18px; margin:14px 0; } footer { display:flex; align-items:center; gap:16px; padding:16px; } footer span { margin-right:auto; } footer :deep(.v-select) { flex:0 0 100px; } .protection { margin-top:18px; font-size:13px; }
@media(max-width:600px) { .tools { padding:12px; } .tools > :deep(.v-text-field), .tools > :deep(.v-select) { flex:1 1 100%; min-width:0; } footer { flex-wrap:wrap; } footer :deep(.v-pagination) { width:100%; } .selected { flex-wrap:wrap; } }
</style>
