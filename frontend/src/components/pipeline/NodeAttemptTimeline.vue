<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { formatDate as formatDateUtil } from '@/utils/format'
import { getNodeLogStatusConfig } from '@/constants/status'
import type { NodeAttempt } from '@/api/types'
import NodeRetryConfirmDialog from './NodeRetryConfirmDialog.vue'
import NodeLogExcerpt from './NodeLogExcerpt.vue'
import { nodeDisplayLabel } from '@/utils/nodePresentation'

const { t } = useI18n()
// Only known system labels are translated; custom plugin/user labels remain intact.
function displayNodeLabel(attempt: NodeAttempt) {
  const label = attempt.nodeLabel || attempt.nodeName || ''
  return nodeDisplayLabel(label, key => t(key))
}
function displayAttemptMessage(attempt: NodeAttempt) {
  return attempt.status === 'SKIPPED' && attempt.errorMessage === 'Precondition not met'
    ? t('nodePresentation.notApplicable') : attempt.errorMessage
}

const props = defineProps<{
  attempts: NodeAttempt[]
  /** 任务当前状态（RUNNING 时禁止重试按钮） */
  taskStatus?: string | null
  /** 节点重试 API 执行中（由父组件驱动确认对话框 loading 态，DEV-05） */
  retrying?: boolean
  /** 节点重试失败信息（由父组件写入，展示在确认对话框内，DEV-05） */
  retryError?: string
  /** 详情页紧凑展示；原始日志内容仍可展开查看。 */
  compact?: boolean
}>()

function logText(attempt: NodeAttempt) {
  const text = attempt.logOutput || ''
  if (!props.compact || expandedLogs.value.has(attempt.id)) return text
  const lines = text.split('\n')
  const heading = (lines[0] || '').replace(/^\s*\d+\s+/, '').trim()
  // Only remove an exact duplicate heading, never infer business results from logs.
  if ([attempt.nodeLabel, attempt.nodeName].includes(heading) && lines.length > 1) return lines.slice(1).join('\n').trim()
  return text
}

const emit = defineEmits<{
  (e: 'retry', attempt: NodeAttempt): void
  (e: 'refresh'): void
}>()

// ── 按 taskAttemptNo 分组（升序）；最新轮次默认展开 ──
interface AttemptRound {
  taskAttemptNo: number
  triggerType: string
  attempts: NodeAttempt[]
  startTime: string | null
  endTime: string | null
  totalDurationMs: number
  finalStatus: string
}

const rounds = computed<AttemptRound[]>(() => {
  const map = new Map<number, NodeAttempt[]>()
  for (const a of props.attempts) {
    const no = a.taskAttemptNo ?? 1
    if (!map.has(no)) map.set(no, [])
    map.get(no)!.push(a)
  }
  return [...map.entries()]
    .sort((a, b) => a[0] - b[0])
    .map(([no, list]) => {
      const sorted = [...list].sort((x, y) => (x.sequenceNo ?? 0) - (y.sequenceNo ?? 0))
      const withTime = sorted.filter(a => a.startTime)
      const start = withTime.length ? withTime[0].startTime : null
      const endCandidates = sorted.filter(a => a.endTime)
      const end = endCandidates.length ? endCandidates[endCandidates.length - 1].endTime : null
      const totalMs = sorted.reduce((sum, a) => sum + (a.durationMs ?? 0), 0)
      // A successful final save must not hide earlier warnings or failures.
      let finalStatus = sorted.length ? sorted[sorted.length - 1].status : 'UNKNOWN'
      if (sorted.some(a => a.status === 'RUNNING')) finalStatus = 'RUNNING'
      else if (sorted.some(a => a.status === 'FAILED')) finalStatus = 'FAILED'
      else if (sorted.some(a => a.status === 'PENDING_ARBITRATION')) finalStatus = 'PENDING_ARBITRATION'
      else if (sorted.some(a => a.status === 'CANCELLED')) finalStatus = 'CANCELLED'
      else if (sorted.some(a => a.status === 'WARN')) finalStatus = 'WARN'
      else if (sorted.some(a => a.status === 'SUCCESS')) finalStatus = 'SUCCESS'
      return {
        taskAttemptNo: no,
        triggerType: sorted[0]?.triggerType || 'INITIAL',
        attempts: sorted,
        startTime: start,
        endTime: end,
        totalDurationMs: totalMs,
        finalStatus,
      }
    })
})

const expandedRounds = ref<Set<number>>(new Set())
const expandedLogs = ref<Set<string>>(new Set())

watch(rounds, (rs) => {
  if (!rs.length) return
  const latest = rs[rs.length - 1].taskAttemptNo
  if (!expandedRounds.value.has(latest)) {
    expandedRounds.value = new Set([...expandedRounds.value, latest])
  }
}, { immediate: true })

function toggleRound(no: number) {
  const s = new Set(expandedRounds.value)
  if (s.has(no)) s.delete(no); else s.add(no)
  expandedRounds.value = s
}
function toggleLog(id: string) {
  const s = new Set(expandedLogs.value)
  if (s.has(id)) s.delete(id); else s.add(id)
  expandedLogs.value = s
}

