<script setup lang="ts">
import { nodeDisplayLabel } from '@/utils/nodePresentation'
/**
 * Run Task 列表（DEV-04）— 通过 getRunTasks(runId, page, size) 获取。
 * 筛选交由后端在完整Run范围内执行，分页沿用同一筛选。
 * DEV-06D.2：筛选增加 CANCELLED；Run 活跃（含 CANCELLING）时禁用重试/裁决并说明原因。
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { PipelineTask } from '../../api/types'
import { getTaskStatusConfig, getScrapeStatusConfig, isRunActive } from '@/constants/status'
import { formatDate } from '../../utils/format'
import {taskReminderKeys,taskPresentationStatus,outcomeCounts} from '@/utils/taskReminders'
import {outcomeNotices,failureStage,hasLegacyNoMetadataMatch} from '@/utils/taskOutcomeNotices'
import TaskWarningAction from './TaskWarningAction.vue'
import TaskProgressPanel from './TaskProgressPanel.vue'
import RunWarningAction from './RunWarningAction.vue'

const props = defineProps<{
  tasks: PipelineTask[]
  runId?:string
  total: number
  page: number
  pageSize: number
  loading: boolean
  /** retry 请求进行中的 Task ID */
  retryingTaskId: string
  /** 所属 Run 状态（活跃 Run 禁用重试/裁决） */
  runStatus: string | null
  filters?:{search:string;status:string}
}>()

const emit = defineEmits<{
  'update:page': [page: number]
  'update:pageSize': [size: number]
  retry: [taskId: string]
  open: [task: PipelineTask]
  filter: [filters:{search:string;status:string}]
  'warnings-acknowledged':[]
}>()

const pageSizeOptions = [20, 50, 100]
const pageRangeText = computed(() => {
  if (!props.total) return '共 0 条'
  const start = (props.page - 1) * props.pageSize + 1
  const end = Math.min(props.total, props.page * props.pageSize)
  return `第 ${start}–${end} 条 · 共 ${props.total} 条`
})

const { t } = useI18n()

function taskBrief(task: PipelineTask) {
  if (task.status === 'WARN' && task.warning?.acknowledgedAt) return { messages: [], attention: false }
  const notices = outcomeNotices(task, t).filter(notice => notice.severity === 'warning').map(notice => notice.text)
  const stage = failureStage(task)
  if (stage) notices.unshift(t(stage.labelKey))
  else if (task.status === 'FAILED' && task.errorMessage) notices.push(task.errorMessage)
  else if (!notices.length && task.status === 'WARN') {
    const legacyKeys = taskReminderKeys(task).filter(key => key !== 'recordExperience.viewReminders')
    if (legacyKeys.length) notices.push(...legacyKeys.map(key => t(key)))
    else if (hasLegacyNoMetadataMatch(task.organizationOutcome)) notices.push(t('taskNotices.noMetadataMatch'))
    else if (task.errorMessage) notices.push(task.errorMessage)
    else notices.push(t('recordExperience.viewReminders'))
  }
  return { messages: [...new Set(notices)], attention: ['WARN', 'FAILED', 'PENDING_ARBITRATION'].includes(taskPresentationStatus(task)) }
}

// 筛选交给后端；父组件按 Run 恢复查询和分页。
const searchQuery = ref(props.filters?.search||'')
const statusFilter = ref(props.filters?.status||'')
watch(()=>props.filters,value=>{if(value){searchQuery.value=value.search;statusFilter.value=value.status}},{deep:true})

watch([searchQuery,statusFilter],(_,__,cleanup)=>{
  if(props.filters?.search===(searchQuery.value||'')&&props.filters?.status===(statusFilter.value||''))return
  const timer=setTimeout(()=>emit('filter',{search:searchQuery.value||'',status:statusFilter.value||''}),200)
  cleanup(()=>clearTimeout(timer))
})

const statusList = [
  { title: t('common.all'), value: '' },
  { title: t('workshop.taskStatusPending'), value: 'PENDING' },
  { title: t('workshop.taskStatusRunning'), value: 'RUNNING' },
  { title: t('workshop.taskStatusSuccess'), value: 'SUCCESS' },
  { title: t('run.status.WARN'), value: 'WARN' },
  { title: t('workshop.taskStatusFailed'), value: 'FAILED' },
  { title: t('workshop.taskStatusSkipped'), value: 'SKIPPED' },
  { title: t('run.status.PENDING_ARBITRATION'), value: 'PENDING_ARBITRATION' },
  { title: t('run.status.QUEUED_RESUME'), value: 'QUEUED_RESUME' },
  { title: t('run.status.CANCELLED'), value: 'CANCELLED' },
]

