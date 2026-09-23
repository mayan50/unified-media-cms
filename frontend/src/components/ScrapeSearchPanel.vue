<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { scrapeSearch, scrapeSources, scrapeApply, scrapeResume } from '@/api/endpoints'
import type { ScrapeSource, ScrapeSearchResult } from '@/api/types'
import { useToast } from '@/composables/useToast'

const { t } = useI18n()

const props = defineProps<{
  taskId: string | undefined
  assetId: string | undefined
  /** Pre-filled title */
  assetTitle?: string
  /** Pre-filled author string */
  authorStr?: string
  /** Current task status — used to decide if resume is needed after apply */
  taskStatus?: string
  lastCompletedNode?: string | null
  scrapeStatus?: string
}>()

const emit = defineEmits<{
  /** Emitted after a search result is applied and task data should be reloaded */
  applied: []
}>()

const { toast } = useToast()

// === Search state ===
const dialog = defineModel<boolean>('show', { default: false })
const searchSources = ref<ScrapeSource[]>([])
const selectedSource = ref('')
const searchForm = ref<Record<string, string>>({})
const searchFields = ref<ScrapeSource['searchFields']>([])
const searchResults = ref<ScrapeSearchResult[]>([])
const searchLoading = ref(false)
const searchError = ref('')

// === Arbitration state ===
const arbitrationDialog = defineModel<boolean>('showArbitration', { default: false })
const arbitrationCandidates = ref<ScrapeSearchResult[]>([])
const arbitrationLoading = ref(false)

// === Search methods ===

async function onOpen() {
  searchResults.value = []
  searchError.value = ''
  if (searchSources.value.length === 0) {
    try {
      const { data } = await scrapeSources('Book')
      searchSources.value = data || []
    } catch { searchSources.value = [] }
  }
  if (searchSources.value.length > 0 && !selectedSource.value) {
    selectSearchSource(searchSources.value[0].source)
  }
  // Pre-fill title
  if (props.assetTitle) {
    searchForm.value.title = props.assetTitle
  }
  // Pre-fill author
  if (props.authorStr) {
    searchForm.value.author = props.authorStr
  }
}

function selectSearchSource(source: string) {
  selectedSource.value = source
  const src = searchSources.value.find(s => s.source === source)
  searchFields.value = src?.searchFields || []
  const newForm: Record<string, string> = {}
  for (const f of searchFields.value) {
    newForm[f.key] = searchForm.value[f.key] || ''
  }
  if (props.assetTitle && newForm.title === undefined) newForm.title = props.assetTitle
  searchForm.value = newForm
}

async function doSearch() {
  if (!selectedSource.value) return
  searchLoading.value = true
  searchError.value = ''
  searchResults.value = []
  try {
    const { data } = await scrapeSearch({
      source: selectedSource.value,
      mediaType: 'Book',
      ...searchForm.value,
    })
    searchResults.value = data || []
    if (searchResults.value.length === 0) {
      searchError.value = t('scrape.noResults')
    }
  } catch (e: any) {
    searchError.value = e?.response?.data?.message || e?.response?.data?.error || t('scrape.searchFailed')
  } finally {
    searchLoading.value = false
  }
}

async function applySearchResult(result: ScrapeSearchResult) {
  if (!props.assetId) return
  try {
    await scrapeApply(props.assetId, props.taskId || undefined, result)
    toast.success(t('scrape.resultsApplied'))
    dialog.value = false
    emit('applied')
    // If task needs resume (downstream DataWriterNode), trigger it
    if (props.taskId && (props.taskStatus === 'PENDING_ARBITRATION' || props.lastCompletedNode)) {
      await doResume()
    }
  } catch {
    toast.error(t('scrape.applyFailed'))
  }
}

// === Arbitration methods ===

async function onArbitrationOpen() {
  arbitrationCandidates.value = []
  arbitrationLoading.value = true
  try {
    // 加载搜索源（复用搜索面板的 searchSources）
    if (searchSources.value.length === 0) {
      try {
        const { data } = await scrapeSources('Book')
        searchSources.value = data || []
      } catch { searchSources.value = [] }
    }
    if (searchSources.value.length === 0) {
      arbitrationLoading.value = false
      return
    }
    // 用第一个搜索源 + 资产标题自动搜索
    const source = searchSources.value[0]
    selectedSource.value = source.source
    const searchParams: Record<string, unknown> = {
      source: source.source,
      mediaType: 'Book',
    }
    if (props.assetTitle) searchParams.title = props.assetTitle
    if (props.authorStr) searchParams.author = props.authorStr
    const { data } = await scrapeSearch(searchParams)
    arbitrationCandidates.value = data || []
  } catch {
    arbitrationCandidates.value = []
  } finally {
    arbitrationLoading.value = false
  }
}

