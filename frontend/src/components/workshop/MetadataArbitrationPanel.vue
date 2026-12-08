<template>
  <v-card v-if="visible" class="mb-4 metadata-arbitration-panel" data-test="metadata-arbitration-panel">
    <v-card-title class="d-flex align-center pa-4 pb-2">
      <v-icon icon="mdi-text-box-check-outline" size="20" class="mr-2" />
      <span class="text-subtitle-1">{{ t('metadataArbitration.title') }}</span>
      <v-spacer />
      <v-chip size="x-small" color="warning" variant="tonal">{{ t('metadataArbitration.pendingChip') }}</v-chip>
    </v-card-title>
    <v-card-text class="pt-0">
      <p class="text-body-2 text-medium-emphasis mb-3">{{ t('metadataArbitration.description') }}</p>
      <v-alert v-if="errorMsg" type="error" variant="tonal" density="compact" class="mb-3" role="alert" data-testid="metadata-arbitration-error">{{ errorMsg }}</v-alert>

      <div v-for="field in decision?.missingFields ?? []" :key="field.field" class="d-flex align-center mb-2" style="gap:8px">
        <span class="field-label" style="min-width:120px">{{ field.label }}</span>
        <v-alert
          v-if="isCoverSlot(field)"
          type="info"
          variant="tonal"
          density="compact"
          class="flex-grow-1"
          data-test="metadata-cover-guidance"
        >{{ t('metadataArbitration.coverGuidance') }}</v-alert>
        <v-text-field
          v-else
          v-model="values[field.field]"
          :label="t('metadataArbitration.supplyLabel', { field: field.label })"
          density="compact"
          hide-details
          data-test="metadata-supply-input"
        />
      </div>

      <div class="d-flex mt-3" style="gap:8px">
        <v-btn
          color="primary"
          :loading="supplying"
          :disabled="!canSupplyAllFields"
          data-test="metadata-supply-submit"
          @click="onSupply"
        >{{ t('metadataArbitration.supplyButton') }}</v-btn>
        <v-btn
          variant="text"
          :loading="waiving"
          data-test="metadata-waive-button"
          @click="onWaive"
        >{{ t('metadataArbitration.waiveButton') }}</v-btn>
      </div>
      <p class="text-caption text-medium-emphasis mt-2">{{ t('metadataArbitration.waiveHint') }}</p>
    </v-card-text>
  </v-card>
</template>

<script setup lang="ts">
import { computed, ref, reactive, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getMetadataDecision, supplyMetadataFields, waiveMetadataFields } from '@/api/endpoints'
import type { MetadataDecisionDto, MissingMetadataFieldDto } from '@/api/types'
import { useToast } from '@/composables/useToast'

import { extractApiError } from '@/utils/apiError'

const { t } = useI18n()
const { toast } = useToast()

const props = defineProps<{ taskId: string; taskStatus?: string; waitingKind?: string }>()
const emit = defineEmits<{ (e: 'resolved', payload?: { queued?: boolean }): void }>()

const decision = ref<MetadataDecisionDto | null>(null)
const values = reactive<Record<string, string>>({})
const supplying = ref(false)
const waiving = ref(false)
const errorMsg = ref('')
let loadRequest = 0

/**
 * 只有「资料完整性」等待才归本面板。来源、封面、用途、目标冲突各有自己的裁决入口，
 * 误请求 /metadata-decision 只会拿到 404；未知等待类型（历史数据缺 kind）沿用旧行为。
 */
const metadataWaiting = computed(() => !props.waitingKind || props.waitingKind === 'METADATA')

const visible = computed(() =>
  decision.value?.status === 'PENDING'
  && (props.taskStatus === 'PENDING_ARBITRATION' || props.taskStatus === undefined)
  && metadataWaiting.value)

const isCoverSlot = (field: MissingMetadataFieldDto) =>
  field.coverSlot === true || field.field === 'coverUrl'

