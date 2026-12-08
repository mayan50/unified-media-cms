<script setup lang="ts">
import {computed,nextTick,onMounted,onBeforeUnmount,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '../../api/index'
import StoragePathSelector,{type StoragePathValue} from '../../components/StoragePathSelector.vue'
import {extractApiError} from '../../utils/apiError'

interface Connection {id:string;name:string;readonly:boolean;maintaining:boolean;batchImport?:boolean}
interface Tool {id:string;name:string;description:string;inputLabel:string;example:string;pluginId?:string;pluginVersion?:string;connections:Connection[]}
interface Row {line:number;name:string;directory:string;status:string;message:string;path:string|null}
interface Job {matchingTotal?:number;batchAcceleration?:boolean;reused?:boolean;directoryLabel?:string;id:string;toolId:string;nodeId:string;directory:string;state:string;message:string;total:number;processed:number;counts:Record<string,number>;items:Row[]}
interface Preview {total:number;valid:number;skipped:number;items:{line:number;name:string;directory:string;problem:string|null}[]}
const props=defineProps<{toolId?:string;jobId?:string}>()
const emit=defineEmits<{job:[value:{toolId:string;jobId:string}];close:[]}>()
const {t}=useI18n()
const tools=ref<Tool[]>([]),selected=ref(''),text=ref(''),target=ref<StoragePathValue>({storage_node_id:'',path:'/'})
const loading=ref(false),busy=ref(false),error=ref(''),preview=ref<Preview|null>(null),job=ref<Job|null>(null),history=ref<Job[]>([])
const unsuccessful=ref(false)
// LIBRARY-01 入口纠偏：深链指向的工具不可用（插件停用/未启动）时如实提示，
// 不静默回落到其他工具，避免误打开或误执行别的插件工具。
const requestedToolId=ref('')
const unavailable=ref(false)
const matchingTotal=computed(()=>job.value?.matchingTotal??job.value?.total??0)
const offset=ref(0),fileInput=ref<HTMLInputElement|null>(null)
const directoryLabel=ref('')
const reused=ref(false)
const reusedModePreserved=ref(false)
const batchAcceleration=ref(false)
const active=computed(()=>tools.value.find(tool=>tool.id===selected.value))
const batchAvailable=computed(()=>!!active.value?.connections.find(c=>c.id===target.value.storage_node_id)?.batchImport)
const running=computed(()=>!!job.value&&['RUNNING','QUEUED','PAUSING'].includes(job.value.state))
const visibleHistory=computed(()=>{
  const records=history.value.filter(record=>record.toolId===selected.value)
  const current=job.value
  if(!current)return records
  return records.some(record=>record.id===current.id)
    ?records.map(record=>record.id===current.id?current:record)
    :[current,...records]
})
const connections=computed(()=>active.value?.connections.map(c=>({title:c.name+(c.readonly?' · '+t('pluginTools.readonly'):c.maintaining?' · '+t('pluginTools.maintaining'):''),value:c.id,props:{disabled:c.readonly||c.maintaining}}))??[])
const canStart=computed(()=>!!active.value&&!!text.value.trim()&&!!target.value.storage_node_id&&!!target.value.path.trim()&&!busy.value&&!running.value)
let timer:ReturnType<typeof setTimeout>|undefined,mounted=true,requestId=crypto.randomUUID(),readGeneration=0
onBeforeUnmount(()=>{mounted=false;readGeneration++;clearTimeout(timer);window.removeEventListener('focus',refreshVisible);document.removeEventListener('visibilitychange',refreshVisible)})
watch([text,selected,()=>target.value.storage_node_id,()=>target.value.path,batchAcceleration],()=>{preview.value=null;requestId=crypto.randomUUID()})
watch(selected,id=>{
  const tool=tools.value.find(x=>x.id===id)
  const usable=tool?.connections.filter(c=>!c.readonly&&!c.maintaining)??[]
  target.value={storage_node_id:usable.length===1?usable[0]!.id:'',path:'/'}
  directoryLabel.value=''
  batchAcceleration.value=false
})
async function load(){
  loading.value=true;error.value=''
  try{
    const [catalog,records]=await Promise.all([api.get<Tool[]>('/tools'),api.get<Job[]>('/tools/jobs')])
    if(!mounted)return
    tools.value=catalog.data;history.value=records.data
    const id=props.toolId??''
    requestedToolId.value=id
    // 入口纠偏：路由指定了工具但目录里没有（插件未启动/已停用）→ 明确提示，不回落到其他工具。
    if(id&&!tools.value.some(x=>x.id===id)){unavailable.value=true;selected.value=''}
    else{unavailable.value=false;selected.value=id||(tools.value[0]?.id??'')}
    const jobId=props.jobId||records.data.find(record=>record.toolId===selected.value&&['RUNNING','QUEUED','PAUSING','PAUSED'].includes(record.state))?.id
    if(jobId&&!unavailable.value)await openJob(jobId)
  }catch(e){error.value=extractApiError(e,t('pluginTools.loadFailed')).message}
  finally{loading.value=false;schedule()}
}
async function chooseFile(event:Event){
  const input=event.target as HTMLInputElement,file=input.files?.[0]
  if(!file)return
  try{
    if(file.size>16*1024*1024)throw new Error(t('pluginTools.fileTooLarge'))
    text.value=new TextDecoder('utf-8',{fatal:true}).decode(await file.arrayBuffer());error.value=''
  }catch{error.value=file.size>16*1024*1024?t('pluginTools.fileTooLarge'):t('pluginTools.encodingError')}
  input.value=''
}
async function inspect(){
  if(!active.value||busy.value)return
  busy.value=true;error.value=''
  try{preview.value=(await api.post<Preview>(`/tools/${active.value.id}/preview`,{text:text.value})).data}
  catch(e){error.value=extractApiError(e,t('pluginTools.previewFailed')).message}
  finally{busy.value=false}
}
async function start(){
  if(!canStart.value||!active.value)return
  busy.value=true;error.value=''
  try{
    const requestedAcceleration=batchAcceleration.value
    job.value=(await api.post<Job>(`/tools/${active.value.id}/jobs`,{requestId,nodeId:target.value.storage_node_id,directory:target.value.path,directoryLabel:directoryLabel.value||target.value.path,text:text.value,batchAcceleration:batchAcceleration.value})).data
    if(!mounted)return
    batchAcceleration.value=job.value.batchAcceleration??false
    reused.value=!!job.value.reused
    reusedModePreserved.value=reused.value&&requestedAcceleration!==batchAcceleration.value
    offset.value=0;unsuccessful.value=false;emit('job',{toolId:active.value.id,jobId:job.value.id})
    history.value=(await api.get<Job[]>('/tools/jobs')).data
    schedule()
  }catch(e){error.value=extractApiError(e,t('pluginTools.submitFailed')).message;await loadHistory()}
  finally{busy.value=false}
}
async function loadHistory(){try{const records=(await api.get<Job[]>('/tools/jobs')).data;if(mounted)history.value=records}catch{/* The main action keeps its original error. */}}
function schedule(){
  clearTimeout(timer)
  if(!mounted)return
  const active=visibleHistory.value.some(record=>['RUNNING','QUEUED','PAUSING'].includes(record.state))
  if(active||visibleHistory.value.some(record=>record.state==='PAUSED'))
    timer=setTimeout(()=>{if(busy.value||loading.value){schedule();return}if(running.value||job.value?.state==='PAUSED')void refreshJob();else void loadHistory().finally(schedule)},active?1500:10000)
}
function refreshVisible(){
  if(!mounted||busy.value||loading.value||document.visibilityState==='hidden')return
  clearTimeout(timer)
  if(job.value)void refreshJob();else void loadHistory().finally(schedule)
}
async function refreshJob(){
  if(!job.value)return
  const id=job.value.id,generation=++readGeneration
  try{
    const result=(await api.get<Job>(`/tools/jobs/${id}`,{params:{offset:offset.value,limit:100,unsuccessful:unsuccessful.value}})).data
    if(!mounted||generation!==readGeneration)return
    job.value=result;error.value=''
    if(!running.value)await loadHistory()
  }catch(e){if(mounted&&generation===readGeneration)error.value=extractApiError(e,t('pluginTools.progressFailed')).message}
  finally{if(mounted&&generation===readGeneration)schedule()}
}
async function openJob(id:string){
  clearTimeout(timer);readGeneration++;error.value='';busy.value=true
  history.value=visibleHistory.value
  reused.value=false
  try{
    const result=(await api.get<Job>(`/tools/jobs/${id}`)).data
    if(!mounted)return
    if(!tools.value.some(tool=>tool.id===result.toolId)||(props.toolId&&props.toolId!==result.toolId)){
      requestedToolId.value=props.toolId||result.toolId;unavailable.value=true;selected.value='';return
    }
    selected.value=result.toolId;await nextTick()
    target.value={storage_node_id:result.nodeId,path:result.directory}
    directoryLabel.value=result.directoryLabel||result.directory
    batchAcceleration.value=result.batchAcceleration??false
    job.value=result;offset.value=0;unsuccessful.value=false
    emit('job',{toolId:result.toolId,jobId:id})
    schedule()
  }catch(e){error.value=extractApiError(e,t('pluginTools.progressFailed')).message}
  finally{busy.value=false}
}
async function control(action:'pause'|'resume'){
  if(!job.value||busy.value)return
  clearTimeout(timer);readGeneration++
  busy.value=true;error.value=''
  try{job.value=(await api.post<Job>(`/tools/jobs/${job.value.id}/${action}`,action==='resume'?{batchAcceleration:batchAcceleration.value}:undefined)).data}
  catch(e){error.value=extractApiError(e,t('pluginTools.actionFailed')).message}
  finally{busy.value=false;await refreshJob()}
}
async function exportRemaining(){
  if(!job.value)return
  try{
    const {data}=await api.get<string>(`/tools/jobs/${job.value.id}/remaining`,{responseType:'text'})
    const url=URL.createObjectURL(new Blob([data],{type:'text/plain;charset=utf-8'})),a=document.createElement('a')
    a.href=url;a.download='remaining-links.txt';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000)
  }catch(e){error.value=extractApiError(e,t('pluginTools.actionFailed')).message}
}
function status(value:string){return t(`pluginTools.status_${value}`)}
async function page(delta:number){offset.value=Math.max(0,offset.value+delta*100);await refreshJob()}
watch(()=>props.jobId,id=>{if(id&&id!==job.value?.id&&!loading.value)void openJob(id)})
onMounted(()=>{window.addEventListener('focus',refreshVisible);document.addEventListener('visibilitychange',refreshVisible);void load()})
</script>

