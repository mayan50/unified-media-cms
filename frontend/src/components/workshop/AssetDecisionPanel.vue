<script setup lang="ts">
/**
 * 通用资产裁决面板（PLUGIN-01C）— 一页展示当前 Task 的全部待裁决槽位。
 * <p>
 * 契约：
 * <ul>
 *   <li>ONE 槽位单选、MANY 槽位多选；必选槽位不可空提交；可选槽位允许"不采用"；</li>
 *   <li>一次提交全部决定（批量 resolve）；提交期间防重复点击；</li>
 *   <li>400/409/404/5xx 稳定错误提示；成功后向上冒泡刷新；</li>
 *   <li>候选摘要只含脱敏来源（sourceReferenceDisplay）—— 原始 URL/token 不进 DOM。</li>
 * </ul>
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getAssetDecisions, resolveAssetDecisions } from '../../api/endpoints'
import type { AssetDecisionDto } from '../../api/types'
import { extractApiError } from '../../utils/apiError'

const props = defineProps<{ taskId: string; hideEmpty?: boolean }>()
const emit = defineEmits<{ (e: 'resolved', payload?: { queued?: boolean }): void }>()

const { t } = useI18n()

const decisions = ref<AssetDecisionDto[]>([])
const loading = ref(false)
const submitting = ref(false)
const errorMsg = ref('')
let loadRequest = 0
/** decisionId → 选中的候选 ID 列表 */
const selections = ref<Record<string, string[]>>({})
/** decisionId → 明确不采用（可选槽位） */
const dismissals = ref<Record<string, boolean>>({})

const pendingDecisions = computed(() => decisions.value.filter(d => d.status === 'PENDING'))
const resolvedDecisions = computed(() => decisions.value.filter(d => d.status !== 'PENDING'))
const hasPending = computed(() => pendingDecisions.value.length > 0)

const cardinalityLabel = (c: string): string => {
  switch (c) {
    case 'ONE': return '1'
    case 'OPTIONAL_ONE': return '0..1'
    case 'MANY': return '0..*'
    case 'NON_EMPTY_MANY': return '1..*'
    default: return c
  }
}

/** 槽位基数（DTO 顶层 slotCardinality —— 权威来源，不从候选摘要推断）。 */
function slotCardinalityOf(d: AssetDecisionDto): string {
  return d.slotCardinality ?? 'ONE'
}

/** 多值槽位判定：后端 slotCardinality 为权威来源。 */
function multiSelect(d: AssetDecisionDto): boolean {
  const c = slotCardinalityOf(d)
  return c === 'MANY' || c === 'NON_EMPTY_MANY'
}

function canSubmit(): boolean {
  if (!hasPending.value) return false
  for (const d of pendingDecisions.value) {
    if (dismissals.value[d.decisionId]) {
      // 明确不采用：仅可选槽位允许
      if (d.requiredSlot) return false
      continue
    }
    const sel = selections.value[d.decisionId] || []
    if (sel.length === 0) return false // 必选不可空；可选也需显式选择或不采用
    if (!multiSelect(d) && sel.length > 1) return false
  }
  return true
}

async function load() {
  const req = ++loadRequest
  const targetTaskId = props.taskId
  loading.value = true
  errorMsg.value = ''
  try {
    const { data } = await getAssetDecisions(targetTaskId)
    if (req !== loadRequest || targetTaskId !== props.taskId) return
    decisions.value = data
    // 预选：仅后端推荐（recommendedCandidateId）—— 绝不猜测第一个候选
    const nextSel: Record<string, string[]> = {}
    const nextDismiss: Record<string, boolean> = {}
    for (const d of pendingDecisions.value) {
      const recommended = d.recommendedCandidateId
        && d.candidateSummaries.some(s => s.candidateId === d.recommendedCandidateId)
        ? [d.recommendedCandidateId]
        : []
      nextSel[d.decisionId] = recommended
      nextDismiss[d.decisionId] = false
    }
    selections.value = nextSel
    dismissals.value = nextDismiss
  } catch (e: unknown) {
    if (req !== loadRequest || targetTaskId !== props.taskId) return
    const info = extractApiError(e, t('workshop.loadFailed'))
    errorMsg.value = info.message
  } finally {
    if (req === loadRequest && targetTaskId === props.taskId) loading.value = false
  }
}