async function selectArbitrationCandidate(candidate: ScrapeSearchResult) {
  if (!props.assetId) return
  try {
    const result = candidate.result || candidate
    await scrapeApply(props.assetId, props.taskId || undefined, result)
    toast.success(t('scrape.candidateSelected'))
    arbitrationDialog.value = false
    emit('applied')
    if (props.taskId) await doResume()
  } catch {
    toast.error(t('scrape.selectFailed'))
  }
}

async function doResume() {
  if (!props.taskId) return
  try {
    await scrapeResume(props.taskId)
    toast.success(t('scrape.taskResumed'))
  } catch {
    toast.error(t('scrape.resumeFailed'))
  }
}

/** 跳过仲裁，不补任何元数据，任务继续往后跑 */
async function skipArbitration() {
  if (!props.taskId) return
  try {
    await scrapeResume(props.taskId, 'skip')
    toast.success(t('scrape.arbitrationSkipped'))
    arbitrationDialog.value = false
    emit('applied')
  } catch {
    toast.error(t('scrape.resumeFailed'))
  }
}

/** 让 AI 处理元数据，交由引擎异步执行 LLM 节点 */
async function letAiHandle() {
  if (!props.taskId) return
  try {
    await scrapeResume(props.taskId, 'ai')
    toast.success(t('scrape.letAiHandleSubmitted'))
    arbitrationDialog.value = false
    emit('applied')
  } catch {
    toast.error(t('scrape.resumeFailed'))
  }
}

/** 搜索无结果时，尝试 AI 分析 */
function onTryAi() {
  dialog.value = false
  if (props.taskId) {
    // 任务场景：走 pipeline resume
    letAiHandle()
  } else {
    // 资产详情场景：无关联任务，无法触发 AI 全文分析
    toast.warning(t('scrape.aiAnalyzeNeedsTask'))
  }
}

// Load arbitration candidates when dialog opens
watch(arbitrationDialog, (val) => {
  if (val) onArbitrationOpen()
})

// Load search sources when dialog opens
watch(dialog, (val) => { if (val) onOpen() })

// Expose for parent to trigger arbitration load
defineExpose({ onArbitrationOpen })
</script>