/** 按已确认需求（ACTIVE-CHANGES.md）：Run 活跃（QUEUED/RUNNING/CANCELLING）或已排队续跑时禁用普通失败重试；
 *  裁决已保存等待续跑的条目由 resumeQueued 单独呈现为「待续跑」。 */
const retryDisabled = (task: PipelineTask) =>
  isRunActive(props.runStatus) || Boolean(task.resumeQueued)
const retryDisabledHint = (task: PipelineTask) =>
  props.runStatus === 'CANCELLING'
    ? t('run.actionDisabledCancelling')
    : isRunActive(props.runStatus)
      ? t('run.actionDisabledActive')
      : t('run.status.QUEUED_RESUME')
/**
 * FIX-01 三段 + 第七轮：运行中可裁决——来源/元数据/联网复核/用途确认均支持运行中保存并
 * 返回 202 排队续跑，执行结束由收割自动接手；仅 Run 正在取消（CANCELLING）时禁用裁决。
 */
const arbitrationDisabled = (_task: PipelineTask) =>
  props.runStatus === 'CANCELLING'
const arbitrationDisabledHint = (_task: PipelineTask) =>
  t('run.actionDisabledCancelling')

// 当前页状态统计 chips（明确标注非全局）
const pageStatusChips = computed(() => {
  const counts = new Map<string, number>()
  for (const task of props.tasks) {
    const status = taskPresentationStatus(task)
    counts.set(status, (counts.get(status) || 0) + 1)
  }
  return Object.entries(outcomeCounts(Object.fromEntries(counts))).map(([status, count]) => ({
    status,
    count,
    label: getTaskStatusConfig(status).label,
    color: getTaskStatusConfig(status).color,
  }))
})

const filteredTasks = computed(() => props.tasks)
const taskBriefs = computed(() => Object.fromEntries(filteredTasks.value.map(task => [task.id, taskBrief(task)])))

function nodeLabel(name: string | null | undefined): string {
  return name ? nodeDisplayLabel(name, key => t(key)) : t('workshop.notStarted')
}

function openTask(task: PipelineTask) {
  // Flush a just-typed filter before leaving; the debounce may not have fired.
  if(props.filters?.search!==(searchQuery.value||'')||props.filters?.status!==(statusFilter.value||''))emit('filter',{search:searchQuery.value||'',status:statusFilter.value||''})
  emit('open', task)
}
</script>