function toggle(d: AssetDecisionDto, candidateId: string) {
  if (d.status !== 'PENDING') return
  const multi = multiSelect(d)
  const current = selections.value[d.decisionId] || []
  if (multi) {
    selections.value[d.decisionId] = current.includes(candidateId)
      ? current.filter(c => c !== candidateId)
      : [...current, candidateId]
  } else {
    selections.value[d.decisionId] = [candidateId]
  }
  dismissals.value[d.decisionId] = false
}

function setDismiss(d: AssetDecisionDto) {
  if (d.requiredSlot) return
  dismissals.value[d.decisionId] = true
  selections.value[d.decisionId] = []
}

async function submitAll() {
  if (submitting.value || !canSubmit()) return
  const targetTaskId = props.taskId
  submitting.value = true
  errorMsg.value = ''
  try {
    const requests = pendingDecisions.value.map(d => ({
      decisionId: d.decisionId,
      expectedDecisionId: d.id,
      selectedCandidateIds: dismissals.value[d.decisionId] ? [] : (selections.value[d.decisionId] || []),
      dismiss: !!dismissals.value[d.decisionId],
    }))
    const { data } = await resolveAssetDecisions(targetTaskId, { requests })
    if (targetTaskId !== props.taskId) return
    if (isDispatchRejected(data)) {
      // 503：恢复派发被拒 —— Run/Task 已终结，展示错误并刷新真实状态
      errorMsg.value = t('workshop.assetDecisionDispatchFailed')
      await load()
      return
    }
    if (!data.allResolved) {
      errorMsg.value = t('workshop.assetDecisionPartial')
      await load()
      return
    }
    const queued = Boolean((data as { queued?: boolean })?.queued)
    await load()
    if (targetTaskId !== props.taskId) return
    emit('resolved', { queued })
  } catch (e: unknown) {
    if (targetTaskId !== props.taskId) return
    // 409/候选消失：先刷新真实状态（load 会清空 errorMsg，故后赋值），再展示错误
    if (isConflict(e)) {
      await load()
      if (targetTaskId !== props.taskId) return
    }
    const info = extractApiError(e, t('workshop.assetDecisionFailed'))
    errorMsg.value = info.message
  } finally {
    if (targetTaskId === props.taskId) submitting.value = false
  }
}

/** 503 RESUME_DISPATCH_REJECTED 响应（HTTP 200 不会出现；仅类型收窄用） */
function isDispatchRejected(data: unknown): boolean {
  const obj = data as { error?: { code?: string } } | null
  return obj?.error?.code === 'RESUME_DISPATCH_REJECTED'
}

function isConflict(e: unknown): boolean {
  const status = (e as { response?: { status?: number } })?.response?.status
  return status === 409 || status === 400
}

watch(() => props.taskId, (id) => {
  ++loadRequest
  decisions.value = []
  errorMsg.value = ''
  submitting.value = false
  if (id) void load()
}, { immediate: true })

defineExpose({ load })
</script>