<template>
  <!-- Search Panel Dialog -->
  <v-dialog v-model="dialog" max-width="640" scrollable>
    <v-card>
      <v-card-title>
        <v-icon icon="mdi-magnify" class="mr-2" />{{ t('scrape.searchMetadata') }}
      </v-card-title>
      <v-card-text class="pa-4">
        <!-- Source selector -->
        <v-select v-model="selectedSource" :items="searchSources.map(s => ({ title: s.label, value: s.source }))"
          :label="t('scrape.searchSource')" density="compact" hide-details class="mb-4"
          @update:model-value="selectSearchSource($event)" />

        <!-- Dynamic search form -->
        <div v-for="field in searchFields" :key="field.key" class="mb-3">
          <v-text-field v-model="searchForm[field.key]" :label="field.label"
            :placeholder="field.placeholder" :required="field.required"
            density="compact" hide-details />
        </div>

        <v-btn color="primary" block :loading="searchLoading" @click="doSearch"
          :disabled="!selectedSource" class="mb-4">
          <v-icon icon="mdi-magnify" class="mr-1" />{{ t('common.search') }}
        </v-btn>

        <div v-if="searchError" class="text-center text-error text-caption mb-3">{{ searchError }}</div>

        <!-- No results hint: try AI -->
        <div v-if="!searchLoading && searchResults.length === 0 && selectedSource && searchForm.title" class="text-center py-4">
          <div class="text-disabled text-caption mb-2">{{ t('scrape.noResultsHint') }}</div>
          <v-btn variant="tonal" color="warning" size="small" @click="onTryAi">
            <v-icon icon="mdi-brain" class="mr-1" />{{ t('scrape.tryAiAnalyze') }}
          </v-btn>
        </div>

        <!-- Search results -->
        <div v-if="searchResults.length" class="search-results">
          <div v-for="(r, idx) in searchResults" :key="idx" class="search-result-card" @click="applySearchResult(r)">
            <div class="search-result-info">
              <div class="search-result-title">{{ r.assetDraft?.title || r.title || '-' }}</div>
              <div v-if="r.assetDraft?.summary" class="search-result-summary">{{ r.assetDraft.summary.substring(0, 100) }}{{ r.assetDraft.summary.length > 100 ? '...' : '' }}</div>
              <div class="search-result-meta">
                <span v-if="r.source" class="search-result-source">{{ r.source }}</span>
                <span v-if="r.externalId" class="search-result-extid">ID: {{ r.externalId }}</span>
              </div>
              <div v-if="r.assetDraft?.pendingTagNames?.length" class="search-result-tags">
                <span v-for="tag in [...r.assetDraft.pendingTagNames].slice(0, 5)" :key="tag" class="search-result-tag">{{ tag }}</span>
              </div>
            </div>
            <v-btn size="small" variant="tonal" color="primary" @click.stop="applySearchResult(r)">{{ t('scrape.apply') }}</v-btn>
          </div>
        </div>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn variant="text" @click="dialog = false">{{ t('common.close') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>

  <!-- Arbitration Panel Dialog -->
  <v-dialog v-model="arbitrationDialog" max-width="720" scrollable>
    <v-card>
      <v-card-title>
        <v-icon icon="mdi-gavel" class="mr-2" />{{ t('workshop.selectResult') }}
        <span v-if="assetTitle" class="text-body-2 text-disabled ml-2">「{{ assetTitle }}」</span>
      </v-card-title>
      <v-card-text class="pa-4">
        <v-progress-linear v-if="arbitrationLoading" indeterminate color="primary" class="mb-3" />

        <!-- Source selector -->
        <v-select v-model="selectedSource" :items="searchSources.map(s => ({ title: s.label, value: s.source }))"
          :label="t('scrape.searchSource')" density="compact" hide-details class="mb-4"
          @update:model-value="selectSearchSource($event)" />

        <!-- Dynamic search form -->
        <div v-for="field in searchFields" :key="field.key" class="mb-3">
          <v-text-field v-model="searchForm[field.key]" :label="field.label"
            :placeholder="field.placeholder" :required="field.required"
            density="compact" hide-details />
        </div>

        <v-btn color="primary" block :loading="arbitrationLoading" @click="onArbitrationOpen()"
          :disabled="!selectedSource" class="mb-4">
          <v-icon icon="mdi-magnify" class="mr-1" />{{ t('common.search') }}
        </v-btn>

        <div v-if="arbitrationCandidates.length === 0 && !arbitrationLoading" class="text-center text-disabled py-6">
          {{ t('scrape.noCandidates') }}
        </div>

        <div v-if="arbitrationCandidates.length" class="search-results">
          <div v-for="(c, idx) in arbitrationCandidates" :key="idx" class="search-result-card">
            <div class="search-result-info">
              <div class="search-result-title">{{ c.assetDraft?.title || c.title || '-' }}</div>
              <div v-if="c.assetDraft?.summary" class="search-result-summary">{{ c.assetDraft.summary.substring(0, 120) }}{{ c.assetDraft.summary.length > 120 ? '...' : '' }}</div>
              <div class="search-result-meta">
                <span v-if="c.source" class="search-result-source">{{ c.source }}</span>
                <span v-if="c.externalId" class="search-result-extid">ID: {{ c.externalId }}</span>
              </div>
              <div v-if="c.assetDraft?.pendingTagNames?.length" class="search-result-tags">
                <span v-for="tag in [...c.assetDraft.pendingTagNames].slice(0, 5)" :key="tag" class="search-result-tag">{{ tag }}</span>
              </div>
            </div>
            <v-btn size="small" variant="tonal" color="success" @click="selectArbitrationCandidate(c)">{{ t('scrape.selectThis') }}</v-btn>
          </div>
        </div>
      </v-card-text>
      <v-card-actions>
        <v-btn variant="text" @click="skipArbitration">{{ t('scrape.skipArbitration') }}</v-btn>
        <v-btn variant="text" color="warning" @click="letAiHandle">{{ t('scrape.letAiHandle') }}</v-btn>
        <v-spacer />
        <v-btn variant="text" @click="arbitrationDialog = false">{{ t('common.close') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.search-results { display: flex; flex-direction: column; gap: 8px; }
.search-result-card {
  display: flex; align-items: center; justify-content: space-between;
  padding: 12px; border: 1px solid rgb(var(--v-border-color)); border-radius: 8px;
  cursor: pointer; transition: background .15s, border-color .15s;
}
.search-result-card:hover { background: rgb(var(--v-theme-surface-variant)); border-color: rgb(var(--v-theme-primary)); }
.search-result-info { flex: 1; min-width: 0; }
.search-result-title { font-size: 14px; font-weight: 600; margin-bottom: 4px; }
.search-result-summary { font-size: 12px; color: rgb(var(--v-theme-secondary)); margin-bottom: 6px; line-height: 1.4; }
.search-result-meta { display: flex; gap: 8px; margin-bottom: 4px; }
.search-result-source { font-size: 11px; padding: 1px 6px; border-radius: 3px; background: rgba(124,92,252,.12); color: rgb(var(--v-theme-primary)); }
.search-result-extid { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.search-result-tags { display: flex; gap: 4px; flex-wrap: wrap; }
.search-result-tag { font-size: 10px; padding: 1px 6px; border-radius: 3px; background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-secondary)); }
</style>
