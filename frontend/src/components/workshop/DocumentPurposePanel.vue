<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { decideDocumentPurpose } from '@/api/endpoints'
import { useToast } from '@/composables/useToast'
import { extractApiError } from '@/utils/apiError'
const props=defineProps<{taskId:string;review:{inputHash:string;kind:string;reasons:string[];decision:string}}>()
const emit=defineEmits<{resolved:[payload?:{queued?:boolean}]}>()
const {t}=useI18n()
const {toast}=useToast()
const busy=ref(false)
const errorMsg=ref('')
watch(()=>props.taskId,()=>{errorMsg.value='';busy.value=false})
const purposeMessages:Record<string,string>={RESOURCE_LINK:'documentPurpose.link',INSTRUCTIONS:'documentPurpose.instructions',CREDITS:'documentPurpose.credits',CONFIGURATION:'documentPurpose.configuration'}
const purposeMessage=computed(()=>purposeMessages[props.review.kind]??'documentPurpose.other')
const alreadyDecided=computed(()=>props.review.decision==='INCLUDE'||props.review.decision==='SKIP')
async function decide(include:boolean){
  if(busy.value||alreadyDecided.value)return
  const targetTaskId=props.taskId
  busy.value=true
  errorMsg.value=''
  try{
    const { data }=await decideDocumentPurpose(targetTaskId,{inputHash:props.review.inputHash,include})
    if(targetTaskId!==props.taskId)return
    if(data?.dispatchAccepted===false){
      const msg=data.message||t('documentPurpose.failed')
      errorMsg.value=msg
      toast.warning(msg)
      return
    }
    if(data?.queued===true)toast.info(data.message||t('scrape.savedQueued'))
    emit('resolved',{queued:data?.queued===true})
  }catch(error){
    if(targetTaskId!==props.taskId)return
    const msg=extractApiError(error,t('documentPurpose.failed')).message
    errorMsg.value=msg
    toast.error(msg)
  }
  finally{if(targetTaskId===props.taskId)busy.value=false}
}
</script>
<template>
  <section class="purpose-panel" data-test="document-purpose-panel">
    <div class="purpose-body">
      <h2>{{t('documentPurpose.title')}}</h2>
      <p>{{t(purposeMessage)}}</p>
      <v-alert v-if="errorMsg" type="error" variant="tonal" density="compact" class="mt-2" role="alert" data-testid="document-purpose-error">{{errorMsg}}</v-alert>
      <p v-if="alreadyDecided" class="purpose-queued" data-testid="document-purpose-queued">{{t('documentPurpose.queued')}}</p>
    </div>
    <div v-if="!alreadyDecided" class="purpose-actions">
      <v-btn variant="tonal" :disabled="busy" @click="decide(true)">{{t('documentPurpose.include')}}</v-btn>
      <v-btn color="primary" :loading="busy" @click="decide(false)">{{t('documentPurpose.skip')}}</v-btn>
    </div>
  </section>
</template>
<style scoped>
.purpose-panel{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:16px;border:1px solid rgba(var(--v-theme-arbitration),.45);border-radius:12px;margin-bottom:16px}
.purpose-body{flex:1;min-width:0}
h2{font-size:16px}p{margin:4px 0 0;color:rgb(var(--v-theme-on-surface-variant));font-size:14px}.purpose-queued{color:rgb(var(--v-theme-primary))}.purpose-actions{display:flex;gap:8px;flex-shrink:0}
@media(max-width:600px){.purpose-panel{align-items:flex-start;flex-direction:column}}
</style>