<template>
  <div class="rt-panel">
    <!-- 筛选整个 Run，不限当前页。 -->
    <div class="rt-filter">
      <v-text-field
        v-model="searchQuery"
        :label="t('workshop.searchFileName')"
        density="compact" hide-details clearable
        prepend-inner-icon="mdi-magnify" style="flex: 1 1 240px; max-width: 380px"
      />
      <v-select
        v-model="statusFilter"
        :items="statusList"
        :label="t('common.status')"
        density="compact" hide-details style="flex: 0 1 180px; min-width: 150px"
      />
      <v-spacer />
      <RunWarningAction v-if="runId" :run-id="runId" :revision="tasks" @acknowledged="emit('warnings-acknowledged')"/>
      <span class="text-caption text-medium-emphasis">{{ t('workshop.totalTasks', { count: total }) }}</span>
    </div>

    <!-- 当前页状态 chips（非全局统计） -->
    <div v-if="pageStatusChips.length" class="rt-chips">
      <span class="text-caption text-disabled mr-1">{{ t('run.taskCountMismatch') }}:</span>
      <span v-for="chip in pageStatusChips" :key="chip.status" class="rt-chip" :style="{ color: chip.color }">
        {{ chip.label }} {{ chip.count }}
      </span>
    </div>

    <!-- 5 列均衡表格：消除宽屏大面积留白，整行可点击进入单本详情 -->
    <v-table density="compact" hover class="rt-table">
      <thead>
        <tr>
          <th class="rt-th rt-status-col">{{ t('common.status') }}</th>
          <th class="rt-th rt-work-col">作品与文件</th>
          <th class="rt-th rt-note-col">进度 / 附注</th>
          <th class="rt-th rt-time-col">{{ t('common.updatedAt') }}</th>
          <th class="rt-th rt-actions">{{ t('common.action') }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="task in filteredTasks" :key="task.id" class="rt-tr" @click="openTask(task)">
          <td>
            <div class="rt-status-stack">
              <span
                class="rt-status"
                :style="{
                  background: getTaskStatusConfig(taskPresentationStatus(task)).color + '22',
                  color: getTaskStatusConfig(taskPresentationStatus(task)).color,
                  borderColor: getTaskStatusConfig(taskPresentationStatus(task)).color + '44',
                }"
              >
                {{ getTaskStatusConfig(taskPresentationStatus(task)).label }}
              </span>
              <span v-if="task.scrapeStatus && task.scrapeStatus !== 'PENDING'" class="rt-scrape" :style="{color:task.status==='PENDING_ARBITRATION'?'rgb(var(--v-theme-arbitration))':getScrapeStatusConfig(task.scrapeStatus).color}">{{ getScrapeStatusConfig(task.scrapeStatus).label }}</span>
            </div>
          </td>
          <td>
            <div class="rt-work-title">
              <button type="button" class="rt-link" @click.stop="openTask(task)" :title="task.filePath || ''">
                {{ task.resultSummary?.title || task.displayFileName || task.filePath?.split('/').pop() || task.filePath || '-' }}
              </button>
              <span v-if="task.resultSummary?.authors?.length" class="rt-author">{{ task.resultSummary.authors.join('、') }}</span>
            </div>
            <div v-if="task.resultSummary?.title" class="rt-filename" :title="task.filePath || ''">
              {{ task.resultSummary.fileName || task.displayFileName }}
            </div>
          </td>
          <td>
            <TaskProgressPanel :task="task" compact class="rt-progress" />
            <div v-if="task.status === 'PENDING_ARBITRATION' && !task.resumeQueued && task.pendingNodeLabel" class="task-step">{{ nodeLabel(task.pendingNodeLabel) }}</div>
            <div v-if="taskBriefs[task.id]?.messages.length" class="rt-reminder" :class="{ 'rt-reminder-error': task.status === 'FAILED', 'rt-reminder-attention': task.status === 'PENDING_ARBITRATION' }" data-testid="run-task-reason" :title="taskBriefs[task.id]?.messages.join('；')">
              {{ taskBriefs[task.id]?.messages.slice(0, 2).join('；') }}
            </div>
          </td>
          <td class="rt-time-cell">
            {{ formatDate(task.updatedAt || task.createdAt, 'full') }}
          </td>
          <td @click.stop>
           <div class="rt-row-actions">
            <span class="rt-primary-action">
            <TaskWarningAction v-if="task.status==='WARN'" :task="task" compact @refresh="emit('warnings-acknowledged')"/>
            <v-tooltip location="bottom" :disabled="!(task.status === 'PENDING_ARBITRATION' && arbitrationDisabled(task))">
              <template #activator="{ props: tipProps }">
                <span v-bind="tipProps">
                  <v-btn v-if="task.status === 'PENDING_ARBITRATION' && !task.resumeQueued" icon="mdi-gavel" size="x-small" variant="text" color="arbitration"
                    :disabled="arbitrationDisabled(task)"
                    :aria-label="t('run.goArbitration')"
                    :title="arbitrationDisabled(task) ? '' : t('run.goArbitration')" @click="openTask(task)" />
                </span>
              </template>
              {{ arbitrationDisabledHint(task) }}
            </v-tooltip>
            <v-tooltip location="bottom" :disabled="task.status !== 'FAILED'">
              <template #activator="{ props: tipProps }">
                <span v-bind="tipProps">
                  <v-btn v-if="task.status === 'FAILED'" icon="mdi-refresh" size="x-small" variant="text" color="warning"
                    :disabled="retryDisabled(task)"
                    :aria-label="t('workshop.retryJob')"
                    :title="retryDisabled(task) ? '' : t('workshop.retryJob')"
                    :loading="retryingTaskId === task.id" @click="emit('retry', task.id)" />
                </span>
              </template>
              {{ retryDisabled(task) ? retryDisabledHint(task) : t('run.retryTaskScope') }}
            </v-tooltip>
            </span>
            <v-btn class="rt-detail-action" icon="mdi-chevron-right" size="x-small" variant="text" :aria-label="t('processing.open')" :title="t('processing.open')" @click="openTask(task)" />
           </div>
          </td>
        </tr>
        <tr v-if="!loading && !filteredTasks.length">
          <td colspan="5" class="text-center py-6 text-disabled">{{ t('workshop.noTasks') }}</td>
        </tr>
      </tbody>
    </v-table>

    <!-- 底部分页与每页条数栏：大数据量时清晰分页 -->
    <div class="rt-footer">
      <span class="rt-range">{{ pageRangeText }}</span>
      <div class="rt-footer-right">
        <div class="rt-size-wrap">
          <span>每页</span>
          <select
            class="rt-size-select"
            :value="pageSize"
            aria-label="每页显示条数"
            @change="emit('update:pageSize', Number(($event.target as HTMLSelectElement).value))"
          >
            <option v-for="n in pageSizeOptions" :key="n" :value="n">{{ n }} 条</option>
          </select>
        </div>
        <v-pagination
          v-if="total > pageSize"
          class="rt-pagination"
          :model-value="page"
          :length="Math.ceil(total / pageSize)"
          :total-visible="7"
          density="compact"
          @update:model-value="(p: number) => emit('update:page', p)"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.rt-filter { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }

