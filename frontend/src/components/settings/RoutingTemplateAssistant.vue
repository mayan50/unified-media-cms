<script setup lang="ts">
import {ref,onMounted,onBeforeUnmount,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '../../api'
import {extractApiError,internetExtractionErrorKey} from '../../utils/apiError'
const props=defineProps<{mediaCategory:string}>()
const emit=defineEmits<{apply:[template:string]}>()
const {t}=useI18n()
const models=ref<{value:string;title:string}[]>([]),model=ref<string|null>(null),requirement=ref('')
const open=ref(false),busy=ref(false),error=ref(''),draft=ref<{template:string;explanation:string}|null>(null)
let generation=0
const lifetime=new AbortController()
onMounted(async()=>{try{const {data}=await api.get<typeof models.value>('/storage-routings/assistant-models',{signal:lifetime.signal});models.value=data;if(data.length===1)model.value=data[0]!.value}catch(e){if(!lifetime.signal.aborted)error.value=extractApiError(e,t('toast.operationFailed')).message}})
onBeforeUnmount(()=>{generation++;lifetime.abort()})
watch([requirement,model,()=>props.mediaCategory],()=>{generation++;draft.value=null;error.value=''})
async function generate(){
 if(busy.value||!model.value||!requirement.value.trim())return
 const current=++generation;busy.value=true;error.value='';draft.value=null
 try{const {data}=await api.post<{template:string;explanation:string}>('/storage-routings/generate-template',{model:model.value,requirement:requirement.value,mediaCategory:props.mediaCategory},{signal:lifetime.signal,timeout:180000});if(current===generation)draft.value=data}
 catch(e){if(current===generation){const info=extractApiError(e,t('toast.operationFailed'));const key=internetExtractionErrorKey(info.code);error.value=key?t(key):info.message}}
 finally{if(!lifetime.signal.aborted)busy.value=false}
}
</script>
<template>
 <section class="routing-ai">
  <v-btn variant="text" size="small" prepend-icon="mdi-auto-fix" :aria-expanded="open" @click="open=!open">{{t('routingRules.aiTitle')}}</v-btn>
  <div v-if="open" class="routing-ai-body">
   <v-textarea v-model="requirement" :disabled="busy" rows="2" auto-grow maxlength="2000" :label="t('routingRules.aiRequirement')" :placeholder="t('routingRules.aiPlaceholder')" hide-details data-testid="routing-ai-requirement" />
   <div class="routing-ai-actions"><v-select v-model="model" :items="models" :disabled="busy" :label="t('internetMetadata.model')" density="compact" hide-details /><v-btn color="primary" variant="tonal" :loading="busy" :disabled="!model||!requirement.trim()" @click="generate" data-testid="routing-ai-generate">{{t('routingRules.aiGenerate')}}</v-btn></div>
   <p class="text-caption">{{t('routingRules.aiHint')}}</p>
   <v-btn v-if="!models.length" variant="text" size="small" to="/settings/llm">{{t('internetMetadata.manageModels')}}</v-btn>
   <v-alert v-if="error" type="error" density="compact">{{error}}</v-alert>
   <div v-if="draft" class="routing-ai-draft" data-testid="routing-ai-draft"><code>{{draft.template}}</code><p>{{draft.explanation}}</p><v-btn size="small" variant="tonal" @click="emit('apply',draft.template)">{{t('routingRules.aiApply')}}</v-btn></div>
  </div>
 </section>
</template>
<style scoped>
.routing-ai-body{display:grid;gap:10px;padding:12px;background:rgba(var(--v-theme-on-surface),.035);border-radius:6px}.routing-ai-actions{display:flex;gap:12px;align-items:center}.routing-ai-actions>.v-select{flex:1;min-width:0}.routing-ai-draft{display:grid;gap:8px;font-size:13px}.routing-ai-draft code{overflow-wrap:anywhere}.routing-ai-draft .v-btn{justify-self:start}@media(max-width:600px){.routing-ai-actions{flex-direction:column;align-items:stretch}}
</style>
