<script setup lang="ts">
import {ref,watch,onBeforeUnmount,computed} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '@/api'
import type {SourceFileOperationOutcome,SourceFileOperationEvent,SourceFileOperationPreview} from '@/api/types'
import {extractApiError} from '@/utils/apiError'
const opened=defineModel<boolean>({default:false})
const props=defineProps<{nodeId:string;directory:string;paths:string[];directoryPaths?:string[];names:Record<string,string>;action:'RENAME'|'DELETE'}>()
const emit=defineEmits<{finished:[value:SourceFileOperationEvent]}>()
const {t}=useI18n()
const name=ref(''),busy=ref(false),error=ref(''),uncertain=ref(false),result=ref<SourceFileOperationOutcome[]|null>(null)
const failures=computed(()=>result.value?.filter(item=>!item.completed)??[])
const fileName=(path:string)=>props.names[path]??path.slice(path.lastIndexOf('/')+1)
const renameValid=computed(()=>!!name.value.trim()&&name.value.length<=255&&!/[\\/\x00-\x1f]/.test(name.value)&&!['.','..'].includes(name.value.trim())&&name.value!==fileName(props.paths[0]??''))
const hasDirectories=computed(()=>!!props.directoryPaths?.length)
const preview=ref<SourceFileOperationPreview|null>(null),previewBusy=ref(false),previewError=ref('')
const previewAllowed=computed(()=>!!preview.value?.token?.trim()&&preview.value.action===props.action&&props.paths.length>0&&props.paths.every(path=>preview.value!.items.some(item=>item.path===path&&item.allowed))&&preview.value.items.every(item=>item.allowed))
const deleteCheckError=computed(()=>{
 if(previewError.value)return previewError.value
 if(!preview.value||previewBusy.value)return ''
 const blocked=preview.value.items.find(item=>!item.allowed)
 return blocked?(blocked.reason||t('directoryOperations.blocked')):previewAllowed.value?'':t('directoryOperations.invalidPreview')
})
const canConfirm=computed(()=>!busy.value&&!uncertain.value&&!error.value&&!result.value&&(props.action!=='RENAME'||renameValid.value)&&(!hasDirectories.value||!previewBusy.value&&!previewError.value&&previewAllowed.value))
let previewGeneration=0,previewTimer:ReturnType<typeof setTimeout>|undefined
async function inspect(){
 const current=++previewGeneration
 preview.value=null;previewError.value='';previewBusy.value=true
 try{
  const {data}=await api.post<SourceFileOperationPreview>('/files/operations/preview',{storageNodeId:props.nodeId,directory:props.directory,paths:[...props.paths],action:props.action,newName:props.action==='RENAME'?name.value:null},{timeout:120000})
  if(current===previewGeneration)preview.value=data
 }catch(failure){if(current===previewGeneration)previewError.value=extractApiError(failure,t('directoryOperations.previewFailed')).message}
 finally{if(current===previewGeneration)previewBusy.value=false}
}
let generation=0
async function submit(){
 if(!canConfirm.value)return
 const current=++generation,context={nodeId:props.nodeId,directory:props.directory,action:props.action,...(hasDirectories.value?{directoryPaths:[...props.directoryPaths!]}:{})},paths=[...props.paths]
 busy.value=true;error.value=''
 try{
  const {data}=await api.post<{items:SourceFileOperationOutcome[]}>(hasDirectories.value?'/files/operations/execute':'/files/operations/submit',hasDirectories.value?{token:preview.value!.token}:{storageNodeId:context.nodeId,directory:context.directory,paths,action:context.action,newName:context.action==='RENAME'?name.value:null},{timeout:120000})
  if(current!==generation)return
  const failed=data.items.filter(item=>!item.completed)
  if(failed.length===0)opened.value=false
  else if(paths.length===1)error.value=failed[0]?.reason||t('fileOperations.failed')
  else result.value=data.items
  emit('finished',{...context,items:data.items,uncertain:false})
 }catch(failure){if(current===generation){uncertain.value=true;error.value=extractApiError(failure,t('fileOperations.uncertain')).message;emit('finished',{...context,items:paths.map(path=>({path,completed:false,reason:null,destination:null,name:null})),uncertain:true})}}
 finally{if(current===generation)busy.value=false}
}
watch(name,()=>{if(!uncertain.value)error.value=''})
watch(()=>[opened.value,props.nodeId,props.directory,props.paths.join('\n'),props.action],()=>{
 generation++;busy.value=false;error.value='';uncertain.value=false;result.value=null;name.value=fileName(props.paths[0]??'')
})
watch(()=>[opened.value,props.nodeId,props.directory,props.paths.join('\n'),props.directoryPaths?.join('\n'),props.action,name.value],()=>{
 previewGeneration++;if(previewTimer)clearTimeout(previewTimer)
 preview.value=null;previewBusy.value=false;previewError.value=''
 if(!opened.value||!hasDirectories.value||props.action==='RENAME'&&!renameValid.value)return
 previewBusy.value=true
 previewTimer=setTimeout(()=>{previewTimer=undefined;void inspect()},props.action==='RENAME'?350:0)
},{immediate:true})
onBeforeUnmount(()=>{generation++;previewGeneration++;if(previewTimer)clearTimeout(previewTimer)})
</script>
<template>
 <v-dialog v-model="opened" :persistent="busy" max-width="520" scrollable><v-card class="source-operation-card">
  <v-card-title class="configuration-dialog-title">{{t(action==='DELETE'?(hasDirectories?'directoryOperations.delete':'fileOperations.deleteTitle'):'fileOperations.rename')}}<v-spacer/><v-btn icon="mdi-close" variant="text" :disabled="busy" :aria-label="t('common.close')" @click="opened=false"/></v-card-title>
  <v-card-text class="configuration-dialog-content">
   <template v-if="!result">
    <p v-if="action==='DELETE'" class="delete-question">{{hasDirectories?t('directoryOperations.deleteQuestion',{name:fileName(paths[0]??'')}):paths.length===1?t('fileOperations.deleteQuestion',{name:fileName(paths[0]??'')}):t('fileOperations.deleteBatchQuestion',{count:paths.length})}}</p>
    <v-text-field v-else v-model="name" :label="t('fileOperations.newName')" :disabled="busy||uncertain" variant="outlined" maxlength="255" hide-details @keydown.enter="submit"/>
    <ul v-if="action==='DELETE'&&paths.length>1" class="operation-files"><li v-for="path in paths" :key="path">{{fileName(path)}}</li></ul>
   </template>
   <v-alert v-if="hasDirectories&&action==='DELETE'&&!result&&deleteCheckError" type="error" variant="tonal" class="my-3" data-testid="directory-operation-error">{{deleteCheckError}}<v-btn variant="text" @click="inspect">{{t('common.retry')}}</v-btn></v-alert>
   <section v-if="hasDirectories&&action==='RENAME'&&!result" class="directory-operation-preview" data-testid="directory-operation-preview" aria-live="polite">
    <p class="text-caption mb-2">{{t('directoryOperations.renameScope')}}</p>
    <div v-if="previewBusy" role="status"><v-progress-linear indeterminate class="mb-2"/>{{t('directoryOperations.loading')}}</div>
    <v-alert v-else-if="previewError" type="error" variant="tonal">{{previewError}}<v-btn variant="text" @click="inspect">{{t('common.retry')}}</v-btn></v-alert>
    <template v-else-if="preview">
     <article v-for="item in preview.items" :key="item.path" class="directory-operation-item">
      <strong>{{item.name}}</strong><span class="directory-operation-path">{{item.path}}</span>
      <p v-if="item.directory">{{t('directoryOperations.counts',{files:item.fileCount??0,directories:item.directoryCount??0})}}</p>
      <p v-if="item.destination" class="directory-operation-path">{{t('directoryOperations.destination')}}: {{item.destination}}</p>
      <v-alert v-if="!item.allowed||item.reason" :type="item.allowed?'info':'warning'" variant="tonal" class="my-2">{{item.reason||t('directoryOperations.blocked')}}</v-alert>
      <ul v-if="item.entries?.length" class="operation-files directory-entries"><li v-for="entry in item.entries" :key="entry.path" :title="entry.path"><span><v-icon size="16" :icon="entry.directory?'mdi-folder-outline':'mdi-file-document-outline'"/> {{entry.name}}</span><span class="directory-operation-path">{{entry.path}}</span></li></ul>
     </article>
     <v-alert v-if="!previewAllowed&&preview.items.every(item=>item.allowed)" type="warning" variant="tonal">{{t('directoryOperations.invalidPreview')}}</v-alert>
    </template>
   </section>
   <v-alert v-if="error" type="error" variant="tonal" class="my-3">{{error}}</v-alert>
   <template v-if="result"><p class="mb-3">{{t('fileOperationRefresh.resultCount',{count:result.filter(item=>item.completed).length,total:result.length})}}</p>
    <ul v-if="failures.length" class="operation-files text-error"><li v-for="item in failures" :key="item.path"><span>{{fileName(item.path)}}</span><span>{{item.reason}}</span></li></ul></template>
  </v-card-text><v-card-actions><v-spacer/><v-btn :disabled="busy" @click="opened=false">{{t(result?'common.close':'common.cancel')}}</v-btn>
   <v-btn v-if="!result" :color="action==='DELETE'?'error':'primary'" variant="flat" :disabled="!canConfirm" :loading="busy||(hasDirectories&&action==='DELETE'&&previewBusy)" @click="submit">{{t(action==='DELETE'?'fileOperations.confirmDelete':'fileOperations.confirmRename')}}</v-btn>
  </v-card-actions>
 </v-card></v-dialog>
</template>
<style scoped>
.source-operation-card>.configuration-dialog-title{display:flex;align-items:center;padding:16px 20px 8px;font-size:18px}
.source-operation-card>.configuration-dialog-content{padding:12px 20px 16px;line-height:1.6}
.source-operation-card>.v-card-actions{padding:8px 16px 16px}
.directory-operation-preview{margin-top:16px;min-width:0}.directory-operation-item{margin-top:12px;overflow-wrap:anywhere}.directory-operation-path{display:block;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));overflow-wrap:anywhere}.directory-entries{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:8px;padding:10px}
.delete-question{overflow-wrap:anywhere;margin:0}
.operation-files{list-style:none;padding:0;margin:12px 0;display:grid;gap:10px;max-height:240px;overflow:auto}
.operation-files li{display:flex;flex-direction:column;gap:4px;font-size:13px;overflow-wrap:anywhere}
</style>
