<script setup lang="ts">
/** Compact user-facing run outcome; technical execution plans are not page content. */
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { PipelineRun, PipelineRunDetail } from '../../api/types'
import { getRunStatusConfig, getRunTriggerLabelKey, isRunActive } from '@/constants/status'
import { formatDate, formatDuration } from '../../utils/format'
import RunOutcomeSummary from './RunOutcomeSummary.vue'

const props = defineProps<{
  jobId?: string
  run: PipelineRun | PipelineRunDetail | null
  /** 详情（含快照）加载中 */
  detailLoading: boolean
  /** 详情加载失败信息（快照区显示降级提示） */
  detailError: string
  /** 后台刷新（轮询/重连/事件）失败：已有内容保留，只给一句可重试的提示 */
  backgroundError?: string
  /** 取消请求进行中（防重复提交） */
  cancelLoading: boolean
}>()

const emit = defineEmits<{
  (e: 'cancel'): void
  (e: 'focus-files', status: string): void
  (e: 'retry-detail'): void
}>()

const { t } = useI18n()
const statusConfig = computed(() => getRunStatusConfig(props.run?.displayStatus||props.run?.status))
const attentionStatus=computed(()=>props.run?.status==='PENDING_ARBITRATION'?'PENDING_ARBITRATION':props.run?.status==='FAILED'?'FAILED':'')

/** 仅活跃 Run 可取消（QUEUED/RUNNING 可点击；CANCELLING 禁用；终态隐藏） */
const showCancelAction = computed(() => isRunActive(props.run?.status))
const cancelDisabled = computed(() => props.run?.status === 'CANCELLING' || props.cancelLoading)

const durationText = computed(() => {
  const run = props.run
  if (!run) return '-'
  if (run.startedAt && run.finishedAt) {
    return formatDuration(new Date(run.finishedAt).getTime() - new Date(run.startedAt).getTime())
  }
  // RUNNING / CANCELLING 均按当前时间增长（CANCELLING 未终态，无 finishedAt）
  if ((run.status === 'RUNNING' || run.status === 'CANCELLING') && run.startedAt) {
    return formatDuration(Date.now() - new Date(run.startedAt).getTime())
  }
  if (!run.startedAt) return t('run.waitingForStart')
  return '-'
})

/** 取消语义的状态消息（CANCELLING/CANCELLED）用中性样式，不与失败红色混淆 */
const statusMessageNeutral = computed(() =>
  props.run?.status === 'CANCELLING' || props.run?.status === 'CANCELLED')

/**
 * 批次进度（FIX-01 复核六轮）：计划总数只读自冻结清单（服务端 plannedTotal），
 * 未派发＝计划−已建任务行数；运行中随补位推进，取消后不再变化。
 * 无计划快照的历史记录（plannedTotal=null）显示未知，不猜数。
 */
const batchProgress = computed(() => {
  const run = props.run
  if (run?.plannedTotal == null) return null
  const dispatched = run.taskCount ?? 0
  const undispatched = Math.max(0, run.plannedTotal - dispatched)
  return { planned: run.plannedTotal, dispatched, undispatched }
})

function fmt(d: string | null): string {
  return d ? formatDate(d, 'full') : '-'
}
</script>