<template>
  <div class="plugin-tools">
    <v-progress-linear v-if="loading" indeterminate/>
    <div class="tool-content">
      <v-alert v-if="error" type="error" variant="tonal" role="alert" class="mb-4">{{error}}<v-btn variant="text" :disabled="busy" @click="job?refreshJob():load()">{{t('common.retry')}}</v-btn></v-alert>
      <v-alert v-if="unavailable" type="warning" variant="tonal" class="mb-4" data-testid="plugin-tool-unavailable">
        {{t('pluginTools.unavailable',{id:requestedToolId})}}
        <v-btn variant="tonal" color="primary" class="ml-2" @click="emit('close')">{{t('pluginTools.backToPlugins')}}</v-btn>
      </v-alert>
      <p v-if="!loading&&!tools.length&&!unavailable">{{t('pluginTools.empty')}}</p>
      <template v-if="active">
        <v-select v-if="!toolId&&tools.length>1" v-model="selected" :items="tools.map(x=>({title:x.name,value:x.id}))" :label="t('pluginTools.chooseTool')" :disabled="busy||running"/>
        <section class="tool-panel">
          <h2>{{active.name}}</h2>
          <p v-if="active.pluginId" class="text-caption text-medium-emphasis mb-1" data-testid="plugin-tool-owner">
            {{t('pluginTools.pluginOwner',{plugin:active.pluginId})}}<template v-if="active.pluginVersion"> · v{{active.pluginVersion}}</template>
          </p>
          <p class="tool-description">{{active.description}}</p>
          <v-alert v-if="!active.connections.length" type="info" variant="tonal" class="mb-4">
            {{t('pluginTools.noConnection')}}<v-btn to="/settings/storage" variant="text">{{t('pluginTools.manageConnections')}}</v-btn>
          </v-alert>
          <div class="target-fields">
            <v-select :model-value="target.storage_node_id" :items="connections" :label="t('pluginTools.connection')" :disabled="busy||running" hide-details
              @update:model-value="target={storage_node_id:$event,path:'/'};directoryLabel='';batchAcceleration=false"/>
            <StoragePathSelector v-model="target" :display-label="directoryLabel" @selected-label="directoryLabel=$event" :node-id="target.storage_node_id||undefined" :disabled="!target.storage_node_id||busy||running" selectable-type="directory" output :label="t('pluginTools.directory')"/>
          </div>
          <div v-if="batchAvailable" class="mt-3">
            <v-switch v-model="batchAcceleration" :label="t('pluginTools.batchAcceleration')" :disabled="busy||running" color="primary" density="compact" hide-details/>
            <p v-if="batchAcceleration&&(!job||job.state!=='COMPLETED'||text.trim())" class="text-caption mt-1">{{t('pluginTools.batchHint')}}</p>
            <p v-if="job?.state==='PAUSED'&&batchAcceleration!==!!job.batchAcceleration" class="text-caption mt-1">{{t('pluginTools.batchApplyOnResume')}}</p>
          </div>
          <v-textarea v-model="text" :label="active.inputLabel" :placeholder="active.example" :readonly="busy||running" rows="6" hide-details class="tool-input mt-5"/>
          <div class="tool-actions">
            <input ref="fileInput" type="file" accept=".txt,text/plain" :aria-label="t('pluginTools.chooseFile')" class="file-input" @change="chooseFile">
            <v-btn variant="tonal" prepend-icon="mdi-file-document-outline" :disabled="busy||running" @click="fileInput?.click()">{{t('pluginTools.chooseFile')}}</v-btn>
            <v-btn variant="text" :disabled="!text.trim()||busy||running" @click="inspect">{{t('pluginTools.preview')}}</v-btn>
            <v-btn color="primary" :disabled="!canStart" :loading="busy" @click="start">{{t('pluginTools.start')}}</v-btn>
          </div>
          <div v-if="preview" class="preview" role="status">
            <strong>{{t('pluginTools.previewSummary',{total:preview.total,valid:preview.valid,skipped:preview.skipped})}}</strong>
            <ul v-if="preview.skipped"><li v-for="item in preview.items.filter(x=>x.problem).slice(0,5)" :key="item.line">{{item.line}} · {{item.name}} — {{item.problem}}</li></ul>
            <p class="text-caption">{{t('pluginTools.previewHint')}}</p>
          </div>
        </section>
      </template>
      <section v-if="job" class="tool-panel mt-5" aria-live="polite">
        <p v-if="reused" class="text-caption mb-2">{{t(reusedModePreserved?'pluginTools.reusedMode':'pluginTools.reused')}}</p>
        <div class="result-heading"><h2>{{t('pluginTools.progress')}} · {{status(job.state)}}</h2>
          <div class="tool-actions">
            <v-btn v-if="running" variant="tonal" :disabled="busy||job.state==='PAUSING'" @click="control('pause')">{{t('pluginTools.pause')}}</v-btn>
            <v-btn v-if="job.state==='PAUSED'" color="primary" :disabled="busy" @click="control('resume')">{{t('pluginTools.resume')}}</v-btn>
            <v-btn variant="text" :disabled="busy" @click="exportRemaining">{{t('pluginTools.export')}}</v-btn>
          </div>
        </div>
        <p v-if="job.batchAcceleration" class="text-caption mt-1">{{t(running?'pluginTools.batchProgress':'pluginTools.batchAcceleration')}}</p>
        <p>{{job.message}}</p><v-progress-linear :model-value="job.total?job.processed/job.total*100:0" color="primary" height="6" class="my-3"/>
        <p>{{job.processed}} / {{job.total}}<span v-for="(count,key) in job.counts" :key="key" class="ml-4">{{status(key)}} {{count}}</span></p>
        <v-switch v-model="unsuccessful" :label="t('pluginTools.onlyUnsuccessful')" color="primary" density="compact" hide-details @update:model-value="offset=0;refreshJob()"/>
        <div class="result-table"><v-table density="compact"><thead><tr><th>{{t('pluginTools.file')}}</th><th>{{t('pluginTools.directory')}}</th><th>{{t('common.status')}}</th><th>{{t('pluginTools.result')}}</th></tr></thead>
          <tbody><tr v-for="row in job.items" :key="row.line"><td>{{row.name}}</td><td>{{row.directory||'/'}}</td><td>{{status(row.status)}}</td><td>{{row.message}}</td></tr></tbody>
        </v-table></div>
        <div class="pagination"><v-btn variant="text" :disabled="offset===0||busy" @click="page(-1)">{{t('pluginTools.previous')}}</v-btn><span>{{matchingTotal?offset+1:0}}–{{Math.min(offset+100,matchingTotal)}} / {{matchingTotal}}</span><v-btn variant="text" :disabled="offset+100>=matchingTotal||busy" @click="page(1)">{{t('pluginTools.next')}}</v-btn></div>
      </section>
      <section v-if="visibleHistory.length" class="tool-panel mt-5"><h2>{{t('pluginTools.history')}}</h2>
        <v-list density="compact"><v-list-item v-for="record in visibleHistory" :key="record.id" :title="`${tools.find(x=>x.id===record.toolId)?.name??record.toolId} · ${status(record.state)}`" :subtitle="`${record.processed} / ${record.total}`" :active="record.id===job?.id" :disabled="busy" @click="openJob(record.id)"/></v-list>
      </section>
    </div>
  </div>
