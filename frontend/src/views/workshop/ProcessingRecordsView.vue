<script setup lang="ts">
import {processingRecordTitle} from '@/utils/processingRecordTitle'
import {computed,nextTick,onMounted,onUnmounted,ref,watch} from 'vue'
import {onBeforeRouteLeave,useRoute,useRouter} from 'vue-router'
import {useI18n} from 'vue-i18n'
import {getProcessingRecords,getRunTasks,updateJob,type ProcessingRecord} from '../../api/endpoints'
import type {PipelineTask} from '../../api/types'
import {classifyReadFailure,extractApiError} from '../../utils/apiError'
import {formatDate} from '../../utils/format'
import {getTaskStatusConfig} from '@/constants/status'
import {taskPresentationStatus} from '@/utils/taskReminders'
import {failureStage,outcomeNotices} from '@/utils/taskOutcomeNotices'
import {readPageViewState,savePageViewState} from '@/utils/pageViewState'
import {isOpaqueNumericLocator} from '@/utils/locators'
import {storageProviderLabel} from '@/utils/storageNodes'
import RecordDeletionDialog from '../../components/RecordDeletionDialog.vue'
import ReprocessDialog from '../../components/workshop/ReprocessDialog.vue'
import RunOutcomeSummary from '../../components/pipeline/RunOutcomeSummary.vue'
import StatusIcon, { type StatusIconState } from '@/components/ui/StatusIcon.vue'

interface ExpandedRunState {
  loading: boolean
  error: string
  tasks: PipelineTask[]
  total: number
  loaded: boolean
}

const {t,locale}=useI18n(),route=useRoute(),router=useRouter()
const pageViewRef=ref<HTMLElement|null>(null)
const rows=ref<ProcessingRecord[]>([]),total=ref(0),loading=ref(false),error=ref('')
const search=ref(''),status=ref(''),page=ref(1),size=20
// 已生效的筛选（来自 URL）；输入框里未提交的文字不参与刷新请求。
const appliedSearch=ref(''),appliedStatus=ref('')
const viewMode=ref<'card'|'table'>('card')
const expandedRunIds=ref<Set<string>>(new Set())
const expandedRuns=ref<Record<string,ExpandedRunState>>({})
const action=ref<'rename'|'restart'|'delete'|null>(null),target=ref<ProcessingRecord|null>(null),draftName=ref(''),busy=ref(false),actionError=ref('')
const deletionOpened=computed({get:()=>action.value==='delete',set:(value:boolean)=>{if(!value)action.value=null}})
const reprocessOpened=computed({get:()=>action.value==='restart',set:(value:boolean)=>{if(!value)action.value=null}})

function viewStateKey(){return `records:${route.fullPath}`}
// .page-view 本身不滚动；实际滚动容器是其中的 .page-body。
const scroller=()=>pageViewRef.value?.querySelector<HTMLElement>('.page-body')??null
function persistViewState(){
  const scrollTop=scroller()?.scrollTop??0
  savePageViewState(viewStateKey(),{
    scrollTop,
    expanded:[...expandedRunIds.value],
  })
}
function restoreViewState(){
  const saved=readPageViewState(viewStateKey())
  const savedExpanded=Array.isArray(saved.expanded)?saved.expanded.filter((id):id is string=>typeof id==='string'):[]
  const pending:Promise<void>[]=[]
  if(savedExpanded.length){
    const valid=savedExpanded.filter(id=>rows.value.some(r=>r.id===id))
    expandedRunIds.value=new Set(valid)
    for(const runId of valid){
      if(!expandedRuns.value[runId]?.loaded)pending.push(loadExpandedTasks(runId))
    }
  }
  const savedScroll=typeof saved.scrollTop==='number'&&Number.isFinite(saved.scrollTop)&&saved.scrollTop>0?saved.scrollTop:0
  if(savedScroll>0){
    // 展开批次的文件列表会改变页面高度，等它们加载完再定位。
    void Promise.all(pending).then(()=>nextTick()).then(()=>requestAnimationFrame(()=>{
      const el=scroller();if(el)el.scrollTop=savedScroll
    }))
  }
}