<template>
  <v-card v-if="!hideEmpty || loading || errorMsg || decisions.length" data-testid="asset-decision-panel" class="mb-4">
    <v-card-title class="text-h6 d-flex align-center ga-2">
      {{ t('workshop.assetDecisions') }}
      <v-chip v-if="hasPending" color="warning" size="small" data-testid="asset-decision-pending-count">
        {{ pendingDecisions.length }}
      </v-chip>
    </v-card-title>
    <v-card-text>
      <v-alert v-if="errorMsg" type="error" variant="tonal" density="compact" class="mb-3"
               data-testid="asset-decision-error">
        {{ errorMsg }}
      </v-alert>

      <div v-if="loading" class="text-body-2 text-medium-emphasis">{{ t('common.loading') }}</div>

      <template v-else>
        <div v-if="decisions.length === 0" class="text-body-2 text-medium-emphasis"
             data-testid="asset-decision-empty">
          {{ t('workshop.assetDecisionNone') }}
        </div>

        <!-- 待裁决槽位 -->
        <div v-for="d in pendingDecisions" :key="d.decisionId" class="ad-slot mb-4"
             :data-testid="'asset-decision-slot-' + d.slotKey">
          <div class="d-flex align-center ga-2 mb-2">
            <span class="text-subtitle-2">{{ d.slotKey }}</span>
            <v-chip size="x-small" variant="tonal">{{ d.roleName }}</v-chip>
            <v-chip size="x-small" variant="tonal" data-testid="asset-decision-cardinality">
              {{ cardinalityLabel(slotCardinalityOf(d)) }}
            </v-chip>
            <v-chip v-if="d.requiredSlot" size="x-small" color="warning" data-testid="asset-decision-required">
              {{ t('workshop.assetDecisionRequired') }}
            </v-chip>
            <v-chip size="x-small" color="warning" class="ml-auto">{{ t('workshop.assetDecisionPending') }}</v-chip>
          </div>
          <div v-for="s in d.candidateSummaries" :key="String(s.candidateId)" class="ad-candidate"
               :data-testid="'asset-decision-candidate-' + s.candidateId">
            <v-checkbox
              v-if="multiSelect(d)"
              :model-value="(selections[d.decisionId] || []).includes(String(s.candidateId))"
              hide-details density="compact"
              @update:model-value="toggle(d, String(s.candidateId))"
            >
              <template #label>
                <span class="ad-summary">
                  <code>{{ s.candidateId }}</code> · {{ s.source }} ·
                  {{ s.mediaFormat }} ·
                  {{ t('workshop.assetDecisionScore') }} {{ Number(s.adjustedScore).toFixed(2) }}
                  <span class="text-medium-emphasis">({{ s.sourceReferenceDisplay }})</span>
                </span>
              </template>
            </v-checkbox>
            <v-radio-group v-else :model-value="(selections[d.decisionId] || [])[0]" hide-details density="compact"
                           @update:model-value="toggle(d, String(s.candidateId))">
              <v-radio :value="String(s.candidateId)">
                <template #label>
                  <span class="ad-summary">
                    <code>{{ s.candidateId }}</code> · {{ s.source }} ·
                    {{ s.mediaFormat }} ·
                    {{ t('workshop.assetDecisionScore') }} {{ Number(s.adjustedScore).toFixed(2) }}
                    <span class="text-medium-emphasis">({{ s.sourceReferenceDisplay }})</span>
                  </span>
                </template>
              </v-radio>
            </v-radio-group>
          </div>
          <v-btn
            v-if="!d.requiredSlot"
            size="small" variant="text" class="mt-1"
            :data-testid="'asset-decision-dismiss-' + d.slotKey"
            :disabled="submitting"
            @click="setDismiss(d)"
          >
            {{ t('workshop.assetDecisionDismiss') }}
          </v-btn>
        </div>

        <!-- 批量提交 -->
        <div v-if="hasPending" class="d-flex ga-2 align-center">
          <v-btn
            color="primary" :loading="submitting" :disabled="!canSubmit()"
            data-testid="asset-decision-submit"
            @click="submitAll"
          >
            {{ t('workshop.assetDecisionSubmitAll') }}
          </v-btn>
          <span v-if="!canSubmit()" class="text-caption text-medium-emphasis">
            {{ t('workshop.assetDecisionIncomplete') }}
          </span>
        </div>

        <!-- 已决议（只读历史） -->
        <div v-if="resolvedDecisions.length" class="mt-4">
          <div class="text-caption text-medium-emphasis mb-1">{{ t('workshop.assetDecisionResolvedTitle') }}</div>
          <div v-for="d in resolvedDecisions" :key="d.decisionId" class="text-body-2">
            <code>{{ d.slotKey }}</code> · {{ d.status }} ·
            {{ d.resolutionType }} · {{ (d.selectedCandidateIds || []).join(', ') }}
          </div>
        </div>
      </template>
    </v-card-text>
  </v-card>
</template>

<style scoped>
.ad-slot {
  border: 1px solid rgb(var(--v-border-color));
  border-radius: 8px;
  padding: 8px 12px;
}
.ad-candidate {
  margin-bottom: 2px;
}
.ad-summary { font-size: 12px; }
</style>