</template>

<style scoped>
.plugin-tools{min-width:0}.tool-content{width:100%;max-width:1400px;margin:0 auto;padding:24px;min-height:0}.tool-input :deep(textarea){max-height:30vh;overflow-y:auto}.tool-panel{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:12px;padding:20px;background:rgb(var(--v-theme-surface));min-width:0}.tool-panel h2{font-size:1.1rem}.tool-description{margin:8px 0 20px;color:rgb(var(--v-theme-on-surface));opacity:.8;line-height:1.6}.target-fields{display:grid;grid-template-columns:1fr 1fr;gap:16px}.tool-actions{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin-top:16px}.file-input{display:none}.preview{padding:14px;margin-top:16px;background:rgba(var(--v-theme-primary),.06);border-radius:8px}.preview ul{padding-left:20px}.preview p{margin:8px 0 0}.result-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}.result-heading .tool-actions{margin:0}.result-table{overflow:auto;max-height:40vh;margin-top:16px}.result-table td{min-width:120px;max-width:380px;overflow-wrap:anywhere}.pagination{display:flex;align-items:center;justify-content:flex-end;gap:8px;margin-top:12px}@media(max-width:600px){.tool-content{padding:16px 12px 24px}.tool-panel{padding:14px}.target-fields{grid-template-columns:1fr}.tool-actions .v-btn{flex-grow:1}.pagination{justify-content:center}}
</style>
