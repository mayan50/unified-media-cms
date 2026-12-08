<script setup lang="ts">
import {computed,onBeforeUnmount,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '../../api'
import {extractApiError} from '../../utils/apiError'
import type {ConfirmedFragmentGroup} from '../../api/endpoints'

interface FileCandidate {path:string;name:string;sha256:string;ordinal:number|null;kind:string|null;suggestedTitle?:string|null;note?:string;strength:string;evidence?:string[]}
interface Candidate {key:string;title:string;files:FileCandidate[];warnings:string[]}
interface Draft {key:string;title:string;warnings:string[];selected:boolean;manual:boolean;kind:string;files:Array<FileCandidate & {ordinal:number}>}
const props=defineProps<{nodeId:string;path:string;selectedPaths?:string[];directoryPreviewId?:string;disabled?:boolean}>()
const emit=defineEmits<{change:[groups:ConfirmedFragmentGroup[]];busy:[value:boolean];valid:[value:boolean]}>()
const {t}=useI18n()
const KINDS=['PART','CHAPTER','VOLUME']
const kindItems=computed(()=>KINDS.map(value=>({value,title:t(`organizerFragments.modes.${value.toLowerCase()}`)})))
const groups=ref<Draft[]>([]),files=ref<FileCandidate[]>([]),picked=ref<string[]>([])
const warnings=ref<string[]>([]),error=ref(''),busy=ref(false),checked=ref(false)
let generation=0,manualSeq=0
let controller:AbortController|null=null
let debounce:ReturnType<typeof setTimeout>|null=null
let attemptedScope=''
const scope=computed(()=>JSON.stringify([props.nodeId,props.path,props.selectedPaths??null,props.directoryPreviewId??null]))
// 缺段/不连续只作提示，不作为硬校验：用户明确确认后才作为一个作品的分段集合提交。
const valid=computed(()=>groups.value.filter(group=>group.selected).every(group=>group.title.trim().length>0&&group.files.length>1
  &&KINDS.includes(group.kind)
  &&group.files.every(file=>Number.isSafeInteger(file.ordinal)&&file.ordinal>0&&file.ordinal<=9999&&file.kind===group.kind)
  &&new Set(group.files.map(file=>file.ordinal)).size===group.files.length))
watch([groups,valid],()=>{
  emit('valid',valid.value)
  emit('change',valid.value?groups.value.filter(group=>group.selected).map(group=>({key:group.key,title:group.title.trim(),
    files:group.files.map(file=>({path:file.path,sha256:file.sha256,ordinal:file.ordinal,kind:file.kind??group.kind}))})):[])
},{deep:true})
function clear() {
  if(debounce){clearTimeout(debounce);debounce=null}
  generation++;controller?.abort();controller=null;groups.value=[];files.value=[];picked.value=[]
  warnings.value=[];error.value='';checked.value=false;busy.value=false
  emit('busy',false);emit('change',[]);emit('valid',true)
}
watch([scope,()=>props.disabled],([current,disabled],previous)=>{
  if(current!==previous?.[0]){clear();attemptedScope=''}
  if(disabled){
    if(debounce){clearTimeout(debounce);debounce=null;busy.value=false;emit('busy',false)}
    return
  }
  if(!props.nodeId||!props.path.trim()||attemptedScope===current||debounce)return
  busy.value=true;emit('busy',true)
  debounce=setTimeout(()=>{debounce=null;void inspect()},300)
},{immediate:true})
function move(group:Draft,index:number,delta:number) {
  const other=index+delta;if(other<0||other>=group.files.length)return
  const a=group.files[index]!,b=group.files[other]!
  const ordinal=a.ordinal;a.ordinal=b.ordinal;b.ordinal=ordinal
  group.files.splice(index,1);group.files.splice(other,0,a)
}
function setKind(group:Draft,value:string) {
  if(!KINDS.includes(value))return
  group.kind=value
  group.files.forEach(file=>file.kind=value)
}
function removeFile(group:Draft,index:number) {group.files.splice(index,1)}
function continuity(group:Draft):string {
  const ordinals=group.files.map(file=>Number(file.ordinal))
  if(ordinals.some(value=>!Number.isSafeInteger(value)||value<1||value>9999))return ''
  if(new Set(ordinals).size!==ordinals.length)return t('organizerFragments.continuityDuplicate')
  const sorted=[...ordinals].sort((a,b)=>a-b)
  return sorted[0]===1&&sorted[sorted.length-1]===sorted.length?'':t('organizerFragments.continuityGap')
}
/** 候选为空或序号线索冲突时，用户仍可从同一次真实读数里勾选文件手动归组。
 *  只建立待确认草稿，不写入资料、不合并文件、不消除冲突提示。 */
function createManualGroup() {
  if(props.disabled||busy.value||picked.value.length<2)return
  const chosen=files.value.filter(file=>picked.value.includes(file.path))
  if(chosen.length<2)return
  const folders=new Set(chosen.map(file=>{const slash=file.path.lastIndexOf('/');return slash<0?'':file.path.slice(0,slash)}))
  const notes:string[]=[]
  if(folders.size>1)notes.push(t('organizerFragments.crossDirectory'))
  if(chosen.some(file=>file.strength==='CONFLICT'||file.strength==='NONE'))notes.push(t('organizerFragments.manualEvidence'))
  const suggested=chosen.map(file=>file.suggestedTitle?.trim()).find(title=>!!title)??''
  groups.value.push({key:`manual-${++manualSeq}`,title:suggested,warnings:notes,selected:true,manual:true,kind:'PART',
    files:chosen.map((file,index)=>({...file,kind:'PART',ordinal:file.ordinal??index+1}))})
  picked.value=[]
}
async function inspect() {
  clear();attemptedScope=scope.value;const current=generation;controller=new AbortController();busy.value=true;emit('busy',true)
  try {
    const {data}=await api.post<{groups:Candidate[];warnings:string[];files?:FileCandidate[]}>('/products/novel-organizer/fragment-preview',
      {input:{storageNodeId:props.nodeId,path:props.path},...(props.directoryPreviewId?{directoryPreviewId:props.directoryPreviewId}:props.selectedPaths?{selectedPaths:props.selectedPaths}:{})},{signal:controller.signal})
    if(current!==generation)return
    warnings.value=data.warnings??[]
    files.value=data.files??[]
    groups.value=(data.groups??[]).map(group=>{
      const first=group.files[0]?.kind
      const kind=first&&KINDS.includes(first)?first:'PART'
      return {...group,selected:false,manual:false,kind,
        files:group.files.map((file,index)=>({...file,kind,ordinal:file.ordinal??index+1}))}
    })
    checked.value=true
  }catch(cause){if(current===generation)error.value=extractApiError(cause,t('organizerFragments.failed')).message}
  finally{if(current===generation){busy.value=false;emit('busy',false)}}
}
onBeforeUnmount(clear)
</script>
<template>
  <section class="fragment-preview mb-5" data-testid="organizer-fragment-preview">
    <div class="d-flex align-center flex-wrap ga-2 mb-2">
      <h3 class="text-subtitle-1">{{t('organizerFragments.title')}}</h3>
      <v-btn size="small" variant="tonal" :loading="busy" :disabled="disabled||busy||!nodeId||!path" @click="inspect">{{t('organizerFragments.inspect')}}</v-btn>
    </div>
    <p class="text-body-2 text-medium-emphasis mb-3">{{t('organizerFragments.hint')}}</p>
    <v-alert v-if="error" type="error" variant="tonal" class="mb-2">{{error}}</v-alert>
    <p v-for="(warning,index) in warnings" :key="index" class="text-caption text-warning mb-1">{{warning}}</p>
    <p v-if="checked&&!groups.length" class="text-body-2 text-medium-emphasis">{{t('organizerFragments.empty')}}</p>

    <div v-if="files.length" class="fragment-picker mb-4" data-testid="fragment-file-picker">
      <div class="d-flex align-center flex-wrap ga-2 mb-2">
        <h4 class="text-subtitle-2">{{t('organizerFragments.fileList')}}（{{files.length}}）</h4>
        <v-btn size="small" variant="tonal" data-testid="fragment-create-manual"
          :disabled="disabled||busy||picked.length<2" @click="createManualGroup">
          {{t('organizerFragments.createGroup')}}（{{picked.length}}）
        </v-btn>
      </div>
      <p class="text-body-2 text-medium-emphasis mb-2">{{t('organizerFragments.manualHint')}}</p>
      <label v-for="(file,index) in files" :key="file.path" class="fragment-pick-row">
        <input type="checkbox" v-model="picked" :value="file.path" :disabled="disabled||busy" :data-testid="`fragment-pick-${index}`"/>
        <span class="fragment-name" :title="file.path">{{file.name}}</span>
        <span v-if="file.note" class="text-caption text-warning fragment-note">{{file.note}}</span>
        <code v-else class="text-caption">{{file.sha256.slice(0,8)}}</code>
      </label>
    </div>

    <v-card v-for="group in groups" :key="group.key" :data-testid="`fragment-group-${group.key}`" variant="outlined" color="on-surface" class="mb-3">
      <v-card-text>
        <div class="d-flex align-center flex-wrap ga-2">
          <v-checkbox v-model="group.selected" :disabled="disabled||busy" :label="t('organizerFragments.confirm')" hide-details density="compact"/>
          <v-chip v-if="group.manual" size="x-small" variant="tonal">{{t('organizerFragments.manualGroup')}}</v-chip>
        </div>
        <div class="d-flex flex-wrap ga-2 my-3">
          <v-text-field v-model="group.title" :disabled="disabled||busy" :label="t('organizerFragments.workTitle')"
            :hint="group.manual?t('organizerFragments.manualTitleHint'):''" persistent-hint variant="outlined" density="compact" hide-details
            :data-testid="`fragment-title-${group.key}`" class="fragment-title"/>
          <v-select :model-value="group.kind" :items="kindItems" :disabled="disabled||busy"
            :label="t('organizerFragments.organizationMode')" variant="outlined" density="compact" hide-details
            :data-testid="`fragment-kind-${group.key}`" class="fragment-kind"
            @update:model-value="value=>setKind(group,String(value))"/>
        </div>
        <div v-for="(file,index) in group.files" :key="file.path" class="fragment-row">
          <v-text-field v-model.number="file.ordinal" :disabled="disabled||busy" type="number" min="1" max="9999"
            :aria-label="t('organizerFragments.order')" density="compact" hide-details class="fragment-ordinal"
            :data-testid="`fragment-ordinal-${group.key}-${index}`"/>
          <span class="fragment-name" :title="file.path">{{file.name}}</span>
          <span v-if="file.note" class="text-caption text-warning fragment-note">{{file.note}}</span>
          <v-btn icon="mdi-arrow-up" size="x-small" variant="text" :disabled="disabled||busy||index===0" :aria-label="t('organizerFragments.up')" @click="move(group,index,-1)"/>
          <v-btn icon="mdi-arrow-down" size="x-small" variant="text" :disabled="disabled||busy||index===group.files.length-1" :aria-label="t('organizerFragments.down')" @click="move(group,index,1)"/>
          <v-btn icon="mdi-close" size="x-small" variant="text" :disabled="disabled||busy" :aria-label="t('organizerFragments.remove')"
            :data-testid="`fragment-remove-${group.key}-${index}`" @click="removeFile(group,index)"/>
        </div>
        <p v-if="continuity(group)" class="text-caption text-warning mt-2" :data-testid="`fragment-continuity-${group.key}`">{{continuity(group)}}</p>
        <p v-for="(warning,index) in group.warnings" :key="index" class="text-caption text-warning mt-2">{{warning}}</p>
      </v-card-text>
    </v-card>
    <p v-if="!valid" role="alert" class="text-error text-body-2">{{t('organizerFragments.invalid')}}</p>
  </section>
</template>
<style scoped>
.fragment-picker{border-left:2px solid rgba(var(--v-theme-on-surface),.18);padding-left:12px}
.fragment-pick-row{display:flex;align-items:center;gap:8px;padding:3px 0;min-width:0;flex-wrap:wrap}
.fragment-row{display:flex;align-items:center;gap:8px;margin:6px 0;min-width:0;flex-wrap:wrap}
.fragment-ordinal{flex:0 0 72px}.fragment-title{flex:1 1 220px;min-width:0}.fragment-kind{flex:0 1 180px;min-width:0}
.fragment-name{flex:1 1 160px;min-width:0;overflow-wrap:anywhere}.fragment-note{min-width:0;overflow-wrap:anywhere}
</style>
