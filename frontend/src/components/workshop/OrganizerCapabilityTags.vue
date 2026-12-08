<script setup lang="ts">
export interface CapabilityTag {
  id: string
  name: string
  group: 'analysis' | 'metadata'
  tone: 'success' | 'warning' | 'error' | 'disabled'
  reason: string
}
defineProps<{ items: CapabilityTag[]; analysisLabel: string; metadataLabel: string }>()
</script>

<template>
  <div class="capability-groups">
    <div v-for="group in (['analysis', 'metadata'] as const)" :key="group" v-show="items.some(item => item.group === group)" class="capability-group">
      <span class="group-label">{{ group === 'analysis' ? analysisLabel : metadataLabel }}</span>
      <div class="status-tags">
        <v-tooltip v-for="item in items.filter(item => item.group === group)" :key="item.id" :text="item.reason" open-on-click>
          <template #activator="{ props }">
            <button v-bind="props" type="button" class="status-tag" :class="item.tone" :data-state="item.tone" :aria-label="`${item.name}：${item.reason}`">
              <v-icon :icon="item.tone === 'success' ? 'mdi-check-circle-outline' : item.tone === 'error' ? 'mdi-alert-circle-outline' : item.tone === 'disabled' ? 'mdi-minus-circle-outline' : 'mdi-information-outline'" size="15" />{{ item.name }}
            </button>
          </template>
        </v-tooltip>
      </div>
    </div>
  </div>
</template>

<style scoped>
.capability-groups { display:grid; gap:12px; }
.capability-group { display:flex; align-items:baseline; gap:14px; }
.group-label { flex:0 0 72px; font-size:12px; color:rgba(var(--v-theme-on-surface),.6); }
.status-tags { display:flex; flex-wrap:wrap; gap:8px; min-width:0; }
.status-tag { display:inline-flex; align-items:center; gap:6px; border:1px solid currentColor; border-radius:8px; padding:6px 10px; font-size:13px; cursor:pointer; background:transparent; }
.warning { color:rgb(var(--v-theme-warning)); background:rgba(var(--v-theme-warning),.06); }
.error { color:rgb(var(--v-theme-error)); background:rgba(var(--v-theme-error),.06); }
.success { color:rgb(var(--v-theme-success)); background:rgba(var(--v-theme-success),.06); }
.disabled { color:rgba(var(--v-theme-on-surface),.5); }
.status-tag:focus-visible { outline:2px solid currentColor; outline-offset:3px; }
@media(max-width:450px) { .capability-group { flex-direction:column; gap:7px; } .group-label { flex-basis:auto; } }
</style>
