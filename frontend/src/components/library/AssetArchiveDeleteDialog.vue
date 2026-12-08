<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  executeFormalArchiveDeletion, previewFormalArchiveDeletion,
  type FormalArchiveDeletionPreview, type FormalArchiveDeletionResult,
} from '../../api/endpoints'
import { extractApiError } from '../../utils/apiError'

const { t } = useI18n()
const opened = defineModel<boolean>({ default: false })
const props = defineProps<{ assetId: string; assetTitle?: string }>()
const emit = defineEmits<{ finished: [] }>()
const preview = ref<FormalArchiveDeletionPreview | null>(null)
const result = ref<FormalArchiveDeletionResult | null>(null)
const loading = ref(false)
const submitting = ref(false)
const error = ref('')
let generation = 0

watch([opened, () => props.assetId], ([open]) => {
  generation++
  loading.value = false
  submitting.value = false
  preview.value = null
  result.value = null
  error.value = ''
  if (open && props.assetId) void load()
})

async function load() {
  const request = generation
  error.value = ''
  loading.value = true
  preview.value = null
  try {
    const { data } = await previewFormalArchiveDeletion(props.assetId)
    if (request === generation) preview.value = data
  } catch (failure) {
    if (request === generation) error.value = extractApiError(failure, t('archiveDelete.previewFailed')).message
  } finally {
    if (request === generation) loading.value = false
  }
}

async function confirm() {
  if (!preview.value?.entries.length || submitting.value) return
  const request = generation
  submitting.value = true
  error.value = ''
  try {
    const { data } = await executeFormalArchiveDeletion(props.assetId, preview.value.token)
    if (request === generation) result.value = data
  } catch (failure) {
    if (request !== generation) return
    const info = extractApiError(failure, t('archiveDelete.deleteFailed'))
    error.value = info.message
    if (info.status === 409 && !result.value) preview.value = null
  } finally {
    if (request === generation) submitting.value = false
  }
}

function close() {
  if (submitting.value) return
  const confirmed = result.value !== null
  opened.value = false
  if (confirmed) emit('finished')
}
</script>

<template>
  <v-dialog :model-value="opened" :persistent="submitting" max-width="620"
    @update:model-value="value => { if (!value) close() }">
    <v-card :title="t('archiveDelete.title')" data-testid="asset-archive-delete-dialog">
      <v-card-text>
        <p>{{ t('archiveDelete.question', { name: assetTitle }) }}</p>
        <p class="text-medium-emphasis mt-2">{{ t('archiveDelete.scope') }}</p>
        <v-progress-linear v-if="loading" indeterminate class="mt-4" />
        <template v-if="preview">
          <ul v-if="preview.entries.length" class="archive-scope mt-4" data-testid="asset-archive-delete-scope">
            <li v-for="entry in preview.entries" :key="`${entry.storageName}:${entry.path}`">
              <strong>{{ t(`archiveDelete.kinds.${entry.kind}`) }}</strong>
              <span>{{ entry.storageName }} · {{ entry.path }}</span>
            </li>
          </ul>
          <p v-else class="mt-4" data-testid="asset-archive-delete-empty">{{ t('archiveDelete.empty') }}</p>
          <ul v-if="preview.preserved.length" class="archive-scope text-medium-emphasis mt-3">
            <li v-for="reason in preview.preserved" :key="reason">{{ t('archiveDelete.preserved', { reason }) }}</li>
          </ul>
        </template>
        <v-alert v-if="error" type="warning" variant="tonal" density="compact" class="mt-4" role="alert">{{ error }}</v-alert>
        <v-alert v-if="result" :type="result.pendingFiles + result.pendingDirectories + result.retainedFiles + result.retainedDirectories ? 'warning' : 'success'"
          variant="tonal" density="compact" class="mt-4" data-testid="asset-archive-delete-result">
          <p>{{ t('archiveDelete.deleted', { count: result.deletedFiles }) }}</p>
          <p v-if="result.pendingFiles || result.pendingDirectories">{{ t('archiveDelete.pending', { files: result.pendingFiles, directories: result.pendingDirectories }) }}</p>
          <p v-if="result.retainedFiles || result.retainedDirectories">{{ t('archiveDelete.retained', { files: result.retainedFiles, directories: result.retainedDirectories }) }}</p>
          <p v-for="problem in result.problems" :key="problem">{{ problem }}</p>
        </v-alert>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn :disabled="submitting" @click="close">{{ t(result ? 'common.close' : 'common.cancel') }}</v-btn>
        <v-btn v-if="error && !preview && !result" :loading="loading" @click="load">{{ t('archiveDelete.refresh') }}</v-btn>
        <v-btn v-else-if="result && (result.pendingFiles || result.pendingDirectories)" :loading="submitting"
          color="primary" @click="confirm">{{ t('archiveDelete.retry') }}</v-btn>
        <v-btn v-else-if="!result" color="error" variant="flat" :disabled="!preview?.entries.length" :loading="submitting"
          data-testid="asset-archive-delete-confirm" @click="confirm">{{ t('archiveDelete.confirm') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.archive-scope { list-style: none; padding: 0; overflow-wrap: anywhere; max-height: 40vh; overflow-y: auto; }
.archive-scope li { display: grid; gap: 3px; padding: 8px 0; }
</style>
