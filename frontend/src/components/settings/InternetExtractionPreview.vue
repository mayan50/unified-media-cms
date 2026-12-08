<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { testInternetExtraction, type InternetConfiguration, type ExtractionOutcome, type ExtractionCandidate } from '../../api/internetMetadata'
import { extractApiError, internetExtractionErrorKey } from '../../utils/apiError'
const props=defineProps<{ configuration: InternetConfiguration; ready: boolean; disabled: boolean; providerNames: Record<string,string> }>()
const emit=defineEmits<{busy:[boolean]}>()
const {t}=useI18n()
const title=ref(''),author=ref(''),busy=ref(false),confirm=ref(false),error=ref(''),errorDetails=ref(''),result=ref<ExtractionOutcome|null>(null)
const failedAttempts=ref<ExtractionOutcome['attempts']>([])
const canExtract=computed(()=>!props.disabled&&!busy.value&&props.ready&&!!props.configuration.modelSelection&&!!title.value.trim())
watch([title,author,()=>JSON.stringify(props.configuration)],()=>{result.value=null;error.value='';errorDetails.value='';failedAttempts.value=[]})
const candidates=computed(()=>result.value?.extraction.alternatives.length ? result.value.extraction.alternatives : result.value?.extraction.candidates??[])
const usage=computed(()=>result.value&&'totalUsage' in result.value?result.value.totalUsage:result.value?.extraction.usage)
function fieldLabel(key:string){return t('internetExtraction.fields.'+key)}
function valueText(value:string|string[]){return Array.isArray(value)?value.join('、'):value}
function proofs(candidate:ExtractionCandidate){return Object.entries(candidate.fields).flatMap(([field,finding])=>finding.evidence.map(e=>({field,...e})))}
async function extract(){
  confirm.value=false
  if(!canExtract.value)return
  busy.value=true;emit('busy',true);error.value='';errorDetails.value='';result.value=null;failedAttempts.value=[]
  try{result.value=(await testInternetExtraction(title.value.trim(),author.value.trim(),props.configuration)).data}
  catch(e:unknown){
    const info=extractApiError(e,t('internetExtraction.failed'))
    const key=internetExtractionErrorKey(info.code)
    error.value=key?t(key):info.message
    if(e&&typeof e==='object'&&'response' in e){
      const response=e.response as {data?:{attempts?:ExtractionOutcome['attempts'];diagnostics?:{outputBudget?:unknown;finishReason?:unknown;usage?:{outputTokens?:unknown}}}}
      if(Array.isArray(response.data?.attempts))failedAttempts.value=response.data.attempts
      const d=response.data?.diagnostics,budget=d?.outputBudget,count=d?.usage?.outputTokens
      if(typeof budget==='number'&&Number.isInteger(budget)&&budget>0&&budget<=1_000_000){
        const knownCount=typeof count==='number'&&Number.isSafeInteger(count)&&count>=0?count:t('internetExtraction.unknown')
        const reason=d?.finishReason==='length'?t('internetExtraction.outputEnded'):d?.finishReason==='stop'?t('internetExtraction.completed'):t('internetExtraction.unknown')
        errorDetails.value=t('internetExtraction.diagnostics',{budget,count:knownCount,reason})
      }
    }
  }finally{busy.value=false;emit('busy',false)}
}
</script>
<template>
  <div class="extraction-preview">
    <h3>{{t('internetExtraction.test')}}</h3>
    <p class="text-caption text-medium-emphasis mt-2">{{t('internetExtraction.hint')}}</p>
    <div class="extraction-inputs mt-3">
      <v-text-field v-model="title" :label="t('internetExtraction.bookTitle')" maxlength="250" hide-details :disabled="busy||disabled" @keydown.enter="canExtract&&(confirm=true)"/>
      <v-text-field v-model="author" :label="t('internetExtraction.author')" maxlength="250" hide-details :disabled="busy||disabled" @keydown.enter="canExtract&&(confirm=true)"/>
      <v-btn variant="tonal" :disabled="!canExtract" :loading="busy" @click="confirm=true">{{t('internetExtraction.extract')}}</v-btn>
    </div>
    <p v-if="!configuration.modelSelection" class="text-caption text-medium-emphasis mt-2">{{t('internetExtraction.chooseModel')}}</p>
    <p v-if="error" role="alert" class="text-error mt-3">{{error}}</p>
    <p v-if="errorDetails" class="text-caption text-medium-emphasis mt-2" data-testid="extraction-error-diagnostics">{{errorDetails}}</p>
    <ul v-if="failedAttempts.length" class="mt-2 extraction-attempts"><li v-for="attempt in failedAttempts" :key="attempt.providerId">{{providerNames[attempt.providerId]??attempt.providerId}}：{{t('internetMetadata.status.'+attempt.status,{count:attempt.results})}}</li></ul>
    <div v-if="result" class="extraction-result mt-4" role="status">
      <p :class="result.extraction.status==='MATCHED'?'text-success':'text-medium-emphasis'">{{t('internetExtraction.status.'+result.extraction.status)}}</p>
      <p v-if="result.extraction.omittedSources" class="text-caption text-warning mt-2">{{t('internetExtraction.omitted',{count:result.extraction.omittedSources})}}</p>
      <p v-if="result.extraction.rejectedFields" class="text-caption text-medium-emphasis mt-2">{{t('internetExtraction.rejected',{count:result.extraction.rejectedFields})}}</p>
      <p v-if="result.extraction.conflictingFields.length" class="text-caption text-warning mt-2">{{t('internetExtraction.conflicts',{fields:result.extraction.conflictingFields.map(fieldLabel).join('、')})}}</p>
      <article v-for="(candidate,index) in candidates" :key="index" class="extraction-candidate mt-3">
        <dl><template v-for="(finding,key) in candidate.fields" :key="key"><dt>{{fieldLabel(String(key))}}</dt><dd>{{valueText(finding.value)}}</dd></template></dl>
        <details class="mt-3"><summary>{{t('internetExtraction.evidence')}}</summary><ul><li v-for="(proof,i) in proofs(candidate)" :key="i"><span>{{fieldLabel(proof.field)}} · </span><a :href="proof.url" target="_blank" rel="noopener noreferrer">{{t('internetExtraction.source')}}</a><blockquote>{{proof.quote}}</blockquote></li></ul></details>
      </article>
      <ul class="mt-3 extraction-attempts"><li v-for="attempt in result.attempts" :key="attempt.providerId">{{providerNames[attempt.providerId]??attempt.providerId}}：{{t('internetMetadata.status.'+attempt.status,{count:attempt.results})}}</li></ul>
      <ul v-if="result.providerExtractions?.length" class="mt-2 extraction-attempts"><li v-for="(entry,i) in result.providerExtractions" :key="i">{{entry.providerIds.map(id=>providerNames[id]??id).join(' · ')}}：{{t('internetExtraction.providerStatus.'+entry.extraction.status)}}</li></ul>
      <p v-if="usage?.totalTokens!=null" class="text-caption text-medium-emphasis mt-2">{{t('internetExtraction.usage',{count:usage.totalTokens})}}</p>
    </div>
    <v-dialog v-model="confirm" max-width="450"><v-card><v-card-title>{{t('internetExtraction.test')}}</v-card-title><v-card-text>{{t('internetExtraction.confirm')}}</v-card-text><v-card-actions><v-spacer/><v-btn @click="confirm=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" @click="extract">{{t('internetExtraction.continue')}}</v-btn></v-card-actions></v-card></v-dialog>
  </div>
</template>
<style scoped>
.extraction-preview{margin-top:24px}.extraction-preview h3{font-size:15px;font-weight:600}.extraction-inputs{display:flex;gap:12px;align-items:center}.extraction-inputs :deep(.v-input){flex:1;min-width:0}.extraction-candidate{padding:16px;border:1px solid rgb(var(--v-theme-border-color));border-radius:8px;overflow-wrap:anywhere}.extraction-candidate dl{display:grid;grid-template-columns:90px minmax(0,1fr);gap:8px}.extraction-candidate dt{color:rgb(var(--v-theme-on-surface-variant));font-size:13px}.extraction-candidate dd{margin:0;white-space:pre-wrap}.extraction-candidate ul,.extraction-attempts{padding-inline-start:22px}.extraction-candidate blockquote{white-space:pre-wrap;margin:8px 0 12px;color:rgb(var(--v-theme-on-surface-variant))}.extraction-candidate a{color:rgb(var(--v-theme-primary))}.extraction-candidate summary{cursor:pointer;font-size:13px}@media(max-width:650px){.extraction-inputs{flex-wrap:wrap}.extraction-inputs :deep(.v-input){flex-basis:100%}.extraction-candidate dl{grid-template-columns:65px minmax(0,1fr)}}
</style>
