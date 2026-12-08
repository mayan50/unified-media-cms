<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import api from '@/api'
import { extractApiError } from '@/utils/apiError'
const props = defineProps<{ modelValue?: string | null; disabled?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: string | null] }>()
const { t } = useI18n()
type Background = { id: string; name: string; bytes: number; width: number; height: number }
const backgrounds = ref<Background[]>([])
const busy = ref(false)
const error = ref('')
const files = ref<File | File[] | null>(null)
const items = computed(() => {
  const values = backgrounds.value.map(row => ({ title: row.name, value: row.id }))
  if (props.modelValue && !values.some(row => row.value === props.modelValue))
    values.unshift({ title: t('coverStyle.unavailableBackground'), value: props.modelValue })
  return [{ title: t('coverStyle.plainBackground'), value: '' }, ...values]
})
async function load() {
  busy.value = true
  try { backgrounds.value = (await api.get<Background[]>('/cover-backgrounds')).data; error.value = '' }
  catch (failure) { error.value = extractApiError(failure, t('coverStyle.backgroundFailed')).message }
  finally { busy.value = false }
}
async function upload(value: File | File[] | null) {
  const file = Array.isArray(value) ? value[0] : value
  if (!file) return
  if (file.size > 12 * 1024 * 1024) { error.value = t('coverStyle.backgroundLimit'); files.value = null; return }
  busy.value = true; error.value = ''
  try {
    const form = new FormData(); form.append('file', file)
    const { data } = await api.post<Background>('/cover-backgrounds', form, { headers: { 'Content-Type': undefined } })
    backgrounds.value.unshift(data)
    emit('update:modelValue', data.id)
  } catch (failure) { error.value = extractApiError(failure, t('coverStyle.backgroundFailed')).message }
  finally { busy.value = false; files.value = null }
}
async function remove() {
  const id = props.modelValue
  if (!id) return
  busy.value = true; error.value = ''
  try {
    await api.delete(`/cover-backgrounds/${id}`)
    backgrounds.value = backgrounds.value.filter(row => row.id !== id)
    emit('update:modelValue', null)
  } catch (failure) { error.value = extractApiError(failure, t('coverStyle.backgroundFailed')).message }
  finally { busy.value = false }
}
onMounted(load)
</script>
<template>
  <div class="background-picker">
    <v-select :model-value="modelValue ?? ''" :items="items" :label="t('coverStyle.background')"
      variant="outlined" density="comfortable" hide-details="auto" :disabled="disabled || busy"
      @update:model-value="value => emit('update:modelValue', value || null)" />
    <div class="background-actions">
      <v-file-input v-model="files" accept="image/png,image/jpeg" :label="t('coverStyle.uploadBackground')"
        variant="outlined" density="compact" hide-details :disabled="disabled || busy" :loading="busy"
        @update:model-value="upload" />
      <v-btn v-if="modelValue" variant="text" color="error" :disabled="disabled || busy" @click="remove">{{ t('coverStyle.deleteBackground') }}</v-btn>
    </div>
    <div v-if="modelValue" class="text-caption text-medium-emphasis">{{ t('coverStyle.backgroundLimit') }}</div>
    <v-alert v-if="error" type="error" density="compact" variant="tonal">{{ error }}</v-alert>
    <v-btn v-if="error" variant="text" size="small" :disabled="busy" @click="load">{{ t('coverStyle.reloadBackgrounds') }}</v-btn>
  </div>
</template>
<style scoped>
.background-picker { display: grid; gap: 10px; }
.background-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.background-actions :deep(.v-input) { flex: 1; min-width: 180px; }
</style>