const canSupplyAllFields = computed(() => {
  const missing = decision.value?.missingFields ?? []
  return missing.length > 0
    && missing.every(field => !isCoverSlot(field))
    && missing.every(field => (values[field.field] ?? '').trim().length > 0)
})

function resetFormValues() {
  for (const key of Object.keys(values)) delete values[key]
}

async function load() {
  const req = ++loadRequest
  const targetTaskId = props.taskId
  if (props.taskStatus !== undefined && props.taskStatus !== 'PENDING_ARBITRATION') {
    decision.value = null
    errorMsg.value = ''
    return
  }
  if (!metadataWaiting.value) {
    decision.value = null
    errorMsg.value = ''
    return
  }
  try {
    const { data } = await getMetadataDecision(targetTaskId)
    if (req !== loadRequest || targetTaskId !== props.taskId) return
    decision.value = data
    for (const f of data.missingFields ?? []) {
      if (!isCoverSlot(f) && !(f.field in values)) values[f.field] = ''
    }
  } catch {
    if (req !== loadRequest || targetTaskId !== props.taskId) return
    decision.value = null
  }
}

async function onSupply() {
  if (!canSupplyAllFields.value || supplying.value || waiving.value) return
  const targetTaskId = props.taskId
  supplying.value = true
  errorMsg.value = ''
  try {
    const payload: Record<string, string> = {}
    for (const [k, v] of Object.entries(values)) {
      if (typeof v === 'string' && v.trim()) payload[k] = v.trim()
    }
    const { data } = await supplyMetadataFields(targetTaskId, payload, decision.value?.decisionId)
    if (targetTaskId !== props.taskId) return
    if (data?.dispatchAccepted) {
      if (data?.queued === true) toast.info(t('scrape.savedQueued'))
      else toast.success(t('metadataArbitration.supplySuccess'))
      decision.value = null
      emit('resolved', { queued: data?.queued === true })
    } else {
      const msg = t('metadataArbitration.dispatchFailed')
      errorMsg.value = msg
      toast.error(msg)
      await load()
    }
  } catch (e: unknown) {
    if (targetTaskId !== props.taskId) return
    const msg = extractApiError(e, t('metadataArbitration.supplyFailed')).message
    errorMsg.value = msg
    toast.error(msg)
    await load()
  } finally {
    if (targetTaskId === props.taskId) supplying.value = false
  }
}

async function onWaive() {
  if (supplying.value || waiving.value) return
  const targetTaskId = props.taskId
  waiving.value = true
  errorMsg.value = ''
  try {
    const { data } = await waiveMetadataFields(targetTaskId, decision.value?.decisionId)
    if (targetTaskId !== props.taskId) return
    if (data?.dispatchAccepted) {
      if (data?.queued === true) toast.info(t('scrape.savedQueued'))
      else toast.info(t('metadataArbitration.waiveSuccess'))
      decision.value = null
      emit('resolved', { queued: data?.queued === true })
    } else {
      const msg = t('metadataArbitration.dispatchFailed')
      errorMsg.value = msg
      toast.error(msg)
      await load()
    }
  } catch (e: unknown) {
    if (targetTaskId !== props.taskId) return
    const msg = extractApiError(e, t('metadataArbitration.waiveFailed')).message
    errorMsg.value = msg
    toast.error(msg)
    await load()
  } finally {
    if (targetTaskId === props.taskId) waiving.value = false
  }
}

watch(() => [props.taskId, props.taskStatus, props.waitingKind] as const, ([id, st], prev) => {
  if (!prev || prev[0] !== id) {
    ++loadRequest
    decision.value = null
    errorMsg.value = ''
    supplying.value = false
    waiving.value = false
    resetFormValues()
  }
  if (st === undefined || st === 'PENDING_ARBITRATION') void load()
  else {
    ++loadRequest
    decision.value = null
  }
}, { immediate: true })
</script>