async function onReprocessed(data:{jobId:string;runId:string}){
  action.value=null
  persistViewState()
  await router.push({path:`/workshop/pipeline/jobs/${data.jobId}`,query:{runId:data.runId,returnTo:route.fullPath}})
}
const active=(record:ProcessingRecord)=>rows.value.some(row=>row.jobId===record.jobId&&['QUEUED','RUNNING','CANCELLING'].includes(row.status))
function sourceLabel(record: ProcessingRecord): string {
  const path = record.inputPath?.replace(/\\/g, '/').replace(/\/+$/, '')
  const provider = record.storageProviderType
  if ((provider === 'CLOUD115' || provider === 'QUARK') && isOpaqueNumericLocator(path)) {
    return record.storageName || storageProviderLabel(provider, t)
  }
  return path?.split('/').pop() || record.storageName || ''
}
function triggerLabel(record:ProcessingRecord){return record.triggerType?t(`run.trigger.${record.triggerType}`):''}
const deletingActive=(record:ProcessingRecord)=>['QUEUED','RUNNING','CANCELLING'].includes(record.status)
function beginAction(kind:'rename'|'restart'|'delete',record:ProcessingRecord){action.value=kind;target.value=record;draftName.value=processingRecordTitle(record.name);actionError.value=''}
async function confirmAction(){
  const record=target.value,kind=action.value;if(!record||!kind||busy.value)return
  if(kind==='rename'&&!draftName.value.trim()){actionError.value=t('workshop.nameRequired');return}
  busy.value=true;actionError.value=''
  try{
    if(kind==='rename')await updateJob(record.jobId,{name:draftName.value.trim()})
    action.value=null;await load()
  }catch(e){actionError.value=extractApiError(e,t('common.failed')).message}
  finally{busy.value=false}
}
const pages=computed(()=>Math.max(1,Math.ceil(total.value/size)))
const filters=computed(()=>[{title:t('processing.all'),value:''},{title:t('processing.active'),value:'ACTIVE'},{title:t('processing.attention'),value:'ATTENTION'},
  ...['SUCCESS','WARN','FAILED','PENDING_ARBITRATION','CANCELLED','SKIPPED'].map(value=>({value,title:t(`run.status.${value}`)}))])
let generation=0,timer:ReturnType<typeof setInterval>|undefined
// 进入页面或换筛选时按保存的位置恢复；本轮浏览中的刷新只更新数据。
let pendingRestore=true
function adoptRoute(){viewMode.value=route.query.view==='table'?'table':'card';search.value=typeof route.query.q==='string'?route.query.q:'';status.value=typeof route.query.status==='string'?route.query.status:'';appliedSearch.value=search.value.trim();appliedStatus.value=status.value;const parsed=Number(route.query.page);page.value=Number.isSafeInteger(parsed)&&parsed>0?parsed:1}
/**
 * @param restore 是否按保存状态恢复滚动与展开。默认只在本次进入页面后的第一次加载恢复；
 * 定时刷新和手动刷新传 false，保留用户此刻的滚动、筛选和展开状态，只替换数据。
 */
