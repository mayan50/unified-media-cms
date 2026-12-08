<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { decideTargetConflict, type TargetConflictChoice } from '@/api/endpoints'
import { useToast } from '@/composables/useToast'
import { extractApiError } from '@/utils/apiError'
import { formatDate, formatFileSize } from '@/utils/format'
import { cachedDirectoryDisplay, isOpaqueNumericLocator, resolveDirectoryDisplayPath } from '@/utils/directoryDisplay'

interface ConflictReview {
  storageNodeId: string
  plannedDestination: string
  canonicalDestination: string
  fileName: string
  inputHash: string
  incomingSize: number
  incomingModifiedAt?: string | null
  existingSize: number
  existingModifiedAt?: string | null
  contentMatches?: boolean | null
  decision: string
}

const props = defineProps<{ taskId: string; review: ConflictReview }>()
const emit = defineEmits<{ resolved: [payload?: { queued?: boolean }] }>()
const { t } = useI18n()
const { toast } = useToast()
const busy = ref(false)
const activeChoice = ref<TargetConflictChoice | null>(null)
const errorMsg = ref('')
const resolvedDir = ref('')
let dirRequest = 0

watch(() => props.taskId, () => {
  errorMsg.value = ''
  busy.value = false
  activeChoice.value = null
})

const alreadyDecided = computed(() => !!props.review.decision && props.review.decision !== 'PENDING')
const isNumericLocator = isOpaqueNumericLocator

watch(() => [props.review.storageNodeId, props.review.plannedDestination], ([nodeId, planned]) => {
  const req = ++dirRequest
  resolvedDir.value = ''
  if (!nodeId || !planned) return
  const clean = planned.replace(/\/+$/, '')
  const idx = clean.lastIndexOf('/')
  const parent = idx > 0 ? clean.slice(0, idx) : ''
  if (!parent || !isNumericLocator(parent)) return
  const hit = cachedDirectoryDisplay(nodeId, parent)
  if (hit) { resolvedDir.value = hit; return }
  void resolveDirectoryDisplayPath(nodeId, parent).then(dir => {
    if (req === dirRequest && dir) resolvedDir.value = dir
  })
}, { immediate: true })

const targetLocationText = computed(() => {
  if (resolvedDir.value) return `${resolvedDir.value}/${props.review.fileName}`
  if (!isNumericLocator(props.review.plannedDestination)) return props.review.plannedDestination
  return props.review.fileName
})

const contentBadge = computed(() => {
  if (props.review.contentMatches === true) return { text: t('targetConflict.contentSame'), tone: 'same' }
  if (props.review.contentMatches === false) return { text: t('targetConflict.contentDifferent'), tone: 'diff' }
  return { text: t('targetConflict.contentUnverified'), tone: 'unknown' }
})

async function choose(choice: TargetConflictChoice) {
  if (busy.value || alreadyDecided.value) return
  const targetTaskId = props.taskId
  busy.value = true
  activeChoice.value = choice
  errorMsg.value = ''
  try {
    const { data } = await decideTargetConflict(targetTaskId, { inputHash: props.review.inputHash, choice })
    if (targetTaskId !== props.taskId) return
    if (data?.dispatchAccepted === false) {
      const msg = data.message || t('targetConflict.failed')
      errorMsg.value = msg
      toast.warning(msg)
      return
    }
    if (data?.queued === true) toast.info(data.message || t('scrape.savedQueued'))
    emit('resolved', { queued: data?.queued === true })
  } catch (error) {
    if (targetTaskId !== props.taskId) return
    const msg = extractApiError(error, t('targetConflict.failed')).message
    errorMsg.value = msg
    toast.error(msg)
  } finally {
    if (targetTaskId === props.taskId) {
      busy.value = false
      activeChoice.value = null
    }
  }
}
</script>

