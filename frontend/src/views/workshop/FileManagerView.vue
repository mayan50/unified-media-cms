<script setup lang="ts">
import {computed,onMounted,onBeforeUnmount,ref,watch,watchEffect} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {useI18n} from 'vue-i18n'
import {abandonOrganizerDropFiles,browseStorageNode,getStorageNodes,getOrganizerDefaultPolicy,stageOrganizerDropFiles} from '../../api/endpoints'
import type {BrowseEntry,StorageNode,StorageBreadcrumb,SourceFileOperationEvent} from '../../api/types'
import FileDirectoryBranch from '../../components/workshop/FileDirectoryBranch.vue'
import FilePathBreadcrumbs from '../../components/workshop/FilePathBreadcrumbs.vue'
import {storeFileSelection,readFileSelection,forgetFileSelection,isOrganizerAudioFile,type FileSelection} from '../../utils/fileSelection'
import {extractApiError} from '../../utils/apiError'
import OrganizerSubmissionPanel from '../../components/workshop/OrganizerSubmissionPanel.vue'
import FileRecognitionDialog from '../../components/workshop/FileRecognitionDialog.vue'
import SourceFileOperationDialog from '../../components/workshop/SourceFileOperationDialog.vue'
import {readFileManagerLocation,rememberFileManagerLocation,lastFileManagerPath,directoryMissing} from '../../utils/fileManagerLocation'
const {t}=useI18n(),route=useRoute(),router=useRouter()
const nodes=ref<StorageNode[]>([]),nodeId=ref(''),path=ref('/'),pathDraft=ref('/'),entries=ref<BrowseEntry[]>([])
const loading=ref(false),initializing=ref(false),error=ref(''),tree=ref(false),filter=ref(''),selected=ref<string[]>([])
const policyLoading=ref(true),policyError=ref(false)
const formats=ref<string[]>([]),sort=ref('name'),desc=ref(false),draftError=ref(false)
const editingPath=ref(false),pathInput=ref<HTMLInputElement|null>(null),breadcrumbs=ref<StorageBreadcrumb[]>([])
const submission=ref<FileSelection|null>(null),submissionBusy=ref(false),memoryError=ref(false)
const dropActive=ref(false),dropUploading=ref(false),dropError=ref(''),dropInput=ref<HTMLInputElement|null>(null)
// 与后端 OrganizerStagedUploadService.ALLOWED_EXTENSIONS 保持一致，覆盖所有可整理图书与有声书格式。
const DROP_EXTENSIONS=['.txt','.epub','.pdf','.azw3','.mobi','.mp3','.m4b']
const readableDropExtensions=computed(()=>DROP_EXTENSIONS.filter(extension=>{
  if(isOrganizerAudioFile(extension))return true
  return formats.value.includes(extension.slice(1).toUpperCase())
}))
function dropExtension(name:string){const i=name.lastIndexOf('.');return i<0?'':name.slice(i).toLowerCase()}
async function handleDropFiles(fileList:FileList|File[]|null|undefined){
 const list=Array.from(fileList??[])
 if(!list.length||dropUploading.value||submission.value)return
 dropError.value=''
 const rejected=list.filter(f=>!DROP_EXTENSIONS.includes(dropExtension(f.name)))
 const unavailable=list.filter(f=>DROP_EXTENSIONS.includes(dropExtension(f.name))&&!readableDropExtensions.value.includes(dropExtension(f.name)))
 const fileNames=(files:File[])=>files.map(f=>f.name).join(t('common.listSeparator'))
 const notices=[]
 if(rejected.length)notices.push(t('fileManager.dropUnsupported',{names:fileNames(rejected)}))
 if(unavailable.length)notices.push(policyLoading.value?t('fileManager.dropReadersLoading')
  :policyError.value?t('fileManager.policyUnavailable'):t('fileManager.dropReaderUnavailable',{names:fileNames(unavailable)}))
 dropError.value=notices.join(' ')
 const accepted=list.filter(f=>readableDropExtensions.value.includes(dropExtension(f.name)))
 const mixed=accepted.some(f=>isOrganizerAudioFile(f.name))&&accepted.some(f=>!isOrganizerAudioFile(f.name))
 if(mixed)dropError.value=t('organizer.mixedSelection')
 if(!accepted.length||mixed){dropActive.value=false;if(dropInput.value)dropInput.value.value='';return}
 const returnTo=route.fullPath
 let stagedDirectory:string|undefined
 dropUploading.value=true
 try{
  const {data}=await stageOrganizerDropFiles(accepted)
  stagedDirectory=data.directoryPath
  if(!alive||route.fullPath!==returnTo||submission.value)return
  const paths=data.files.map(f=>f.path)
  const names=Object.fromEntries(data.files.map(f=>[f.path,f.fileName]))
  const draft:FileSelection={nodeId:data.storageNodeId,directory:data.directoryPath,paths,names,directoryLabel:t('fileManager.dropStaged'),returnTo,stagedUpload:true}
  const key=storeFileSelection(draft)
  await router.replace({query:{...route.query,selection:key}})
  if(alive&&route.path==='/workshop/files'&&route.query.selection===key){
   submission.value=draft
   stagedDirectory=undefined
  }
 }catch(e){if(alive&&route.fullPath===returnTo)dropError.value=extractApiError(e,t('fileManager.dropFailed')).message}
 finally{
  if(stagedDirectory)void releaseDrop(stagedDirectory)
  dropUploading.value=false;dropActive.value=false;if(dropInput.value)dropInput.value.value=''
 }
}
async function releaseDrop(directory:string){
 try{await abandonOrganizerDropFiles(directory)}
 catch{if(alive)dropError.value=t('fileManager.dropReleaseDeferred')}
}
function onDrop(e:DragEvent){dropActive.value=false;void handleDropFiles(e.dataTransfer?.files)}
const submissionPanel=ref<InstanceType<typeof OrganizerSubmissionPanel>|null>(null)
const locationNotice=ref(''),treeVersion=ref(0)
const inspected=ref<BrowseEntry|null>(null)
const recognitionOpened=ref(false),recognitionPath=ref(''),recognitionNode=ref('')
const operationOpened=ref(false),operationContext=ref<{nodeId:string;directory:string;paths:string[];directoryPaths?:string[];names:Record<string,string>;action:'RENAME'|'DELETE'}>({nodeId:'',directory:'/',paths:[],names:{},action:'DELETE'})
const operationRefreshState=ref<'idle'|'loading'|'ready'|'error'>('idle')
let lastOperationResult:SourceFileOperationEvent|null=null
const mutationAvailable=computed(()=>!!activeNode.value&&!activeNode.value.isReadonly&&!activeNode.value.isMaintaining&&!loading.value&&!error.value&&!['loading','error'].includes(operationRefreshState.value))
const canMutate=computed(()=>mutationAvailable.value&&activeNode.value?.sourceFileOperationsSupported===true)
function canMutateEntry(entry:BrowseEntry){return mutationAvailable.value&&(entry.is_dir?activeNode.value?.sourceDirectoryOperationsSupported:activeNode.value?.sourceFileOperationsSupported)===true}
const operationCapabilityLoading=ref(false),operationCapabilityError=ref(false)
let capabilityGeneration=0
watch(nodeId,()=>{capabilityGeneration++;operationCapabilityLoading.value=false;operationCapabilityError.value=false})
function mutationReason(entry:BrowseEntry){return operationCapabilityLoading.value?t('common.loading'):operationCapabilityError.value?t('fileManager.storageUnavailable'):activeNode.value?.isReadonly||activeNode.value?.isMaintaining?t('fileOperations.readOnly'):!(entry.is_dir?activeNode.value?.sourceDirectoryOperationsSupported:activeNode.value?.sourceFileOperationsSupported)?t(entry.is_dir?'directoryOperations.unsupported':'fileOperations.unsupported'):error.value}
async function refreshOperationCapability(open:boolean){
 if(!open)return
 const id=nodeId.value,current=++capabilityGeneration;operationCapabilityLoading.value=true;operationCapabilityError.value=false
 try{const {data}=await getStorageNodes();if(alive&&nodeId.value===id&&current===capabilityGeneration)nodes.value=data}
 catch{if(alive&&nodeId.value===id&&current===capabilityGeneration)operationCapabilityError.value=true}
 finally{if(alive&&current===capabilityGeneration)operationCapabilityLoading.value=false}
}
const selectedSupported=computed(()=>selected.value.length>0&&selected.value.every(path=>entries.value.some(entry=>entryKey(entry)===path&&organizableFile(entry))))
function entryKey(entry:BrowseEntry){return entry.sourcePath??entry.path}
function startOperation(action:'RENAME'|'DELETE',entry?:BrowseEntry){
 if(entry?!canMutateEntry(entry):!canMutate.value)return
 const targets=entry?[entry]:entries.value.filter(item=>selected.value.includes(entryKey(item)))
 operationRefreshState.value='idle';lastOperationResult=null
 operationContext.value={nodeId:nodeId.value,directory:path.value,paths:targets.map(entryKey),directoryPaths:targets.filter(item=>item.is_dir).map(entryKey),names:Object.fromEntries(targets.map(item=>[entryKey(item),item.name])),action}
 operationOpened.value=true
}
function operationFinished(value:SourceFileOperationEvent){
 if(!alive||nodeId.value!==value.nodeId||path.value!==value.directory)return
 lastOperationResult=value
 const completed=value.items.filter(item=>item.completed),done=new Set(completed.map(item=>item.path))
 if(value.action==='DELETE')entries.value=entries.value.filter(entry=>!done.has(entryKey(entry)))
 else for(const item of completed){
  const index=entries.value.findIndex(entry=>entryKey(entry)===item.path),entry=entries.value[index]
  if(entry&&item.destination&&item.name)entries.value[index]={...entry,name:item.name,path:item.destination,...(entry.sourcePath?{sourcePath:item.destination}:{})}
 }
 selected.value=selected.value.filter(path=>!done.has(path))
 if(value.directoryPaths?.length)treeVersion.value++
 if(value.directoryPaths?.length||value.uncertain||value.action==='RENAME'&&completed.some(item=>!item.destination||!item.name))void refreshOperation()
}
async function refreshOperation(){
 const value=lastOperationResult
 if(!value||operationRefreshState.value==='loading'||!alive||nodeId.value!==value.nodeId||path.value!==value.directory)return
 const current=++generation;operationRefreshState.value='loading'
 try{
  const response=await browseStorageNode(value.nodeId,value.directory,true)
  if(!alive||current!==generation||lastOperationResult!==value)return
  entries.value=response.data;breadcrumbs.value=response.breadcrumbs
  selected.value=selected.value.filter(path=>entries.value.some(entry=>entryKey(entry)===path))
  operationRefreshState.value='ready'
 }catch{if(alive&&current===generation&&lastOperationResult===value)operationRefreshState.value='error'}
}
function recognize(entry:BrowseEntry){recognitionNode.value=nodeId.value;recognitionPath.value=entry.path;recognitionOpened.value=true}
const parentPath=computed(()=>path.value.split('/').filter(Boolean).slice(0,-1).join('/'))
let generation=0,loadGeneration=0,alive=true
// 大目录短路提示：存储端拒绝全量列目录（如 115 超预算）时只报数不渲染列表。
const browseNotice=ref('')
const activeNode=computed(()=>nodes.value.find(node=>node.id===nodeId.value))
const canOrganize=computed(()=>!!activeNode.value&&!loading.value&&!initializing.value&&!error.value&&!policyLoading.value&&!policyError.value&&formats.value.length>0)
const visible=computed(()=>entries.value.filter(entry=>entry.name.toLocaleLowerCase().includes((filter.value??'').toLocaleLowerCase())).sort((a,b)=>{
  if(a.is_dir!==b.is_dir)return a.is_dir?-1:1
  const order=sort.value==='size'?(a.size??-1)-(b.size??-1):sort.value==='modified'?(a.modifiedAt??-1)-(b.modifiedAt??-1):a.name.localeCompare(b.name)
  return desc.value?-order:order
}))
function supported(entry:BrowseEntry){return !entry.is_dir&&formats.value.includes(entry.name.split('.').pop()?.toUpperCase()??'')}
function organizableFile(entry:BrowseEntry){return supported(entry)||(activeNode.value?.providerType==='LOCAL'&&!entry.is_dir&&isOrganizerAudioFile(entry.name))}
const selectable=computed(()=>visible.value.filter(entry=>!entry.is_dir))
const allSelected=computed(()=>selectable.value.length>0&&selectable.value.every(entry=>selected.value.includes(entryKey(entry))))
/** 手动选择上限与后端整理/删除的单批上限一致；达到后要直接说明选了多少、范围是什么。 */
const selectionLimit=200
const partiallySelected=computed(()=>{
  const chosen=selectable.value.filter(entry=>selected.value.includes(entryKey(entry))).length
  return chosen>0&&chosen<selectable.value.length
})
const atSelectionLimit=computed(()=>selected.value.length>=selectionLimit)
const unselectedVisible=computed(()=>selectable.value.filter(entry=>!selected.value.includes(entryKey(entry))).length)
const selectionScope=computed(()=>filter.value.trim()?t('fileManager.selectionScopeFiltered',{count:selectable.value.length}):t('fileManager.selectionScopeDirectory'))
// 表头的勾选/半选是浏览器属性，不会因为绑定值没变而自动复位（例如全选 200 后清空）。
// 必须显式同步，否则清空后仍显示为已全选。
const selectAllBox=ref<HTMLInputElement|null>(null)
watchEffect(()=>{const box=selectAllBox.value;if(!box)return;box.checked=allSelected.value;box.indeterminate=partiallySelected.value})
function selectAll(){selected.value=allSelected.value?selected.value.filter(value=>!selectable.value.some(item=>entryKey(item)===value)):[...new Set([...selected.value,...selectable.value.map(entryKey)])].slice(0,selectionLimit)}
function clearSelection(){selected.value=[]}
function toggle(value:string){selected.value=selected.value.includes(value)?selected.value.filter(path=>path!==value):[...selected.value,value].slice(0,selectionLimit)}
function sortBy(value:string){if(sort.value===value)desc.value=!desc.value;else{sort.value=value;desc.value=false}}
async function browse(destination:string,replace=false,refresh=false,fallbackToRootOnFailure=false){
  if(!alive)return
  const current=++generation
  operationRefreshState.value='idle';lastOperationResult=null
  const target=entries.value.find(entry=>entry.path===destination)
  breadcrumbs.value=breadcrumbs.value.filter(b=>destination===b.path||destination.startsWith(b.path+'/'))
  if(target&&!breadcrumbs.value.some(b=>b.path===destination))breadcrumbs.value.push({path:destination,name:target.name})
  selected.value=[];entries.value=[];error.value='';browseNotice.value='';loading.value=true
  path.value=destination||'/';pathDraft.value=path.value
  const requestedNode=nodeId.value,requestedPath=path.value
  editingPath.value=false
  try{
    if(!activeNode.value||activeNode.value.isMaintaining){error.value=t('fileManager.storageUnavailable');return}
    await router[replace?'replace':'push']({path:'/workshop/files',query:{...route.query,node:nodeId.value,path:path.value}})
    if(!alive||current!==generation)return
    const result=await browseStorageNode(requestedNode,requestedPath,refresh)
    if(current===generation){entries.value=result.data;breadcrumbs.value=result.breadcrumbs;browseNotice.value=result.notice??'';memoryError.value=!rememberFileManagerLocation({nodeId:requestedNode,path:requestedPath})}
  }catch(e:unknown){
    if(current!==generation)return
    // 只有「确认不存在」才静默回退根目录；权限、限流、网络和服务故障保留当前目录并报具体原因。
    if(fallbackToRootOnFailure&&requestedPath!=='/'&&directoryMissing(e)){
      try{
        const rootResult=await browseStorageNode(requestedNode,'/',false)
        if(!alive||current!==generation)return
        path.value='/';pathDraft.value='/'
        await router.replace({path:'/workshop/files',query:{...route.query,node:requestedNode,path:'/'}})
        if(!alive||current!==generation)return
        entries.value=rootResult.data;breadcrumbs.value=rootResult.breadcrumbs;browseNotice.value=rootResult.notice??''
        memoryError.value=!rememberFileManagerLocation({nodeId:requestedNode,path:'/'})
        return
      }catch(rootErr:unknown){
        if(current===generation)error.value=extractApiError(rootErr,t('fileManager.browseFailed')).message
        return
      }
    }
    error.value=extractApiError(e,t('fileManager.browseFailed')).message
  }
  finally{if(current===generation)loading.value=false}
}
async function changeNode(value:string){
  breadcrumbs.value=[];nodeId.value=value;filter.value=''
  const rememberedPath=lastFileManagerPath(value)
  await browse(rememberedPath,false,false,rememberedPath!=='/')
}
async function load(){
  const current=++loadGeneration;generation++
  initializing.value=true;error.value=''
  policyLoading.value=true;policyError.value=false;formats.value=[]
  // Browsing must not depend on organizer/model settings, including slow or failed reads.
  void getOrganizerDefaultPolicy().then(({data})=>{if(alive&&current===loadGeneration)formats.value=data.inputFormats??[]})
    .catch(()=>{if(alive&&current===loadGeneration)policyError.value=true})
    .finally(()=>{if(alive&&current===loadGeneration)policyLoading.value=false})
  try{
    const storage=await getStorageNodes();if(!alive||current!==loadGeneration)return;nodes.value=storage.data
    const remembered=readFileManagerLocation()
    const explicit=typeof route.query.node==='string'||typeof route.query.path==='string'
    const wanted=typeof route.query.node==='string'?route.query.node:!explicit?remembered?.nodeId??'':''
    const available=nodes.value.some(node=>node.id===wanted&&!node.isMaintaining)
    locationNotice.value=!explicit&&wanted&&!available?t('fileManager.storageUnavailable'):''
    nodeId.value=(explicit?wanted:available?wanted:'')||nodes.value.find(node=>!node.isMaintaining)?.id||''
    if(nodeId.value&&!nodes.value.some(node=>node.id===nodeId.value&&!node.isMaintaining)){error.value=t('fileManager.storageUnavailable');return}
    if(nodeId.value){
      const explicitPath=typeof route.query.path==='string'?route.query.path:null
      const initialPath=explicitPath!==null?explicitPath:!explicit&&remembered?.nodeId===nodeId.value?remembered.path:'/'
      await browse(initialPath,true,false,explicitPath===null&&initialPath!=='/')
    }
  }catch{if(alive&&current===loadGeneration)error.value=t('fileManager.loadFailed')}
  finally{if(alive&&current===loadGeneration)initializing.value=false}
}
async function organize(paths?:string[],folder?:BrowseEntry){
  if(!canOrganize.value||paths&&paths.some(path=>!entries.value.some(entry=>entryKey(entry)===path&&organizableFile(entry))))return
  if(paths)paths=[...new Set(paths.map(path=>entries.value.find(entry=>entryKey(entry)===path)!.path))]
  draftError.value=false
  try{const value:FileSelection={nodeId:nodeId.value,directory:folder?.path??path.value,paths:paths??[],names:Object.fromEntries(entries.value.filter(entry=>paths?.includes(entryKey(entry))).map(entry=>[entryKey(entry),entry.name])),directoryLabel:folder?(breadcrumbs.value.length?'/'+[...breadcrumbs.value.map(crumb=>crumb.name),folder.name].join('/'):folder.name):(breadcrumbs.value.length?'/'+breadcrumbs.value.map(crumb=>crumb.name).join('/'):path.value),returnTo:'/workshop/files?'+new URLSearchParams({node:nodeId.value,path:path.value}).toString(),...(paths?{}:{wholeDirectory:true as const})};const key=storeFileSelection(value);await router.replace({query:{...route.query,selection:key}});if(alive&&route.path==='/workshop/files'&&route.query.selection===key)submission.value=value}
  catch{draftError.value=true}
}
function size(value:number|null|undefined){if(value==null)return '—';return value<1024?value+' B':value<1048576?(value/1024).toFixed(1)+' KB':(value/1048576).toFixed(1)+' MB'}
function modified(value:number|null|undefined){return typeof value==='number'&&Number.isFinite(value)&&Number.isFinite(new Date(value).getTime())?new Intl.DateTimeFormat(undefined,{year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false}).format(value):'—'}
function restoreSubmission(){
  if(route.path!=='/workshop/files')return
  const key=route.query.selection
  submission.value=readFileSelection(key)
  if(key!==undefined&&!submission.value){
    const query={...route.query};delete query.selection
    void router.replace({query})
  }
}
function openDraftPath(){
  if(loading.value||!nodeId.value)return
  pathInput.value?.blur()
  void browse(pathDraft.value.trim())
}
/** 读取失败后重试当前目录：保留用户所在位置，不清空目录记忆。 */
function retryBrowse(){ if(!loading.value&&nodeId.value) void browse(path.value,true,true) }
async function closeSubmission(){
 if(submissionBusy.value)return
 const draft=submission.value
 submission.value=null
 forgetFileSelection(route.query.selection)
 const query={...route.query};delete query.selection
 await router.replace({query})
 if(draft?.stagedUpload)void releaseDrop(draft.directory)
}
onMounted(async()=>{await load();if(alive)restoreSubmission()})
onBeforeUnmount(()=>{alive=false;generation++;loadGeneration++})
watch(()=>route.query.selection,restoreSubmission)
watch(()=>[route.query.node,route.query.path],()=>{
  if(initializing.value||route.path!=='/workshop/files')return
  const nextNode=typeof route.query.node==='string'?route.query.node:''
  const nextPath=typeof route.query.path==='string'?route.query.path:'/'
  if(nextNode===nodeId.value&&nextPath===path.value)return
  nodeId.value=nextNode;filter.value='';void browse(nextPath,true)
})
</script>
<template>
  <div class="file-manager" data-testid="organizer-drop-surface" @dragover.prevent="dropActive=true" @dragleave.self="dropActive=false" @drop.prevent="onDrop">
    <input ref="dropInput" type="file" multiple :accept="readableDropExtensions.join(',')" hidden data-testid="organizer-drop-input"
           @change="(e:Event)=>handleDropFiles((e.target as HTMLInputElement).files)"/>
    <div v-if="dropActive" class="drop-overlay" data-testid="organizer-drop-zone" @dragleave.self="dropActive=false" @drop.prevent="onDrop">
      <div class="drop-overlay-card">
        <v-icon icon="mdi-tray-arrow-up" size="32" color="primary"/>
        <strong>释放文件以暂存并整理</strong>
        <span>支持 TXT / EPUB / PDF / AZW3 / MOBI / MP3 / M4B</span>
      </div>
    </div>
    <header class="page-heading">
      <h1>{{t('fileManager.title')}}</h1>
      <div class="page-toolbar-right">
        <v-btn size="small" variant="tonal" color="primary" prepend-icon="mdi-tray-arrow-up" :loading="dropUploading" :disabled="policyLoading||!readableDropExtensions.length" data-testid="organizer-drop-pick" @click="dropInput?.click()">上传并整理</v-btn>
        <v-btn v-if="activeNode&&!loading&&!error" variant="text" prepend-icon="mdi-folder-clock-outline" :to="{path:'/workshop/automatic',query:{node:nodeId,path}}">{{t('automatic.configure')}}</v-btn>
        <v-btn variant="text" prepend-icon="mdi-cog-outline" to="/settings/storage">{{t('organizer.configureStorage')}}</v-btn>
      </div>
    </header>
    <v-alert v-if="operationRefreshState==='error'" type="warning" variant="tonal" class="mb-4">{{t('fileOperationRefresh.refreshFailed')}} <v-btn variant="text" @click="refreshOperation">{{t('fileOperationRefresh.retryRefresh')}}</v-btn></v-alert>
    <v-alert v-if="error" type="error" variant="tonal" class="mb-4" data-testid="file-manager-error">{{error}} <v-btn variant="text" :disabled="loading" @click="retryBrowse">{{t('common.retry')}}</v-btn></v-alert>
    <v-alert v-if="policyError" type="warning" variant="tonal" class="mb-4">{{t('fileManager.policyUnavailable')}} <v-btn variant="text" @click="load">{{t('common.retry')}}</v-btn></v-alert>
    <v-alert v-if="locationNotice" type="info" variant="tonal" closable class="mb-4" @click:close="locationNotice=''">{{locationNotice}}</v-alert>
    <v-alert v-if="draftError" type="error" variant="tonal">{{t('fileManager.draftFailed')}}</v-alert>
    <v-alert v-if="dropError" type="error" variant="tonal" closable class="mb-3" data-testid="drop-upload-error" @click:close="dropError=''">{{dropError}}</v-alert>
    <p v-if="memoryError" class="text-caption mb-3">{{t('organizer.preferencesUnavailable')}}</p>
    <p v-if="activeNode&&(activeNode.isReadonly||activeNode.isMaintaining||!activeNode.sourceFileOperationsSupported)" class="text-caption text-medium-emphasis mb-3">{{t(activeNode.isReadonly||activeNode.isMaintaining?'fileOperations.readOnly':'fileOperations.unsupported')}}</p>
    <v-progress-linear v-if="initializing||loading" indeterminate color="primary"/>
    <v-alert v-if="!initializing&&!nodes.length&&!error" type="info" variant="tonal">{{t('fileManager.noStorage')}}</v-alert>
    <section v-if="nodes.length" class="explorer" :aria-label="t('fileManager.title')">
      <div class="location-bar">
        <v-select class="storage-select" :model-value="nodeId" :items="nodes" item-title="name" item-value="id" :item-props="item=>({disabled:item.isMaintaining})" :aria-label="t('fileManager.storage')" prepend-inner-icon="mdi-folder-network-outline" variant="plain" density="compact" hide-details :disabled="initializing" @update:model-value="changeNode"/>
        <span class="location-divider"/>
        <form class="path-form" :class="{'path-form-editing':editingPath}" @submit.prevent="openDraftPath">
          <input ref="pathInput" v-model="pathDraft" :aria-label="t('fileManagerLayout.editPath')" spellcheck="false" autocomplete="off"
                 :disabled="!nodeId" @focus="editingPath=true" @blur="editingPath=false"
                 @keydown.esc.prevent="pathDraft=path;pathInput?.blur()"/>
          <div v-if="!editingPath" class="path-overlay">
            <FilePathBreadcrumbs :path="path" :breadcrumbs="breadcrumbs" :disabled="loading" @navigate="browse"/>
          </div>
          <button v-if="editingPath" type="submit" class="path-submit" :aria-label="t('fileManager.go')"
                  :disabled="loading||!nodeId" @mousedown.prevent><v-icon icon="mdi-keyboard-return" size="18"/></button>
        </form>
        <div class="location-actions">
          <v-btn icon="mdi-arrow-up" variant="text" size="small" :aria-label="t('fileManagerLayout.parent')" :title="t('fileManagerLayout.parent')" :disabled="loading||path==='/'" @click="browse('/'+parentPath)"/>
          <v-btn icon="mdi-refresh" variant="text" size="small" :aria-label="t('common.refresh')" :title="t('common.refresh')" :disabled="loading||!nodeId" @click="browse(path,false,true)"/>
        </div>
      </div>
      <div class="file-toolbar"><v-btn color="primary" variant="flat" prepend-icon="mdi-folder-arrow-right-outline" :disabled="!canOrganize" @click="organize()">{{t('organizerFlow.organizeDirectory')}}</v-btn><v-btn class="tree-toggle" :variant="tree?'tonal':'text'" prepend-icon="mdi-file-tree-outline" :aria-expanded="tree" @click="tree=!tree">{{t('fileManager.tree')}}</v-btn><v-text-field v-model="filter" :placeholder="t('fileManager.filter')" :aria-label="t('fileManager.filter')" prepend-inner-icon="mdi-magnify" variant="outlined" rounded="lg" density="compact" hide-details clearable @click:clear="filter=''"/><v-btn color="primary" variant="tonal" prepend-icon="mdi-folder-arrow-right-outline" :disabled="!selectedSupported||!canOrganize" @click="organize(selected)">{{t('fileManager.organizeSelected',{count:selected.length})}}</v-btn><v-btn v-if="selected.length" color="error" variant="text" prepend-icon="mdi-delete-outline" :disabled="!canMutate" @click="startOperation('DELETE')">{{t('fileOperations.deleteSelected',{count:selected.length})}}</v-btn></div>
      <div v-if="selected.length" class="selection-bar" data-testid="selection-summary">
        <span class="selection-count" role="status">{{t('fileManager.selectionSummary',{count:selected.length,scope:selectionScope})}}</span>
        <span v-if="atSelectionLimit" class="selection-limit" data-testid="selection-limit">{{t('fileManager.selectionLimit',{limit:selectionLimit,remaining:unselectedVisible})}}</span>
        <v-btn size="small" variant="text" data-testid="selection-clear" :disabled="loading" @click="clearSelection">{{t('fileManager.clearSelection')}}</v-btn>
      </div>
      <div class="file-layout" :class="{'with-tree':tree}">
        <aside v-if="tree" :aria-label="t('fileManager.tree')"><div class="tree-heading">{{t('fileManager.tree')}}</div><FileDirectoryBranch :key="nodeId+':'+treeVersion" :node-id="nodeId" path="/" :label="t('fileManager.root')" :current="path" @navigate="browse"/></aside>
        <div class="file-list">
          <v-alert v-if="browseNotice" type="warning" variant="tonal" density="compact" class="mb-3" data-testid="browse-notice">{{browseNotice}}</v-alert>
          <table>
          <thead><tr><th class="selection-cell"><input ref="selectAllBox" type="checkbox" :aria-label="t('fileOperations.selectAll')" :checked="allSelected" :disabled="loading||!selectable.length||(atSelectionLimit&&!allSelected)" @change="selectAll"/></th><th><button @click="sortBy('name')">{{t('fileManager.name')}} {{sort==='name'?(desc?'↓':'↑'):''}}</button></th><th class="metadata-cell"><button @click="sortBy('size')">{{t('fileManager.size')}} {{sort==='size'?(desc?'↓':'↑'):''}}</button></th><th class="metadata-cell"><button @click="sortBy('modified')">{{t('fileManager.modified')}} {{sort==='modified'?(desc?'↓':'↑'):''}}</button></th><th/></tr></thead>
          <tbody><tr v-for="entry in visible" :key="entryKey(entry)" :class="{'is-selected':selected.includes(entryKey(entry))}">
           <td class="selection-cell"><input v-if="!entry.is_dir" type="checkbox" :aria-label="t('fileManager.select',{name:entry.name})" :checked="selected.includes(entryKey(entry))" :disabled="loading||selected.length>=selectionLimit&&!selected.includes(entryKey(entry))" @change="toggle(entryKey(entry))"/></td>
           <td><div class="name-cell"><v-icon :color="entry.is_dir?'primary':undefined" size="23">{{entry.is_dir?'mdi-folder':'mdi-file-document-outline'}}</v-icon><div class="file-name-content"><button v-if="entry.is_dir" :title="entry.name" @click="browse(entry.path)">{{entry.name}}</button><button v-else :title="entry.name" :aria-label="t('settingsFeedback.showFileDetails')+'：'+entry.name" @click="inspected=entry">{{entry.name}}</button><span class="compact-file-meta">{{entry.is_dir?'':size(entry.size)+' · '}}{{modified(entry.modifiedAt)}}</span></div></div></td>
           <td class="metadata-cell">{{entry.is_dir?'—':size(entry.size)}}</td><td class="metadata-cell">{{modified(entry.modifiedAt)}}</td><td><div class="file-actions"><v-menu @update:model-value="refreshOperationCapability"><template #activator="{props}"><v-btn v-bind="props" icon="mdi-dots-vertical" size="small" variant="text" :aria-label="t(entry.is_dir?'directoryOperations.actions':'fileRecognition.actions',{name:entry.name})"/></template><v-list density="compact">
            <v-list-item v-if="supported(entry)" prepend-icon="mdi-text-recognition" :title="t('fileRecognition.action')" @click="recognize(entry)"/>
            <v-list-item v-if="entry.is_dir||organizableFile(entry)" prepend-icon="mdi-folder-arrow-right-outline" :disabled="!canOrganize" :title="t('fileManager.organize')" @click="entry.is_dir?organize(undefined,entry):organize([entryKey(entry)])"/>
            <v-divider/>
            <v-list-item prepend-icon="mdi-pencil-outline" :disabled="!canMutateEntry(entry)||operationCapabilityLoading||operationCapabilityError" :title="t('fileOperations.rename')" @click="startOperation('RENAME',entry)"/>
            <v-list-item prepend-icon="mdi-delete-outline" class="text-error" :disabled="!canMutateEntry(entry)||operationCapabilityLoading||operationCapabilityError" :title="t(entry.is_dir?'directoryOperations.delete':'fileOperations.delete')" @click="startOperation('DELETE',entry)"/>
            <p v-if="mutationReason(entry)" class="px-4 py-2 text-caption text-medium-emphasis" style="max-width:280px">{{mutationReason(entry)}}</p>
           </v-list></v-menu></div></td>
          </tr></tbody>
        </table><div v-if="!loading&&!error&&!visible.length&&!browseNotice" class="empty"><v-icon size="38">{{entries.length?'mdi-file-search-outline':'mdi-folder-open-outline'}}</v-icon><p>{{t(entries.length?'fileManager.noMatches':'fileManager.empty')}}</p></div></div>
      </div>
      <footer class="explorer-footer"><span>{{t('fileManagerLayout.itemCount',{count:visible.length})}}</span><span v-if="activeNode?.providerType==='LOCAL'" :title="t('fileManager.localHint')"><v-icon size="15">mdi-desktop-tower-monitor</v-icon> {{t('fileManagerLayout.serverFiles')}}</span><v-menu location="top"><template #activator="{props}"><v-btn v-bind="props" icon="mdi-information-outline" size="x-small" variant="text" :aria-label="t('fileManagerLayout.selectionInfo')"/></template><div class="selection-help">{{t('fileOperations.selectionHint',{formats:formats.join(' / ')||'—'})}} {{t('fileOperations.browseHint')}}</div></v-menu></footer>
    </section>
    <v-dialog :model-value="!!submission" :persistent="submissionBusy" scrollable max-width="1000"
              @update:model-value="value=>{if(!value)closeSubmission()}">
      <v-card class="configuration-dialog-card">
        <v-card-title class="configuration-dialog-title">{{t('organizerFlow.title')}}<v-spacer/>
          <v-btn icon="mdi-close" variant="text" :aria-label="t('common.close')" :disabled="submissionBusy" @click="closeSubmission"/>
        </v-card-title>
        <v-card-text class="configuration-dialog-content">
          <OrganizerSubmissionPanel ref="submissionPanel" v-if="submission" :key="String(route.query.selection)"
            :location="{nodeId:submission.nodeId,directory:submission.directory,...(submission.wholeDirectory?{}:{paths:submission.paths}),names:submission.names,directoryLabel:submission.directoryLabel}"
            :preferred-output="typeof route.query.outputNode==='string' && typeof route.query.outputPath==='string' ? {storage_node_id:route.query.outputNode,path:route.query.outputPath}:undefined"
            :return-to="submission.returnTo" @busy="submissionBusy=$event" @submitted="forgetFileSelection(route.query.selection)"/>
        </v-card-text>
        <v-card-actions><v-spacer/>
          <v-btn :disabled="submissionBusy" @click="closeSubmission">{{t('common.cancel')}}</v-btn>
          <v-btn color="primary" variant="flat" :disabled="!submissionPanel?.canSubmit" :loading="submissionBusy" @click="submissionPanel?.submit()">{{t('organizer.start')}}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
    <v-dialog :model-value="!!inspected" max-width="560" @update:model-value="value=>{if(!value)inspected=null}"><v-card><v-card-title>{{t('settingsFeedback.fileDetails')}}</v-card-title><v-card-text><dl class="file-detail"><dt>{{t('fileManager.name')}}</dt><dd>{{inspected?.name}}</dd><dt>{{t('settingsFeedback.fullPath')}}</dt><dd>{{inspected?.path}}</dd><dt>{{t('fileManager.size')}}</dt><dd>{{size(inspected?.size)}}</dd><dt>{{t('fileManager.modified')}}</dt><dd>{{modified(inspected?.modifiedAt)}}</dd></dl></v-card-text><v-card-actions><v-spacer/><v-btn @click="inspected=null">{{t('common.close')}}</v-btn></v-card-actions></v-card></v-dialog>
    <FileRecognitionDialog v-model="recognitionOpened" :node-id="recognitionNode" :path="recognitionPath"/>
    <SourceFileOperationDialog v-model="operationOpened" v-bind="operationContext" @finished="operationFinished"/>
  </div>
