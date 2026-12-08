<script setup lang="ts">
import { ref, watch, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import api from '@/api'
import { getAssetDetail } from '@/api/endpoints'
import { extractApiError } from '@/utils/apiError'

interface Member { id:string; title:string; authors:string|null; publisher:string|null; isbn:string|null }
interface Group { id:string|null; revision:number; selectedAssetId:string; members:Member[] }
const props=defineProps<{assetId:string; metadataKey?:string; disabled?:boolean}>()
const emit=defineEmits<{changed:[]}>()
const {t}=useI18n(),router=useRouter(),route=useRoute()
const group=ref<Group|null>(null),error=ref(''),busy=ref(false),loading=ref(false)
const suggestions=ref<Member[]>([]),suggestionError=ref('')
const dialog=ref(false),search=ref(''),candidates=ref<Member[]>([]),target=ref<Member|null>(null),searching=ref(false)
let sequence=0,searchSequence=0,disposed=false
let request:AbortController|undefined,searchRequest:AbortController|undefined
onBeforeUnmount(()=>{disposed=true;sequence++;searchSequence++;request?.abort();searchRequest?.abort()})
const label=(member:Member)=>[member.title,member.publisher,member.isbn].filter(Boolean).join(' · ')
const revision=()=>({expectedGroupId:group.value?.id??null,expectedRevision:group.value?.revision??0})
async function load(){
  const id=props.assetId,token=++sequence;request?.abort();request=new AbortController();loading.value=true
  try{const {data}=await api.get<Group>(`/assets/${id}/work-group`,{signal:request.signal});if(!data||!Array.isArray(data.members)||typeof data.revision!=='number')throw new Error(t('assetDetail.workGroupFailed'));if(!disposed&&token===sequence&&id===props.assetId){group.value=data;void loadSuggestions(id,token,request.signal)}}
  catch(failure){if(!disposed&&token===sequence)error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message}
  finally{if(token===sequence)loading.value=false}
}
async function loadSuggestions(id:string,token:number,signal:AbortSignal){
  suggestions.value=[];suggestionError.value=''
  try{const {data}=await api.get<Member[]>(`/assets/${id}/work-group/suggestions`,{signal});if(!Array.isArray(data))throw new Error(t('assetDetail.workSuggestionFailed'));if(!disposed&&token===sequence&&id===props.assetId)suggestions.value=data}
  catch{if(!disposed&&token===sequence&&id===props.assetId&&!signal.aborted)suggestionError.value=t('assetDetail.workSuggestionFailed')}
}
watch(()=>[props.assetId,props.metadataKey],()=>{group.value=null;suggestions.value=[];suggestionError.value='';error.value='';dialog.value=false;searchRequest?.abort();searchSequence++;void load()},{immediate:true})
async function select(id:string){
  if(!group.value||busy.value||id===props.assetId)return
  const owner=props.assetId;busy.value=true;error.value=''
  try{
    const {data}=await api.post<Group>(`/assets/${owner}/work-group/selection`,{assetId:id,...revision()})
    if(disposed||owner!==props.assetId)return
    group.value=data
    await router.replace({name:'AssetDetail',params:{id:data.selectedAssetId},query:route.query})
  }catch(failure){if(!disposed&&owner===props.assetId){error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message;await load()}}
  finally{busy.value=false}
}
async function find(){
  const owner=props.assetId,token=++searchSequence;searchRequest?.abort();searchRequest=new AbortController();searching.value=true
  try{const {data}=await api.get<Member[]>(`/assets/${owner}/work-group/candidates`,{params:{search:search.value},signal:searchRequest.signal});if(!disposed&&token===searchSequence&&owner===props.assetId)candidates.value=data}
  catch(failure){if(!disposed&&token===searchSequence)error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message}
  finally{if(token===searchSequence)searching.value=false}
}
async function openAssociation(id?:string){
  if(busy.value||props.disabled)return
  const owner=props.assetId;error.value='';target.value=null;search.value='';candidates.value=[];await load()
  if(disposed||owner!==props.assetId||!group.value)return
  dialog.value=true
  if(id){
    if(group.value.members.some(member=>member.id===id)){dialog.value=false;return}
    try{const {data}=await getAssetDetail(id);if(owner===props.assetId&&dialog.value){
      const isbn=data.bookDetail?.extraData?.isbn
      target.value={id,title:data.effectiveTitle||data.asset.title,authors:(data.creators??[]).filter(c=>c.role==='AUTHOR').map(c=>c.name).join('、')||null,publisher:data.bookDetail?.publisher??null,isbn:typeof isbn==='string'?isbn:null}
    }}
    catch(failure){error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message}
  }else await find()
}
async function associate(){
  if(!target.value||!group.value||busy.value)return
  const owner=props.assetId;busy.value=true;error.value=''
  try{const {data}=await api.post<Group>(`/assets/${owner}/work-group`,{targetId:target.value.id,...revision()});if(!disposed&&owner===props.assetId){group.value=data;dialog.value=false;await load();emit('changed')}}
  catch(failure){if(!disposed&&owner===props.assetId){error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message;await load()}}
  finally{busy.value=false}
}
async function detach(){
  if(!group.value?.id||busy.value)return
  const owner=props.assetId;busy.value=true;error.value=''
  try{await api.post(`/assets/${owner}/work-group/detach`,revision());if(!disposed&&owner===props.assetId){await load();emit('changed')}}
  catch(failure){if(!disposed&&owner===props.assetId){error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message;await load()}}
  finally{busy.value=false}
}
defineExpose({openAssociation})
</script>
<template>
  <div class="work-group-controls">
    <v-select v-if="group && group.members.length>1" :model-value="assetId" :items="group.members" :item-title="label" item-value="id"
      :label="t('assetDetail.workEdition')" density="compact" variant="outlined" hide-details :disabled="disabled||busy||loading" @update:model-value="select" />
    <v-menu><template #activator="{props:menu}"><v-btn v-bind="menu" size="small" variant="text" :disabled="disabled||busy||loading||!group" prepend-icon="mdi-book-multiple-outline">{{t('assetDetail.workEditionManage')}}</v-btn></template>
      <v-list density="compact"><v-list-item :title="t('assetDetail.workAssociate')" @click="openAssociation()" />
        <v-list-item v-if="group?.id" :title="t('assetDetail.workDetach')" @click="detach" /></v-list>
    </v-menu>
  </div>
  <p v-if="error&&!dialog" class="text-error text-body-2">{{error}}</p>
  <div v-if="suggestions.length" class="work-suggestions text-body-2">
    <span class="text-medium-emphasis">{{t('assetDetail.workSuggestionHint')}}</span>
    <v-btn v-for="member in suggestions.slice(0,3)" :key="member.id" size="small" variant="tonal" :disabled="disabled||busy||loading" @click="openAssociation(member.id)">{{label(member)}}</v-btn>
    <v-btn v-if="suggestions.length>3" size="small" variant="text" :disabled="disabled||busy||loading" @click="openAssociation()">{{t('assetDetail.workSuggestionMore')}}</v-btn>
  </div>
  <p v-else-if="suggestionError" class="text-medium-emphasis text-caption">{{suggestionError}} <v-btn size="small" variant="text" :disabled="busy||loading" @click="load">{{t('assetDetail.workSuggestionRetry')}}</v-btn></p>
  <v-dialog v-model="dialog" max-width="640" :persistent="busy">
    <v-card :title="t('assetDetail.workAssociate')">
      <v-card-text>
        <p class="text-body-2 mb-4">{{t('assetDetail.workAssociateHint')}}</p>
        <v-alert v-if="error" type="warning" variant="tonal" density="compact" class="mb-3">{{error}}</v-alert>
        <template v-if="!target"><v-text-field v-model="search" :label="t('assetDetail.correctionSearch')" density="compact" hide-details append-inner-icon="mdi-magnify" @keyup.enter="find" @click:append-inner="find" />
          <v-progress-linear v-if="searching" indeterminate class="mt-2" />
          <v-list class="work-candidates" density="compact"><v-list-item v-for="member in candidates" :key="member.id" :title="label(member)" :subtitle="member.authors||''" @click="target=member" />
          <v-list-item v-if="!searching&&!candidates.length" :title="t('assetDetail.correctionNoTargets')" /></v-list>
        </template>
        <v-alert v-else variant="tonal" type="info" density="compact">{{label(target)}}<v-btn size="small" variant="text" :disabled="busy" @click="target=null;find()">{{t('assetDetail.workChooseAnother')}}</v-btn></v-alert>
      </v-card-text>
      <v-card-actions><v-spacer/><v-btn :disabled="busy" @click="dialog=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" :loading="busy" :disabled="!target" @click="associate">{{t('assetDetail.workAssociateConfirm')}}</v-btn></v-card-actions>
    </v-card>
  </v-dialog>
</template>
<style scoped>
.work-group-controls{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin-top:16px}
.work-group-controls :deep(.v-select){max-width:600px;min-width:220px;flex:1}
.work-candidates{max-height:320px;overflow:auto}
.work-suggestions{display:flex;align-items:center;flex-wrap:wrap;gap:8px;margin-top:8px}
</style>
