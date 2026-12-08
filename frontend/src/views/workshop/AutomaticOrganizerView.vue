<script setup lang="ts">
import {computed,onMounted,onBeforeUnmount,ref,watch} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {useI18n} from 'vue-i18n'
import StoragePathSelector from '../../components/StoragePathSelector.vue'
import CronScheduleEditor from '../../components/workshop/CronScheduleEditor.vue'
import StatusIcon, { type StatusIconState } from '@/components/ui/StatusIcon.vue'
import {automaticCronPresets,calendarCronTime} from '../../utils/automaticCronPresets'
import {getResourceLocationSettings,getStorageNodes,type ResourceLocationSelection} from '../../api/endpoints'
import {listLibraries,type MediaLibrary} from '../../api/resourceLibraries'
import type {StorageNode} from '../../api/types'
import {automaticRules,automaticCapabilities,saveAutomaticRule,removeAutomaticRule,executeAutomaticRule,automaticHistory,type AutomaticRule,type AutomaticDraft,type AutomaticMode,type AutomaticHistory} from '../../api/automaticOrganizer'
import {classifyReadFailure,extractApiError} from '../../utils/apiError'
import {cachedDirectoryDisplay,readableCloudDirectory,resolveDirectoryDisplayPath,useDirectoryDisplayPath} from '../../utils/directoryDisplay'
import {isCloudStorageNode} from '../../utils/storageNodes'
import {formatDate} from '../../utils/format'
import {displayInterval,intervalMinutes,intervalMaximum,type IntervalUnit} from '../../utils/automaticInterval'
const {t,locale}=useI18n(),route=useRoute(),router=useRouter()
const rows=ref<AutomaticRule[]>([]),nodes=ref<StorageNode[]>([]),libraries=ref<MediaLibrary[]>([]),displayPaths=ref<Record<string,string>>({}),loading=ref(false),busy=ref(false),loadError=ref(''),connectionError=ref(''),actionError=ref(''),notice=ref('')
const dialog=ref(false),formError=ref(''),deleteTarget=ref<AutomaticRule|null>(null),historyTarget=ref<AutomaticRule|null>(null),history=ref<AutomaticHistory[]>([]),historyLoading=ref(false),historyError=ref('')
const zone='Asia/Shanghai'
const fresh=():AutomaticDraft=>({storageNodeId:'',path:'',intervalMinutes:5,enabled:false,triggerMode:'CRON',cronExpression:'0 */5 * * * *',dailyTime:'02:00',timeZone:zone,includeExisting:false,targetLibraryId:null})
const targetLibraryItems=computed(()=>[
 {value:null as string|null,title:'默认系统位置（不搬移原件）'},
 ...libraries.value.filter(l=>l.contentStorageNodeId&&l.contentRoot).map(l=>({value:l.id as string|null,title:`${l.name}（复制归档，原件保留）`})),
])
const ruleTargetLabel=(row:AutomaticRule)=>{
 if(!row.targetLibraryId)return ''
 const lib=libraries.value.find(l=>l.id===row.targetLibraryId)
 return lib?`目标库：${lib.name}（复制）`:'目标库已指定（复制）'
}
const cronValid=ref(false)
const intervalAmount=ref<number|string>(5),intervalUnit=ref<IntervalUnit>('minutes'),previewNow=ref(Date.now()),cronTimes=ref<string[]>([])
const convertedMinutes=computed(()=>intervalMinutes(intervalAmount.value,intervalUnit.value))
const intervalUnits=computed(()=>(['minutes','hours','days'] as const).map(value=>({value,title:t('automaticInterval.'+value)})))
const intervalError=computed(()=>convertedMinutes.value===null?t('automaticInterval.invalid',{max:intervalMaximum(intervalUnit.value),unit:t('automaticInterval.'+intervalUnit.value)}):'')
const draft=ref<AutomaticDraft>(fresh()),modes=ref<AutomaticMode[]>([]),capLoading=ref(false),capError=ref('')
watch([dialog,intervalAmount,intervalUnit,()=>draft.value.enabled],()=>{previewNow.value=Date.now()})
const nextPreview=computed(()=>draft.value.triggerMode==='INTERVAL'&&convertedMinutes.value!==null?new Date(previewNow.value+convertedMinutes.value*60000).toISOString():draft.value.triggerMode==='CRON'?cronTimes.value.find(time=>Date.parse(time)>previewNow.value):undefined)
let alive=true,generation=0,historyGeneration=0,refreshTimer:ReturnType<typeof setInterval>|undefined
let pendingLoad:Promise<void>|null=null
const location=computed({get:()=>({storage_node_id:draft.value.storageNodeId,path:draft.value.path}),set:value=>{draft.value.storageNodeId=value.storage_node_id;draft.value.path=value.path}})
const modeItems=computed(()=>[...new Set<AutomaticMode>(['CRON','INTERVAL',...modes.value,...(draft.value.id&&draft.value.triggerMode==='DAILY'?['DAILY' as const]:[])])].map(value=>({value,title:t('automatic.mode_'+value)})))
const valid=computed(()=>!!draft.value.storageNodeId&&!!draft.value.path.trim()&&!capLoading.value&&!capError.value&&(modes.value.includes(draft.value.triggerMode)||(draft.value.id&&draft.value.triggerMode==='DAILY'&&modes.value.includes('CRON')))&&(draft.value.triggerMode!=='CRON'||cronValid.value)&&(draft.value.triggerMode!=='INTERVAL'||convertedMinutes.value!==null)&&(draft.value.triggerMode!=='DAILY'||/^(?:[01][0-9]|2[0-3]):[0-5][0-9]$/.test(draft.value.dailyTime)&&!!draft.value.timeZone.trim()))
const nodeName=(id:string)=>nodes.value.find(n=>n.id===id)?.name??t('automatic.missingConnection')
const isCloudNode=(id:string)=>isCloudStorageNode(nodes.value.find(n=>n.id===id))
const resourceDestination=ref<ResourceLocationSelection|null>(null)
const destinationError=ref('')
const destinationLoading=ref(true)
const destinationNode=computed(()=>nodes.value.find(node=>node.id===resourceDestination.value?.storageNodeId))
const destinationDirectory=useDirectoryDisplayPath(
 ()=>resourceDestination.value?.storageNodeId??'',
 ()=>resourceDestination.value?.path??'',
 ()=>isCloudStorageNode(destinationNode.value),
)
const destinationText=computed(()=>{
 if(destinationLoading.value)return t('automaticDestination.loading')
 if(destinationError.value)return destinationError.value
 if(connectionError.value||loading.value&&!destinationNode.value)return t('automaticDestination.connectionPending')
 const destination=resourceDestination.value
 const node=destinationNode.value
 if(!node||!destination)return t('automatic.missingConnection')
 const path=isCloudStorageNode(node)
  ?readableCloudDirectory(destination.path,destinationDirectory.value)??t('resourceLibraries.directoryNameUnavailable')
  :destination.path
 return `${node.name} · ${path}`
})
const displayKey=(row:Pick<AutomaticRule,'storageNodeId'|'path'>)=>`${row.storageNodeId}:${row.path}`
function readablePath(row:Pick<AutomaticRule,'storageNodeId'|'path'>):string|undefined{
 if(!isCloudNode(row.storageNodeId))return row.path
 return readableCloudDirectory(row.path,displayPaths.value[displayKey(row)],cachedDirectoryDisplay(row.storageNodeId,row.path))
}
function ruleTitle(row:AutomaticRule):string{
 const readable=readablePath(row)
 return readable?folderName(readable):nodeName(row.storageNodeId)
}
function ruleSubtitle(row:AutomaticRule):string{
 const readable=readablePath(row)
 return `${nodeName(row.storageNodeId)} · ${readable??t('resourceLibraries.directoryNameUnavailable')}`
}
async function resolveCloudDisplayPaths(){
 for(const row of rows.value){
  if(!isCloudNode(row.storageNodeId))continue
  const key=displayKey(row)
  if(readableCloudDirectory(row.path,displayPaths.value[key],cachedDirectoryDisplay(row.storageNodeId,row.path)))continue
  const resolved=await resolveDirectoryDisplayPath(row.storageNodeId,row.path)
  if(!alive)return
  if(resolved&&resolved!==row.path)displayPaths.value={...displayPaths.value,[key]:resolved}
 }
}
const date=(value:string|null)=>value?formatDate(value,'datetime',locale.value):t('automatic.never')
function plannedDate(value:string,mode:AutomaticMode,timeZone:string){
 if((mode==='CRON'||mode==='DAILY')&&timeZone)try{return new Intl.DateTimeFormat(locale.value,{timeZone,year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false}).format(new Date(value))+' · '+timeZone}catch{/* Keep malformed historical zones from breaking the page. */}
 return date(value)
}
function schedule(row:AutomaticRule){
 if(row.triggerMode==='CRON'){
  const time=calendarCronTime(row.cronExpression),tail=row.cronExpression.trim().split(/\s+/).slice(3).join(' ')
  const name=automaticCronPresets.find(item=>item[1]===row.cronExpression)?.[0]??(time?({'* * *':'daily','* * MON-FRI':'weekdays','* * MON':'weekly','1 * *':'monthly'} as Record<string,string>)[tail]:'custom')
  return `${t('automatic.cronPreset_'+name)}${time?' '+time:''} · ${row.timeZone}`
 }
 const interval=displayInterval(row.intervalMinutes)
 return row.triggerMode==='WATCH'?t('automatic.mode_WATCH'):row.triggerMode==='DAILY'?t('automatic.dailySummary',{time:row.dailyTime,zone:row.timeZone}):t('automaticInterval.summary',{value:interval.value,unit:t('automaticInterval.'+interval.unit)})
}
function message(failure:unknown,fallback='common.failed'){return extractApiError(failure,t(fallback)).message}
async function loadDestination(){
 destinationLoading.value=true
 destinationError.value=''
 try{
  const {data}=await getResourceLocationSettings()
  if(alive)resourceDestination.value=data.current
 }catch(failure){
  if(alive)destinationError.value=classifyReadFailure(failure,t,'automaticDestination.loadFailed').message
 }finally{if(alive)destinationLoading.value=false}
}
function load():Promise<void>{
 if(pendingLoad)return pendingLoad
 loading.value=true;loadError.value=''
 pendingLoad=Promise.allSettled([automaticRules(),getStorageNodes(),listLibraries()]).then(([rules,connections,libs])=>{
  if(!alive)return
  if(rules.status==='fulfilled')rows.value=rules.value.data
  else loadError.value=message(rules.reason,'organizerWatch.loadFailed')
  if(connections.status==='fulfilled'){nodes.value=connections.value.data;connectionError.value=''}
  else connectionError.value=message(connections.reason,'automatic.nodesLoadFailed')
  if(libs.status==='fulfilled'&&Array.isArray(libs.value.data))libraries.value=libs.value.data
  if(rules.status==='fulfilled'&&connections.status==='fulfilled')void resolveCloudDisplayPaths()
 }).finally(()=>{if(alive)loading.value=false;pendingLoad=null})
 return pendingLoad
}
async function reloadSaved(){if(pendingLoad)await pendingLoad;await load()}
async function capabilities(){const current=++generation;capError.value='';modes.value=[];if(!draft.value.storageNodeId){capLoading.value=false;return}capLoading.value=true;try{const {data}=await automaticCapabilities(draft.value.storageNodeId);if(alive&&current===generation)modes.value=data.modes}catch(failure){if(alive&&current===generation)capError.value=message(failure)}finally{if(current===generation)capLoading.value=false}}
watch(()=>draft.value.storageNodeId,()=>{if(dialog.value)void capabilities()})
function edit(row?:AutomaticRule){draft.value=row?{id:row.id,storageNodeId:row.storageNodeId,path:row.path,intervalMinutes:row.intervalMinutes,enabled:row.enabled,triggerMode:row.triggerMode,dailyTime:row.dailyTime,cronExpression:row.cronExpression??'0 */5 * * * *',timeZone:row.timeZone,includeExisting:row.includeExisting??false,targetLibraryId:row.targetLibraryId??null}:fresh();const interval=displayInterval(draft.value.intervalMinutes);intervalAmount.value=interval.value;intervalUnit.value=interval.unit;cronTimes.value=[];formError.value='';dialog.value=true;void capabilities()}
function enabledNotice(id:string){const row=rows.value.find(item=>item.id===id);if(loadError.value||!row?.enabled)return t('automaticInterval.nextUnavailable');return row.triggerMode==='WATCH'?t('automatic.watchEnabled'):row.nextScanAt&&Number.isFinite(Date.parse(row.nextScanAt))?t('automaticInterval.enabledNext',{time:plannedDate(row.nextScanAt,row.triggerMode,row.timeZone)}):t('automaticInterval.nextUnavailable')}
const folderName=(path:string)=>path.replace(/[\\/]+$/,'').split(/[\\/]/).pop()||path
function ruleState(row:AutomaticRule){return row.lastError||row.manualError?'needsAttention':!row.enabled?'paused':(row.processing??0)>0?'processing':row.waiting>0||row.manualRunning?'waiting':row.triggerMode==='WATCH'?(row.watching?'watching':'starting'):'scheduled'}
function ruleIconState(row:AutomaticRule):StatusIconState{
 const s=ruleState(row)
 if(s==='needsAttention')return 'warn'
 if(s==='processing'||s==='waiting'||s==='starting')return 'run'
 if(s==='watching'||s==='scheduled')return 'ok'
 return 'todo'
}
async function save(){if(!valid.value||busy.value)return;busy.value=true;formError.value='';try{const {data}=await saveAutomaticRule({...draft.value,intervalMinutes:draft.value.triggerMode==='INTERVAL'?convertedMinutes.value!:Number(draft.value.intervalMinutes)});dialog.value=false;notice.value='';await reloadSaved();notice.value=draft.value.enabled?enabledNotice(data.id):t('automatic.saved')}catch(failure){formError.value=message(failure)}finally{busy.value=false}}
async function toggle(row:AutomaticRule){if(busy.value||loading.value)return;busy.value=true;actionError.value='';notice.value='';try{await saveAutomaticRule({...row,enabled:!row.enabled});await reloadSaved();notice.value=row.enabled?t('automatic.pausedNotice'):enabledNotice(row.id)}catch(failure){actionError.value=message(failure)}finally{busy.value=false}}
async function check(row:AutomaticRule){busy.value=true;actionError.value='';try{const {data}=await executeAutomaticRule(row.id);notice.value=t(data.count?'automatic.manualAccepted':'automatic.manualEmpty',{count:data.count});await reloadSaved()}catch(failure){actionError.value=message(failure)}finally{busy.value=false}}
async function remove(){if(!deleteTarget.value)return;busy.value=true;actionError.value='';try{await removeAutomaticRule(deleteTarget.value.id);deleteTarget.value=null;await load()}catch(failure){actionError.value=message(failure)}finally{busy.value=false}}
async function showHistory(row:AutomaticRule){const current=++historyGeneration;historyTarget.value=row;history.value=[];historyLoading.value=true;historyError.value='';try{const {data}=await automaticHistory(row.id);if(alive&&current===historyGeneration)history.value=data}catch(failure){if(alive&&current===historyGeneration)historyError.value=message(failure)}finally{if(current===historyGeneration)historyLoading.value=false}}
function closeHistory(){historyTarget.value=null;historyGeneration++;historyLoading.value=false}
onMounted(async()=>{void loadDestination();await load();if(!alive)return;if(typeof route.query.node==='string'&&typeof route.query.path==='string'){edit();draft.value.storageNodeId=route.query.node;draft.value.path=route.query.path;const query={...route.query};delete query.node;delete query.path;await router.replace({query})}if(!alive)return;refreshTimer=setInterval(()=>{previewNow.value=Date.now();if(alive&&!dialog.value&&!historyTarget.value&&!deleteTarget.value&&!busy.value&&!loadError.value)void load()},15000)})
onBeforeUnmount(()=>{alive=false;generation++;historyGeneration++;if(refreshTimer)clearInterval(refreshTimer)})
</script>
<template>
 <div class="page-view automatic-page">
  <header class="page-toolbar page-heading">
   <div class="page-toolbar-left automatic-heading-copy">
    <h1>{{t('automatic.title')}}</h1>
    <span class="automatic-subtitle">{{t('automatic.subtitle')}}</span>
   </div>
   <div class="page-toolbar-right">
    <v-btn variant="text" size="small" :disabled="busy||loading||destinationLoading" @click="load();loadDestination()">{{t('common.refresh')}}</v-btn>
    <v-btn color="primary" variant="flat" size="small" prepend-icon="mdi-plus" :disabled="busy||loading||!!loadError" @click="edit()">{{t('automatic.add')}}</v-btn>
   </div>
  </header>

  <div class="page-body">
   <div class="automatic-content">
    <!-- 产物默认位置细线信息条 -->
    <section class="automatic-destination" :aria-label="t('automaticDestination.label')">
     <div class="automatic-destination-main">
      <v-icon icon="mdi-harddisk" size="16" class="dest-icon" />
      <span class="dest-label">{{t('automaticDestination.label')}}</span>
      <span class="dest-path" :class="{'text-error':destinationError}" :title="destinationText">{{destinationText}}</span>
      <span v-if="!destinationLoading&&!destinationError&&(destinationNode?.isReadonly||destinationNode?.isMaintaining)" class="dest-warn">{{t('automaticDestination.readOnly')}}</span>
     </div>
     <div class="automatic-destination-right">
      <span class="dest-policy">
       <v-icon icon="mdi-shield-check-outline" size="14" />
       <span>{{t('automaticDestination.keepOriginal')}}</span>
      </span>
      <span class="dest-sep" aria-hidden="true" />
      <v-btn v-if="destinationError" variant="text" size="x-small" @click="loadDestination">{{t('common.retry')}}</v-btn>
      <v-btn v-else to="/settings/storage" variant="text" size="x-small" prepend-icon="mdi-cog-outline" class="dest-link-btn">{{t('settings.storage')}}</v-btn>
     </div>
    </section>

    <v-progress-linear v-if="loading" color="primary" indeterminate class="mb-3"/>
    <v-alert v-if="loadError" type="error" variant="tonal" density="compact" class="mb-3" role="alert">{{loadError}}<v-btn variant="text" size="small" @click="load">{{t('common.retry')}}</v-btn></v-alert>
    <v-alert v-if="connectionError" type="error" variant="tonal" density="compact" class="mb-3" role="alert">{{connectionError}}<v-btn variant="text" size="small" @click="load">{{t('common.retry')}}</v-btn></v-alert>
    <v-alert v-if="actionError" type="error" variant="tonal" density="compact" class="mb-3" role="alert">{{actionError}}</v-alert>
    <p v-if="notice" role="status" class="automatic-notice">{{notice}}</p>

    <div v-if="!rows.length&&!loading&&!loadError" class="automatic-empty">
     <div class="automatic-empty-icon"><v-icon size="28" color="primary">mdi-folder-clock-outline</v-icon></div>
     <h2>{{t('automatic.empty')}}</h2>
     <p>{{t('automatic.emptyHint')}}</p>
     <v-btn color="primary" variant="tonal" size="small" class="mt-3" @click="edit()">{{t('automatic.add')}}</v-btn>
    </div>

    <!-- 紧凑行式规则列表（消除卡片套卡片与右侧大片死黑留白） -->
    <div v-if="rows.length" class="automatic-rules-list">
     <article
      v-for="row in rows"
      :key="row.id"
      class="automatic-rule"
      :class="{ 'is-attention': !!(row.lastError || row.manualError || (row.attention ?? 0) > 0), 'is-paused': !row.enabled }"
      :aria-label="row.path"
     >
      <div class="rule-row-main">
       <!-- 左侧：状态图标 + 无衬线规则名 + 路径 + 带明确语义标签的触发与检查时间 -->
       <div class="rule-lead">
        <StatusIcon :state="ruleIconState(row)" :size="15" />
        <div class="rule-ident">
         <div class="rule-title">
          <h2>{{ruleTitle(row)}}</h2>
          <span class="rule-state-pill" :class="`is-${ruleIconState(row)}`">{{t('automatic.state_'+ruleState(row))}}</span>
          <span v-if="ruleTargetLabel(row)" class="rule-target-tag" data-testid="rule-target-library">{{ruleTargetLabel(row)}}</span>
         </div>
         <p class="rule-path" :title="row.path">{{ruleSubtitle(row)}}</p>
         <div class="rule-meta">
          <span class="rule-schedule" :title="row.triggerMode==='CRON'?row.cronExpression:undefined">{{schedule(row)}}</span>
          <span class="rule-meta-sep" aria-hidden="true">·</span>
          <span class="rule-meta-item">上次检查 {{date(row.lastScanAt)}}</span>
          <template v-if="row.triggerMode!=='WATCH'&&row.enabled&&row.nextScanAt">
           <span class="rule-meta-sep" aria-hidden="true">·</span>
           <span class="rule-meta-item">下次计划 {{plannedDate(row.nextScanAt,row.triggerMode,row.timeZone)}}</span>
          </template>
         </div>
        </div>
       </div>

       <!-- 中右：无边框等宽指标条（0 一律低调灰，非 0 才着色） -->
       <dl class="rule-counts">
        <div class="rule-stat" :class="{ 'is-nonzero': row.waiting > 0 }">
         <dt>{{t('automatic.pending')}}</dt>
         <dd>{{row.waiting}}</dd>
        </div>
        <div class="rule-stat" :class="{ 'is-info': (row.processing ?? 0) > 0 }">
         <dt>{{t('automatic.processing')}}</dt>
         <dd>{{row.processing??0}}</dd>
        </div>
        <div class="rule-stat" :class="{ 'is-warn': (row.attention ?? 0) > 0 }">
         <dt>{{t('automatic.attention')}}</dt>
         <dd>{{row.attention??0}}</dd>
        </div>
        <div class="rule-stat" :class="{ 'is-success': (row.completed ?? 0) > 0 }">
         <dt>{{t('automatic.completed')}}</dt>
         <dd>{{row.completed??0}}</dd>
        </div>
       </dl>

       <!-- 右侧：合理层级的操作区（已暂停时「启用」为主倾向，删除低噪音淡化且保留直达 aria-label） -->
       <div class="rule-actions">
        <v-btn
         v-if="!row.enabled"
         color="primary"
         variant="tonal"
         size="x-small"
         prepend-icon="mdi-play-circle-outline"
         :disabled="busy||loading||!!loadError"
         @click="toggle(row)"
        >{{t('automatic.enable')}}</v-btn>
        <v-btn
         :color="row.enabled ? 'primary' : undefined"
         :variant="row.enabled ? 'tonal' : 'outlined'"
         size="x-small"
         prepend-icon="mdi-play"
         class="rule-run-btn"
         :disabled="busy||loading||row.manualRunning||!!loadError"
         @click="check(row)"
        >{{t(row.manualRunning?'organizerFlow.executing':row.triggerMode==='INTERVAL'?'automatic.manualInterval':'automatic.manualNow')}}</v-btn>
        <v-btn
         v-if="row.enabled"
         variant="text"
         size="x-small"
         prepend-icon="mdi-pause"
         :disabled="busy||loading||!!loadError"
         @click="toggle(row)"
        >{{t('organizerWatch.pause')}}</v-btn>
        <v-btn variant="text" size="x-small" prepend-icon="mdi-pencil-outline" :disabled="busy||!!loadError" @click="edit(row)">{{t('common.edit')}}</v-btn>
        <v-btn variant="text" size="x-small" prepend-icon="mdi-history" :disabled="busy" @click="showHistory(row)">{{t('automatic.records')}}</v-btn>
        <span class="rule-action-sep" aria-hidden="true" />
        <v-btn
         icon="mdi-delete-outline"
         variant="text"
         size="x-small"
         class="rule-delete-btn"
         :disabled="busy||!!loadError"
         :aria-label="t('automatic.deleteRule',{path:row.path})"
         @click="deleteTarget=row"
        />
       </div>
      </div>

      <div v-if="row.lastError || row.manualError" class="rule-errors">
       <p v-if="row.lastError" class="rule-error-line" role="status">{{row.lastError}}</p>
       <v-alert v-if="row.manualError" type="warning" variant="tonal" density="compact" class="mt-2">{{row.manualError}}</v-alert>
      </div>
     </article>
    </div>
   </div>
  </div>
 <v-dialog v-model="dialog" persistent scrollable max-width="720"><v-card class="configuration-dialog-card"><v-card-title class="configuration-dialog-title">{{t(draft.id?'automatic.edit':'automatic.add')}}</v-card-title><v-card-text class="configuration-dialog-content">
  <StoragePathSelector v-model="location" selectable-type="directory" :label="t('automatic.directory')" :disabled="busy"/>
  <v-select
    v-model="draft.targetLibraryId"
    class="mt-4"
    label="归档目标库"
    :items="targetLibraryItems"
    item-title="title"
    item-value="value"
    :disabled="busy"
    density="comfortable"
    data-testid="automatic-target-library"
    hint="选定资源库后自动复制归档并按路径规则命名，原目录文件保留"
    persistent-hint
  />
  <v-progress-linear v-if="capLoading" indeterminate class="my-4"/>
  <v-alert v-if="capError" type="error" variant="tonal" class="my-3">{{capError}}<v-btn variant="text" @click="capabilities">{{t('common.retry')}}</v-btn></v-alert>
  <v-select v-model="draft.triggerMode" class="mt-5" :label="t('automatic.trigger')" :items="modeItems" :disabled="busy" hide-details><template #selection>{{t('automatic.mode_'+draft.triggerMode)}}</template></v-select>
  <p v-if="draft.storageNodeId&&!capError&&!capLoading&&!modes.includes('WATCH')" class="text-caption text-medium-emphasis mt-2">{{t('automatic.scheduledOnly')}}</p>
  <p v-if="!draft.storageNodeId" class="text-caption text-medium-emphasis mt-2">{{t('automatic.chooseDirectoryForWatch')}}</p>
  <p v-if="draft.triggerMode==='WATCH'&&draft.storageNodeId&&!capLoading&&!capError&&!modes.includes('WATCH')" role="alert" class="text-caption text-warning mt-2">{{t('automatic.watchUnavailable')}}</p>
  <div v-if="draft.triggerMode==='INTERVAL'" class="interval-fields mt-4">
   <v-text-field v-model="intervalAmount" type="number" min="1" :max="intervalMaximum(intervalUnit)" step="1" :label="t('automaticInterval.label')" :disabled="busy" :error-messages="intervalError"/>
   <v-select v-model="intervalUnit" :items="intervalUnits" :label="t('automaticInterval.unit')" :disabled="busy" hide-details/>
  </div>
  <p v-if="draft.triggerMode==='INTERVAL'" class="text-caption text-medium-emphasis">{{t('automaticInterval.hint')}}</p>
  <div v-if="draft.triggerMode==='DAILY'" class="daily-fields mt-4"><v-text-field v-model="draft.dailyTime" type="time" :label="t('automatic.time')" :disabled="busy" hide-details/><v-text-field v-model="draft.timeZone" :label="t('automatic.zone')" :disabled="busy" hide-details/></div>
  <div v-if="draft.triggerMode==='WATCH'" class="mt-3"><v-checkbox v-model="draft.includeExisting" :label="t('automatic.includeExisting')" :disabled="busy" color="primary" hide-details density="compact"/><p class="text-caption text-medium-emphasis">{{t('automatic.existingChoice')}}</p><p class="text-caption text-medium-emphasis mt-1">{{t('automatic.reconnectHint')}}</p></div>
  <CronScheduleEditor v-if="dialog&&draft.triggerMode==='CRON'" v-model="draft.cronExpression" v-model:time-zone="draft.timeZone" :disabled="busy" @valid="cronValid=$event" @preview="cronTimes=$event"/>
  <v-switch v-model="draft.enabled" :label="t('automatic.enable')" :disabled="busy" color="primary" hide-details class="my-4"/>
  <p v-if="draft.enabled&&draft.triggerMode!=='WATCH'" class="enable-preview text-body-2 mb-4" role="status" data-testid="automatic-enable-preview">{{nextPreview?t('automaticInterval.expectedNext',{time:plannedDate(nextPreview,draft.triggerMode,draft.timeZone)}):t('automaticInterval.calculateOnSave')}}</p>
  <v-alert v-if="formError" type="error" variant="tonal" class="mt-4" role="alert">{{formError}}</v-alert>
 </v-card-text><v-card-actions><v-spacer/><v-btn :disabled="busy" @click="dialog=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" :loading="busy" :disabled="!valid" @click="save">{{t('common.save')}}</v-btn></v-card-actions></v-card></v-dialog>
 <v-dialog :model-value="!!deleteTarget" persistent max-width="460"><v-card><v-card-title>{{t('automatic.remove')}}</v-card-title><v-card-text><p class="break-path mb-3">{{deleteTarget?.path}}</p>{{t('organizerWatch.deleteHint')}}<v-alert v-if="actionError" type="error" variant="tonal" class="mt-3">{{actionError}}</v-alert></v-card-text><v-card-actions><v-spacer/><v-btn :disabled="busy" @click="deleteTarget=null">{{t('common.cancel')}}</v-btn><v-btn color="error" :loading="busy" @click="remove">{{t('dialog.confirmDelete')}}</v-btn></v-card-actions></v-card></v-dialog>
 <v-dialog :model-value="!!historyTarget" scrollable max-width="800" @update:model-value="v=>{if(!v)closeHistory()}"><v-card><v-card-title>{{t('automatic.records')}}</v-card-title><v-card-text><p class="text-caption text-medium-emphasis break-path mb-4">{{historyTarget?.path}} · {{t('automatic.recent')}}</p><v-progress-linear v-if="historyLoading" indeterminate/><v-alert v-if="historyError" type="error" variant="tonal">{{historyError}}<v-btn v-if="historyTarget" variant="text" @click="showHistory(historyTarget)">{{t('common.retry')}}</v-btn></v-alert><p v-if="!historyLoading&&!historyError&&!history.length">{{t('automatic.noRecords')}}</p><ul class="history-list"><li v-for="item in history" :key="item.runId"><router-link :to="{path:'/workshop/pipeline/jobs/'+item.jobId,query:{runId:item.runId}}">{{(item.fileCount??1)>1?t('automatic.batchFiles',{count:item.fileCount}):item.fileName.split('/').pop()}}</router-link><span>{{t('run.status.'+item.status)}} · {{date(item.createdAt)}}</span></li></ul></v-card-text><v-card-actions><v-spacer/><v-btn @click="closeHistory">{{t('common.close')}}</v-btn></v-card-actions></v-card></v-dialog>
 </div>
