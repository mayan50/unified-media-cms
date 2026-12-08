<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import api from '../../api'
import { extractApiError } from '../../utils/apiError'
import CoverStyleFields from './CoverStyleFields.vue'
import SettingsSaveBar from './SettingsSaveBar.vue'
import {useToast} from '@/composables/useToast'
import type { CoverStyleOptions as Options } from '@/api/types'

const { t } = useI18n()
const props=defineProps<{pluginId:string}>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Configuration = { common: Options; epubOverride: Options | null }
const common = ref<Options>({ layout: 'CLASSIC', palette: 'INK' })
const epubOverride = ref<Options | null>(null)
const options = computed({
  get: () => common.value,
  set: (value: Options) => { common.value = value },
})
const previewTitle = ref(t('coverStyle.exampleTitle'))
const previewAuthor = ref(t('coverStyle.exampleAuthor'))
const loading = ref(true)
const saving = ref(false)
const previewing = ref(false)
const preview = ref('')
const error = ref('')
const saved = ref(false)
const baseline=ref('')
const dirty=computed(()=>!!baseline.value&&JSON.stringify({common:common.value,epubOverride:epubOverride.value})!==baseline.value)
watch(saved,value=>{if(value)useToast().toast.success(t('coverStyle.saved'))})
const loadFailed = ref(false)
const editingDisabled = computed(() => loading.value || saving.value)
watch(saving, value => emit('busy', value))
let disposed = false
let previewSequence = 0

async function renderPreview() {
  const sequence = ++previewSequence
  previewing.value = true
  error.value = ''
  try {
    const response = await api.post<Blob>(`/plugins/${props.pluginId}/cover-preview`, {
      title: previewTitle.value, author: previewAuthor.value,
      versionId: '9c8c8bf7-c0e8-448b-9ec7-558f70fa4d80', options: options.value,
    }, { responseType: 'blob' })
    if (disposed || sequence !== previewSequence) return
    if (preview.value) URL.revokeObjectURL(preview.value)
    preview.value = URL.createObjectURL(response.data)
  } catch (failure: unknown) {
    if (disposed || sequence !== previewSequence) return
    if(preview.value)URL.revokeObjectURL(preview.value)
    preview.value=''
    error.value = extractApiError(failure, t('coverStyle.previewFailed')).message
  } finally { if (sequence === previewSequence) previewing.value = false }
}

async function save() {
  saving.value = true
  saved.value = false
  error.value = ''
  try {
    const submitted: Configuration = { common: { ...common.value }, epubOverride: epubOverride.value ? { ...epubOverride.value } : null }
    await api.put(`/plugins/${props.pluginId}/configuration`, submitted)
    baseline.value=JSON.stringify(submitted)
    saved.value = true
  } catch (failure: unknown) {
    error.value = extractApiError(failure, t('coverStyle.saveFailed')).message
  } finally { saving.value = false }
}

async function load() {
  loading.value = true
  loadFailed.value = false
  error.value = ''
  try {
    const { data } = await api.get<Configuration>(`/plugins/${props.pluginId}/configuration`)
    common.value = data.common
    epubOverride.value = data.epubOverride
    baseline.value=JSON.stringify(data)
    loading.value = false
    await renderPreview()
  } catch (failure: unknown) {
    loadFailed.value = true
    error.value = extractApiError(failure, t('coverStyle.loadFailed')).message
  } finally { loading.value = false }
}
onMounted(load)
onBeforeUnmount(() => { disposed = true; emit('busy', false); if (preview.value) URL.revokeObjectURL(preview.value) })
</script>

<template>
  <section class="cover-style-settings">
    <div v-if="loadFailed" class="cover-load-error">
      <v-alert type="error" variant="tonal" class="mb-4">{{ error }}</v-alert>
      <v-btn variant="tonal" @click="load">{{ t('coverStyle.reload') }}</v-btn>
    </div>
    <v-progress-linear v-else-if="loading" indeterminate color="primary" />
    <template v-else>
    <div class="cover-style-content">
    <div class="cover-style-form">
      <CoverStyleFields v-model="options" :plugin-id="pluginId" :preview-title="previewTitle" :preview-author="previewAuthor" :disabled="editingDisabled" @update:model-value="saved = false; renderPreview()" />
      <v-alert v-if="error" type="error" variant="tonal" class="mb-3">{{ error }}</v-alert>
    </div>
    <div class="cover-style-preview" :aria-label="t('coverStyle.preview')" :aria-busy="previewing">
      <div class="preview-image">
       <img v-if="preview" :src="preview" :alt="t('coverStyle.preview')" :class="{updating:previewing}">
       <v-progress-circular v-if="previewing || loading" class="preview-progress" indeterminate color="primary" />
      </div>
      <v-text-field v-model="previewTitle" :label="t('coverStyle.previewTitle')" variant="outlined" density="compact" hide-details
        :disabled="editingDisabled" @change="renderPreview()" />
      <v-text-field v-model="previewAuthor" :label="t('coverStyle.previewAuthor')" variant="outlined" density="compact" hide-details
        :disabled="editingDisabled" @change="renderPreview()" />
    </div>
    </div>
    <SettingsSaveBar :dirty="dirty" :saved="saved" :busy="saving" :disabled="loading||previewing" :reason="previewing?t('settingsFeedback.previewing'):''" :label="t('coverStyle.save')" @save="save"/>
    </template>
  </section>
</template>

<style scoped>
.cover-style-content { display: grid; grid-template-columns: minmax(0, 1fr) 180px; gap: 20px; }

.cover-style-form { max-width: 640px; min-width: 0; }
.cover-style-preview { position: sticky; top: 0; display: flex; flex-direction: column; gap: 16px; align-items: stretch; align-self: start; min-height: 280px; padding: 0; border-radius: 12px; }
.cover-style-preview img { display: block; width: 180px; height: 252px; border-radius: 5px; box-shadow: 0 12px 28px #0003; }
.preview-image{position:relative;width:180px;height:252px}.preview-image .updating{opacity:.55}.preview-progress{position:absolute;left:calc(50% - 16px);top:calc(50% - 16px)}
@media (max-width: 640px) { .cover-style-content { grid-template-columns: 1fr; gap: 20px; } .cover-style-preview { grid-row: 1; position: static; align-items: center; } .cover-style-preview :deep(.v-input) { width: 100%; } }
</style>