<template>
  <section class="conflict-panel" data-test="target-conflict-panel">
    <div class="conflict-head">
      <div class="conflict-title-row">
        <h2>{{ t('targetConflict.title') }}</h2>
        <span class="conflict-badge" :class="contentBadge.tone">{{ contentBadge.text }}</span>
      </div>
      <p class="conflict-path" :title="review.canonicalDestination">{{ targetLocationText }}</p>
    </div>

    <div class="conflict-compare">
      <div class="conflict-col">
        <div class="conflict-col-label">{{ t('targetConflict.existingFile') }}</div>
        <div class="conflict-col-val">
          <span>{{ review.existingSize >= 0 ? formatFileSize(review.existingSize) : t('targetConflict.unknownSize') }}</span>
          <span v-if="review.existingModifiedAt" class="conflict-meta">{{ formatDate(review.existingModifiedAt, 'full') }}</span>
        </div>
      </div>
      <div class="conflict-col">
        <div class="conflict-col-label">{{ t('targetConflict.incomingFile') }}</div>
        <div class="conflict-col-val">
          <span>{{ formatFileSize(review.incomingSize) }}</span>
          <span v-if="review.incomingModifiedAt" class="conflict-meta">{{ formatDate(review.incomingModifiedAt, 'full') }}</span>
        </div>
      </div>
    </div>

    <v-alert v-if="errorMsg" type="error" variant="tonal" density="compact" role="alert" data-testid="target-conflict-error">{{ errorMsg }}</v-alert>
    <p v-if="alreadyDecided" class="conflict-queued" data-testid="target-conflict-queued">{{ t('targetConflict.queued') }}</p>
    <div v-else class="conflict-actions">
      <v-btn v-if="review.contentMatches !== false" color="primary" variant="flat" size="small" :disabled="busy" :loading="activeChoice==='REUSE_EXISTING'" data-testid="target-conflict-reuse" @click="choose('REUSE_EXISTING')">{{ t('targetConflict.reuseExisting') }}</v-btn>
      <v-btn color="warning" variant="tonal" size="small" :disabled="busy" :loading="activeChoice==='OVERWRITE'" data-testid="target-conflict-overwrite" @click="choose('OVERWRITE')">{{ t('targetConflict.overwrite') }}</v-btn>
      <v-btn variant="tonal" size="small" :disabled="busy" :loading="activeChoice==='KEEP_BOTH'" data-testid="target-conflict-keep-both" @click="choose('KEEP_BOTH')">{{ t('targetConflict.keepBoth') }}</v-btn>
      <v-btn variant="text" size="small" :disabled="busy" :loading="activeChoice==='SKIP'" data-testid="target-conflict-skip" @click="choose('SKIP')">{{ t('targetConflict.skip') }}</v-btn>
    </div>
  </section>
</template>

<style scoped>
.conflict-panel {
  display: grid;
  gap: 12px;
  padding: 16px;
  border: 1px solid rgba(var(--v-theme-warning), 0.45);
  border-radius: 12px;
  margin-bottom: 16px;
  background: rgba(var(--v-theme-warning), 0.04);
}
.conflict-title-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.conflict-title-row h2 { font-size: 16px; margin: 0; }
.conflict-badge { font-size: 12px; padding: 2px 8px; border-radius: 999px; font-weight: 500; }
.conflict-badge.same { background: rgba(var(--v-theme-success), 0.14); color: rgb(var(--v-theme-success)); }
.conflict-badge.diff { background: rgba(var(--v-theme-warning), 0.16); color: rgb(var(--v-theme-warning)); }
.conflict-badge.unknown { background: rgba(var(--v-theme-info), 0.14); color: rgb(var(--v-theme-info)); }
.conflict-path { margin: 4px 0 0; font-size: 13px; color: rgb(var(--v-theme-on-surface-variant)); overflow-wrap: anywhere; }
.conflict-compare { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.conflict-col { padding: 10px 12px; border-radius: 8px; background: rgba(var(--v-theme-surface-variant), 0.45); }
.conflict-col-label { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); margin-bottom: 4px; }
.conflict-col-val { display: flex; align-items: baseline; gap: 10px; flex-wrap: wrap; font-size: 14px; font-weight: 600; }
.conflict-meta { font-size: 12px; font-weight: 400; color: rgb(var(--v-theme-on-surface-variant)); }
.conflict-queued { margin: 0; font-size: 13px; color: rgb(var(--v-theme-primary)); }
.conflict-actions { display: flex; gap: 8px; flex-wrap: wrap; }
@media (max-width: 600px) { .conflict-compare { grid-template-columns: 1fr; } }
</style>
