<script setup lang="ts">
import { ref, computed, nextTick, onMounted, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useThemeStore } from './stores/theme'
import ThemePicker from './components/ThemePicker.vue'
import WorkspaceNavigation from './components/WorkspaceNavigation.vue'
import { useSidebarStore } from './stores/sidebar'
import { useDictStore } from './stores/dict'
import { useAuthStore } from './stores/auth'
import { setLocale } from './locales'
import { getProcessingRecords,getLibraryFacets } from './api/endpoints'
import {useLibraryNavigationStore} from './stores/libraryNavigation'
import ToastProvider from './components/ToastProvider.vue'
import { subscribe, onConnectionChange } from './composables/useStompClient'
import { useToast } from './composables/useToast'
import { useDisplay, useTheme } from 'vuetify'
import { getAccentPreset } from './theme/palettes'
import {onRecordChange} from './utils/recordChanges'
import { libraryLink } from './utils/libraryNavigation'
import { searchFocusRequest } from './composables/useLibrarySearch'

const router = useRouter()
const route = useRoute()
const adminArea = computed(() => route.meta.adminArea === true)
const themeStore = useThemeStore()
const vuetifyTheme = useTheme()
watch([() => themeStore.mode, () => themeStore.accent], ([mode, accent]) => {
  const preset = getAccentPreset(accent)
  for (const m of ['dark', 'light'] as const) {
    const target = vuetifyTheme.themes.value[m]
    if (target) {
      target.colors.primary = preset[m].primary
      target.colors['primary-hover'] = preset[m].hover
      target.colors['on-primary'] = preset[m].onPrimary
    }
  }
  vuetifyTheme.change(mode)
}, { immediate: true })
const sidebarStore = useSidebarStore()
const dictStore = useDictStore()
const authStore = useAuthStore()

async function handleLogout() {
  await authStore.logout()
  await router.replace('/login')
}
const libraryNavigation=useLibraryNavigationStore()
let navigationGeneration=0
watch(()=>route.path,async path=>{
 const generation=++navigationGeneration
 // Library and search publish their existing read; only direct detail entry needs a catalogue read.
 if(route.meta.chromeHidden||(!path.startsWith('/asset/')&&!path.startsWith('/authors/'))||libraryNavigation.types.length)return
 try{const {data}=await getLibraryFacets();if(generation===navigationGeneration&&Array.isArray(data.mediaTypes))libraryNavigation.updateTypes(data.mediaTypes)}catch{/* Main content owns its error feedback. */}
},{immediate:true})
const { t, locale } = useI18n()
const { toast, snackbars, removeSnackbar } = useToast()
const { smAndDown: mobileNavigation } = useDisplay()
const mobileNavigationOpen = ref(false)
const navigationToggle = ref<{ $el: HTMLButtonElement } | null>(null)
watch(mobileNavigation, () => { mobileNavigationOpen.value = false })
watch(() => route.fullPath, () => { mobileNavigationOpen.value = false })

function toggleNavigation() {
  if (!mobileNavigation.value) {
    sidebarStore.toggle()
    return
  }
  mobileNavigationOpen.value = !mobileNavigationOpen.value
  if (mobileNavigationOpen.value) {
    void nextTick(() => {
      const drawer = document.getElementById('app-navigation')
      const link = drawer?.querySelector<HTMLElement>('a[aria-current="page"]') ?? drawer?.querySelector('a')
      link?.focus()
    })
  }
}

function dismissNavigation() {
  mobileNavigationOpen.value = false
  navigationToggle.value?.$el.focus()
}

const sidebarCollapsed = computed(() => sidebarStore.collapsed)
const isAttentionRecords = computed(() =>
  route.path === '/workshop/pipeline/jobs' && route.query.status === 'ATTENTION'
)
// 沉浸式阅读路由（ReaderShell）隐藏全局铬栏，避免遮挡与层叠冲突
const chromeHidden = computed(() => route.meta.chromeHidden === true)
const pendingCount = ref(0)
const headerSearch = ref(typeof route.query.q === 'string' ? route.query.q : '')
watch(() => route.query.q, value => {
  headerSearch.value = typeof value === 'string' ? value : ''
})

async function submitHeaderSearch() {
  const q = headerSearch.value.trim()
  if (!q) {
    await openSearch()
    return
  }
  await router.push({ path: '/search', query: { q } })
}

const topLibraryLinks = computed(() => [
  { label: t('nav.home'), to: libraryLink(route), active: route.path === '/' && !route.query.type },
  ...libraryNavigation.types.map(type => ({
    label: type === 'BOOK' ? t('nav.books') : dictStore.getLabel('MediaCategory', type),
    to: libraryLink(route, type),
    active: route.path === '/' && route.query.type === type,
  })),
])

