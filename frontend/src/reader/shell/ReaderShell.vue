<script setup lang="ts">
// ReaderShell：统一骨架 + 会话状态机 + 恢复闸门 + 世代隔离（Design-1 §2/§4）。
// 本组件不 import 任何第三方阅读库，也不认识具体适配器实现。
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import type { ReaderAdapter, ReaderStateSnapshot } from '../adapters/adapter'
import type {
  ReaderOptions,
  ReaderSearchHit,
  ReaderSource,
  ReaderTocItem,
  SavedLocation,
} from '../model/types'
import { DEFAULT_READER_OPTIONS } from '../model/types'
import { findCurrentChapter, fingerprintMatches } from '../model/locator'
import type { ProgressKey, ReaderProgressStore } from '../progress/ReaderProgressStore'
import ReaderTopBar from './ReaderTopBar.vue'
import ReaderTocDrawer from './ReaderTocDrawer.vue'
import ReaderSearchPanel from './ReaderSearchPanel.vue'
import ReaderBottomBar from './ReaderBottomBar.vue'
import ReaderSettingsPanel from './ReaderSettingsPanel.vue'
import ReaderStateOverlay from './ReaderStateOverlay.vue'
import './reader-shell.css'

const props = defineProps<{
  source: ReaderSource
  adapter: ReaderAdapter
  meta: { title: string; authorsText: string }
  store: ReaderProgressStore
}>()

const emit = defineEmits<{ back: []; generation: [generation: number]; saved: [location: SavedLocation] }>()

const stageEl = ref<HTMLElement | null>(null)
const rootEl = ref<HTMLElement | null>(null)

const generation = ref(0)
const phase = ref<'idle' | 'loading' | 'restoring' | 'ready' | 'blocked' | 'error'>('idle')
const snapshot = shallowRef<ReaderStateSnapshot | null>(null)
const toc = ref<ReaderTocItem[]>([])
const current = shallowRef<SavedLocation | null>(null)
const notice = ref('')
const tocOpen = ref(false)
const settingsOpen = ref(false)
const pageCount = ref<number | undefined>(undefined)
const sectionTotal = ref<number | undefined>(undefined)

// C05 书内搜索：外壳持有状态并执行适配器检索；只读不导航，选择结果才 goTo。
const searchOpen = ref(false)
const searchQuery = ref('')
const searchState = ref<'idle' | 'searching' | 'done' | 'error'>('idle')
const searchHits = shallowRef<ReaderSearchHit[]>([])
const searchCapped = ref(false)
const searchUnsearched = ref(0)
const searchError = ref('')
const selectedHitId = ref<string | null>(null)
let searchAbort: AbortController | null = null
let searchGeneration = 0

const optionsStorageKey = 'cms.reader.options.v1'
const loadOptions = (): ReaderOptions => {
  try {
    const raw = localStorage.getItem(optionsStorageKey)
    return raw ? { ...DEFAULT_READER_OPTIONS, ...(JSON.parse(raw) as Partial<ReaderOptions>) } : { ...DEFAULT_READER_OPTIONS }
  } catch {
    return { ...DEFAULT_READER_OPTIONS }
  }
}
const options = ref<ReaderOptions>(loadOptions())

let sessionKey: ProgressKey | null = null
let abortController: AbortController | null = null
let saveTimer: ReturnType<typeof setTimeout> | null = null
let pendingLocation: SavedLocation | null = null
let noticeTimer: ReturnType<typeof setTimeout> | null = null
const unsubscribers: Array<() => void> = []

