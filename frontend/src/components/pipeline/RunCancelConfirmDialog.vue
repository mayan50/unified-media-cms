<script setup lang="ts">
/**
 * Run 取消确认对话框（DEV-06D.2）— 展示 Run 标识/当前状态/取消语义说明，
 * 可选原因（≤500 字符，超长禁确认）。关闭不发送请求；确认由父组件调用 API。
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { PipelineRunStatus } from '@/api/types'
import { getRunStatusConfig } from '@/constants/status'

const MAX_REASON_LENGTH = 500

const props = defineProps<{
  modelValue: boolean
  /** 取消请求进行中（防重复提交） */
  loading: boolean
  runId: string
  runStatus: PipelineRunStatus | null
  /** 后端 400 等错误信息（对话框内展示，保持打开） */
  error: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'confirm', reason: string): void
}>()

const { t } = useI18n()

const reason = ref('')
/** 用户输入长度（v-textarea counter 用） */
const reasonLength = computed(() => reason.value.length)
/** 超长禁确认（maxlength 兜底 + 显式禁用，粘贴超限也拦截） */
const canConfirm = computed(() => reasonLength.value <= MAX_REASON_LENGTH)

watch(() => props.modelValue, (open) => {
  if (open) {
    reason.value = ''
  }
})

function close() { emit('update:modelValue', false) }

function confirm() {
  if (props.loading || !canConfirm.value) return
  // 空原因不发送空字符串：trim 后为空 → 不携带 reason
  emit('confirm', reason.value.trim())
}
</script>

<template>
  <v-dialog :model-value="modelValue" max-width="520" @update:model-value="emit('update:modelValue', $event)">
    <v-card data-testid="run-cancel-dialog">
      <v-card-title class="text-h6">{{ t('run.cancelDialogTitle') }}</v-card-title>
      <v-card-text>
        <div class="d-flex align-center ga-2 mb-3">
          <code class="rcd-run-id" :data-testid="'run-cancel-run-id'">{{ runId.substring(0, 8) }}</code>
          <span
            v-if="runStatus"
            class="rcd-status"
            :style="{ background: getRunStatusConfig(runStatus).hex }"
            data-testid="run-cancel-status"
          >
            <v-icon :icon="getRunStatusConfig(runStatus).icon" size="10" class="mr-1" />
            {{ t(getRunStatusConfig(runStatus).labelKey) }}
          </span>
        </div>
        <div class="text-body-2 text-medium-emphasis mb-3" data-testid="run-cancel-intro">
          {{ t('run.cancelDialogIntro') }}
        </div>
        <v-textarea
          v-model="reason"
          :label="t('run.cancelReasonLabel')"
          :counter="MAX_REASON_LENGTH"
          :maxlength="MAX_REASON_LENGTH"
          :rows="3"
          density="compact"
          variant="outlined"
          data-testid="run-cancel-reason"
        />
        <v-alert v-if="error" type="error" variant="tonal" density="compact" class="mt-3" data-testid="run-cancel-error">
          {{ error }}
        </v-alert>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn :disabled="loading" @click="close" data-testid="run-cancel-keep-waiting">
          {{ t('run.cancelKeepWaiting') }}
        </v-btn>
        <v-btn
          color="error" :loading="loading" :disabled="!canConfirm"
          data-testid="run-cancel-confirm"
          @click="confirm"
        >
          {{ t('run.cancelConfirm') }}
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.rcd-run-id { font-family: 'JetBrains Mono', monospace; font-size: 12px; }
.rcd-status {
  display: inline-flex; align-items: center;
  font-size: 10px; font-weight: 600; padding: 2px 8px; border-radius: 4px;
  color: rgb(var(--v-theme-on-surface)); white-space: nowrap;
}
</style>