async function openSearch() {
  if (route.name !== 'Search' || route.query.q !== undefined || route.query.categories || route.query.tags) {
    await router.push('/search')
  }
  searchFocusRequest.value++
}

let pendingGeneration=0

async function loadPendingCount() {
  if (!adminArea.value || (authStore.authEnabled && !authStore.authenticated)) return
  const generation=++pendingGeneration
  try {
    const { data } = await getProcessingRecords({status:'ATTENTION',page:1,size:1})
    if(adminArea.value&&generation===pendingGeneration)pendingCount.value = data.total || 0
  } catch { /* */ }
}

interface TaskNotice {taskId:string; name:string; status:string; jobId:string|null; runId:string|null}
/** 批量执行时把短时间内的多条结果合成一条，避免一次整理弹出上百条提示。 */
let noticeBuffer: TaskNotice[] = []
let noticeTimer: ReturnType<typeof setTimeout> | null = null

function noticeName(event: {displayFileName?: unknown; taskId?: unknown}): string {
  const name = typeof event.displayFileName === 'string' ? event.displayFileName.trim() : ''
  return name || String(event.taskId ?? '').substring(0, 8)
}
function jobRunLink(items: TaskNotice[]): string {
  const last = items[items.length - 1]
  if (!last?.jobId) return '/workshop/pipeline/jobs'
  return `/workshop/pipeline/jobs/${last.jobId}${last.runId ? `?runId=${last.runId}` : ''}`
}
const individualAction = (item: TaskNotice) => ({label: t('ws.viewTask'), to: `/workshop/pipeline/tasks/${item.taskId}`})

function flushTaskNotices() {
  const items = noticeBuffer
  noticeBuffer = []
  noticeTimer = null
  if (!items.length || !adminArea.value) return
  // 同一任务在缓冲期内多次变化只留最后一次。
  const unique = [...new Map(items.map(item => [item.taskId, item])).values()]
  if (unique.length === 1) {
    const item = unique[0]
    if (item.status === 'SUCCESS') toast.withAction(t('ws.taskSuccess', {name: item.name}), 'success', individualAction(item))
    else if (item.status === 'FAILED') toast.withAction(t('ws.taskFailed', {name: item.name}), 'error', individualAction(item))
    else if (item.status === 'PENDING_ARBITRATION') toast.withAction(t('ws.taskPendingArbitration', {name: item.name}), 'warning', individualAction(item))
    return
  }
  const count = (status: string) => unique.filter(item => item.status === status).length
  const parts: string[] = []
  const done = count('SUCCESS') + count('WARN')
  if (done) parts.push(t('ws.batchDone', {count: done}))
  if (count('FAILED')) parts.push(t('ws.batchFailed', {count: count('FAILED')}))
  if (count('PENDING_ARBITRATION')) parts.push(t('ws.batchPending', {count: count('PENDING_ARBITRATION')}))
  if (!parts.length) return
  const color = count('FAILED') ? 'error' : count('PENDING_ARBITRATION') ? 'warning' : 'success'
  toast.withAction(t('ws.batchSummary', {parts: parts.join(' · ')}), color, {label: t('ws.viewRecords'), to: jobRunLink(unique)})
}

function queueTaskNotice(event: {taskId?: unknown; status?: unknown; displayFileName?: unknown; jobId?: unknown; runId?: unknown}) {
  const status = String(event.status ?? '')
  if (!event.taskId || !['SUCCESS', 'FAILED', 'WARN', 'PENDING_ARBITRATION'].includes(status)) return
  noticeBuffer.push({
    taskId: String(event.taskId), name: noticeName(event), status,
    jobId: typeof event.jobId === 'string' && event.jobId ? event.jobId : null,
    runId: typeof event.runId === 'string' && event.runId ? event.runId : null,
  })
  if (!noticeTimer) noticeTimer = setTimeout(flushTaskNotices, 800)
}

