<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import {useToast} from '@/composables/useToast'
import { useI18n } from 'vue-i18n'
import StoragePathSelector, { type StoragePathValue } from './StoragePathSelector.vue'
import { getResourceLocationSettings, saveResourceLocationSettings, getStorageNodes, type ResourceLocationSettings } from '@/api/endpoints'
import type { StorageNode } from '@/api/types'
import { extractApiError } from '@/utils/apiError'
const { t } = useI18n()
const settings = ref<ResourceLocationSettings | null>(null), nodes = ref<StorageNode[]>([])
const loading = ref(false), saving = ref(false), error = ref(''), saved = ref(false)
watch(saved,value=>{if(value)useToast().toast.success(t('resourceLocation.saved'))})
const useDefault = ref(true), selection = ref<StoragePathValue>({ storage_node_id: '', path: '' })
let mounted = true
onBeforeUnmount(() => { mounted = false })
const canSave = computed(() => !loading.value && !saving.value && settings.value !== null
  && (useDefault.value || (!!selection.value.storage_node_id && !!selection.value.path.trim())))
const defaultName = computed(() => nodes.value.find(n => n.id === settings.value?.deploymentDefault.storageNodeId)?.name ?? t('resourceLocation.defaultConnection'))
function apply(value: ResourceLocationSettings) {
  settings.value = value; useDefault.value = !value.current.overridden
  selection.value = { storage_node_id: value.current.storageNodeId, path: value.current.path }
}
async function load() {
  if (saving.value || loading.value) return
  loading.value = true; error.value = ''; saved.value = false
  try {
    const { data } = await getResourceLocationSettings()
    const storage = await getStorageNodes()
    if (!mounted) return
    apply(data); nodes.value = storage.data
  } catch (failure) { if (mounted) error.value = extractApiError(failure, t('resourceLocation.loadFailed')).message }
  finally { if (mounted) loading.value = false }
}
async function save() {
  if (!canSave.value) return
  saving.value = true; error.value = ''; saved.value = false
  try {
    const { data } = await saveResourceLocationSettings({ useDefault: useDefault.value,
      storageNodeId: useDefault.value ? null : selection.value.storage_node_id,
      path: useDefault.value ? null : selection.value.path })
    if (mounted) { apply(data); saved.value = true }
  } catch (failure) { if (mounted) error.value = extractApiError(failure, t('resourceLocation.saveFailed')).message }
  finally { if (mounted) saving.value = false }
}
async function restoreDefault() {
  if (loading.value || saving.value) return
  saving.value = true; error.value = ''; saved.value = false
  try {
    const { data } = await saveResourceLocationSettings({ useDefault: true, storageNodeId: null, path: null })
    if (mounted) { apply(data); saved.value = true }
  } catch (failure) { if (mounted) error.value = extractApiError(failure, t('resourceLocation.saveFailed')).message }
  finally { if (mounted) saving.value = false }
}
onMounted(load)
defineExpose({ load })
</script>

<template>
  <section class="resource-location" data-test="resource-location-settings">
    <div class="resource-heading">
      <div class="resource-title-wrap">
        <h3><v-icon icon="mdi-folder-cog-outline" size="18" color="secondary" /> {{ t('resourceLocation.title') }}</h3>
        <v-chip size="x-small" variant="tonal" color="secondary">历史过渡 · 系统受管目录</v-chip>
      </div>
      <v-btn size="x-small" variant="text" prepend-icon="mdi-bookshelf" to="/settings/resource-libraries">原书归档与库资料请前往资源库管理</v-btn>
    </div>
    <p class="resource-hint">当前仅用于存放扫描 PDF 阅读包、未迁移格式转换产物及封面附件（原书已按「资源库」归档）。{{ t('resourceLocation.changeBoundary') }}</p>
    <v-progress-linear v-if="loading" indeterminate class="mt-3" />
    <v-alert v-if="error" type="warning" variant="tonal" density="compact" class="mt-3">
      {{ error }}
      <template #append><v-btn variant="text" size="small" :disabled="loading || saving" @click="load">{{ t('common.retry') }}</v-btn></template>
    </v-alert>
    <v-btn v-if="error && !settings" variant="tonal" class="mt-3" :disabled="loading || saving" :loading="saving" @click="restoreDefault">{{ t('resourceLocation.restoreDefault') }}</v-btn>
    <div v-if="settings" class="resource-controls">
      <v-radio-group v-model="useDefault" inline hide-details density="compact" :disabled="loading || saving" class="resource-radios">
        <v-radio :value="true" :label="t('resourceLocation.useDefault')" /><v-radio :value="false" :label="t('resourceLocation.custom')" />
      </v-radio-group>
      <div v-if="useDefault" class="resource-default"><strong>{{ defaultName }}</strong><span>{{ settings.deploymentDefault.path }}</span></div>
      <StoragePathSelector v-else v-model="selection" selectable-type="directory" output :label="t('organizer.directory')" :disabled="loading || saving" class="resource-selector" />
      <v-btn color="primary" variant="tonal" size="small" :disabled="!canSave" :loading="saving" @click="save">{{ t('common.save') }}</v-btn>
    </div>
  </section>
</template>

<style scoped>
.resource-location { padding:16px 20px; margin:20px 28px 16px; border:1px dashed rgb(var(--v-theme-border-color)); border-radius:14px; background:rgba(var(--v-theme-surface), .75); min-width:0; }
.resource-heading { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:8px; }
.resource-title-wrap { display:flex; align-items:center; flex-wrap:wrap; gap:8px; }
.resource-heading h3 { display:flex; align-items:center; gap:7px; font-size:14.5px; font-weight:600; line-height:1.4; margin:0; color:rgb(var(--v-theme-on-surface)); }
.resource-hint { font-size:12px; line-height:1.6; color:rgb(var(--v-theme-on-surface-variant)); margin:6px 0 0; }
.resource-location :deep(.v-alert__content) {color:rgb(var(--v-theme-on-surface));}
.resource-controls { display:flex; align-items:center; flex-wrap:wrap; gap:12px; margin-top:12px; }
.resource-radios { flex:none; }
.resource-default { flex:1; min-width:240px; display:flex; align-items:center; flex-wrap:wrap; gap:6px 12px; padding:8px 12px; border-radius:8px; background:rgb(var(--v-theme-surface-variant)); font-size:12.5px; overflow-wrap:anywhere; }
.resource-selector { flex:1; min-width:260px; }
@media(max-width:650px) { .resource-location { margin:16px 20px; padding:16px; border-radius:14px; } }
</style>
