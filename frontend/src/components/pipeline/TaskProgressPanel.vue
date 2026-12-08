<script setup lang="ts">
/**
 * 单文件处理进度（一期：整理运行的进度反馈）
 *
 * 目标：用户停在一个页面就知道这本文件在做什么、卡在哪里、要不要自己动手。
 * 只读后端已记录的字段（见 utils/taskProgress.ts），不根据更新时间猜耗时、不给虚假百分比。
 * 阶段耗时仅在某阶段确有起止时间时显示；页数只在后端写入 OCR 进度时显示。
 */
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { PipelineTask } from '@/api/types'
import { taskProgress, progressParams, stageElapsedText } from '@/utils/taskProgress'

const props = defineProps<{
  task: PipelineTask
  /** 紧凑版用于运行任务列表的一行，减少纵向占用 */
  compact?: boolean
  /**
   * 重试已受理、本次尝试还没出现在数据里：读到的仍是上一轮 FAILED，
   * 此时不把旧结论当现状（不显示「需要你处理 / 已中断」）。
   */
  awaitingRetry?: boolean
}>()

const { t } = useI18n()
const progress = computed(() => taskProgress(props.task))
const activityText = computed(() => {
  if (props.awaitingRetry) return t('progress.waitingThisAttempt')
  const key = progress.value.activityKey
  return key ? t(key, progressParams(progress.value)) : ''
})
/** 跟进期间不以旧结论判断「是否需要你处理」。 */
const needsUser = computed(() => !props.awaitingRetry && progress.value.needsUser)
const pageText = computed(() => {
  const pages = progress.value.pages
  return pages ? t('progress.pagesSuffix', {completed: pages.completed, total: pages.total}) : ''
})
/** 紧凑模式是否还有未收尾的阶段（进行中/等待）；全部完成就只显示一行结论。 */
const hasOpenStep = computed(() => progress.value.steps.some(step => step.state === 'active' || step.state === 'waiting'))
const pagePercent = computed(() => {
  const pages = progress.value.pages
  if (!pages || pages.total <= 0) return null
  return Math.min(100, Math.round((pages.completed / pages.total) * 100))
})
function stepLabel(step: {key: string}) {
  return t(`progress.stages.${step.key}`)
}
function stepStateText(state: string) {
  return t(`progress.step${state[0]!.toUpperCase()}${state.slice(1)}`)
}
function clock(value: string | null) {
  if (!value || !Number.isFinite(Date.parse(value))) return ''
  return new Date(value).toLocaleTimeString([], {hour: '2-digit', minute: '2-digit'})
}
</script>

<template>
  <section class="tp" :class="{'tp-compact':compact}" data-testid="task-progress" :data-activity="progress.activityKey || ''">
    <!-- 首行：现在在做什么 + 要不要我处理 -->
    <header class="tp-head">
      <span class="tp-now" :class="{'tp-now-active':progress.activityLive}" role="status" data-testid="task-progress-activity">
        {{ activityText }}
      </span>
      <span class="tp-need" :class="needsUser || (!awaitingRetry && progress.activityKey==='progress.stopped') ? 'tp-need-you' : 'tp-need-none'" data-testid="task-progress-need">
        {{ needsUser || (!awaitingRetry && progress.activityKey==='progress.stopped') ? t('progress.needsYou') : t('progress.noAction') }}
      </span>
    </header>

    <!-- 已裁决排队：沿用现有自动续跑语义，刷新/返回列表后也能认出来 -->
    <p v-if="progress.resumeQueued" class="tp-queued" data-testid="task-progress-resume-queued">
      <v-icon icon="mdi-timer-sand" size="14" aria-hidden="true" />
      {{ t('progress.resumeQueued') }}
    </p>
    <p v-if="progress.archiveFocus?.status === 'FAILED'" class="tp-archive-failed" data-testid="task-progress-archive-stage">
      {{ t(`progress.stages.ARCHIVE`) }} · {{ t(`progress.archiveStage.${progress.archiveFocus.key}`) }}
    </p>

    <!-- 扫描页数：后端有页数才显示，并按完成数推进 -->
    <div v-if="pagePercent !== null" class="tp-pages" data-testid="task-progress-pages">
      <v-progress-linear :model-value="pagePercent" height="4" rounded color="primary" />
      <span class="tp-pages-text">{{ pageText }}</span>
    </div>

    <!-- 阶段：只列后端已有依据的阶段，未开始的不显示预计。
         紧凑列表里已完成的任务只保留上面那一行，避免每行重复四个「已完成」。 -->
    <ol v-if="progress.hasRecordedStages && (!compact || hasOpenStep)" class="tp-steps" data-testid="task-progress-steps">
      <li v-for="step in progress.steps" :key="step.key" class="tp-step" :class="`is-${step.state}`" :data-stage="step.key" :data-state="step.state">
        <span class="tp-dot" aria-hidden="true" />
        <span class="tp-step-name">{{ stepLabel(step) }}</span>
        <span class="tp-step-state">{{ stepStateText(step.state) }}</span>
        <span v-if="stageElapsedText(step.elapsedSeconds)" class="tp-step-time" data-testid="task-progress-stage-elapsed">
          {{ t('progress.stageElapsed', {value: stageElapsedText(step.elapsedSeconds)}) }}
        </span>
        <span v-else-if="clock(step.finishedAt)" class="tp-step-time" data-testid="task-progress-stage-recorded">
          {{ t('progress.recordedAt', {time: clock(step.finishedAt)}) }}
        </span>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.tp { min-width:0; }
