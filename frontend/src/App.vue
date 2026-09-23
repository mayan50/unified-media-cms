<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useThemeStore } from './stores/theme'
import { useSidebarStore } from './stores/sidebar'
import { useDictStore } from './stores/dict'
import { setLocale } from './locales'
import { getJobPendingCount } from './api/endpoints'
import ToastProvider from './components/ToastProvider.vue'
import { subscribe } from './composables/useStompClient'
import { useToast } from './composables/useToast'

const router = useRouter()
const route = useRoute()
const themeStore = useThemeStore()
const sidebarStore = useSidebarStore()
const dictStore = useDictStore()
const { t, locale } = useI18n()
const { toast } = useToast()

const sidebarCollapsed = computed(() => sidebarStore.collapsed)
const isWorkshop = computed(() => route.path.startsWith('/workshop'))
const isSettings = computed(() => route.path.startsWith('/settings'))
const hideSidebar = computed(() => isWorkshop.value || isSettings.value)
const pendingCount = ref(0)
const globalSearch = ref('')

async function handleSearch() {
  const q = globalSearch.value?.trim()
  if (!q) return
  router.push({ path: '/search', query: { q } })
}

let pollTimer: ReturnType<typeof setInterval> | null = null
let globalWsUnsub: (() => void) | null = null

async function loadPendingCount() {
  try {
    const { data } = await getJobPendingCount()
    pendingCount.value = data.total || 0
  } catch { /* */ }
}

/** 全局 Pipeline WS 通知 — 任何页面都能收到任务/Job 状态变化 */
function connectGlobalPipelineWs() {
  globalWsUnsub = subscribe('/topic/pipeline', (event: any) => {
    if (event.type === 'statusChanged') {
      // 任务状态变化通知
      const status = event.status
      const taskId = event.taskId
      if (status === 'SUCCESS') {
        toast.success(t('ws.taskSuccess', { id: taskId?.substring(0, 8) }))
      } else if (status === 'FAILED') {
        const errMsg = event.errorMessage ? `: ${event.errorMessage}` : ''
        toast.error(t('ws.taskFailed', { id: taskId?.substring(0, 8), error: errMsg }))
      } else if (status === 'PENDING_ARBITRATION') {
        toast.info(t('ws.taskPendingArbitration', { id: taskId?.substring(0, 8) }))
      }
      // 刷新 pending count
      loadPendingCount()
    } else if (event.type === 'jobStatusChanged') {
      const status = event.status
      const jobId = event.jobId
      if (status === 'SUCCESS') {
        toast.success(t('ws.jobSuccess', { id: jobId?.substring(0, 8) }))
      } else if (status === 'FAILED') {
        toast.error(t('ws.jobFailed', { id: jobId?.substring(0, 8) }))
      }
      loadPendingCount()
    }
  })
}

onMounted(() => { loadPendingCount(); pollTimer = setInterval(loadPendingCount, 15000); dictStore.fetchAll(); connectGlobalPipelineWs() })
onUnmounted(() => { if (pollTimer) clearInterval(pollTimer); if (globalWsUnsub) globalWsUnsub() })
</script>

<template>
  <v-app :theme="themeStore.mode">
    <ToastProvider />

    <!-- HEADER -->
    <v-app-bar flat height="56" class="app-bar">
      <div class="header-left">
        <v-btn
          :icon="sidebarCollapsed ? 'mdi-menu-open' : 'mdi-menu'"
          size="small"
          variant="plain"
          @click="sidebarStore.toggle()"
        />
        <h1 class="app-logo" @click="router.push('/')">
          <span class="logo-icon">M</span>
          <span class="logo-text">Unified Media</span>
          <span class="logo-version">v1.0.0</span>
        </h1>
      </div>

      <div class="header-center">
        <v-text-field
          v-model="globalSearch"
          :placeholder="t('library.searchPlaceholder')"
          prepend-inner-icon="mdi-magnify"
          hide-details
          density="compact"
          flat
          solo
          class="global-search"
          clearable
          @keyup.enter="handleSearch"
        />
      </div>

      <div class="header-right">
        <v-badge :model-value="pendingCount > 0" :content="pendingCount" color="error" overlap>
          <v-btn
            :icon="'mdi-tools'"
            size="small"
            :variant="route.path.startsWith('/workshop') ? 'tonal' : 'plain'"
            :color="route.path.startsWith('/workshop') ? 'primary' : undefined"
            @click="router.push(isWorkshop ? '/' : '/workshop')"
          />
        </v-badge>
        <v-btn
          icon="mdi-cog"
          size="small"
          :variant="route.path.startsWith('/settings') ? 'tonal' : 'plain'"
          :color="route.path.startsWith('/settings') ? 'primary' : undefined"
          @click="router.push('/settings')"
        />
        <v-btn
          :icon="themeStore.mode === 'dark' ? 'mdi-white-balance-sunny' : 'mdi-moon-waning-crescent'"
          size="small"
          variant="plain"
          class="theme-toggle-btn"
          @click="themeStore.toggle()"
        />
        <v-menu>
          <template v-slot:activator="{ props }">
            <v-btn
              size="small"
              variant="plain"
              class="locale-toggle-btn"
              v-bind="props"
            >
              {{ locale === 'zh' ? '🇨🇳' : '🇺🇸' }}
              <v-icon size="14" class="ml-1">mdi-chevron-down</v-icon>
            </v-btn>
          </template>
          <v-list density="compact" min-width="120">
            <v-list-item
              :active="locale === 'zh'"
              @click="setLocale('zh')"
            >
              <template v-slot:prepend><span class="mr-2">🇨🇳</span></template>
              <v-list-item-title>中文</v-list-item-title>
            </v-list-item>
            <v-list-item
              :active="locale === 'en'"
              @click="setLocale('en')"
            >
              <template v-slot:prepend><span class="mr-2">🇺🇸</span></template>
              <v-list-item-title>English</v-list-item-title>
            </v-list-item>
          </v-list>
        </v-menu>
      </div>
    </v-app-bar>

    <!-- SIDEBAR -->
    <v-navigation-drawer
      v-if="!hideSidebar"
      :rail="sidebarStore.collapsed"
      permanent
      width="220"
      rail-width="60"
      class="app-sidebar"
    >
      <v-list density="compact" nav class="py-2">
        <v-list-item
          prepend-icon="mdi-home"
          :title="t('nav.library')"
          :active="route.path === '/'"
          @click="router.push('/')"
        />
      </v-list>

      <template #append>
        <div class="pa-3 text-center">
          <span class="text-caption text-disabled">v1.0.0</span>
        </div>
      </template>
    </v-navigation-drawer>

    <!-- MAIN -->
    <v-main class="app-main" ref="mainRef">
      <router-view />
    </v-main>

  </v-app>
