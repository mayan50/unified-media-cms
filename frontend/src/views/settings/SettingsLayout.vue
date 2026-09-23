<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useSidebarStore } from '../../stores/sidebar'

const route = useRoute()
const router = useRouter()
const { t } = useI18n()
const sidebarStore = useSidebarStore()

const menuItems = [
  { key: 'storage', label: () => t('settings.storage'), icon: 'mdi-server', path: '/settings/storage' },
  { key: 'routing', label: () => t('settings.routing'), icon: 'mdi-sitemap', path: '/settings/routing' },
  { key: 'llm', label: () => t('settings.aiConfig'), icon: 'mdi-brain', path: '/settings/llm' },
  { key: 'categories-tags', label: () => t('settings.categoriesAndTags'), icon: 'mdi-tag-multiple', path: '/settings/categories-tags' },
  { key: 'plugins', label: () => t('settings.pluginManagement'), icon: 'mdi-puzzle', path: '/settings/plugins' },
  { key: 'ops', label: () => t('settings.opsJobs'), icon: 'mdi-wrench', path: '/settings/ops' },
]
</script>

<template>
  <div class="settings-layout">
    <aside v-if="!sidebarStore.collapsed" class="sl-sidebar">
      <div class="sl-sidebar-top">
        <v-btn icon="mdi-arrow-left" size="small" variant="plain" @click="router.push('/')" />
        <div class="sl-sidebar-title">{{ t('settings.title') }}</div>
      </div>
      <nav class="sl-nav">
        <v-btn
          v-for="item in menuItems"
          :key="item.key"
          :variant="route.path === item.path ? 'tonal' : 'plain'"
          :color="route.path === item.path ? 'primary' : undefined"
          block
          class="sl-nav-item"
          @click="router.push(item.path)"
        >
          <v-icon :icon="item.icon" start />
          {{ item.label() }}
        </v-btn>
      </nav>
    </aside>
    <div class="sl-main">
      <router-view />
    </div>
  </div>
</template>

<style scoped>
.settings-layout { display: flex; height: 100%; background: rgb(var(--v-theme-background)); }
.sl-sidebar {
  width: 220px; flex-shrink: 0; display: flex; flex-direction: column;
  background: rgb(var(--v-theme-surface)); border-right: 1px solid rgb(var(--v-border-color));
}
.sl-sidebar-top {
  display: flex; align-items: center; gap: 10px;
  padding: 14px 16px; border-bottom: 1px solid rgb(var(--v-border-color));
}
.sl-sidebar-title { font-size: 15px; font-weight: 700; letter-spacing: -0.2px; }
.sl-nav { padding: 12px 8px; display: flex; flex-direction: column; gap: 2px; }
.sl-nav-item {
  justify-content: flex-start !important; text-transform: none !important;
  font-weight: 500; font-size: 13px; border-radius: 8px;
}
.sl-main { flex: 1; overflow: hidden; display: flex; flex-direction: column; }
</style>