const ready = computed(() => phase.value === 'ready')
const searchAvailable = computed(() => ready.value && props.adapter.capabilities.has('search') && typeof props.adapter.search === 'function')
const overlayShown = computed(() => phase.value === 'loading' || phase.value === 'blocked' || phase.value === 'error')
const activeChapterId = computed(() => {
  // P2a：真实适配器能精确报告当前章时优先采用，否则回退模型层顺序兜底（Mock 路径不变）。
  // 必须先无条件读取 current/toc 建立响应式依赖：适配器的 activeId 是非响应式字段，
  // 否则 ?? 短路后本 computed 只在首次求值，目录高亮会永久停在第一章。
  const location = current.value
  const items = toc.value
  const adapterChapter = props.adapter.getActiveChapterId?.()
  return adapterChapter ?? findCurrentChapter(items, location)?.id ?? null
})
const tocAvailable = computed(() => props.adapter.capabilities.has('toc') && toc.value.length > 0)
const authorsText = computed(() => {
  const raw = props.meta.authorsText.trim()
  if (!raw || raw.toLowerCase() === 'unknown author') return '作者未知'
  return raw
})

const rootStyle = computed(() => ({
  '--rs-content-width': `${options.value.maxContentWidth}px`,
  '--rs-line-height': String(options.value.lineHeight),
}))

function setNotice(text: string): void {
  notice.value = text
  if (noticeTimer) clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { notice.value = '' }, 4200)
}

function scheduleSave(location: SavedLocation): void {
  // 恢复闸门：restoring/loading 阶段的事件只更新 UI，绝不落存储。
  if (phase.value !== 'ready') return
  if (saveTimer) clearTimeout(saveTimer)
  pendingLocation = location
  saveTimer = setTimeout(flushProgress, 600)
}

function flushProgress(): void {
  if (saveTimer) clearTimeout(saveTimer)
  saveTimer = null
  const location = pendingLocation
  pendingLocation = null
  if (location && sessionKey) void props.store.save(sessionKey, location).then(() => emit('saved', location))
}

function onVisibilityChange(): void {
  if (document.visibilityState === 'hidden') flushProgress()
}

async function startSession(): Promise<void> {
  const gen = generation.value + 1
  generation.value = gen
  emit('generation', gen)
  phase.value = 'loading'
  current.value = null
  toc.value = []
  notice.value = ''
  pageCount.value = undefined
  sectionTotal.value = undefined
  sessionKey = { assetId: props.source.assetId, versionId: props.source.contentVersionId, fileId: props.source.fileId }
  abortController = new AbortController()
  const ctx = {
    el: stageEl.value as HTMLElement, // 指向 rs-stage-inner，适配器只在该容器内渲染
    source: props.source,
    options: options.value,
    signal: abortController.signal,
    isCurrentGeneration: () => generation.value === gen,
  }

  unsubscribers.push(
    props.adapter.onStateChange((state) => {
      if (generation.value !== gen) return
      snapshot.value = state
      if (state.phase === 'loading') phase.value = 'loading'
      else if (state.phase === 'blocked') phase.value = 'blocked'
      else if (state.phase === 'error') phase.value = 'error'
      else if (state.phase === 'ready') void settleReady(state, gen)
    }),
    props.adapter.onLocationChange((location) => {
      if (generation.value !== gen) return
      current.value = location
      scheduleSave(location)
    }),
  )

  props.adapter.applyOptions(options.value)
  try {
    await props.adapter.mount(ctx)
    toc.value = await props.adapter.getToc()
  } catch (error) {
    if (generation.value === gen) {
      phase.value = 'error'
      snapshot.value = {
        phase: 'error',
        message: error instanceof Error ? error.message : '文档加载失败',
        retry: () => void startSession(),
      }
    }
  }
}

async function settleReady(state: ReaderStateSnapshot, gen: number): Promise<void> {
  if (state.phase !== 'ready') return
  pageCount.value = state.pageCount
  sectionTotal.value = state.sectionTotal
  const initial = props.source.initialLocation
  if (initial && generation.value === gen) {
    if (!fingerprintMatches(initial, props.source.renditionFingerprint)) {
      setNotice('转换产物已更新，旧进度不适用，已从头打开')
    } else {
      phase.value = 'restoring'
      try {
        await props.adapter.restore(initial)
      } catch {
        setNotice('恢复点失效，已从头打开')
      }
    }
  }
  if (generation.value !== gen) return
  phase.value = 'ready'
}