.tp-head { display:flex; align-items:baseline; justify-content:space-between; gap:10px; flex-wrap:wrap; }
.tp-now { font-size:14px; font-weight:600; line-height:1.5; overflow-wrap:anywhere; }
.tp-now-active { color:rgb(var(--v-theme-primary)); }
.tp-need { font-size:12px; font-weight:600; padding:1px 8px; border-radius:10px; white-space:nowrap; }
.tp-need-you { color:rgb(var(--v-theme-arbitration)); background:rgba(var(--v-theme-arbitration),.12); }
.tp-need-none { color:rgb(var(--v-theme-on-surface-variant)); background:rgba(var(--v-theme-on-surface),.06); }
.tp-queued { display:flex; align-items:center; gap:6px; margin:8px 0 0; font-size:13px; line-height:1.6;
  color:rgb(var(--v-theme-on-surface-variant)); background:rgba(var(--v-theme-info),.08); border-radius:8px; padding:6px 10px; }
.tp-archive-failed { margin:8px 0 0; font-size:12px; color:rgb(var(--v-theme-warning)); }
.tp-pages { display:flex; align-items:center; gap:10px; margin-top:10px; }
.tp-pages :deep(.v-progress-linear) { flex:1 1 auto; }
.tp-pages-text { font-size:12px; color:rgb(var(--v-theme-on-surface-variant)); font-variant-numeric:tabular-nums; white-space:nowrap; }
.tp-steps { list-style:none; margin:10px 0 0; padding:0; display:flex; flex-wrap:wrap; gap:8px 16px; }
.tp-step { display:inline-flex; align-items:center; gap:6px; font-size:12px; color:rgb(var(--v-theme-on-surface-variant)); min-width:0; }
.tp-dot { width:8px; height:8px; border-radius:50%; background:rgba(var(--v-theme-on-surface),.22); flex:0 0 auto; }
.tp-step.is-done .tp-dot { background:rgb(var(--v-theme-success)); }
.tp-step.is-active .tp-dot { background:rgb(var(--v-theme-primary)); }
.tp-step.is-waiting .tp-dot { background:rgb(var(--v-theme-arbitration)); }
.tp-step.is-active .tp-step-name, .tp-step.is-waiting .tp-step-name { color:rgb(var(--v-theme-on-surface)); font-weight:600; }
.tp-step-state { color:inherit; }
.tp-step.is-waiting .tp-step-state { color:rgb(var(--v-theme-arbitration)); }
.tp-step-time { color:rgb(var(--v-theme-on-surface-variant)); font-variant-numeric:tabular-nums; opacity:.85; }
.tp-compact .tp-head { justify-content:flex-start; align-items:center; gap:8px; flex-wrap:nowrap; }
.tp-compact .tp-now { font-size:13px; font-weight:500; white-space:nowrap; }
.tp-compact .tp-need-none { background:transparent; padding:0; font-size:11px; font-weight:400; opacity:.45; }
.tp-compact .tp-steps { gap:6px 12px; }
.tp-compact .tp-step-time { display:none; }
@media (max-width:600px) {
  .tp-steps { flex-direction:column; gap:5px; }
  .tp-head { gap:6px; }
}
@media (prefers-reduced-motion:reduce) { .tp * { transition:none; } }
</style>