<template>
  <div class="ro-panel">
    <!-- 状态行 -->
    <template v-if="run">
    <div class="ro-status-row">
      <span class="ro-status" :style="{ background: statusConfig.hex }">
        <v-icon :icon="statusConfig.icon" size="12" class="mr-1" />
        {{ t(statusConfig.labelKey) }}
      </span>
      <span class="ro-trigger">{{ t('run.triggerLabel') }}: {{ t(getRunTriggerLabelKey(run?.triggerType)) }}</span>
      <!-- 批次总量与未派发数（FIX-01 复核六轮）：有冻结清单才显示计划口径，历史无快照＝未知 -->
      <span v-if="batchProgress" class="ro-tasks" data-testid="run-batch-progress">
        {{ t('run.plannedTotal') }} {{ batchProgress.planned }} ·
        {{ t('run.dispatched') }} {{ batchProgress.dispatched }} ·
        {{ t('run.undispatched') }} {{ batchProgress.undispatched }}
      </span>
      <span v-else-if="run?.taskCount != null && run?.taskCount > 0" class="ro-tasks" data-testid="run-batch-unknown">
        {{ t('run.taskCount') }}: {{ run.taskCount }} · {{ t('run.plannedTotal') }} {{ t('run.plannedUnknown') }}
      </span>
      <span v-else class="ro-tasks">{{ t('run.taskCount') }}: {{ run?.taskCount ?? '—' }}</span>
      <v-spacer />
      <v-tooltip location="bottom" :disabled="!cancelDisabled || !showCancelAction">
        <template #activator="{ props: tipProps }">
          <span v-bind="tipProps">
            <v-btn
              v-if="showCancelAction"
              size="x-small" variant="tonal" color="error" prepend-icon="mdi-cancel"
              :disabled="cancelDisabled" :loading="cancelLoading"
              data-testid="run-cancel-button"
              @click="emit('cancel')"
            >
              {{ run?.status === 'CANCELLING' ? t('run.cancellingInProgress') : t('run.cancelRun') }}
            </v-btn>
          </span>
        </template>
        {{ t('run.cancellingInProgressHint') }}
      </v-tooltip>
    </div>

    <div v-if="attentionStatus" class="ro-next-step">
      <p>{{t(attentionStatus==='FAILED'?'run.failedFilesHint':'run.reviewFilesHint')}}</p>
      <v-btn variant="tonal" :color="attentionStatus==='FAILED'?'error':'arbitration'" size="small" :disabled="detailLoading||!!detailError" @click="emit('focus-files',attentionStatus)">{{t(attentionStatus==='FAILED'?'run.viewFailedFiles':'run.viewReviewFiles')}}</v-btn>
    </div>

    <RunOutcomeSummary v-if="run?.taskCounts&&!detailError&&!detailLoading" :counts="run.taskCounts" interactive @select="emit('focus-files',$event)"/>    <!-- 时间行 -->
    <div class="ro-grid">
      <div class="ro-item"><span class="ro-k">{{ t('run.startedAt') }}</span><span class="ro-v">{{ fmt(run?.startedAt ?? null) }}</span></div>
      <div class="ro-item"><span class="ro-k">{{ t('run.finishedAt') }}</span><span class="ro-v">{{ fmt(run?.finishedAt ?? null) }}</span></div>
      <div class="ro-item"><span class="ro-k">{{ t('run.duration') }}</span><span class="ro-v">{{ durationText }}</span></div>
      <div class="ro-item" v-if="run?.cancelRequestedAt">
        <span class="ro-k">{{ t('run.cancelRequestedAt') }}</span><span class="ro-v">{{ fmt(run.cancelRequestedAt) }}</span>
      </div>
    </div>

    <!-- 错误/状态消息：errorMessage 只用于真失败；取消原因走 statusMessage（中性样式） -->
    <div v-if="run?.errorMessage" class="ro-error">{{ run.errorMessage }}</div>
    <div v-else-if="run?.statusMessage" :class="statusMessageNeutral ? 'ro-statusmsg' : 'ro-warn'">{{ run.statusMessage }}</div>

    <!-- 冻结计划的原件处理方式与执行同源（sourceFileActionSnapshot）；如实展示，不再恒报「保留原件」 -->
    <p v-if="(run as PipelineRunDetail)?.sourceFileActionSnapshot === 'COPY'" class="ro-statusmsg">{{ t('run.sourceActionCopied') }}</p>
    <p v-else-if="(run as PipelineRunDetail)?.sourceFileActionSnapshot === 'MOVE'" class="ro-statusmsg">{{ t('run.sourceActionMoved') }}</p>
    <p v-else-if="(run as PipelineRunDetail)?.sourceFileActionSnapshot === 'NONE'" class="ro-statusmsg">{{ t('run.sourcePreserved') }}</p>
    </template>
    <v-progress-linear v-else-if="detailLoading" indeterminate color="primary" class="mb-2" />
    <div v-if="detailError" class="ro-error ro-error-retry" role="alert" data-testid="run-overview-error">
      <span>{{ detailError }}</span>
      <v-btn size="x-small" variant="tonal" color="primary" :loading="detailLoading" data-testid="run-overview-retry" @click="emit('retry-detail')">{{ t('common.retry') }}</v-btn>
    </div>
    <!-- 后台刷新失败：已有统计留在原位，只追加一条轻提示，不把面板换成错误页 -->
    <div v-if="backgroundError" class="ro-background-error" role="status" data-testid="run-overview-background-error">
      <span>{{ t('run.backgroundRefreshFailed', { reason: backgroundError }) }}</span>
      <v-btn size="x-small" variant="text" color="primary" data-testid="run-overview-background-retry" @click="emit('retry-detail')">{{ t('common.retry') }}</v-btn>
    </div>
  </div>
</template>

<style scoped>
.ro-status-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 12px; }
.ro-status {
  display: inline-flex; align-items: center;
  font-size: 11px; font-weight: 600; padding: 3px 10px; border-radius: 4px;
  color: rgb(var(--v-theme-on-surface));
}
.ro-trigger, .ro-tasks { font-size: 13px; color: rgb(var(--v-theme-on-surface-variant)); }

.ro-next-step{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:12px;margin:16px 0 20px;padding:16px;border-radius:12px;background:rgb(var(--v-theme-surface-variant))}.ro-next-step p{font-size:14px;line-height:1.7;margin:0;flex:1 1 260px}
.ro-grid { display: flex;flex-wrap:wrap;gap:14px 32px; }
.ro-grid .ro-item{display:flex;flex-direction:column;gap:3px}.ro-grid .ro-v{text-align:left}
.ro-item { display: flex; justify-content: space-between; gap: 8px; font-size: 13px; padding: 4px 0; }
.ro-k { color: rgb(var(--v-theme-on-surface-variant)); white-space: nowrap; }
.ro-v { color: rgb(var(--v-theme-on-surface)); text-align: right; overflow-wrap:anywhere; }
.ro-v.mono { font-family: 'JetBrains Mono', monospace; font-size: 11px; }

.ro-error {
  margin-top: 8px; font-size: 12px; color: rgb(var(--v-theme-error));
  background: rgba(var(--v-theme-error), 0.08); border-radius: 6px; padding: 6px 10px;
  word-break: break-all;
}
.ro-error-retry {
  display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap;
}
.ro-background-error {
  display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap;
  margin-top: 10px; padding: 6px 10px; border-radius: 8px; font-size: 12px; line-height: 1.6;
  color: rgba(var(--v-theme-on-surface), .72); background: rgba(var(--v-theme-on-surface), .06);
}
.ro-warn {
  margin-top: 8px; font-size: 12px; color: rgb(var(--v-theme-warning));
  background: rgba(var(--v-theme-warning), 0.08); border-radius: 6px; padding: 6px 10px;
  word-break: break-all;
}
.ro-statusmsg {
  margin-top: 8px; font-size: 12px; color: rgb(var(--v-theme-on-surface-variant));
  background: rgb(var(--v-theme-surface-variant)); border-radius: 6px; padding: 6px 10px;
  word-break: break-all;
}

</style>