async function teardown(): Promise<void> {
  flushProgress()
  generation.value += 1 // 让所有在途回调立刻过期
  if (noticeTimer) clearTimeout(noticeTimer)
  while (unsubscribers.length) unsubscribers.pop()?.()
  abortController?.abort()
  // 搜索会话随阅读会话一起收口：中止在途检索并复位面板状态。
  searchAbort?.abort()
  searchAbort = null
  searchGeneration += 1
  searchOpen.value = false
  searchState.value = 'idle'
  searchHits.value = []
  searchCapped.value = false
  searchUnsearched.value = 0
  searchError.value = ''
  selectedHitId.value = null
  try {
    await props.adapter.destroy()
  } catch {
    // 销毁失败不应阻塞新会话
  }
  tocOpen.value = false
  settingsOpen.value = false
}

function onOptionsChange(next: ReaderOptions): void {
  options.value = next
  try { localStorage.setItem(optionsStorageKey, JSON.stringify(next)) } catch { /* ignore */ }
  props.adapter.applyOptions(next)
}

async function navigate(item: ReaderTocItem): Promise<void> {
  tocOpen.value = false
  await props.adapter.goTo(item.target)
  focusTrigger('rs-open-toc')
}

function onKeydown(event: KeyboardEvent): void {
  const target = event.target
  if (event.defaultPrevented || event.ctrlKey || event.metaKey || event.altKey) return
  if (target instanceof Element && target.closest('button, a, input, select, textarea, [contenteditable]')) return
  if (tocOpen.value || searchOpen.value || settingsOpen.value || !ready.value) return
  if (event.key === 'ArrowLeft') { event.preventDefault(); void props.adapter.prevPage() }
  else if (event.key === 'ArrowRight' || event.key === ' ') { event.preventDefault(); void props.adapter.nextPage() }
}

function openToc(): void {
  tocOpen.value = true
}
function closeToc(): void {
  tocOpen.value = false
  focusTrigger('rs-open-toc')
}
function openSettings(): void {
  settingsOpen.value = true
}
function closeSettings(): void {
  settingsOpen.value = false
  focusTrigger('rs-open-settings')
}

function openSearch(): void {
  if (!searchAvailable.value) return
  searchOpen.value = true
}
function closeSearch(): void {
  searchOpen.value = false
  searchAbort?.abort()
  if (searchState.value === 'searching') searchState.value = 'idle'
  focusTrigger('rs-open-search')
}
/**
 * 执行检索：适配器只读正文，不产生 location 事件，原有阅读位置与续读记录不动。
 * 换词/重试/关面板都会中止上一轮；结果只进列表，跳转等用户明确选择。
 */
async function runSearch(): Promise<void> {
  if (!searchOpen.value || searchState.value === 'searching') return
  const query = searchQuery.value.trim()
  if (!query || typeof props.adapter.search !== 'function') return
  searchAbort?.abort()
  const controller = new AbortController()
  searchAbort = controller
  const generation = ++searchGeneration
  searchState.value = 'searching'
  searchError.value = ''
  try {
    const result = await props.adapter.search(query, controller.signal)
    if (searchGeneration !== generation || controller.signal.aborted) return
    searchHits.value = result.hits
    searchCapped.value = result.capped === true
    searchUnsearched.value = result.unsearchedSections ?? 0
    searchState.value = 'done'
  } catch (error) {
    if (searchGeneration !== generation || controller.signal.aborted) return
    searchHits.value = []
    searchCapped.value = false
    searchUnsearched.value = 0
    searchError.value = error instanceof Error ? error.message : ''
    searchState.value = 'error'
  }
}
function onSearchQueryChange(value: string): void {
  searchQuery.value = value
  // 换词即中止在途检索并清空旧结果；不保留与新词不符的命中列表。
  searchAbort?.abort()
  searchGeneration += 1
  searchState.value = 'idle'
  searchHits.value = []
  searchCapped.value = false
  searchUnsearched.value = 0
  searchError.value = ''
  selectedHitId.value = null
}
/** 明确选择命中才跳转；跳转由适配器产生正常 location 事件，续读随用户意图更新。 */
async function selectSearchHit(hit: ReaderSearchHit): Promise<void> {
  const readerGeneration = generation.value
  try {
    await props.adapter.goTo(hit.target)
    if (generation.value !== readerGeneration) return
    selectedHitId.value = hit.id
    closeSearch()
  } catch {
    if (generation.value === readerGeneration) setNotice('未能跳转到该位置，可能内容已变化，请重试或换一条结果')
  }
}

