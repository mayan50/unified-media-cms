<script setup lang="ts">
import { computed } from 'vue'
import { useDisplay } from 'vuetify'
import { useRoute, useRouter, type RouteLocationRaw } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useDictStore } from '../stores/dict'
import { useLibraryNavigationStore } from '../stores/libraryNavigation'
import { useSidebarStore } from '../stores/sidebar'
import { useAuthStore } from '../stores/auth'
import { libraryLink } from '../utils/libraryNavigation'

const open = defineModel<boolean>({ required: true })
const props = defineProps<{ adminArea: boolean; pendingCount?: number }>()
const emit = defineEmits<{ dismiss: [] }>()
const route = useRoute()
const router = useRouter()
const { t } = useI18n()
const { smAndDown: mobile } = useDisplay()
const dict = useDictStore()
const library = useLibraryNavigationStore()
const sidebar = useSidebarStore()
const auth = useAuthStore()
const rail = computed(() => !mobile.value && sidebar.collapsed)

// 前台资料库在桌面端采用顶栏直达导航，释放全部书架宽度；仅移动端抽屉与管理后台显示侧栏
const showDrawer = computed(() => props.adminArea || mobile.value)
const visible = computed({
  get: () => showDrawer.value && (!mobile.value || open.value),
  set: value => { if (mobile.value) open.value = value },
})

interface NavigationItem {
  label: string
  icon: string
  to: RouteLocationRaw
  active: boolean
  badge?: number
}

function item(label: string, icon: string, path: string, otherPath?: string): NavigationItem {
  const matches = (base: string) => route.path === base || route.path.startsWith(`${base}/`)
  const isAttention = route.path === '/workshop/pipeline/jobs' && route.query.status === 'ATTENTION'
  const active = path === '/workshop/pipeline/jobs'
    ? (matches(path) && !isAttention) || (!!otherPath && matches(otherPath))
    : matches(path) || (!!otherPath && matches(otherPath))
  return { label, icon, to: path, active }
}

const libraryIcons: Record<string, string> = {
  BOOK: 'mdi-book-open-page-variant-outline',
  AUDIO: 'mdi-music-note-outline',
  VIDEO: 'mdi-movie-outline',
}

const groups = computed<Array<{ label: string; items: NavigationItem[] }>>(() => {
  if (!props.adminArea) {
    return [{
      label: t('nav.library'),
      items: [
        { label: t('nav.home'), icon: 'mdi-home-outline', to: libraryLink(route), active: route.path === '/' && !route.query.type },
        ...library.types.map(type => ({
          label: type === 'BOOK' ? t('nav.books') : dict.getLabel('MediaCategory', type),
          icon: libraryIcons[type] ?? 'mdi-folder-outline',
          to: libraryLink(route, type),
          active: route.path === '/' && route.query.type === type,
        })),
      ],
    }]
  }
  const isAttention = route.path === '/workshop/pipeline/jobs' && route.query.status === 'ATTENTION'
  return [
    {
      label: t('nav.organizing'),
      items: [
        item(t('fileManager.title'), 'mdi-folder-multiple-outline', '/workshop/files'),
        item(t('automatic.title'), 'mdi-folder-clock-outline', '/workshop/automatic'),
        item(t('processing.recordsNav'), 'mdi-history', '/workshop/pipeline/jobs', '/workshop/pipeline/tasks'),
        {
          label: t('workshop.pendingTodo'),
          icon: 'mdi-inbox-arrow-down-outline',
          to: '/workshop/pipeline/jobs?status=ATTENTION',
          active: isAttention,
          badge: props.pendingCount && props.pendingCount > 0 ? props.pendingCount : undefined,
        },
        item(t('resourceHealth.title'), 'mdi-folder-check-outline', '/workshop/resources'),
      ],
    },
    {
      label: '存储与资源库',
      items: [
        item(t('resourceLibraries.settingsNav'), 'mdi-bookshelf', '/settings/resource-libraries', '/resource-libraries/collections'),
        item(t('settings.storage'), 'mdi-server-outline', '/settings/storage'),
        item(t('settings.routing'), 'mdi-file-tree-outline', '/settings/routing'),
        item(t('cache.managementTitle'), 'mdi-cached', '/settings/cache'),
      ],
    },
    {
      label: '能力与规则',
      items: [
        item(t('organizer.settingsTitle'), 'mdi-tune-variant', '/settings/organizer'),
        item(t('settings.aiConfig'), 'mdi-creation-outline', '/settings/llm'),
        item(t('settings.pluginManagement'), 'mdi-puzzle-outline', '/settings/plugins'),
        ...(auth.authEnabled ? [item('账号与安全', 'mdi-shield-lock-outline', '/settings/security')] : []),
      ],
    },
  ]
})
</script>

<template>
  <v-navigation-drawer
    v-if="showDrawer"
    id="app-navigation"
    v-model="visible"
    :rail="rail"
    :permanent="!mobile"
    :temporary="mobile"
    :retain-focus="mobile"
    disable-resize-watcher
    :width="mobile ? 276 : 232"
    :rail-width="64"
    :aria-label="t(adminArea ? 'nav.adminNavigation' : 'nav.libraryNavigation')"
    :aria-hidden="mobile && !visible ? true : undefined"
    class="app-sidebar"
    tag="nav"
    :inert="mobile && !visible"
    @keydown.esc="mobile && emit('dismiss')"
  >
    <v-list density="compact" nav class="navigation-list">
      <template v-for="(group, index) in groups" :key="group.label">
        <v-divider v-if="index > 0" class="group-divider" />
        <v-list-subheader v-if="!rail" class="nav-group-label">{{ group.label }}</v-list-subheader>
        <v-list-item
          v-for="entry in group.items"
          :key="entry.label"
          :to="entry.to"
          :prepend-icon="entry.icon"
          :title="entry.label"
          :aria-label="entry.label"
          :aria-current="entry.active ? 'page' : undefined"
          :active="entry.active"
          color="primary"
          class="nav-entry"
          @click="mobile && router.resolve(entry.to).fullPath === route.fullPath && emit('dismiss')"
        >
          <template v-if="entry.badge && !rail" #append>
            <span class="nav-badge">{{ entry.badge }}</span>
          </template>
        </v-list-item>
      </template>
    </v-list>
  </v-navigation-drawer>
</template>

<style scoped>
.app-sidebar {
  border-right: 1px solid rgb(var(--v-theme-border-color));
  background: rgb(var(--v-theme-surface));
}
.navigation-list { padding: 12px 10px; }
.group-divider { margin: 10px 8px; opacity: 0.55; }
.nav-group-label {
  min-height: 24px;
  font-size: 11px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface-variant));
  letter-spacing: 0.04em;
  padding-inline: 10px;
}
.nav-entry {
  min-height: 36px;
  margin-bottom: 2px;
  border-radius: 8px;
  position: relative;
  transition: background-color 140ms ease, color 140ms ease;
}
.nav-entry.v-list-item--active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 7px;
  bottom: 7px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: rgb(var(--v-theme-primary));
}
.v-navigation-drawer--temporary .nav-entry { min-height: 44px; }
.nav-entry :deep(.v-list-item-title) { font-size: 13px; font-weight: 500; }
.nav-entry :deep(.v-list-item__prepend .v-icon) { opacity: 0.8; font-size: 18px; }
.nav-entry.v-list-item--active :deep(.v-list-item__prepend .v-icon) { opacity: 1; }
.nav-entry:focus-visible { outline: 2px solid rgb(var(--v-theme-primary)); outline-offset: -2px; }
.nav-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: rgb(var(--v-theme-warning));
  color: #101214;
  font-size: 11px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
</style>