.rt-chips { display: flex; align-items: center; gap: 8px; margin: 8px 0 2px; flex-wrap: wrap; }
.rt-chip { font-size: 11px; font-weight: 600; }

.rt-th { font-size: 12px; font-weight: 600; color: rgb(var(--v-theme-on-surface-variant)); padding: 10px 12px !important; white-space: nowrap; }
.task-step{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:4px}
.rt-tr { cursor: pointer; transition: background-color .14s ease; }
.rt-tr:hover { background: rgb(var(--v-theme-surface-variant)); }
.rt-status-stack { display: flex; flex-direction: column; align-items: flex-start; gap: 3px; }
.rt-status {
  white-space: nowrap;
  display: inline-flex; align-items: center; font-size: 11px; font-weight: 600;
  padding: 2px 8px; border-radius: 5px; border: 1px solid transparent; line-height: 1.35;
}
.rt-scrape { font-size: 10px; opacity: .85; }
.rt-work-title { display: flex; align-items: baseline; gap: 8px; flex-wrap: wrap; }
.rt-link { color: rgb(var(--v-theme-on-surface)); cursor: pointer; font-family: inherit; font-size: 13.5px; font-weight: 600; text-decoration: none; text-align: left; overflow-wrap: anywhere; line-height: 1.4; }
.rt-tr:hover .rt-link { color: rgb(var(--v-theme-primary)); }
.rt-author { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); }
.rt-filename { font-size: 11.5px; font-family: var(--font-mono, monospace); color: rgb(var(--v-theme-on-surface-variant)); opacity: .78; margin-top: 2px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.v-table :deep(table) { width: 100%; table-layout: fixed; }
.rt-status-col { width: 84px; }
.rt-work-col { width: 27%; }
.rt-note-col { width: auto; }
.rt-time-col { width: 148px; }
.rt-actions { width: 72px; text-align: right !important; }
.rt-time-cell { font-size: 12px; font-variant-numeric: tabular-nums; color: rgb(var(--v-theme-on-surface-variant)); white-space: nowrap; }
.rt-row-actions{display:grid;grid-template-columns:28px 28px;gap:4px;justify-content:end;align-items:center}.rt-primary-action{width:28px;min-height:28px;display:flex;align-items:center;justify-content:center}
.rt-reminder{margin-top:4px;font-size:12px;line-height:1.45;color:rgb(var(--v-theme-on-surface-variant));display:-webkit-box;-webkit-line-clamp:1;-webkit-box-orient:vertical;overflow:hidden}
.rt-reminder-attention{color:rgb(var(--v-theme-warning))}
.rt-reminder-error{color:rgb(var(--v-theme-error))}
.rt-tr :deep(td){padding:12px !important;vertical-align:middle}
.rt-footer { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; margin-top: 14px; padding-top: 12px; border-top: 1px solid rgb(var(--v-theme-border-color)); }
.rt-range { font-size: 12px; line-height: 28px; color: rgb(var(--v-theme-on-surface-variant)); font-variant-numeric: tabular-nums; }
.rt-footer-right { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.rt-size-wrap { display: inline-flex; align-items: center; gap: 8px; font-size: 12px; line-height: 1; color: rgb(var(--v-theme-on-surface-variant)); }
.rt-size-select {
  height: 28px;
  line-height: 26px;
  padding: 0 10px;
  border-radius: 6px;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  border: 1px solid rgb(var(--v-theme-border-color));
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface));
  cursor: pointer;
  vertical-align: middle;
}
.rt-size-select:hover { border-color: rgba(var(--v-theme-on-surface), 0.28); }
@media(max-width:900px){.rt-time-col,.rt-time-cell{display:none}}
@media(max-width:650px){.rt-status-col{width:88px}.rt-actions{width:68px}.rt-note-col{display:none}.rt-tr :deep(td:nth-child(3)){display:none}.rt-tr :deep(td){padding:10px 6px!important}.rt-th{padding:10px 6px!important}}
</style>
