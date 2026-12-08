<script setup lang="ts">
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {useI18n} from 'vue-i18n'
import {recognizeFile,type RecognitionPreview} from '@/api/endpoints'
import MetadataCandidateList from './MetadataCandidateList.vue'
import {extractApiError} from '@/utils/apiError'
const opened=defineModel<boolean>({default:false})
const props=defineProps<{nodeId:string;path:string}>()
const {t}=useI18n()
const result=ref<RecognitionPreview|null>(null),busy=ref(false),error=ref('')
function fileSize(size:number|null){if(size==null)return '—';return size<1024*1024?`${(size/1024).toFixed(1)} KB`:`${(size/1024/1024).toFixed(1)} MB`}
const fileFacts=computed(()=>{
 const file=result.value?.file
 return file?[file.author||t('metadataCandidate.authorMissing'),file.format,file.size==null?'':fileSize(file.size),file.publisher,file.publishedDate].filter(Boolean):[]
})
let generation=0
async function load(){
 const current=++generation;result.value=null;error.value='';busy.value=true
 try{
  const {data}=await recognizeFile(props.nodeId,props.path)
  if(current!==generation)return
  // A successful HTTP response can still come from an older or incompatible server.
  // Validate before rendering so the dialog cannot collapse into a blank result.
  if(!data?.file||typeof data.file.path!=='string'||typeof data.file.format!=='string'
   ||!Array.isArray(data.metadata?.candidates)||!Array.isArray(data.metadata?.warnings)){
   error.value=t('fileRecognition.incompatible');return
  }
  result.value=data
 }
 catch(failure){if(current===generation)error.value=extractApiError(failure,t('fileRecognition.failed')).message}
 finally{if(current===generation)busy.value=false}
}
watch(()=>[opened.value,props.nodeId,props.path],()=>{generation++;if(opened.value&&props.nodeId&&props.path)void load();else{result.value=null;error.value='';busy.value=false}})
onBeforeUnmount(()=>generation++)
</script>
<template>
 <v-dialog v-model="opened" max-width="860" scrollable><v-card class="recognition-card">
  <v-card-title class="recognition-header"><div class="recognition-heading"><span>{{t('fileRecognition.title')}}</span><p class="recognition-path" :title="path">{{path.split('/').pop()}}</p></div><v-btn icon="mdi-close" size="small" variant="text" :aria-label="t('common.close')" @click="opened=false"/></v-card-title>
  <v-card-text class="recognition-body">
   <v-progress-linear v-if="busy" indeterminate :aria-label="t('common.loading')"/>
   <v-alert v-if="error" type="error" variant="tonal">{{error}}<v-btn variant="text" @click="load">{{t('common.retry')}}</v-btn></v-alert>
   <template v-if="result"><section class="file-overview"><div class="file-icon" aria-hidden="true"><v-icon icon="mdi-book-open-page-variant-outline" size="24"/></div><div class="file-information"><h2>{{result.file.title||path.split('/').pop()}} <span class="file-type">{{t('metadataLookup.book')}}</span></h2><div class="file-facts">{{fileFacts.join(' · ')}}</div><p v-if="result.file.summary" class="file-summary">{{result.file.summary}}</p></div></section>
    <h3 class="results-heading">{{t('metadataCandidate.results',{count:result.metadata.candidates.length})}}</h3>
    <MetadataCandidateList v-if="result.metadata.candidates.length" :items="result.metadata.candidates"/>
    <p v-else class="text-medium-emphasis">{{t('metadataLookup.noMatch')}}</p>
    <p v-for="warning in result.metadata.warnings" :key="warning" class="text-warning mt-3">{{warning}}</p>
   </template>
  </v-card-text><v-card-actions class="recognition-actions"><v-spacer/><v-btn @click="opened=false">{{t('common.close')}}</v-btn></v-card-actions>
 </v-card></v-dialog>
</template>
<style scoped>
.recognition-card{border-radius:16px!important;min-height:0}
.recognition-card>.recognition-header{display:flex;align-items:flex-start;justify-content:space-between;gap:16px;padding:18px 24px 14px;flex-shrink:0;line-height:1.4}
.recognition-heading{min-width:0;font-size:18px;font-weight:650}.recognition-path{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:rgb(var(--v-theme-on-surface-variant));font-size:12px;font-weight:400;margin:5px 0 0;line-height:1.6}
.recognition-card>.recognition-body.v-card-text{padding:0 24px 8px;overflow-y:auto;min-height:0;overscroll-behavior:contain}
.file-overview{display:flex;gap:12px;padding:16px 0 18px;border-bottom:1px solid rgba(var(--v-border-color),var(--v-border-opacity));align-items:flex-start}
.file-icon{width:40px;height:48px;display:grid;place-items:center;flex-shrink:0;border-radius:6px;background:rgba(var(--v-theme-primary),.08);color:rgb(var(--v-theme-primary))}.file-information{min-width:0;flex:1}
.file-overview h2{font-size:18px;font-weight:600;line-height:1.5;overflow-wrap:anywhere}.file-type{font-size:11px;font-weight:400;color:rgb(var(--v-theme-on-surface-variant));margin-left:6px;white-space:nowrap}
.file-facts{color:rgb(var(--v-theme-on-surface-variant));font-size:12px;line-height:1.7;margin-top:5px;overflow-wrap:anywhere}.file-summary{white-space:pre-line;line-height:1.65;max-height:120px;overflow:auto;margin-top:10px;font-size:13px}
.results-heading{font-size:13px;font-weight:600;margin:18px 0 0;color:rgb(var(--v-theme-on-surface-variant))}
.recognition-card>.recognition-actions{padding:8px 16px;min-height:52px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));flex-shrink:0}
@media(max-width:480px){.recognition-card>.recognition-header{padding:16px 16px 10px}.recognition-card>.recognition-body.v-card-text{padding:0 16px 8px}.file-icon{display:none}.file-overview{padding-top:12px}.file-overview h2{font-size:17px}}
</style>