async function load(restore=pendingRestore){const current=++generation;loading.value=true;error.value='';try{
  const {data}=await getProcessingRecords({q:appliedSearch.value,status:appliedStatus.value,page:page.value,size})
  if(current!==generation)return
  // 用户可能在上一次请求期间滚到新位置，取应用数据前的位置作为刷新后应保持的位置。
  const keptScroll=restore?0:(scroller()?.scrollTop??0)
  rows.value=data.items;total.value=data.total
  if(page.value>pages.value){await router.replace({query:{...route.query,page:pages.value>1?String(pages.value):undefined}});return}
  if(restore){pendingRestore=false;restoreViewState()}
  else if(keptScroll>0){await nextTick();const el=scroller();if(el)el.scrollTop=keptScroll}
  // 已展开的批次随刷新更新文件列表，展开状态本身不变。
  if(!restore)for(const runId of expandedRunIds.value)if(expandedRuns.value[runId]?.loaded)void loadExpandedTasks(runId)
}catch(e){if(current===generation)error.value=classifyReadFailure(e,t,'processing.loadFailed').message}finally{if(current===generation)loading.value=false}}
async function filter(){appliedSearch.value=search.value.trim();appliedStatus.value=status.value;const previous=route.fullPath;await router.replace({path:'/workshop/pipeline/jobs',query:{...(search.value?.trim()?{q:search.value.trim()}:{}),...(status.value?{status:status.value}:{}),...(page.value>1?{page:String(page.value)}:{}),...(viewMode.value==='table'?{view:'table'}:{})}});if(previous===route.fullPath)void load()}
function switchToTasksMode(){
  const query:Record<string,string>={}
  if(search.value?.trim())query.q=search.value.trim()
  if(status.value&&!['ACTIVE','ATTENTION'].includes(status.value))query.status=status.value
  if(viewMode.value==='table')query.view='table'
  router.push({path:'/workshop/pipeline/tasks',query})
}
function recordLocation(record:ProcessingRecord,focusStatus?:string){
  const query:Record<string,string>={runId:record.id,returnTo:route.fullPath}
  if(focusStatus)query.status=focusStatus
  return {path:`/workshop/pipeline/jobs/${record.jobId}`,query}
}
function open(record:ProcessingRecord,focusStatus?:string){
  persistViewState()
  router.push(recordLocation(record,focusStatus))
}
function openSingleTask(task:PipelineTask){
  persistViewState()
  router.push({path:`/workshop/pipeline/tasks/${task.id}`,query:{returnTo:route.fullPath}})
}
function isExpanded(runId:string){return expandedRunIds.value.has(runId)}
async function loadExpandedTasks(runId:string){
  const current=expandedRuns.value[runId]??{loading:false,error:'',tasks:[],total:0,loaded:false}
  expandedRuns.value={...expandedRuns.value,[runId]:{...current,loading:true,error:''}}
  try{
    const {data}=await getRunTasks(runId,1,10)
    expandedRuns.value={...expandedRuns.value,[runId]:{loading:false,error:'',tasks:data.items||[],total:data.total||0,loaded:true}}
  }catch(e){
    const failure=classifyReadFailure(e,t,'processing.loadFailed')
    expandedRuns.value={...expandedRuns.value,[runId]:{...current,loading:false,error:failure.message,loaded:false}}
  }
}
function toggleExpand(record:ProcessingRecord){
  const next=new Set(expandedRunIds.value)
  if(next.has(record.id)){
    next.delete(record.id)
    expandedRunIds.value=next
    persistViewState()
    return
  }
  next.add(record.id)
  expandedRunIds.value=next
  persistViewState()
  if(!expandedRuns.value[record.id]?.loaded)void loadExpandedTasks(record.id)
}
function taskTitle(task:PipelineTask){
  return task.resultSummary?.title||task.displayFileName||task.filePath?.split('/').pop()||task.filePath||'-'
}
function taskBrief(task:PipelineTask){
  if(task.status==='WARN'&&task.warning?.acknowledgedAt)return ''
  const notices=outcomeNotices(task,t).filter(notice => notice.severity === 'warning').map(n=>n.text)
  const stage=failureStage(task)
  if(stage)notices.unshift(t(stage.labelKey))
  else if(task.status==='FAILED'&&task.errorMessage)notices.push(task.errorMessage)
  return notices[0]||''
}
function count(record:ProcessingRecord,...states:string[]){return states.reduce((sum,state)=>sum+(record.counts[state]??0),0)}
function color(value:string){return value==='FAILED'?'error':value==='PENDING_ARBITRATION'?'arbitration':value==='WARN'?'warning':value==='SUCCESS'?'success':'secondary'}
function statusIconState(value:string):StatusIconState{
  if(['RUNNING','QUEUED','CANCELLING'].includes(value))return 'run'
  if(value==='FAILED')return 'fail'
  if(value==='PENDING_ARBITRATION')return 'wait'
  if(value==='WARN')return 'warn'
  if(value==='SUCCESS')return 'ok'
  return 'todo'
}
function recordDisplayStatus(record:ProcessingRecord){return record.displayStatus||record.status}
function isMutedSuccess(statusVal:string){return statusVal==='SUCCESS'}
watch(()=>route.fullPath,()=>{expandedRunIds.value=new Set();pendingRestore=true;adoptRoute();void load()})
onMounted(()=>{adoptRoute();void load();timer=setInterval(()=>{if(rows.value.some(row=>['QUEUED','RUNNING','CANCELLING'].includes(row.status)))void load(false)},5000)})
onBeforeRouteLeave(()=>{persistViewState()})
onUnmounted(()=>{generation++;if(timer)clearInterval(timer)})
</script>
<template>
  <div ref="pageViewRef" class="page-view">
    <header class="page-toolbar page-heading">
      <div class="page-toolbar-left">
        <h1>{{ t(appliedStatus === 'ATTENTION' ? 'workshop.pendingTodo' : 'processing.title') }}</h1>
        <div class="records-mode-switch" role="tablist" :aria-label="t('processing.title')">
          <v-btn size="small" variant="tonal" color="primary" role="tab" aria-selected="true" data-testid="records-mode-batches">{{t('processing.modeBatches')}}</v-btn>
          <v-btn size="small" variant="text" role="tab" aria-selected="false" data-testid="records-mode-tasks" @click="switchToTasksMode">{{t('processing.modeTasks')}}</v-btn>
        </div>
        <div class="record-view-toggle">
          <v-btn icon="mdi-view-grid" size="small" :aria-label="t('pluginPresentation.cardView')" :aria-pressed="viewMode==='card'" :variant="viewMode==='card'?'tonal':'text'" @click="viewMode='card';filter()"/>
          <v-btn icon="mdi-view-list" size="small" :aria-label="t('pluginPresentation.tableView')" :aria-pressed="viewMode==='table'" :variant="viewMode==='table'?'tonal':'text'" @click="viewMode='table';filter()"/>
        </div>
      </div>
      <div class="page-toolbar-right">
        <v-btn variant="text" :loading="loading" @click="load(false)">{{t('common.refresh')}}</v-btn>
        <v-btn color="primary" to="/workshop/files">{{t('fileManager.title')}}</v-btn>
      </div>
    </header>
    <div class="page-body">
      <div class="record-filters">
        <v-text-field v-model="search" :label="t('processing.search')" clearable hide-details @keyup.enter="page=1;filter()" @click:clear="page=1;filter()"/>
        <v-select v-model="status" :items="filters" :label="t('common.status')" hide-details @update:model-value="page=1;filter()"/>
      </div>
      <v-alert v-if="error" type="error" variant="tonal" role="alert" class="my-4" data-testid="records-load-error">
        {{error}}
        <v-btn variant="text" size="small" data-testid="records-load-retry" @click="load">{{t('common.retry')}}</v-btn>
      </v-alert>
      <v-progress-linear v-if="loading&&!rows.length" indeterminate class="my-4"/>
      <div v-if="!loading&&!error&&!rows.length" class="records-empty-card" data-testid="records-empty-state">
        <div class="records-empty-icon">
          <v-icon :icon="appliedStatus==='ATTENTION' ? 'mdi-check-decagram-outline' : 'mdi-clipboard-text-clock-outline'" size="32" />
        </div>
        <h3 class="records-empty-title">
          {{ appliedStatus==='ATTENTION' ? '当前没有待你处理的事项' : t('processing.empty') }}
        </h3>
        <p class="records-empty-desc">
          {{ appliedStatus==='ATTENTION'
            ? '所有整理任务均已处理完毕或正在自动推进中。'
            : '可以从文件管理发起新的整理任务，或调整上方筛选条件查看历史批次。' }}
        </p>
        <div class="records-empty-actions">
          <v-btn
            v-if="appliedStatus || appliedSearch"
            variant="tonal"
            color="primary"
            size="small"
            prepend-icon="mdi-filter-off-outline"
            @click="search='';status='';page=1;filter()"
          >查看全部记录</v-btn>
          <v-btn
            variant="outlined"
            size="small"
            prepend-icon="mdi-folder-outline"
            to="/workshop/files"
          >{{ t('fileManager.title') }}</v-btn>
        </div>
      </div>

      <div v-if="viewMode==='card' && rows.length" class="record-list">
        <article
          v-for="record in rows"
          :key="record.id"
          class="record-row"
          :class="{ 'is-expanded': isExpanded(record.id), 'is-attention': ['FAILED','WARN','PENDING_ARBITRATION'].includes(recordDisplayStatus(record)) }"
          :data-record-id="record.id"
          tabindex="0"
          role="link"
          :aria-label="t('processing.openNamed',{name:processingRecordTitle(record.name)||t('processing.title')})"
          @click="open(record)"
          @keydown.enter.self="open(record)"
        >
          <div class="record-line">
            <div class="record-lead">
              <StatusIcon :state="statusIconState(recordDisplayStatus(record))" :size="15" />
              <div class="record-ident">
                <div class="record-title-line">
                  <h2 class="record-title" :title="record.name">{{processingRecordTitle(record.name)||t('processing.title')}}</h2>
                  <span
                    v-if="!isMutedSuccess(recordDisplayStatus(record))"
                    class="record-status-pill"
                    :class="`is-${statusIconState(recordDisplayStatus(record))}`"
                  >
                    {{t(`run.status.${recordDisplayStatus(record)}`)}}
                  </span>
                </div>
                <div class="record-meta-line">
                  <span v-if="record.inputPath" :title="record.inputPath" class="record-source">{{sourceLabel(record)}}</span>
                  <span v-if="record.triggerType" class="record-meta-item">{{triggerLabel(record)}}</span>
                  <span v-if="record.errorMessage" class="record-err-inline" :title="record.errorMessage">{{record.errorMessage}}</span>
                </div>
              </div>
            </div>

            <div class="record-outcome-wrap" @click.stop>
              <RunOutcomeSummary :counts="record.counts" compact interactive @select="focusStatus=>open(record,focusStatus)"/>
            </div>

            <time class="record-time tabular" :datetime="record.createdAt">
              {{formatDate(record.createdAt,'datetime',locale)}}
            </time>

            <div class="record-actions" @click.stop>
              <v-btn
                size="x-small"
                variant="text"
                class="record-expand-btn"
                :prepend-icon="isExpanded(record.id)?'mdi-chevron-up':'mdi-chevron-down'"
                :aria-expanded="isExpanded(record.id)"
                data-testid="record-expand-btn"
                @click.stop="toggleExpand(record)"
              >
                {{isExpanded(record.id)?t('processing.collapseFiles'):t('processing.expandFiles')}}
              </v-btn>

              <v-menu location="bottom end">
                <template #activator="{ props: menuProps }">
                  <v-btn
                    v-bind="menuProps"
                    icon="mdi-dots-horizontal"
                    size="x-small"
                    variant="text"
                    class="record-more-btn"
                    aria-label="更多操作"
                    @click.stop
                  />
                </template>
                <v-list density="compact" min-width="156">
                  <v-list-item
                    prepend-icon="mdi-pencil-outline"
                    :disabled="active(record)"
                    @click="beginAction('rename',record)"
                  >
                    <v-list-item-title>{{t('processingActions.rename')}}</v-list-item-title>
                  </v-list-item>
                  <v-list-item
                    prepend-icon="mdi-refresh"
                    :disabled="active(record)"
                    @click="beginAction('restart',record)"
                  >
                    <v-list-item-title>{{t('processingActions.restart')}}</v-list-item-title>
                  </v-list-item>
                  <v-divider class="my-1" />
                  <v-list-item
                    prepend-icon="mdi-delete-outline"
                    base-color="error"
                    :disabled="deletingActive(record)"
                    @click="beginAction('delete',record)"
                  >
                    <v-list-item-title>{{t('common.delete')}}</v-list-item-title>
                  </v-list-item>
                </v-list>
              </v-menu>
            </div>
          </div>

          <div v-if="isExpanded(record.id)" class="record-expanded" @click.stop data-testid="record-expanded-tasks">
            <v-progress-linear v-if="expandedRuns[record.id]?.loading" indeterminate height="2" color="primary"/>
            <div v-else-if="expandedRuns[record.id]?.error" class="record-expanded-error" role="alert">
              <span>{{expandedRuns[record.id]?.error}}</span>
              <v-btn size="x-small" variant="text" color="primary" @click="loadExpandedTasks(record.id)">{{t('common.retry')}}</v-btn>
            </div>
            <p v-else-if="!expandedRuns[record.id]?.tasks?.length" class="text-caption text-disabled ma-0">{{t('processing.expandedEmpty')}}</p>
            <ul v-else class="record-task-list">
              <li v-for="task in expandedRuns[record.id]?.tasks" :key="task.id" class="record-task-item">
                <button type="button" class="record-task-link" data-testid="record-expanded-task-link" @click="openSingleTask(task)">
                  <StatusIcon :state="statusIconState(taskPresentationStatus(task))" :size="13" />
                  <span class="record-task-name">{{taskTitle(task)}}</span>
                  <span v-if="!isMutedSuccess(taskPresentationStatus(task))" class="record-task-pill" :class="`is-${statusIconState(taskPresentationStatus(task))}`">
                    {{getTaskStatusConfig(taskPresentationStatus(task)).label}}
                  </span>
                  <span v-if="taskBrief(task)" class="record-task-brief">{{taskBrief(task)}}</span>
                  <v-icon icon="mdi-chevron-right" size="15" class="record-task-arrow"/>
                </button>
              </li>
            </ul>
            <div v-if="(expandedRuns[record.id]?.total??0)>(expandedRuns[record.id]?.tasks?.length??0)" class="record-expanded-more">
              <v-btn size="x-small" variant="text" color="primary" @click="open(record)">{{t('processing.viewAllFiles',{count:expandedRuns[record.id]?.total})}}</v-btn>
            </div>
          </div>
        </article>
      </div>

      <v-table v-else-if="viewMode==='table' && rows.length" class="record-table" density="comfortable">
        <thead><tr><th>{{t('workshop.jobName')}}</th><th>{{t('common.status')}}</th><th>{{t('common.createdAt')}}</th><th>{{t('processingActions.results')}}</th><th>{{t('common.action')}}</th></tr></thead>
        <tbody>
          <template v-for="record in rows" :key="record.id">
            <tr>
              <td>
                <v-btn variant="text" class="record-name" :title="record.name" @click="open(record)">{{processingRecordTitle(record.name)||t('processing.title')}}</v-btn>
                <div class="record-source text-caption" :title="record.inputPath||''"><span>{{sourceLabel(record)}}</span><span v-if="record.triggerType"> · {{triggerLabel(record)}}</span></div>
                <p v-if="record.errorMessage" class="text-caption text-error">{{record.errorMessage}}</p>
              </td>
              <td><v-chip size="small" :color="color(record.displayStatus||record.status)">{{t(`run.status.${record.displayStatus||record.status}`)}}</v-chip></td>
              <td>{{formatDate(record.createdAt,'datetime',locale)}}</td>
              <td class="record-table-counts">
                <button v-if="count(record,'SUCCESS')" type="button" class="count-link" @click="open(record,'SUCCESS')">{{t('processing.success',{count:count(record,'SUCCESS')})}}</button>
                <button v-if="count(record,'WARN')" type="button" class="count-link warn" data-testid="record-warn-count" :aria-label="t('processing.openWarnTasks',{count:count(record,'WARN')})" @click="open(record,'WARN')">{{t('processing.warn',{count:count(record,'WARN')})}}</button>
                <button v-if="count(record,'PENDING_ARBITRATION')" type="button" class="count-link arbitration" @click="open(record,'PENDING_ARBITRATION')">{{t('processing.waiting',{count:count(record,'PENDING_ARBITRATION')})}}</button>
                <button v-if="count(record,'QUEUED_RESUME')" type="button" class="count-link" @click="open(record,'QUEUED_RESUME')">{{t('run.status.QUEUED_RESUME')}} {{count(record,'QUEUED_RESUME')}}</button>
                <button v-if="count(record,'FAILED')" type="button" class="count-link failed" @click="open(record,'FAILED')">{{t('processing.failed',{count:count(record,'FAILED')})}}</button>
              </td>
              <td class="record-table-actions">
                <v-btn :icon="isExpanded(record.id)?'mdi-chevron-up':'mdi-chevron-down'" size="small" variant="text" :aria-label="isExpanded(record.id)?t('processing.collapseFiles'):t('processing.expandFiles')" :aria-expanded="isExpanded(record.id)" data-testid="record-expand-btn" @click="toggleExpand(record)"/>
                <v-btn icon="mdi-pencil" size="small" variant="text" :aria-label="t('processingActions.rename')" :disabled="active(record)" @click="beginAction('rename',record)"/>
                <v-btn icon="mdi-refresh" size="small" variant="text" color="warning" :aria-label="t('processingActions.restart')" :title="t('run.reprocessRunScope')" :disabled="active(record)" @click="beginAction('restart',record)"/>
                <v-btn icon="mdi-delete" size="small" variant="text" color="error" :aria-label="t('common.delete')" :disabled="deletingActive(record)" @click="beginAction('delete',record)"/>
              </td>
            </tr>
            <tr v-if="isExpanded(record.id)" class="record-table-expanded-row">
              <td colspan="5">
                <div class="record-expanded table-inline" data-testid="record-expanded-tasks">
                  <v-progress-linear v-if="expandedRuns[record.id]?.loading" indeterminate height="2" color="primary"/>
                  <div v-else-if="expandedRuns[record.id]?.error" class="record-expanded-error" role="alert">
                    <span>{{expandedRuns[record.id]?.error}}</span>
                    <v-btn size="x-small" variant="text" color="primary" @click="loadExpandedTasks(record.id)">{{t('common.retry')}}</v-btn>
                  </div>
                  <p v-else-if="!expandedRuns[record.id]?.tasks?.length" class="text-caption text-disabled ma-0">{{t('processing.expandedEmpty')}}</p>
                  <ul v-else class="record-task-list">
                    <li v-for="task in expandedRuns[record.id]?.tasks" :key="task.id" class="record-task-item">
                      <button type="button" class="record-task-link" data-testid="record-expanded-task-link" @click="openSingleTask(task)">
                        <span class="record-task-status" :style="{background:getTaskStatusConfig(taskPresentationStatus(task)).color}">{{getTaskStatusConfig(taskPresentationStatus(task)).label}}</span>
                        <span class="record-task-name">{{taskTitle(task)}}</span>
                        <span v-if="taskBrief(task)" class="record-task-brief">{{taskBrief(task)}}</span>
                        <v-icon icon="mdi-chevron-right" size="16" class="record-task-arrow"/>
                      </button>
                    </li>
                  </ul>
                  <div v-if="(expandedRuns[record.id]?.total??0)>(expandedRuns[record.id]?.tasks?.length??0)" class="record-expanded-more">
                    <v-btn size="x-small" variant="text" color="primary" @click="open(record)">{{t('processing.viewAllFiles',{count:expandedRuns[record.id]?.total})}}</v-btn>
                  </div>
                </div>
              </td>
            </tr>
          </template>
        </tbody>
      </v-table>

      <v-pagination v-if="pages>1" v-model="page" :length="pages" @update:model-value="filter"/>
      <v-dialog :model-value="action==='rename'" :persistent="busy" max-width="480" @update:model-value="value=>{if(!value&&!busy)action=null}">
        <v-card>
          <v-card-title>{{t('processingActions.rename')}}</v-card-title>
          <v-card-text>
            <v-text-field v-model="draftName" :label="t('workshop.jobName')" :disabled="busy" @keyup.enter="confirmAction"/>
            <v-alert v-if="actionError" type="error" variant="tonal">{{actionError}}</v-alert>
          </v-card-text>
          <v-card-actions>
            <v-spacer/>
            <v-btn :disabled="busy" @click="action=null">{{t('common.cancel')}}</v-btn>
            <v-btn color="primary" :loading="busy" @click="confirmAction">{{t('common.confirm')}}</v-btn>
          </v-card-actions>
        </v-card>
      </v-dialog>
      <ReprocessDialog v-model="reprocessOpened" kind="run" :record-id="target?.id??''" @submitted="onReprocessed"/>
      <RecordDeletionDialog v-model="deletionOpened" kind="run" :record-id="target?.id??''" @completed="load(false)"/>
    </div>
  </div>