onMounted(() => {
  watch(
    () => authStore.loaded && (!authStore.authEnabled || authStore.authenticated),
    (ready) => { if (ready) void dictStore.fetchAll() },
    { immediate: true },
  )
  watch(
    () => adminArea.value && authStore.loaded && (!authStore.authEnabled || authStore.authenticated),
    (active, _, onCleanup) => {
      if (!active) return
    void loadPendingCount()
    const stopRecords = onRecordChange(() => void loadPendingCount())
    const stopPipeline = subscribe('/topic/pipeline', (event: any) => {
      if (event.type === 'statusChanged') queueTaskNotice(event)
      if (['statusChanged', 'jobStatusChanged', 'runStatusChanged'].includes(event.type)) void loadPendingCount()
    })
    const stopConnection = onConnectionChange(connected => {
      if (connected) void loadPendingCount()
    })
    function onVisibilityChange() {
      if (document.visibilityState === 'visible') void loadPendingCount()
    }
    document.addEventListener('visibilitychange', onVisibilityChange)
    onCleanup(() => {
      stopRecords()
      stopPipeline()
      stopConnection()
      document.removeEventListener('visibilitychange', onVisibilityChange)
      pendingGeneration++
      pendingCount.value = 0
      if (noticeTimer) clearTimeout(noticeTimer)
      noticeTimer = null
      noticeBuffer = []
      for (const notice of snackbars.value) {
        if (notice.action && router.resolve(notice.action.to).meta.adminArea === true) removeSnackbar(notice.id)
      }
    })
  }, { immediate: true })
})
</script>

<template>
  <v-app :theme="themeStore.mode">
    <ToastProvider />

    <!-- HEADER -->
    <v-app-bar v-if="!chromeHidden" flat height="60" class="app-bar" :class="{ 'app-bar--library': !adminArea, 'app-bar--admin': adminArea }">
      <div class="header-shell" :class="{ 'header-shell--library': !adminArea }">
      <div class="header-left">
        <v-btn
          v-if="adminArea || mobileNavigation"
          ref="navigationToggle"
          :icon="sidebarCollapsed && !mobileNavigation ? 'mdi-menu-open' : 'mdi-menu'"
          size="small"
          variant="plain"
          :aria-label="t('nav.toggleNavigation')"
          aria-controls="app-navigation"
          :aria-expanded="mobileNavigation ? mobileNavigationOpen : !sidebarCollapsed"
          @click="toggleNavigation"
        />
        <router-link class="app-logo" :class="{'admin-logo': adminArea}" :to="adminArea ? '/workshop' : '/'"
          :aria-label="t(adminArea ? 'nav.adminArea' : 'nav.library')">
          <span class="logo-mark" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
              <path d="M4 5.5A2.5 2.5 0 0 1 6.5 3H12v17H6.5A2.5 2.5 0 0 0 4 22.5V5.5Z"/>
              <path d="M20 5.5A2.5 2.5 0 0 0 17.5 3H12v17h5.5a2.5 2.5 0 0 1 2.5 2.5V5.5Z"/>
            </svg>
          </span>
          <span class="logo-text">{{ adminArea ? t('nav.adminArea') : '墨卷' }}</span>
          <span v-if="!adminArea" class="logo-sub">Unified Media</span>
        </router-link>

        <nav v-if="!adminArea && !mobileNavigation" class="library-top-nav" :aria-label="t('nav.libraryNavigation')">
          <router-link
            v-for="entry in topLibraryLinks"
            :key="entry.label"
            :to="entry.to"
            class="library-top-link"
            :class="{ active: entry.active }"
            :aria-current="entry.active ? 'page' : undefined"
          >
            {{ entry.label }}
          </router-link>
        </nav>
      </div>

      <form v-if="!adminArea && !mobileNavigation && route.name !== 'Search'" class="header-search-form" role="search" @submit.prevent="submitHeaderSearch">
        <v-icon size="16" class="header-search-icon">mdi-magnify</v-icon>
        <input
          v-model="headerSearch"
          type="search"
          class="header-search-input"
          :placeholder="t('common.search') + '书名、作者、标签…'"
          :aria-label="t('common.search')"
        />
        <button v-if="headerSearch" type="button" class="header-search-clear" :aria-label="t('common.clear')" @click="headerSearch = ''">
          <v-icon size="14">mdi-close</v-icon>
        </button>
      </form>

      <div class="header-right">
        <v-btn v-if="!adminArea && mobileNavigation" icon="mdi-magnify" size="small" variant="plain"
          :aria-label="t('common.search')" @click="openSearch" />
        <v-badge v-if="adminArea" :model-value="pendingCount > 0" :content="pendingCount" color="warning" overlap>
          <v-btn
            data-testid="nav-pending-todo-btn"
            :aria-label="pendingCount > 0 ? t('workshop.pendingTodoCount', { count: pendingCount }) : t('workshop.pendingTodo')"
            :title="pendingCount > 0 ? t('workshop.pendingTodoCount', { count: pendingCount }) : t('workshop.pendingTodo')"
            icon="mdi-bell-outline"
            size="small"
            :variant="isAttentionRecords ? 'tonal' : 'plain'"
            :color="isAttentionRecords ? 'primary' : undefined"
            @click="router.push('/workshop/pipeline/jobs?status=ATTENTION')"
          />
        </v-badge>
        <v-btn data-testid="app-area-switch" class="area-switch" size="small" variant="tonal"
          :color="adminArea ? 'primary' : undefined"
          :prepend-icon="adminArea ? 'mdi-book-open-page-variant-outline' : 'mdi-tune-variant'"
          :to="adminArea ? '/' : '/workshop'" :aria-label="t(adminArea ? 'nav.backToLibrary' : 'nav.adminArea')">
          {{ t(adminArea ? 'nav.library' : 'nav.adminArea') }}
        </v-btn>
        <v-menu v-if="authStore.authEnabled && authStore.authenticated && authStore.user">
          <template v-slot:activator="{ props }">
            <v-btn
              size="small"
              variant="text"
              class="text-none"
              prepend-icon="mdi-shield-account-outline"
              data-testid="app-account-menu"
              v-bind="props"
            >
              {{ authStore.user.username }}
            </v-btn>
          </template>
          <v-list density="compact" min-width="160">
            <v-list-item prepend-icon="mdi-shield-lock-outline" title="账号与安全" to="/settings/security" />
            <v-divider class="my-1" />
            <v-list-item prepend-icon="mdi-logout" title="退出登录" data-testid="app-account-logout" @click="handleLogout" />
          </v-list>
        </v-menu>
        <ThemePicker />
        <v-menu>
          <template v-slot:activator="{ props }">
            <v-btn
              size="small"
              variant="plain"
              class="locale-toggle-btn"
              :aria-label="t('nav.language')"
              v-bind="props"
            >
              <span class="locale-code">{{ locale === 'zh' ? '中' : 'EN' }}</span>
              <v-icon size="14" class="ml-1">mdi-chevron-down</v-icon>
            </v-btn>
          </template>
          <v-list density="compact" min-width="120">
            <v-list-item
              :active="locale === 'zh'"
              @click="setLocale('zh')"
            >
              <v-list-item-title>简体中文</v-list-item-title>
            </v-list-item>
            <v-list-item
              :active="locale === 'en'"
              @click="setLocale('en')"
            >
              <v-list-item-title>English</v-list-item-title>
            </v-list-item>
          </v-list>
        </v-menu>
      </div>
      </div>
    </v-app-bar>

    <WorkspaceNavigation v-if="!chromeHidden" v-model="mobileNavigationOpen" :admin-area="adminArea" :pending-count="pendingCount" @dismiss="dismissNavigation" />

    <!-- MAIN -->
    <v-main class="app-main">
      <router-view />
    </v-main>

  </v-app>
