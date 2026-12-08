<script setup lang="ts">
import {useI18n} from 'vue-i18n'
import PluginToolContent from './PluginToolContent.vue'

defineProps<{toolId:string;jobId?:string}>()
const emit=defineEmits<{close:[];job:[value:{toolId:string;jobId:string}]}>()
const {t}=useI18n()
</script>

<template>
  <v-dialog :model-value="true" fullscreen scrollable aria-labelledby="plugin-tool-dialog-title" @update:model-value="!$event&&emit('close')">
    <v-card class="plugin-tool-dialog" data-testid="plugin-tool-dialog">
      <header class="plugin-tool-toolbar">
        <v-icon icon="mdi-puzzle-outline" aria-hidden="true"/>
        <span id="plugin-tool-dialog-title" class="text-h6">{{t('pluginTools.title')}}</span>
        <v-spacer/>
        <v-btn variant="text" prepend-icon="mdi-close" :aria-label="t('common.close')" @click="emit('close')">{{t('common.close')}}</v-btn>
      </header>
      <div class="plugin-tool-body">
        <PluginToolContent :tool-id="toolId" :job-id="jobId" @close="emit('close')" @job="emit('job',$event)"/>
      </div>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.plugin-tool-dialog{display:flex;flex-direction:column;height:100dvh;max-height:100dvh;border-radius:0!important;background:rgb(var(--v-theme-background));overflow:hidden}
.plugin-tool-toolbar{display:flex;align-items:center;gap:12px;flex:0 0 auto;min-height:64px;padding:8px 24px;border-bottom:1px solid rgba(var(--v-border-color),var(--v-border-opacity));background:rgb(var(--v-theme-surface))}
.plugin-tool-body{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain}
@media(max-width:600px){.plugin-tool-toolbar{padding:8px 12px;gap:8px}.plugin-tool-toolbar .text-h6{font-size:1rem!important}}
</style>