</template>

<style>
/* ============================================================
   THEME CSS VARIABLES (complement Vuetify theme)
   ============================================================ */
:root {
  --bg-base: #0d1117;
  --bg-surface: #161b22;
  --bg-elevated: #1c2129;
  --bg-hover: #21262e;
  --bg-active: #292e38;
  --border-color: #303548;
  --text-primary: #e6edf3;
  --text-secondary: #8b949e;
  --text-muted: #5c6572;
  --accent: #8b6ffc;
  --accent-soft: rgba(139,111,252,0.14);
  --accent-hover: #a48dfd;
  --danger: #f06580;
  --success: #3dd68c;
  --warning: #f0a840;
  --info: #5b8def;
  --status-grey: #8e92a8;
  --rating: #f0a840;
  --shadow-card: 0 2px 10px rgba(0,0,0,0.35);
  --shadow-float: 0 8px 30px rgba(0,0,0,0.45);
  --cover-shadow: 0 4px 20px rgba(0,0,0,0.45);
}

[data-theme="light"] {
  --bg-base: #f4f5f8;
  --bg-surface: #ffffff;
  --bg-elevated: #ffffff;
  --bg-hover: #eef0f5;
  --bg-active: #e2e5ed;
  --border-color: #d9dce5;
  --text-primary: #1c1f2e;
  --text-secondary: #5c6070;
  --text-muted: #8b8fa0;
  --accent: #6f4ffc;
  --accent-soft: rgba(111,79,252,0.08);
  --accent-hover: #5a3be0;
  --danger: #e0445a;
  --success: #22b573;
  --warning: #d9920e;
  --info: #5b8def;
  --status-grey: #8e92a8;
  --rating: #d9920e;
  --shadow-card: 0 1px 4px rgba(0,0,0,0.08);
  --shadow-float: 0 8px 30px rgba(0,0,0,0.12);
  --cover-shadow: 0 4px 16px rgba(0,0,0,0.14);
}

*, *::before, *::after { box-sizing: border-box; margin: 0; padding: 0; }
html, body, #app { height: 100%; }
body {
  font-family: 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
  -webkit-font-smoothing: antialiased;
  -moz-osx-font-smoothing: grayscale;
}

/* Fix Vuetify border opacity - make borders more visible */
.v-theme--dark {
  --v-border-opacity: 0.14;
}
.v-theme--light {
  --v-border-opacity: 0.10;
}

/* Ensure Vuetify text-disabled class uses a visible shade */
.v-theme--dark .text-disabled {
  color: #5c6572 !important;
}
.v-theme--light .text-disabled {
  color: #8b8fa0 !important;
}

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
  border-bottom: 1px solid rgb(var(--v-border-color));
}
.header-left { display: flex; align-items: center; gap: 8px; }
.header-center { flex: 1; max-width: 560px; margin: 0 auto; }
.header-right { display: flex; align-items: center; gap: 4px; }

.global-search :deep(.v-field__outline) { display: none; }
.global-search :deep(.v-field) {
  border-radius: 10px;
  background: rgb(var(--v-theme-surface-variant));
}

.app-logo { display: flex; align-items: center; gap: 10px; cursor: pointer; margin: 0; }
.logo-icon {
  display: flex; align-items: center; justify-content: center;
  width: 30px; height: 30px; border-radius: 8px;
  background: linear-gradient(135deg, rgb(var(--v-theme-primary)), #a855f7);
  color: #fff; font-weight: 800; font-size: 16px;
}
.logo-text { font-size: 15px; font-weight: 600; color: rgb(var(--v-theme-on-surface)); letter-spacing: -0.3px; }
.logo-version {
  font-size: 10px; font-weight: 500;
  color: rgb(var(--v-theme-secondary));
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(var(--v-theme-on-surface), 0.06);
  font-family: 'JetBrains Mono', monospace;
}

.nav-section-label {
  padding: 8px 16px 4px;
  font-size: 10px; font-weight: 700;
  letter-spacing: 1.2px;
  color: rgb(var(--v-theme-secondary));
  text-transform: uppercase;
}

.app-main {
  background: rgb(var(--v-theme-background));
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.app-sidebar {
  border-right: 1px solid rgb(var(--v-border-color));
}

.theme-toggle-btn {
  color: rgb(var(--v-theme-warning));
}

.locale-toggle-btn {
  font-size: 18px;
  min-width: 36px;
  padding: 0;
}
</style>