</template>

<style>
/* Palette and legacy variables are supplied by theme/palettes.ts + the theme store. */

*, *::before, *::after { box-sizing: border-box; margin: 0; padding: 0; }
html, body, #app { height: 100%; }
body {
  font-family: var(--font-sans, 'Inter', 'PingFang SC', -apple-system, BlinkMacSystemFont, sans-serif);
  -webkit-font-smoothing: antialiased;
  -moz-osx-font-smoothing: grayscale;
  font-feature-settings: 'cv02', 'cv03', 'cv04', 'cv11';
}

/* Refined quiet scrollbars */
::-webkit-scrollbar { width: 7px; height: 7px; }
::-webkit-scrollbar-track { background: transparent; }
::-webkit-scrollbar-thumb { background: rgba(var(--v-theme-on-surface), 0.16); border-radius: 999px; }
::-webkit-scrollbar-thumb:hover { background: rgba(var(--v-theme-on-surface), 0.28); }

/* Fix Vuetify border opacity - make borders more visible */
.v-theme--dark {
  --v-border-opacity: 0.14;
}
.v-theme--light {
  --v-border-opacity: 0.10;
}

/* Ensure Vuetify text-disabled class uses a visible shade */
.v-application .text-disabled { color:rgb(var(--v-theme-secondary)) !important; }

/* Make v-card variant=flat actually flat */
.v-card--variant-flat {
  box-shadow: none !important;
}

/* Monospace font utility */
code, pre, .mono {
  font-family: 'JetBrains Mono', 'Fira Code', monospace;
}
</style>

