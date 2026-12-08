<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import NodeDefaultSettings from './NodeDefaultSettings.vue'
import { pluginConfigurationEditor, type PluginConfigurationTarget } from './pluginConfigurationEditors'

const props = defineProps<{ modelValue: PluginConfigurationTarget | null }>()
const emit = defineEmits<{
  'update:modelValue': [value: null]
  busy: [value: boolean]
  updated: []
}>()
const { t } = useI18n()
const busyEditors = ref<Record<string, boolean>>({})
const busy = computed(() => Object.values(busyEditors.value).some(Boolean))
const editor = computed(() => props.modelValue ? pluginConfigurationEditor(props.modelValue) : undefined)
const configurations = computed(() => {
  const target = props.modelValue
  if (!target) return []
  return target.nodeType
    ? [{ typeId: target.nodeType, label: target.name || target.nodeType }]
    : (target.capabilities || []).filter(capability => capability.configurable && capability.configurationId)
        .map(capability => ({ typeId: capability.configurationId!, label: capability.label }))
})
watch(() => props.modelValue, () => { busyEditors.value = {} })
watch(busy, value => emit('busy', value), { immediate: true })
function close() {
  if (busy.value) return
  emit('update:modelValue', null)
  emit('updated')
}
</script>

<template>
  <v-dialog :model-value="!!modelValue" max-width="820" scrollable :persistent="busy" @update:model-value="value => { if (!value) close() }">
    <v-card v-if="modelValue" class="plugin-config-card configuration-dialog-card">
      <v-card-title class="plugin-config-title">
        <div>
          <div class="text-h6">{{ t('coverStyle.configurePlugin', { name: modelValue.name || modelValue.pluginId }) }}</div>
          <div class="text-caption text-medium-emphasis plugin-config-hint">{{ t('nodeDefaults.hint') }}</div>
        </div>
        <v-btn icon="mdi-close" variant="text" size="small" :disabled="busy" :aria-label="t('coverStyle.close')" @click="close" />
      </v-card-title>
      <v-divider />
      <v-card-text class="plugin-config-content">
        <component :is="editor" v-if="editor" :key="modelValue.pluginId" :plugin-id="modelValue.pluginId" @busy="busyEditors.custom = $event" />
        <template v-else>
          <section v-for="node in configurations" :key="modelValue.pluginId + ':' + node.typeId">
            <h3 v-if="configurations.length > 1">{{ node.label }}</h3>
            <NodeDefaultSettings :plugin-id="modelValue.pluginId" :type-id="node.typeId" :label="modelValue?.name || node.label" @busy="busyEditors[node.typeId] = $event" />
          </section>
        </template>
      </v-card-text>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.plugin-config-title {display:flex;align-items:flex-start;justify-content:space-between;gap:16px;padding:20px 24px;white-space:normal}
.plugin-config-title .text-h6 {overflow-wrap:anywhere;font-size:18px!important;line-height:1.5}
.plugin-config-hint {margin-top:4px;line-height:1.5}
.plugin-config-content {padding:24px!important;overflow-y:auto}
.plugin-config-content :deep(.v-field--variant-outlined) {border-radius:10px}
.plugin-config-content section+section {margin-top:24px}
@media(max-width:650px){.plugin-config-title {padding:20px 16px}.plugin-config-content {padding:20px 16px!important}}
</style>