</template>
<style scoped>
.automatic-heading-copy{flex-wrap:wrap;row-gap:2px}
.automatic-subtitle{font-size:12.5px;color:rgb(var(--v-theme-on-surface-variant));margin-left:6px}
.automatic-content{width:100%;max-width:none;padding:12px 0 24px}
.automatic-notice{font-size:13px;color:rgb(var(--v-theme-success));margin:0 0 12px}

/* 顶部产物位置细线信息条（紧凑清晰，静态策略说明与可点击按钮明确区隔） */
.automatic-destination{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:10px 16px;padding:10px 14px;margin-bottom:16px;border-radius:var(--radius-md,8px);background:rgb(var(--v-theme-surface));border:1px solid rgb(var(--v-theme-border-color));font-size:12.5px}
.automatic-destination-main{display:flex;align-items:center;gap:8px;min-width:0;flex:1 1 320px}
.dest-icon{color:rgb(var(--v-theme-on-surface-variant));flex-shrink:0}
.dest-label{font-weight:600;color:rgb(var(--v-theme-on-surface));white-space:nowrap;flex-shrink:0}
.dest-path{color:rgb(var(--v-theme-on-surface-variant));font-family:var(--font-mono,monospace);font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;min-width:0}
.dest-warn{color:rgb(var(--v-theme-warning));font-weight:500;white-space:nowrap;flex-shrink:0}
.automatic-destination-right{display:flex;align-items:center;gap:10px;flex-shrink:0;flex-wrap:wrap}
.dest-policy{display:inline-flex;align-items:center;gap:5px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap}
.dest-sep{width:1px;height:14px;background:rgb(var(--v-theme-border-color))}
.dest-link-btn{color:rgb(var(--v-theme-primary)) !important;letter-spacing:0 !important}

