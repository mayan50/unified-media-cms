<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getMetadataCacheDiagnosis } from '../../api/endpoints'
import type { MetadataCacheDiagnosis } from '../../api/types'
import { extractApiError } from '../../utils/apiError'
import { cacheBytes } from '../../utils/cache'

const props = defineProps<{ modelValue: boolean; id?: string }>()
const emit = defineEmits<{ 'update:modelValue': [boolean] }>()
const { t, locale } = useI18n()
const loading = ref(false), error = ref(''), data = ref<MetadataCacheDiagnosis | null>(null)
let session = 0
watch(() => props.modelValue, open => {
  if (!open) { ++session; return }
  const current = ++session
  loading.value = true; error.value = ''; data.value = null
  if (!props.id) { loading.value = false; return }
  getMetadataCacheDiagnosis(props.id)
    .then(res => { if (session === current) data.value = res.data })
    .catch((e: unknown) => { if (session === current) error.value = extractApiError(e, t('metadataCache.diagnosisLoadFailed')).message })
    .finally(() => { if (session === current) loading.value = false })
}, { immediate: true })
function time(value: number) { return value > 0 ? new Date(value).toLocaleString(locale.value === 'zh' ? 'zh-CN' : 'en-US') : '—' }
function ttl(value: number) { return value < 0 ? t('metadataCache.diagnosisTtlNone') : `${value} s` }
</script>

<template>
  <v-dialog :model-value="modelValue" max-width="520" @update:model-value="emit('update:modelValue', $event)">
    <v-card data-testid="metadata-cache-diagnosis" rounded="lg">
      <v-card-title class="pt-5 px-6">{{ t('metadataCache.diagnosisTitle') }}</v-card-title>
      <v-card-text>
        <p class="text-medium-emphasis mb-4">{{ t('metadataCache.diagnosisHint') }}</p>
        <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-4" />
        <v-alert v-if="error" type="error" variant="tonal" role="alert">{{ error }}</v-alert>
        <template v-else-if="data">
          <v-alert :type="data.present ? 'success' : 'info'" variant="tonal" class="mb-3">
            {{ data.present ? t('metadataCache.diagnosisPresent') : t('metadataCache.diagnosisAbsent') }}
          </v-alert>
          <template v-if="data.present">
            <v-alert :type="data.payloadSafe ? 'success' : 'warning'" variant="tonal" class="mb-4">
              {{ data.payloadSafe ? t('metadataCache.diagnosisSafe') : t('metadataCache.diagnosisUnsafe') }}
            </v-alert>
            <v-table density="compact">
              <tbody>
                <tr><td>{{ t('metadataCache.diagnosisTtl') }}</td><td>{{ ttl(data.ttlSeconds) }}</td></tr>
                <tr><td>{{ t('metadataCache.diagnosisSource') }}</td><td>{{ data.source ?? '—' }}</td></tr>
                <tr><td>{{ t('metadataCache.diagnosisKind') }}</td><td>{{ data.kind ? t(`metadataCache.kind_${data.kind}`) : '—' }}</td></tr>
                <tr><td>{{ t('metadataCache.diagnosisLabel') }}</td><td class="label">{{ data.label ?? '—' }}</td></tr>
                <tr><td>{{ t('metadataCache.diagnosisSize') }}</td><td>{{ cacheBytes(data.byteSize) }}</td></tr>
                <tr><td>{{ t('metadataCache.diagnosisCreated') }}</td><td>{{ time(data.createdAt) }}</td></tr>
                <tr><td>{{ t('metadataCache.diagnosisExpires') }}</td><td>{{ time(data.expiresAt) }}</td></tr>
              </tbody>
            </v-table>
          </template>
        </template>
      </v-card-text>
      <v-card-actions class="px-6 pb-5">
        <v-spacer />
        <v-btn variant="text" @click="emit('update:modelValue', false)">{{ t('common.close') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>
<style scoped>
.label { overflow-wrap: anywhere; }
</style>