<script setup lang="ts">
import {computed,onMounted,onBeforeUnmount,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {scrapeSources,searchOrganizerMetadata,type OrganizerMetadataChoice} from '@/api/endpoints'
import type {ScrapeSource} from '@/api/types'
import type {InternetConfiguration} from '@/api/internetMetadata'
import {extractApiError,internetExtractionErrorKey} from '@/utils/apiError'
import MetadataCandidateList from './MetadataCandidateList.vue'
const title=defineModel<string>('title',{required:true}),author=defineModel<string>('author',{required:true})
const choice=defineModel<string>('choice',{required:true})
const props=defineProps<{nodeId:string;path:string;disabled:boolean;internetConfiguration?:InternetConfiguration|null}>()
const emit=defineEmits<{busy:[value:boolean]}>(),{t}=useI18n()
const mediaType='BOOK',source=ref(''),sources=ref<ScrapeSource[]>([])
const busy=ref(false),error=ref(''),sourceError=ref(false),searched=ref(false),confirm=ref(false)
const resultsOpen=ref(false)
const candidates=ref<OrganizerMetadataChoice[]>([]),warnings=ref<string[]>([])
let generation=0,alive=true
const sourceOptions=computed(()=>[{title:t('metadataLookup.automatic'),value:''},...sources.value.map(s=>({title:s.label,value:s.source})),{title:t('metadataLookup.internet'),value:'internet'}])
const selected=computed(()=>candidates.value.findIndex(c=>c.id===choice.value))
const selectedDescription=computed(()=>{
 const item=candidates.value[selected.value]?.metadata
 if(!item)return ''
 const sourceLabel=sourceOptions.value.find(s=>s.value===item.source)?.title||item.source
 return [Object.values(item.assetDraft?.pendingCreators??{}).flat().join('、'),item.assetDraft?.publishYear,sourceLabel].filter(Boolean).join(' · ')
})
const valid=computed(()=>!!(title.value.trim()||author.value.trim())&&(source.value!=='internet'||!!title.value.trim()))
async function loadSources(){try{const {data}=await scrapeSources(mediaType);if(alive){sources.value=data;sourceError.value=false}}catch{if(alive)sourceError.value=true}}
watch([title,author,source,()=>props.nodeId,()=>props.path],()=>{
 generation++;choice.value='';candidates.value=[];warnings.value=[];searched.value=false;error.value='';confirm.value=false;resultsOpen.value=false
})
watch(busy,value=>emit('busy',value))
onMounted(loadSources)
onBeforeUnmount(()=>{alive=false;generation++})
function requestSearch(){if(!valid.value||busy.value||props.disabled)return;if(source.value==='internet')confirm.value=true;else void search()}
async function search(){
 if(!valid.value||busy.value||props.disabled)return
 const current=++generation;confirm.value=false;busy.value=true;error.value='';choice.value='';candidates.value=[];warnings.value=[];searched.value=false
 const configuration=props.internetConfiguration
 try{
  const {data}=await searchOrganizerMetadata({storageNodeId:props.nodeId,path:props.path,mediaType,title:title.value.trim(),author:author.value.trim(),source:source.value,
   ...(source.value==='internet'?{confirmUsage:true,...(configuration?{internetPlan:{model:configuration.modelSelection,mode:configuration.mode,providers:configuration.providers}}:{})}:{})})
  if(alive&&current===generation){candidates.value=data.candidates;warnings.value=data.warnings;searched.value=true;resultsOpen.value=true}
 }catch(failure){if(alive&&current===generation){const info=extractApiError(failure,t('metadataLookup.failed'));const key=internetExtractionErrorKey(info.code);error.value=key?t(key):info.message}}
 finally{if(alive)busy.value=false}
}
function selectCandidate(index:number){const candidate=candidates.value[index];if(candidate){choice.value=candidate.id;resultsOpen.value=false}}
</script>
<template>
 <section class="metadata-picker" :aria-label="t('metadataLookup.title')">
  <div class="picker-heading"><h2>{{t('metadataLookup.title')}} <span class="picker-type">{{t('metadataLookup.book')}}</span></h2><v-btn v-if="choice" size="small" variant="text" :disabled="busy||disabled" @click="choice=''">{{t('metadataLookup.clear')}}</v-btn></div>
  <p class="picker-hint">{{t('metadataLookup.hint')}}</p>
  <div class="picker-filters"><v-select v-model="source" :items="sourceOptions" :label="t('metadataLookup.source')" :disabled="disabled||busy" variant="outlined" density="comfortable" hide-details/></div>
  <div class="picker-query"><v-text-field v-model="title" :label="t('assetDetail.title')" maxlength="512" :disabled="disabled||busy" variant="outlined" density="comfortable" hide-details @keydown.enter.prevent="requestSearch"/>
   <v-text-field v-model="author" :label="t('assetDetail.creators')" maxlength="256" :disabled="disabled||busy" variant="outlined" density="comfortable" hide-details @keydown.enter.prevent="requestSearch"/>
   <v-btn color="primary" variant="tonal" :loading="busy" :disabled="disabled||!valid" prepend-icon="mdi-magnify" @click="requestSearch">{{t('metadataLookup.search')}}</v-btn></div>
  <p v-if="source==='internet'" class="picker-hint">{{t('metadataLookup.internetHint')}}</p>
  <p v-if="sourceError" class="text-warning mt-3">{{t('metadataLookup.sourceFailed')}} <v-btn variant="text" size="small" @click="loadSources">{{t('common.retry')}}</v-btn></p>
  <v-alert v-if="error" type="error" variant="tonal" class="mt-4">{{error}}</v-alert>
  <div v-if="selected>=0" class="chosen-metadata" role="status">
   <v-icon icon="mdi-check-circle" size="20" color="primary"/>
   <div><strong>{{candidates[selected]!.metadata.assetDraft?.title||candidates[selected]!.metadata.title}}</strong><p>{{selectedDescription}}</p></div>
   <v-btn variant="text" color="primary" size="small" :disabled="busy||disabled" @click="resultsOpen=true">{{t('metadataSelection.change')}}</v-btn>
  </div>
  <v-btn v-else-if="searched" class="mt-3" variant="text" color="primary" :disabled="busy||disabled" @click="resultsOpen=true">{{t('metadataCandidate.results',{count:candidates.length})}}</v-btn>
  <v-dialog v-model="resultsOpen" max-width="860" scrollable aria-labelledby="metadata-selection-title">
   <v-card class="metadata-results-dialog">
    <v-card-title class="metadata-results-title"><div><h2 id="metadata-selection-title">{{t('metadataSelection.title')}}</h2><p>{{title}}<span v-if="author"> · {{author}}</span> · {{t('metadataCandidate.results',{count:candidates.length})}}</p></div><v-btn icon="mdi-close" variant="text" size="small" :aria-label="t('common.close')" @click="resultsOpen=false"/></v-card-title>
    <v-card-text class="metadata-results-body"><p v-for="warning in warnings" :key="warning" class="text-warning mb-3">{{warning}}</p><MetadataCandidateList :items="candidates.map(c=>c.metadata)" :selected="selected" selectable @select="selectCandidate"/><p v-if="!candidates.length" class="picker-hint">{{t('metadataLookup.searchEmpty')}}</p></v-card-text>
    <v-card-actions><v-spacer/><v-btn @click="resultsOpen=false">{{t('common.cancel')}}</v-btn></v-card-actions>
   </v-card>
  </v-dialog>
  <v-dialog v-model="confirm" max-width="460"><v-card><v-card-title>{{t('metadataLookup.internet')}}</v-card-title><v-card-text>{{t('internetExtraction.confirm')}}</v-card-text><v-card-actions><v-spacer/><v-btn @click="confirm=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" @click="search">{{t('metadataLookup.search')}}</v-btn></v-card-actions></v-card></v-dialog>
 </section>
</template>
<style scoped>
.metadata-picker{min-width:0}.picker-heading{display:flex;justify-content:space-between;align-items:center;gap:12px}.picker-heading h2{font-size:17px;font-weight:650}.picker-type{font-size:12px;font-weight:400;color:rgba(var(--v-theme-on-surface),.65);margin-left:8px}.picker-hint{font-size:12px;color:rgba(var(--v-theme-on-surface),.65);line-height:1.7;margin:8px 0 16px}.picker-filters{margin-top:20px}.picker-query{display:grid;grid-template-columns:minmax(0,1.5fr) minmax(0,1fr) auto;gap:12px;align-items:center;margin-top:12px}.results-heading{font-size:14px;margin:22px 0 12px}.selection-notice{font-size:13px;color:rgb(var(--v-theme-primary));margin-top:16px;line-height:1.7}@media(max-width:760px){.picker-query{grid-template-columns:minmax(0,1fr) minmax(0,1fr)}.picker-query>.v-btn{grid-column:1/-1}}@media(max-width:420px){.picker-query{grid-template-columns:1fr}.picker-heading{align-items:flex-start}}
</style>
<style scoped>
.picker-filters{margin-top:14px}.picker-hint{margin-bottom:10px}.chosen-metadata{display:flex;gap:12px;align-items:center;padding:12px 14px;margin-top:16px;border:1px solid rgba(var(--v-theme-primary),.3);border-radius:8px;background:rgba(var(--v-theme-primary),.04)}.chosen-metadata>div{flex:1;min-width:0}.chosen-metadata strong{font-size:14px;overflow-wrap:anywhere}.chosen-metadata p{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:3px;line-height:1.5}
.metadata-results-title.v-card-title{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:20px 24px 12px;white-space:normal}.metadata-results-title h2{font-size:18px;font-weight:650}.metadata-results-title p{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:4px;overflow-wrap:anywhere;line-height:1.6}.metadata-results-body.v-card-text{padding:0 24px 12px;min-height:80px}.metadata-results-dialog :deep(.v-card-actions){border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}
@media(max-width:480px){.metadata-results-title.v-card-title{padding:16px}.metadata-results-body.v-card-text{padding:0 16px 12px}.chosen-metadata{flex-wrap:wrap}.chosen-metadata>div{flex-basis:calc(100% - 36px)}}
</style>
