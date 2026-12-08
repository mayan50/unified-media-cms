<script setup lang="ts">
import { ref, watch, computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { clearFileCaches, clearMetadataCaches } from '../../api/endpoints'
import type { CacheCleanupResult } from '../../api/types'
import { extractApiError } from '../../utils/apiError'

// source 是提交给后端的来源标识，sourceName 只用于显示可读名称。
const props = defineProps<{ modelValue: boolean; ids?: string[]; kind?: 'files' | 'metadata'; source?: string; sourceName?: string }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; cleared: [CacheCleanupResult] }>()
const { t } = useI18n()
const busy = ref(false), error = ref('')
// 明确范围冻结在打开时；页面刷新/选择变化不能扩大一次已确认清理。
const selected = ref<string[] | undefined>()
const targetKind = ref<'files' | 'metadata'>('files')
const targetSource = ref<string | undefined>(), targetSourceName = ref<string | undefined>()
watch(() => props.modelValue, open => {
  if (open) { selected.value = props.ids ? [...props.ids] : undefined; targetKind.value = props.kind ?? 'files'; targetSource.value = props.source; targetSourceName.value = props.sourceName; error.value = '' }
}, { immediate: true })
const confirmText = computed(() => {
  if (selected.value) return t(targetKind.value === 'metadata' ? 'metadataCache.confirmSelected' : 'cache.confirmSelected', { count: selected.value.length })
  if (targetKind.value === 'metadata') return targetSource.value
    ? t('metadataCache.confirmAllSource', { source: targetSourceName.value || targetSource.value })
    : t('metadataCache.confirmAll')
  return t('cache.confirmAll')
})
async function submit() {
  if (busy.value || (selected.value && !selected.value.length)) return
  busy.value = true; error.value = ''
  try {
    const { data } = selected.value
      ? await (targetKind.value === 'metadata' ? clearMetadataCaches({ all: false, ids: selected.value }) : clearFileCaches({ all: false, ids: selected.value }))
      : targetKind.value === 'metadata'
        ? await clearMetadataCaches(targetSource.value ? { all: true, source: targetSource.value } : { all: true })
        : await clearFileCaches({ all: true })
    emit('cleared', data); emit('update:modelValue', false)
  } catch (e: unknown) { error.value = extractApiError(e, t('cache.clearFailed')).message }
  finally { busy.value = false }
}
</script>

<template>
  <v-dialog :model-value="modelValue" :persistent="busy" max-width="480" @update:model-value="emit('update:modelValue', $event)">
    <v-card data-testid="cache-clear-dialog" rounded="lg">
      <v-card-title class="pt-5 px-6">{{ t(targetKind === 'metadata' ? 'metadataCache.confirmTitle' : 'cache.confirmFileTitle') }}</v-card-title>
      <v-card-text>
        <p>{{ confirmText }}</p>
        <p class="text-medium-emphasis mt-3">{{ t(targetKind === 'metadata' ? 'metadataCache.protection' : 'cache.clearProtection') }}</p>
        <v-alert v-if="error" type="error" variant="tonal" class="mt-4" role="alert">{{ error }}</v-alert>
      </v-card-text>
      <v-card-actions class="px-6 pb-5">
        <v-spacer />
        <v-btn variant="text" :disabled="busy" @click="emit('update:modelValue', false)">{{ t('common.cancel') }}</v-btn>
        <v-btn color="primary" :loading="busy" @click="submit">{{ t('cache.confirmClear') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>
