<script setup lang="ts">
import { ref,watch,onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import api from '@/api'
import { extractApiError } from '@/utils/apiError'
interface Member {id:string;title:string;publisher:string|null;isbn:string|null}
interface Group {id:string|null;revision:number;members:Member[]}
const props=defineProps<{modelValue:boolean;assetIds:string[]}>()
const emit=defineEmits<{'update:modelValue':[value:boolean];associated:[]}>()
const {t}=useI18n()
const loading=ref(false),busy=ref(false),error=ref('')
const snapshots=ref<Array<{assetId:string;groupId:string|null;revision:number}>>([])
const members=ref<Member[]>([])
let session=0,disposed=false
onBeforeUnmount(()=>{disposed=true;session++})
async function load(){
  const token=++session,ids=[...props.assetIds];loading.value=true;error.value='';snapshots.value=[];members.value=[]
  try{
    const responses=await Promise.all(ids.map(id=>api.get<Group>(`/assets/${id}/work-group`)))
    if(disposed||token!==session||!props.modelValue)return
    snapshots.value=responses.map((response,index)=>({assetId:ids[index]!,groupId:response.data.id,revision:response.data.revision}))
    members.value=[...new Map(responses.flatMap(response=>response.data.members).map(member=>[member.id,member])).values()]
  }catch(failure){if(token===session)error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message}
  finally{if(token===session)loading.value=false}
}
watch(()=>props.modelValue,open=>{if(open)void load();else session++})
async function associate(){
  if(busy.value||loading.value||!snapshots.value.length)return
  busy.value=true;error.value=''
  try{
    await api.post(`/assets/${snapshots.value[0]!.assetId}/work-group/batch`,{members:snapshots.value})
    emit('update:modelValue',false);emit('associated')
  }catch(failure){error.value=extractApiError(failure,t('assetDetail.workGroupFailed')).message;snapshots.value=[]}
  finally{busy.value=false}
}
</script>
<template>
  <v-dialog :model-value="modelValue" max-width="640" :persistent="busy" @update:model-value="emit('update:modelValue',$event)">
    <v-card :title="t('library.bookAssociate')">
      <v-card-text>
        <p class="text-body-2 mb-3">{{t('assetDetail.workAssociateHint')}}</p>
        <v-progress-linear v-if="loading" indeterminate />
        <v-alert v-if="error" type="warning" variant="tonal" density="compact">{{error}}</v-alert>
        <v-list class="association-members" density="compact"><v-list-item v-for="member in members" :key="member.id" :title="member.title" :subtitle="[member.publisher,member.isbn].filter(Boolean).join(' · ')" /></v-list>
        <v-btn v-if="error" variant="text" :disabled="busy||loading" @click="load">{{t('common.refresh')}}</v-btn>
      </v-card-text>
      <v-card-actions><v-spacer/><v-btn :disabled="busy" @click="emit('update:modelValue',false)">{{t('common.cancel')}}</v-btn>
        <v-btn color="primary" :loading="busy" :disabled="loading||snapshots.length<2" @click="associate">{{t('assetDetail.workAssociateConfirm')}}</v-btn></v-card-actions>
    </v-card>
  </v-dialog>
</template>
<style scoped>.association-members{max-height:320px;overflow:auto}</style>
