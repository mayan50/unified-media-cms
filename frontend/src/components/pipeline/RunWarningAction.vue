<script setup lang="ts">
import {ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {getRunWarnings,acknowledgeRunWarnings} from '@/api/endpoints'
import {useToast} from '@/composables/useToast'
import {extractApiError} from '@/utils/apiError'
const props=defineProps<{runId:string;revision:unknown}>()
const emit=defineEmits<{acknowledged:[]}>()
const {t}=useI18n(),{toast}=useToast(),busy=ref(false),failed=ref(false),snapshot=ref<{token:string;count:number}|null>(null)
let generation=0
async function load(){
 const seq=++generation,run=props.runId;snapshot.value=null;failed.value=false
 if(!run)return
 try{const {data}=await getRunWarnings(run);if(seq===generation)snapshot.value=data}
 catch{if(seq===generation)failed.value=true}
}
watch(()=>[props.runId,props.revision],load,{immediate:true})
async function acknowledge(){
 if(busy.value||!snapshot.value)return
 const run=props.runId,token=snapshot.value.token;busy.value=true
 try{const {data}=await acknowledgeRunWarnings(run,token);toast.success(t('taskWarnings.clearedCount',{count:data.acknowledged}));if(run===props.runId){emit('acknowledged');await load()}}
 catch(error){toast.error(extractApiError(error,t('taskWarnings.failed')).message);if(run===props.runId){emit('acknowledged');await load()}}
 finally{busy.value=false}
}
</script>
<template>
 <v-btn v-if="snapshot?.count" size="small" variant="text" color="warning" prepend-icon="mdi-check-circle-outline" :loading="busy" @click="acknowledge">{{t('taskWarnings.clearRun',{count:snapshot.count})}}</v-btn>
 <v-btn v-else-if="failed" size="small" variant="text" @click="load">{{t('taskWarnings.reload')}}</v-btn>
</template>