/* 空状态 */
.automatic-empty{display:flex;flex-direction:column;align-items:center;text-align:center;gap:6px;max-width:460px;margin:40px auto;padding:32px 24px;border-radius:var(--radius-lg,12px);border:1px dashed rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-surface))}
.automatic-empty-icon{width:48px;height:48px;border-radius:var(--radius-lg,12px);display:grid;place-items:center;background:rgba(var(--v-theme-primary),.12);margin-bottom:4px}
.automatic-empty h2{font-family:var(--font-sans,system-ui,sans-serif);font-size:16px;font-weight:600;margin:0}
.automatic-empty p{font-size:13px;color:rgb(var(--v-theme-on-surface-variant));margin:0;line-height:1.6}

/* 紧凑行式规则列表（Linear / Studio 风格） */
.automatic-rules-list{border:1px solid rgb(var(--v-theme-border-color));border-radius:var(--radius-lg,12px);background:rgb(var(--v-theme-surface));overflow:hidden}
.automatic-rule{position:relative;padding:14px 18px;transition:background-color .14s ease}
.automatic-rule + .automatic-rule{border-top:1px solid rgb(var(--v-theme-border-color))}
.automatic-rule:hover{background:rgba(var(--v-theme-on-surface),.02)}
.automatic-rule.is-attention::before{content:'';position:absolute;left:0;top:0;bottom:0;width:2px;background:rgb(var(--v-theme-warning))}

