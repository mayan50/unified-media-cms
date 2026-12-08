<script setup lang="ts">
/**
 * 运行历史列表面板（DEV-04）— 左侧历史列表。
 * 只负责展示与选择：状态/触发/时间/时长/任务数/Run ID 前缀/失败简报。
 * 分页由父组件控制（createdAt desc，后端顺序）。
 */
import { useI18n } from 'vue-i18n'
import type { PipelineRun } from '../../api/types'
import { getRunStatusConfig, getRunTriggerLabelKey, isRunActive } from '@/constants/status'
import { formatDate, formatDuration } from '../../utils/format'

const props = defineProps<{
  runs: PipelineRun[]
  total: number
  page: number
  pageSize: number
  selectedRunId: string | null
  loading: boolean
  error: string
}>()

const emit = defineEmits<{
  select: [run: PipelineRun]
  'update:page': [page: number]
  'reload': []
}>()

const { t } = useI18n()

function durationText(run: PipelineRun): string {
  if (run.startedAt && run.finishedAt) {
    return formatDuration(new Date(run.finishedAt).getTime() - new Date(run.startedAt).getTime())
  }
  if (run.status === 'CANCELLING') return t('run.cancellingShort')
  if (isRunActive(run.status)) return t('run.stillRunning')
  return '-'
}

function statusLabel(run: PipelineRun): string {
  return t(getRunStatusConfig(run.displayStatus||run.status).labelKey)
}
</script>

<template>
  <div class="rh-panel">
    <div class="rh-header">
      <div class="rh-header-left">
        <span class="rh-title">{{ t('run.history') }}</span>
        <v-tooltip location="bottom" max-width="320">
          <template #activator="{ props: tipProps }">
            <v-icon icon="mdi-information-outline" size="14" class="text-disabled rh-info-icon" v-bind="tipProps" />
          </template>
          {{ t('run.historyRelation') }}
        </v-tooltip>
      </div>
      <v-btn icon="mdi-refresh" size="x-small" variant="text" :loading="loading" @click="emit('reload')" />
    </div>

    <!-- 加载失败 -->
    <div v-if="error" class="rh-error">
      <div class="text-caption text-error mb-1">{{ error }}</div>
      <v-btn size="x-small" variant="tonal" color="primary" @click="emit('reload')">{{ t('run.retryLoad') }}</v-btn>
    </div>

    <!-- 空列表 -->
    <div v-else-if="!loading && !runs.length" class="rh-empty">
      <v-icon icon="mdi-play-box-outline" size="28" class="mb-2" />
      <div class="text-caption">{{ t('run.noRuns') }}</div>
      <div class="text-caption text-disabled">{{ t('run.noRunsHint') }}</div>
    </div>

    <!-- 列表 -->
    <template v-else>
      <div class="rh-runs">
      <div
        v-for="run in runs"
        :key="run.id"
        class="rh-item"
        :class="{ selected: run.id === selectedRunId }"
        role="button" tabindex="0" :aria-pressed="run.id === selectedRunId"
        @click="emit('select', run)"
        @keydown.enter.prevent="emit('select',run)" @keydown.space.prevent="emit('select',run)"
      >
        <div class="rh-item-top">
          <span class="rh-status" :style="{ background: getRunStatusConfig(run.displayStatus||run.status).hex }">
            <v-icon :icon="getRunStatusConfig(run.displayStatus||run.status).icon" size="10" class="mr-1" />
            {{ statusLabel(run) }}
          </span>
          <span class="rh-trigger">{{ t(getRunTriggerLabelKey(run.triggerType)) }}</span>
        </div>
        <div class="rh-item-meta">
          <span>{{ formatDate(run.createdAt, 'datetime') }}</span>
        </div>
        <div class="rh-item-meta">
          <span>
            {{ durationText(run) }}
          </span>
          <span>{{ t('run.taskCount') }}: {{ run.taskCount }}</span>
        </div>
        <div v-if="run.status === 'FAILED' && run.errorMessage" class="rh-item-error">
          {{ run.errorMessage.length > 80 ? run.errorMessage.slice(0, 80) + '…' : run.errorMessage }}
        </div>
        <!-- CANCELLED 取消摘要（statusMessage 中性样式，不与失败红色混淆） -->
        <div v-else-if="run.status === 'CANCELLED' && run.statusMessage" class="rh-item-cancelled">
          {{ run.statusMessage.length > 80 ? run.statusMessage.slice(0, 80) + '…' : run.statusMessage }}
        </div>
        <v-progress-linear
          v-if="isRunActive(run.status)"
          indeterminate color="primary" height="2" class="mt-1"
        />
      </div>

      </div>
      <!-- 分页 -->
      <div v-if="total > pageSize" class="rh-pagination">
        <v-pagination
          :model-value="page"
          :length="Math.ceil(total / pageSize)"
          :total-visible="5"
          density="compact"
          @update:model-value="(p: number) => emit('update:page', p)"
        />
      </div>
    </template>
  </div>
</template>

<style scoped>
.rh-runs{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,260px),1fr));gap:12px}.rh-runs>.rh-item{margin:0}.rh-item:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:3px}
.rh-header { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 10px; }
.rh-header-left { display: inline-flex; align-items: center; gap: 5px; min-width: 0; }
.rh-info-icon { cursor: help; opacity: 0.7; }
.rh-title { font-size: 13px; font-weight: 600; }
.rh-error { text-align: center; padding: 12px 4px; }
.rh-empty { text-align: center; padding: 24px 8px; color: rgb(var(--v-theme-secondary)); }

.rh-item {
  border: 1px solid rgb(var(--v-border-color));
  border-radius: 8px;
  padding: 10px 12px;
  margin-bottom: 8px;
  cursor: pointer;
  transition: border-color .15s, background .15s;
}
.rh-item:hover { background: rgb(var(--v-theme-surface-variant)); }
.rh-item.selected {
  border-color: rgb(var(--v-theme-primary));
  background: rgba(var(--v-theme-primary), 0.08);
}
.rh-item-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.rh-status {
  display: inline-flex; align-items: center;
  font-size: 10px; font-weight: 600; padding: 2px 8px; border-radius: 4px;
  color: rgb(var(--v-theme-on-surface)); white-space: nowrap;
}
.rh-trigger { font-size: 11px; color: rgb(var(--v-theme-secondary)); }
.rh-item-meta {
  display: flex; justify-content: space-between; gap: 8px;
  font-size: 11px; color: rgb(var(--v-theme-secondary)); margin-top: 4px;
  font-variant-numeric: tabular-nums;
}
.rh-id { font-family: 'JetBrains Mono', monospace; font-size: 10px; }
.rh-item-error {
  margin-top: 6px; font-size: 11px; color: rgb(var(--v-theme-error));
  background: rgba(var(--v-theme-error), 0.08); border-radius: 4px; padding: 4px 6px;
  word-break: break-all;
}
.rh-item-cancelled {
  margin-top: 6px; font-size: 11px; color: rgb(var(--v-theme-on-surface-variant));
  background: rgb(var(--v-theme-surface-variant)); border-radius: 4px; padding: 4px 6px;
  word-break: break-all;
}
.rh-pagination { display: flex; justify-content: center; margin-top: 8px; }
</style>