function st(s: string) { return getNodeLogStatusConfig(s) }
function fmt(d: string | null) { return d ? formatDateUtil(d, 'full') : '-' }
function fmtDuration(ms: number | null) {
  if (ms == null) return '-'
  if (ms < 1000) return ms + 'ms'
  if (ms < 60000) return (ms / 1000).toFixed(1) + 's'
  return (ms / 60000).toFixed(1) + 'min'
}

/** 可重试：静态前提满足 + Task 非 RUNNING */
function canRetry(a: NodeAttempt) {
  return a.retryable && props.taskStatus !== 'RUNNING'
}

// ── 重试确认对话框 ──
const retryDialog = ref(false)
const retryTarget = ref<NodeAttempt | null>(null)

function openRetry(a: NodeAttempt) {
  retryTarget.value = a
  retryDialog.value = true
}
defineExpose({ openRetry })


/** PLUGIN-03A：是否为自动重试的后续尝试（executionTryNo > 1） */
function isAutoRetryAttempt(a: NodeAttempt): boolean {
  return (a.executionTryNo ?? 1) > 1
}
</script>

<template>
  <div class="nat-wrap" role="region" :aria-label="t('nodeAttempt.title')" tabindex="0">
    <div v-if="!rounds.length" class="nat-empty">{{ t('nodeAttempt.empty') }}</div>

    <div v-for="round in rounds" :key="round.taskAttemptNo" class="nat-round">
      <!-- 轮次标题 -->
      <button type="button" class="nat-round-head" :aria-expanded="expandedRounds.has(round.taskAttemptNo)" @click="toggleRound(round.taskAttemptNo)">
        <v-icon
          :icon="expandedRounds.has(round.taskAttemptNo) ? 'mdi-chevron-down' : 'mdi-chevron-right'"
          size="16"
        />
        <span class="nat-round-title">{{ t('nodeAttempt.round', { no: round.taskAttemptNo }) }}</span>
        <span class="nat-trigger" :class="'trigger-' + round.triggerType">
          {{ t('nodeAttempt.triggerType.' + (round.triggerType in {} ? 'UNKNOWN' : round.triggerType)) }}
        </span>
        <span class="nat-round-status" :style="{ color: st(round.finalStatus).color }">
          {{ st(round.finalStatus).label }}
        </span>
        <span class="nat-round-meta">{{ round.attempts.length }} · {{ fmtDuration(round.totalDurationMs) }}</span>
        <span v-if="round.startTime" class="nat-round-time">{{ fmt(round.startTime) }}</span>
      </button>

      <!-- 轮次内容 -->
      <div v-if="expandedRounds.has(round.taskAttemptNo)" class="nat-round-body">
        <div v-for="attempt in round.attempts" :key="attempt.id" class="nat-item">
          <div class="nat-rail">
            <div class="nat-dot" :style="{ background: st(attempt.status).color }"></div>
          </div>
          <div class="nat-body">
            <div class="nat-head">
              <span class="nat-label" :title="[attempt.nodeId,fmt(attempt.startTime)].filter(Boolean).join(' · ')">{{ displayNodeLabel(attempt) }}</span>
              <span class="nat-status" :style="{ color: st(attempt.status).color }">{{ st(attempt.status).label }}</span>
              <!-- PLUGIN-03A：失败策略 + 第 X/Y 次自动尝试 -->
              <span v-if="attempt.failureMode === 'BEST_EFFORT'&&['FAILED','WARN'].includes(attempt.status)" class="nat-legacy-chip">{{ t('nodeAttempt.failureMode.BEST_EFFORT') }}</span>
              <span v-if="isAutoRetryAttempt(attempt)" class="nat-legacy-chip">
                {{ t('nodeAttempt.autoTry', { no: attempt.executionTryNo, limit: attempt.executionTryLimit }) }}
              </span>
              <span class="nat-duration">{{ fmtDuration(attempt.durationMs) }}</span>

              <!-- 重试按钮（仅最新失败且可重试）；retryable=false 时保留占位用于 tooltip 展示阻断原因 -->
              <v-tooltip v-if="attempt.retryable || (attempt.retryBlockedReason&&['FAILED','WARN','PENDING_ARBITRATION'].includes(attempt.status))" location="top" max-width="320">
                <template #activator="{ props: tipProps }">
                  <span v-bind="tipProps" class="nat-retry-wrap">
                    <v-btn
                      v-if="canRetry(attempt)"
                      size="x-small" variant="tonal" color="warning"
                      prepend-icon="mdi-restart"
                      data-testid="node-retry-btn"
                      @click.stop="openRetry(attempt)"
                    >{{ t('nodeAttempt.retryFromNode') }}</v-btn>
                    <v-icon v-else-if="attempt.retryBlockedReason" icon="mdi-lock-outline" size="14" data-testid="node-retry-blocked-icon" />
                  </span>
                </template>
                <span v-if="attempt.retryBlockedReason">{{ attempt.retryBlockedReason }}</span>
                <span v-else-if="taskStatus === 'RUNNING'">{{ t('run.status.RUNNING') }}</span>
                <span v-else>{{ t('nodeAttempt.retryFromNode') }}</span>
              </v-tooltip>
            </div>
            <div v-if="expandedLogs.has(attempt.id)" class="nat-time">{{ fmt(attempt.startTime) }}<span v-if="attempt.nodeId"> · {{attempt.nodeId}}</span></div>
            <div v-if="attempt.errorMessage" :class="attempt.status === 'SKIPPED' ? 'nat-time' : 'nat-error'">{{ displayAttemptMessage(attempt) }}</div>

            <NodeLogExcerpt v-if="attempt.logOutput" :text="logText(attempt)" :label="t('nodeAttempt.logLabel',{name:displayNodeLabel(attempt)})" :expanded="expandedLogs.has(attempt.id)" @toggle="toggleLog(attempt.id)"/>
          </div>
        </div>
      </div>
    </div>

    <NodeRetryConfirmDialog
      v-model="retryDialog"
      :loading="props.retrying ?? false"
      :error="props.retryError ?? ''"
      :attempt="retryTarget"
      @confirm="emit('retry', retryTarget!)"
    />
  </div>