</template>
<style scoped>
.file-actions{display:flex;align-items:center;justify-content:flex-end}th:last-child{width:112px!important}@media(max-width:800px){th:last-child{width:100px!important}}
.file-name-content{flex:1;min-width:0}.name-cell .file-name-content button{width:100%;padding:10px 0}.compact-file-meta{display:none!important;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));padding-bottom:8px}.file-detail dt{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:12px}.file-detail dd{margin:4px 0 0;overflow-wrap:anywhere;font-size:14px}@media(max-width:1100px){.with-tree .compact-file-meta{display:block!important}}@media(max-width:800px){.compact-file-meta{display:block!important}.name-cell .file-name-content button{padding-bottom:3px}}
.file-manager{padding:28px 32px;overflow:auto;min-width:0;flex:1;position:relative}
header{display:flex;justify-content:space-between;align-items:center;gap:12px;margin-bottom:18px}h1{font-family:inherit;font-size:22px;font-weight:600}
.explorer{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:16px;background:rgb(var(--v-theme-surface));overflow:hidden;box-shadow:0 2px 12px rgba(0,0,0,.06)}
.location-bar{display:flex;align-items:center;gap:12px;min-height:72px;padding:14px 20px;border-bottom:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}
.storage-select{flex:0 0 180px;min-width:0}.storage-select :deep(.v-field){padding-top:0}.storage-select :deep(.v-field__input){padding-top:0;min-height:32px;font-weight:600}.location-divider{width:1px;height:24px;background:rgba(var(--v-border-color),var(--v-border-opacity))}
.location-actions{display:flex;align-items:center;gap:2px;flex-shrink:0}
.path-form{display:flex;align-items:center;position:relative;flex:1;min-width:0;min-height:36px;border-radius:6px}
.path-form input{flex:1;min-width:0;min-height:36px;padding:4px 6px;outline:none;color:transparent;border-radius:inherit}
.path-form-editing{box-shadow:inset 0 0 0 1px rgb(var(--v-theme-primary))}
.path-form-editing input{color:rgb(var(--v-theme-on-surface))}
.path-overlay{position:absolute;inset:0;display:flex;align-items:center;pointer-events:none}
.path-overlay :deep(.path-breadcrumbs button){pointer-events:auto}
.path-submit{display:grid;place-items:center;width:36px;min-height:36px;flex:none}
.file-toolbar{display:flex;align-items:center;gap:14px;padding:18px 20px}.file-toolbar>.v-input{min-width:0;flex:1}.tree-toggle{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity))!important;border-radius:10px}
.selection-bar{display:flex;align-items:center;gap:6px 12px;flex-wrap:wrap;padding:8px 20px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));background:rgba(var(--v-theme-primary),.05);font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.selection-count{font-weight:500;color:rgb(var(--v-theme-on-surface))}
.selection-limit{color:rgb(var(--v-theme-warning));flex:1 1 260px;min-width:0;overflow-wrap:anywhere}
.file-layout{display:grid;grid-template-columns:minmax(0,1fr);min-height:340px}.file-layout.with-tree{grid-template-columns:220px minmax(0,1fr)}aside{overflow:auto;border-right:1px solid rgba(var(--v-border-color),var(--v-border-opacity));padding:8px 12px;background:rgba(var(--v-theme-on-surface),.015)}.tree-heading{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));padding:8px 12px 12px}.file-list{min-width:0;padding:0 20px 20px}
table{width:100%;border-collapse:collapse;table-layout:fixed}th,td{padding:0 12px;border-bottom:1px solid rgba(var(--v-border-color),.07);text-align:left}th{height:42px;font-size:13px;font-weight:500;color:rgb(var(--v-theme-on-surface-variant))}td{height:58px;font-size:14px}th:first-child{width:36px}th:nth-child(3){width:92px}th:nth-child(4){width:172px}th:last-child{width:76px}tbody tr:hover{background:rgba(var(--v-theme-on-surface),.035)}tbody tr.is-selected{background:rgba(var(--v-theme-primary),.09)}.metadata-cell{font-size:12px;white-space:nowrap;color:rgb(var(--v-theme-on-surface-variant))}
.name-cell{display:flex;align-items:center;gap:12px;min-width:0}.name-cell .v-icon{flex-shrink:0}.name-cell button,.name-cell span{display:block;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;text-align:left}.name-cell button{flex:1;padding:14px 0}.selection-cell input{accent-color:rgb(var(--v-theme-primary));width:15px;height:15px;cursor:pointer;vertical-align:middle}.selection-cell input:disabled{opacity:.28;cursor:default}.empty{padding:70px 16px;text-align:center;color:rgb(var(--v-theme-on-surface-variant))}.empty .v-icon{opacity:.5;margin-bottom:12px}
.explorer-footer{display:flex;align-items:center;gap:16px;padding:8px 20px;min-height:42px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}.explorer-footer>span:first-child{margin-right:auto}.selection-help{max-width:340px;padding:16px;font-size:13px;line-height:1.7;background:rgb(var(--v-theme-surface));color:rgb(var(--v-theme-on-surface));border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:10px;box-shadow:0 6px 24px #0002}
@media(max-width:1100px){.file-layout.with-tree{grid-template-columns:190px minmax(0,1fr)}.with-tree .metadata-cell{display:none}}
@media(max-width:800px){.file-manager{padding:20px 16px}.explorer{border-radius:12px}header{margin-bottom:16px}h1{font-size:20px}.location-bar{flex-wrap:wrap;padding:12px;gap:8px;min-height:60px}.storage-select{flex:1;max-width:none}.location-divider{display:none}.location-actions{margin-left:auto}.location-bar nav,.path-form{order:3;flex-basis:100%}.file-toolbar{padding:12px;gap:10px;flex-wrap:wrap}.file-toolbar>.v-input{flex-basis:100%;order:3}.file-layout.with-tree{grid-template-columns:minmax(0,1fr)}aside{max-height:230px;border-right:none;border-bottom:1px solid rgba(var(--v-border-color),var(--v-border-opacity));padding-bottom:12px}.tree-heading{display:none}.file-list{padding:0 8px 16px}.metadata-cell{display:none}th,td{padding:0 8px}th:first-child{width:30px}th:last-child{width:64px}.name-cell{gap:8px}.explorer-footer{padding:8px 12px;gap:8px}}
.drop-overlay{position:absolute;inset:12px;z-index:20;display:grid;place-items:center;border:2px dashed rgb(var(--v-theme-primary));border-radius:14px;background:rgba(var(--v-theme-surface),.88);backdrop-filter:blur(6px)}
.drop-overlay-card{display:flex;flex-direction:column;align-items:center;gap:6px;text-align:center;color:rgb(var(--v-theme-on-surface))}
.drop-overlay-card span{font-size:12.5px;color:rgb(var(--v-theme-on-surface-variant))}
</style>