</template>
<style scoped>
.records-mode-switch{display:inline-flex;gap:3px;margin-left:8px;padding:3px;border-radius:var(--radius-md,8px);background:rgb(var(--v-theme-surface-variant));border:1px solid rgb(var(--v-theme-border-color))}
.record-filters{display:grid;grid-template-columns:minmax(220px,380px) 200px;gap:12px;margin-bottom:16px;padding-top:6px}
.records-empty-card{display:flex;flex-direction:column;align-items:center;text-align:center;gap:10px;max-width:460px;margin:40px auto;padding:32px 24px;border-radius:var(--radius-lg,12px);border:1px dashed rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-surface))}
.records-empty-icon{width:52px;height:52px;border-radius:var(--radius-lg,12px);display:grid;place-items:center;background:rgba(var(--v-theme-primary),.12);color:rgb(var(--v-theme-primary));margin-bottom:4px}
.records-empty-title{font-family:var(--font-sans,system-ui,sans-serif);font-size:16px;font-weight:600;margin:0;color:rgb(var(--v-theme-on-surface))}
.records-empty-desc{font-size:13px;line-height:1.65;color:rgb(var(--v-theme-on-surface-variant));margin:0}
.records-empty-actions{display:flex;flex-wrap:wrap;justify-content:center;gap:10px;margin-top:8px}