.rule-row-main{display:grid;grid-template-columns:minmax(260px,1.5fr) auto auto;align-items:center;gap:14px 24px}
.rule-lead{display:flex;align-items:flex-start;gap:10px;min-width:0}
.rule-lead > :first-child{margin-top:3px;flex-shrink:0}
.rule-ident{min-width:0;flex:1}
.rule-title{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.rule-title h2{font-family:var(--font-sans,system-ui,sans-serif);font-size:14.5px;font-weight:600;line-height:1.4;margin:0;color:rgb(var(--v-theme-on-surface));overflow-wrap:anywhere}

.rule-state-pill{display:inline-flex;align-items:center;height:19px;padding:0 7px;border-radius:999px;font-size:11px;font-weight:600;white-space:nowrap}
.rule-state-pill.is-todo{background:rgba(var(--v-theme-on-surface),.07);color:rgb(var(--v-theme-on-surface-variant))}
.rule-state-pill.is-ok{background:rgba(var(--v-theme-success),.13);color:rgb(var(--v-theme-success))}
.rule-state-pill.is-run{background:rgba(var(--v-theme-primary),.14);color:rgb(var(--v-theme-primary))}
.rule-state-pill.is-warn{background:rgba(var(--v-theme-warning),.15);color:rgb(var(--v-theme-warning))}

.rule-target-tag{font-size:11px;padding:1px 7px;border-radius:4px;background:rgba(var(--v-theme-on-surface),.05);border:1px solid rgb(var(--v-theme-border-color));color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap}
.rule-path{font-family:var(--font-mono,monospace);font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin:2px 0 0}
.rule-meta{display:flex;align-items:center;flex-wrap:wrap;gap:2px 0;margin-top:4px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.rule-meta-sep{margin:0 6px;opacity:.45}

/* 无边框等宽 KPI 指标条：0 全部低调中性灰，仅非 0 着语义色 */
.rule-counts{display:inline-flex;align-items:center;margin:0;padding:0;gap:0}
.rule-stat{display:flex;flex-direction:column;align-items:flex-end;padding:0 14px;min-width:62px}
.rule-stat + .rule-stat{border-left:1px solid rgb(var(--v-theme-border-color))}
.rule-stat dt{font-size:11px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap;line-height:1.3}
.rule-stat dd{margin:2px 0 0;font-size:15px;font-weight:600;font-variant-numeric:tabular-nums;line-height:1.2;color:rgba(var(--v-theme-on-surface),.42)}
.rule-stat.is-nonzero dd{color:rgb(var(--v-theme-on-surface))}
.rule-stat.is-info dd{color:rgb(var(--v-theme-primary))}
.rule-stat.is-warn dd{color:rgb(var(--v-theme-warning))}
.rule-stat.is-success dd{color:rgb(var(--v-theme-success))}

/* 操作区 */
.rule-actions{display:flex;align-items:center;justify-content:flex-end;gap:4px;flex-wrap:wrap;white-space:nowrap}
.rule-run-btn{border-color:rgb(var(--v-theme-border-color)) !important}
.rule-action-sep{width:1px;height:14px;background:rgb(var(--v-theme-border-color));margin:0 2px}
.rule-delete-btn{color:rgb(var(--v-theme-on-surface-variant)) !important;opacity:.65;transition:color .14s,opacity .14s}
.rule-delete-btn:hover,.rule-delete-btn:focus-visible{color:rgb(var(--v-theme-error)) !important;opacity:1}

.rule-errors{margin-top:10px;padding-left:25px}
.rule-error-line{margin:0;font-size:12.5px;color:rgb(var(--v-theme-error))}

/* 弹窗内部表单样式 */
.interval-fields{display:grid;grid-template-columns:minmax(0,2fr) minmax(120px,1fr);gap:16px;align-items:start;margin-bottom:8px}
.enable-preview{line-height:1.7;overflow-wrap:anywhere;color:rgb(var(--v-theme-on-surface-variant))}
.daily-fields{display:grid;grid-template-columns:1fr 1.5fr;gap:12px}
.break-path,.history-list li{overflow-wrap:anywhere}
.history-list{list-style:none;padding:0}
.history-list li{padding:12px 0;border-bottom:1px solid rgba(var(--v-theme-on-surface),.1)}
.history-list span{display:block;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:6px}

@media(max-width:1100px){
 .rule-row-main{grid-template-columns:minmax(0,1fr);gap:12px}
 .rule-counts{justify-content:flex-start;padding-left:25px}
 .rule-stat{align-items:flex-start;padding:0 14px 0 0;min-width:auto}
 .rule-stat + .rule-stat{padding-left:14px}
 .rule-actions{justify-content:flex-start;padding-left:21px}
}
@media(max-width:600px){
 .automatic-subtitle{margin-left:0;flex-basis:100%}
 .automatic-destination{padding:10px 12px}
 .automatic-rule{padding:12px 14px}
 .rule-counts{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));width:100%;padding-left:25px;gap:8px 0}
 .rule-stat{padding:0 8px 0 0}
 .rule-stat + .rule-stat{padding-left:8px}
 .rule-actions{padding-left:20px}
 .daily-fields{grid-template-columns:1fr}
}
@media(max-width:420px){.interval-fields{grid-template-columns:1fr;gap:24px}}
</style>