function focusTrigger(testid: string): void {
  rootEl.value?.querySelector<HTMLButtonElement>(`[data-testid="${testid}"]`)?.focus()
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  document.addEventListener('visibilitychange', onVisibilityChange)
  void startSession()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  void teardown()
})

watch(() => props.source, () => {
  void teardown().then(startSession)
})

defineExpose({ generation })
</script>

<template>
  <div
    ref="rootEl" class="rs-root" :data-theme="options.theme" :style="rootStyle"
    data-testid="rs-root"
  >
    <ReaderTopBar
      :title="meta.title"
      :authors-text="authorsText"
      :format="source.format"
      :toc-available="tocAvailable"
      :toc-count="toc.length"
      :search-available="searchAvailable"
      @back="flushProgress(); emit('back')"
      @open-toc="openToc"
      @open-search="openSearch"
      @open-settings="openSettings"
    />

    <div class="rs-body">
      <main class="rs-stage" data-testid="rs-stage">
        <div
          ref="stageEl"
          class="rs-stage-inner"
          :class="{ 'is-reflow': adapter.capabilities.has('fontSize') }"
          :style="{ fontSize: `${options.fontSize}%` }"
          data-testid="rs-stage-inner"
        ></div>
      </main>

      <ReaderTocDrawer
        :open="tocOpen"
        :items="toc"
        :active-id="activeChapterId"
        :book-title="meta.title"
        :authors-text="authorsText"
        @close="closeToc"
        @navigate="navigate"
      />

      <ReaderSearchPanel
        :open="searchOpen"
        :query="searchQuery"
        :state="searchState"
        :hits="searchHits"
        :capped="searchCapped"
        :unsearched-sections="searchUnsearched"
        :error-message="searchError"
        :selected-hit-id="selectedHitId"
        @close="closeSearch"
        @update:query="onSearchQueryChange"
        @search="runSearch"
        @select="selectSearchHit"
      />

      <div class="rs-drawer-scrim" :class="{ 'is-open': settingsOpen }" @click="closeSettings" />
      <ReaderSettingsPanel
        :open="settingsOpen"
        :options="options"
        :capabilities="adapter.capabilities"
        @close="closeSettings"
        @change="onOptionsChange"
      />

      <ReaderStateOverlay :shown="overlayShown" :state="snapshot" />
    </div>

    <ReaderBottomBar
      :capabilities="adapter.capabilities"
      :location="current"
      :page-count="pageCount"
      :section-total="sectionTotal"
      :ready="ready"
      @next-page="adapter.nextPage()"
      @prev-page="adapter.prevPage()"
      @next-chapter="adapter.nextChapter?.()"
      @prev-chapter="adapter.prevChapter?.()"
    />

    <div class="rs-sr-only" role="status" aria-live="polite" data-testid="rs-live-region">{{ notice }}</div>
    <div v-if="notice" class="rs-notice" style="position:absolute;left:50%;bottom:70px;transform:translateX(-50%);z-index:10" data-testid="rs-notice">
      {{ notice }}
    </div>

  </div>
</template>
