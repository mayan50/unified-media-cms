<script setup lang="ts">
import { ref, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import api from '@/api'
import type { CoverStyleOptions } from '@/api/types'
import CoverStyleFields from './settings/CoverStyleFields.vue'
import { extractApiError } from '@/utils/apiError'

const props=defineProps<{assetId:string;disabled?:boolean}>()
const emit=defineEmits<{changed:[]}>()
const {t}=useI18n(),route=useRoute(),router=useRouter()
interface View {coverId:string;rowVersion:number;backgroundId:string|null;layout:CoverStyleOptions['layout']|null;palette:CoverStyleOptions['palette']|null;options?:CoverStyleOptions|null;
  refresh:{status:string;jobId:string|null;runId:string|null}|null}
const view=ref<View|null>(null),editor=ref<View|null>(null),busy=ref(false),error=ref('')
const style=ref<CoverStyleOptions>({layout:'CLASSIC',palette:'INK'})
let timer:ReturnType<typeof setTimeout>|undefined,sequence=0,mounted=true
onBeforeUnmount(()=>{mounted=false;sequence++;if(timer)clearTimeout(timer)})
async function load(open=false) {
  const id=props.assetId,request=++sequence
  if(timer)clearTimeout(timer)
  try {
    const {data}=await api.get<View|null>(`/assets/${id}/generated-cover`)
    if(!mounted||request!==sequence||id!==props.assetId)return
    const previous=view.value?.refresh?.status
    view.value=data||null;error.value=''
    if(open&&data){editor.value=data;style.value=data.options?{...data.options}:{layout:data.layout||'CLASSIC',palette:data.palette||'INK',backgroundId:data.backgroundId??null}}
    if(previous==='PENDING'&&data?.refresh?.status!=='PENDING')emit('changed')
    if(data?.refresh?.status==='PENDING')timer=setTimeout(()=>void load(),3000)
  } catch(failure) {if(mounted&&request===sequence)error.value=extractApiError(failure,t('assetDetail.coverStyleFailed')).message}
}
watch(()=>props.assetId,()=>{view.value=null;editor.value=null;void load()}, {immediate:true})
async function save() {
  const selected=editor.value;if(!selected||busy.value)return
  busy.value=true;error.value=''
  try {
    const {data}=await api.post<{jobId:string;runId:string}>(`/assets/${props.assetId}/generated-cover/style`,{
      expectedCoverId:selected.coverId,expectedRowVersion:selected.rowVersion,options:style.value})
    editor.value=null
    await router.push({path:`/workshop/pipeline/jobs/${data.jobId}`,query:{runId:data.runId,returnTo:route.fullPath}})
  } catch(failure) {error.value=extractApiError(failure,t('assetDetail.coverStyleFailed')).message}
  finally {busy.value=false}
}
</script>

<template>
  <div v-if="view||error" class="work-cover-control d-flex align-center flex-wrap ga-2">
    <v-btn v-if="view" variant="text" size="small" :disabled="disabled||busy" @click="load(true)">{{t('assetDetail.coverStyleEdit')}}</v-btn>
    <span v-if="view?.refresh" role="status" :class="['FAILED','PAUSED'].includes(view.refresh.status)?'text-warning':view.refresh.status==='PENDING'?'text-info':'text-success'">{{t(`assetDetail.coverRefresh_${view.refresh.status}`)}}</span>
    <router-link v-if="view?.refresh?.jobId&&view.refresh.runId" :to="{path:`/workshop/pipeline/jobs/${view.refresh.jobId}`,query:{runId:view.refresh.runId,returnTo:route.fullPath}}">{{t('organizer.records')}}</router-link>
    <span v-if="error&&!editor" class="text-warning">{{error}}</span>
    <v-btn v-if="error&&!editor" variant="text" size="small" @click="load()">{{t('assetDetail.versionRefresh')}}</v-btn>
  </div>
  <v-dialog :model-value="!!editor" max-width="760" :persistent="busy" @update:model-value="value=>{if(!value&&!busy)editor=null}">
    <v-card :title="t('assetDetail.coverStyleEdit')">
      <v-card-text>
        <CoverStyleFields v-model="style" :disabled="busy" />
        <v-alert v-if="error" type="error" variant="tonal" class="mt-3">{{error}}</v-alert>
      </v-card-text>
      <v-card-actions><v-spacer/><v-btn :disabled="busy" @click="editor=null">{{t('common.cancel')}}</v-btn><v-btn color="primary" :loading="busy" @click="save">{{t('assetDetail.coverStyleApply')}}</v-btn></v-card-actions>
    </v-card>
  </v-dialog>
</template>