</template>

<style scoped>
.nat-wrap { display: flex; flex-direction: column; gap: 8px; max-height: 560px; overflow-y: auto; }
.nat-empty { text-align: center; padding: 24px; color: var(--text-muted); font-size: 13px; }

.nat-round { flex-shrink: 0; border-radius: 6px; overflow: hidden; }
.nat-round-head {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px;
  background: rgb(var(--v-theme-surface-variant)); cursor: pointer; user-select: none;
  flex-wrap: wrap; width:100%; border:0; color:inherit; font:inherit; text-align:left;
}
.nat-round-title { font-size: 13px; font-weight: 600; }
.nat-trigger {
  font-size: 10px; font-weight: 600; padding: 1px 6px; border-radius: 4px;
  background: rgba(var(--v-theme-primary),.12); color: rgb(var(--v-theme-primary));
}
.nat-trigger.trigger-LEGACY { background: rgba(255,255,255,.08); color: var(--text-muted); }
.nat-trigger.trigger-NODE_RETRY { background: rgba(240,168,64,.15); color: var(--warning); }
.nat-trigger.trigger-RESUME { background: rgba(56,161,105,.15); color: var(--success); }
.nat-round-status { font-size: 11px; font-weight: 600; }
.nat-round-meta { font-size: 11px; color: var(--text-muted); font-family: 'JetBrains Mono', monospace; }
.nat-round-time { font-size: 11px; color: var(--text-muted); margin-left: auto; }

.nat-round-body { padding: 4px 0; display: flex; flex-direction: column; }
.nat-item { display: flex; gap: 10px;padding:10px 2px; }
.nat-item+.nat-item{border-top:1px solid rgba(var(--v-border-color),.12)}
.nat-rail { display: flex; flex-direction: column; align-items: center; width: 14px; flex-shrink: 0; }
.nat-dot { width: 9px; height: 9px; border-radius: 50%; margin-top: 6px; flex-shrink: 0; }
.nat-body { flex: 1; min-width: 0; }
.nat-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.nat-label { font-size: 13px; font-weight: 600; }
.nat-nodeid {
  font-size: 10px; font-family: 'JetBrains Mono', monospace; color: var(--text-muted);
  background: rgba(255,255,255,.06); border-radius: 3px; padding: 0 4px;
}
.nat-legacy-chip {
  font-size: 10px; font-weight: 600; padding: 0 5px; border-radius: 3px;
  background: rgba(255,255,255,.08); color: var(--text-muted);
}
.nat-status { font-size: 11px; font-weight: 600; }
.nat-duration { font-size: 11px; color: var(--text-muted); font-family: 'JetBrains Mono', monospace; }
.nat-retry-wrap { display: inline-flex; padding: 4px; margin: -4px; }
.nat-time { font-size: 11px; color: var(--text-muted); margin-top: 2px; }
.nat-error { font-size: 11px; color: var(--danger); margin-top: 2px; word-break: break-all; }
.nat-log {
  margin-top: 4px; background: rgba(0,0,0,.15); border-radius: 6px; padding: 6px 8px;
  max-height: 300px; overflow-y: auto; font-family: 'JetBrains Mono', monospace; font-size: 11px;
}
.nat-log.collapsed { background:none;padding:0;max-height:none;overflow:hidden;font-family:inherit;line-height:1.65;font-size:12px; }
.nat-log.collapsed .nat-log-text{display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden;font-family:inherit;color:rgb(var(--v-theme-on-surface-variant))}
.nat-log-text { color: var(--text-secondary); white-space: pre-wrap; word-break: break-all; margin: 0; }
.nat-hint { display:block; background:none; border:0; padding:0; text-align:left; font-family:inherit; font-size: 10px; color: var(--text-muted); margin-top: 2px; cursor: pointer; user-select: none; }
.nat-wrap:focus-visible,.nat-log:focus-visible,.nat-round-head:focus-visible,.nat-hint:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:-2px;border-radius:4px}
</style>