<style scoped>
.app-bar {
  border-bottom: 1px solid rgb(var(--v-theme-border-color));
  background: rgba(var(--v-theme-surface), 0.9) !important;
  backdrop-filter: blur(18px) saturate(120%);
}
@media(prefers-reduced-motion: reduce) {
  .app-main, :deep(.app-sidebar), :deep(.v-navigation-drawer__scrim) { transition: none !important; }
}
.header-shell {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  width: 100%;
  min-width: 0;
  padding: 0 18px;
}
.header-shell--library {
  max-width: 1480px;
  margin-inline: auto;
  padding: 0 28px;
}
.header-left { display: flex; align-items: center; gap: 14px; flex-shrink: 0; }
.header-right { display: flex; align-items: center; gap: 6px; flex-shrink: 0; }
@media(max-width:759px) {
  .header-shell, .header-shell--library { gap: 8px; padding: 0 10px; }
  .header-shell :deep(.v-btn--icon) { width: 32px; height: 32px; }
}

.app-logo {
  display: flex;
  align-items: center;
  gap: 9px;
  cursor: pointer;
  margin: 0;
  text-decoration: none;
}
.logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  background: rgba(var(--v-theme-primary), 0.14);
  border: 1px solid rgba(var(--v-theme-primary), 0.34);
  color: rgb(var(--v-theme-primary));
  flex-shrink: 0;
}
.logo-text {
  font-family: var(--font-serif);
  font-size: 17px;
  font-weight: 700;
  color: rgb(var(--v-theme-on-surface));
  letter-spacing: 0.02em;
  white-space: nowrap;
}
.admin-logo .logo-text {
  font-family: var(--font-sans);
  font-size: 15px;
  font-weight: 600;
}
.logo-sub {
  font-size: 11px;
  font-weight: 500;
  color: rgb(var(--v-theme-on-surface-variant));
  letter-spacing: 0.02em;
  padding-left: 8px;
  border-left: 1px solid rgb(var(--v-theme-border-color));
  white-space: nowrap;
}
@media(max-width:1100px) {
  .logo-sub { display: none; }
}
.library-top-nav {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-left: 8px;
}
.library-top-link {
  position: relative;
  padding: 6px 12px;
  border-radius: 8px;
  font-size: 13.5px;
  font-weight: 500;
  color: rgb(var(--v-theme-on-surface-variant));
  text-decoration: none;
  transition: color 140ms ease, background-color 140ms ease;
}
.library-top-link:hover {
  color: rgb(var(--v-theme-on-surface));
  background: rgba(var(--v-theme-on-surface), 0.05);
}
.library-top-link.active {
  color: rgb(var(--v-theme-on-surface));
  font-weight: 600;
  background: rgba(var(--v-theme-primary), 0.12);
}

.header-search-form {
  position: relative;
  flex: 1 1 280px;
  max-width: 420px;
  display: flex;
  align-items: center;
}
.header-search-icon {
  position: absolute;
  left: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
  pointer-events: none;
}
.header-search-input {
  width: 100%;
  height: 36px;
  padding: 0 32px 0 36px;
  border-radius: 999px;
  border: 1px solid rgb(var(--v-theme-border-color));
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface));
  font-size: 13px;
  outline: none;
  transition: border-color 140ms ease, background-color 140ms ease;
}
.header-search-input::placeholder {
  color: rgb(var(--v-theme-on-surface-variant));
}
.header-search-input:focus {
  border-color: rgb(var(--v-theme-primary));
  background: rgb(var(--v-theme-surface));
}
.header-search-clear {
  position: absolute;
  right: 10px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  border: none;
  background: transparent;
  color: rgb(var(--v-theme-on-surface-variant));
  cursor: pointer;
}
.header-search-clear:hover {
  color: rgb(var(--v-theme-on-surface));
}

.area-switch {
  border-radius: 999px !important;
  font-weight: 500;
  letter-spacing: 0;
  padding-inline: 12px !important;
}
.locale-code {
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

.app-logo:focus-visible { outline: 2px solid rgb(var(--v-theme-primary)); outline-offset: 4px; border-radius: 6px; }
@media(max-width:479px) {
  .app-logo:not(.admin-logo) .logo-text { display: none; }
  .admin-logo .logo-text { font-size: 13px; }
  .header-left { gap: 4px; }
  .area-switch { padding-inline: 8px !important; }
  .area-switch :deep(.v-btn__prepend) { margin-inline-end: 4px; }
}

.app-main {
  background: rgb(var(--v-theme-background));
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.theme-toggle-btn {
  color: rgb(var(--v-theme-warning));
}

.locale-toggle-btn {
  font-size: 18px;
  min-width: 36px;
  height:32px;
  padding: 0;
}
</style>