/* ====== Linear / GitHub 风格紧凑批次行列表 ====== */
.record-list{border:1px solid rgb(var(--v-theme-border-color));border-radius:var(--radius-lg,12px);background:rgb(var(--v-theme-surface));overflow:hidden}
.record-row{position:relative;cursor:pointer;transition:background-color .14s ease}
.record-row + .record-row{border-top:1px solid rgb(var(--v-theme-border-color))}
.record-row:hover{background:rgba(var(--v-theme-on-surface),.03)}
.record-row:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:-2px}
.record-row.is-attention::before{content:'';position:absolute;left:0;top:0;bottom:0;width:2px;background:rgb(var(--v-theme-warning))}

.record-line{display:grid;grid-template-columns:minmax(220px,1.5fr) minmax(140px,auto) 128px auto;align-items:center;gap:12px 16px;padding:11px 16px;min-height:54px}
.record-lead{display:flex;align-items:flex-start;gap:10px;min-width:0}
.record-lead > :first-child{margin-top:3px;flex-shrink:0}
.record-ident{min-width:0;flex:1}
.record-title-line{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.record-title{font-family:var(--font-sans,system-ui,sans-serif);font-size:14px;font-weight:600;line-height:1.4;margin:0;color:rgb(var(--v-theme-on-surface));min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:100%}

.record-status-pill,.record-task-pill{display:inline-flex;align-items:center;height:19px;padding:0 7px;border-radius:999px;font-size:11px;font-weight:600;white-space:nowrap;flex-shrink:0}
.record-status-pill.is-warn,.record-status-pill.is-wait,.record-task-pill.is-warn,.record-task-pill.is-wait{background:rgba(var(--v-theme-warning),.14);color:rgb(var(--v-theme-warning))}
.record-status-pill.is-fail,.record-task-pill.is-fail{background:rgba(var(--v-theme-error),.14);color:rgb(var(--v-theme-error))}
.record-status-pill.is-run,.record-task-pill.is-run{background:rgba(var(--v-theme-primary),.14);color:rgb(var(--v-theme-primary))}
.record-status-pill.is-todo,.record-task-pill.is-todo{background:rgba(var(--v-theme-on-surface),.07);color:rgb(var(--v-theme-on-surface-variant))}

.record-meta-line{display:flex;align-items:center;flex-wrap:wrap;gap:2px 0;margin-top:2px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.record-source{min-width:0;max-width:260px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.record-meta-item::before,.record-err-inline::before{content:'·';margin:0 6px;opacity:.45}
.record-err-inline{color:rgb(var(--v-theme-error));max-width:300px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}

.record-outcome-wrap{display:flex;align-items:center;justify-content:flex-end;font-variant-numeric:tabular-nums}
.record-time{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));text-align:right;white-space:nowrap}
.tabular{font-variant-numeric:tabular-nums}
.record-actions{display:flex;align-items:center;justify-content:flex-end;gap:2px;white-space:nowrap}
.record-expand-btn{color:rgb(var(--v-theme-on-surface-variant)) !important;font-size:12px !important;letter-spacing:0 !important}
.record-more-btn{opacity:.65;transition:opacity .14s}
.record-row:hover .record-more-btn,.record-row:focus-within .record-more-btn{opacity:1}

.record-expanded{border-top:1px solid rgb(var(--v-theme-border-color));background:rgba(var(--v-theme-on-surface),.025);padding:8px 16px 10px 41px}
.record-expanded.table-inline{border-top:0;border-radius:var(--radius-md,8px);margin:4px 0;padding:8px 12px}
.record-expanded-error{display:flex;align-items:center;justify-content:space-between;gap:8px;font-size:12px;color:rgb(var(--v-theme-error))}
.record-task-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:2px}
.record-task-link{width:100%;display:flex;align-items:center;gap:8px;padding:6px 8px;border:0;border-radius:var(--radius-sm,6px);background:transparent;color:inherit;text-align:left;cursor:pointer;font:inherit;font-size:13px;transition:background-color .12s}
.record-task-link:hover{background:rgba(var(--v-theme-on-surface),.05)}
.record-task-status{flex-shrink:0;font-size:10px;font-weight:600;padding:1px 7px;border-radius:4px;color:rgb(var(--v-theme-on-surface));white-space:nowrap}
.record-task-name{font-weight:500;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;flex:1}
.record-task-brief{font-size:11.5px;color:rgb(var(--v-theme-on-surface-variant));max-width:40%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.record-task-arrow{flex-shrink:0;opacity:.45}
.record-expanded-more{margin-top:6px;text-align:right}

.record-table{border:1px solid rgb(var(--v-theme-border-color));border-radius:var(--radius-lg,12px);overflow:hidden}
.record-table :deep(table){min-width:760px}
.record-table :deep(th),.record-table-actions{white-space:nowrap}
.record-table .record-name{max-width:420px;min-width:0;flex:1;text-transform:none;letter-spacing:normal;height:auto;min-height:36px;white-space:normal;text-align:left;justify-content:flex-start}
.record-table .record-name :deep(.v-btn__content){display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;white-space:normal;overflow-wrap:anywhere}
.record-table-counts{display:flex;flex-wrap:wrap;gap:6px 10px;align-items:center;font-variant-numeric:tabular-nums}
.count-link{border:0;background:none;padding:2px 4px;border-radius:4px;font:inherit;font-size:12px;cursor:pointer;color:rgb(var(--v-theme-on-surface-variant))}
.count-link:hover{background:rgb(var(--v-theme-surface-variant));color:rgb(var(--v-theme-primary))}
.count-link.warn{color:rgb(var(--v-theme-warning));font-weight:600}
.count-link.arbitration{color:rgb(var(--v-theme-arbitration));font-weight:600}
.count-link.failed{color:rgb(var(--v-theme-error));font-weight:600}
.record-view-toggle{display:flex;gap:4px}
.record-view-toggle :deep(.v-btn[aria-pressed="true"]){color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.15)}

@media(max-width:960px){
  .record-line{grid-template-columns:minmax(0,1fr) auto;gap:6px 12px;padding:12px 14px}
  .record-outcome-wrap{justify-content:flex-start;grid-column:1 / 2;padding-left:25px}
  .record-time{grid-column:2 / 3;grid-row:1;align-self:start;padding-top:2px}
  .record-actions{grid-column:2 / 3;grid-row:2}
  .record-expanded{padding-left:14px}
}
@media(max-width:650px){
  .record-filters{grid-template-columns:1fr}
  .record-line{grid-template-columns:minmax(0,1fr);gap:8px;padding:12px 14px}
  .record-outcome-wrap{padding-left:25px}
  .record-time{grid-column:1;grid-row:auto;text-align:left;padding-left:25px}
  .record-actions{grid-column:1;grid-row:auto;justify-content:space-between;padding-left:20px}
}
</style>
