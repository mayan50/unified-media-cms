<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {getInternetReview,decideInternetReview,type InternetReview} from '@/api/endpoints'
import {extractApiError,safeApiMessage} from '@/utils/apiError'
const props=defineProps<{taskId:string;assetTitle?:string;embedded?:boolean;disabled?:boolean}>()
const emit=defineEmits<{'resolved':[payload?:{queued?:boolean}];'dispatch-failed':[];'busy':[value:boolean];'close':[]}>()
const {t}=useI18n()
const review=ref<InternetReview|null>(null),loading=ref(false),busy=ref(false),selection=ref<number|null>(null),error=ref('')
const saved=ref(false)
const locked=computed(()=>busy.value||saved.value||!!props.disabled)
function backendErrorMessage(e:unknown){const info=extractApiError(e,'');return safeApiMessage(info.message,info.status,'')||undefined}
function display(value:unknown):string{return Array.isArray(value)?value.map(display).join('、'):typeof value==='string'?value:'—'}
function sourceUrl(value:string):string|undefined{try{const url=new URL(value);return ['https:','http:'].includes(url.protocol)&&!url.username&&!url.password?url.href:undefined}catch{return undefined}}
function hostOf(value:string):string{try{return new URL(value).hostname.replace(/^www\./,'')}catch{return ''}}
const primaryTitle=computed(()=>{
  const existingTitle=review.value?.existing?.title
  if(typeof existingTitle==='string'&&existingTitle.trim())return existingTitle.trim()
  return props.assetTitle?.trim()||''
})
const headline=computed(()=>{
  if(!review.value)return t('internetReview.metadataPending')
  const conflicts=review.value.conflictingFields||[]
  if(conflicts.includes('author')&&!conflicts.includes('title'))return t('internetReview.authorPending')
  if(conflicts.includes('title')&&!conflicts.includes('author'))return t('internetReview.titlePending')
  const allDiffFields=new Set<string>()
  for(const cand of review.value.candidates){
    for(const [field,finding] of Object.entries(cand.fields)){
      if(display(review.value.existing[field])!==display(finding.value))allDiffFields.add(field)
    }
  }
  if(allDiffFields.size===1&&allDiffFields.has('author'))return t('internetReview.authorPending')
  if(allDiffFields.size===1&&allDiffFields.has('title'))return t('internetReview.titlePending')
  return t('internetReview.metadataPending')
})
function visibleFields(candidate:InternetReview['candidates'][number]){
  const existing=review.value?.existing??{}
  const entries=Object.entries(candidate.fields)
  const diffs=entries.filter(([field,finding])=>{
    if(field==='title'&&primaryTitle.value&&display(finding.value)===primaryTitle.value&&!(review.value?.conflictingFields||[]).includes('title'))return false
    return display(existing[field])!==display(finding.value)||(review.value?.conflictingFields||[]).includes(field)
  })
  return diffs.length?diffs:entries
}
function candidateLabel(candidate:InternetReview['candidates'][number],index:number):string{
  const candTitle=display(candidate.fields.title?.value)
  const candAuthor=candidate.fields.author?display(candidate.fields.author.value):''
  if(primaryTitle.value&&candTitle===primaryTitle.value&&candAuthor)return `${t('internetReview.candidateValue')}：${candAuthor}`
  return candTitle!=='—'?candTitle:`#${index+1}`
}
function evidenceEntries(candidate:InternetReview['candidates'][number]){
  const out:{field:string;url?:string;host:string;quote:string}[]=[]
  for(const [field,finding] of Object.entries(candidate.fields)){
    for(const ev of finding.evidence||[]){
      const safe=sourceUrl(ev.url)
      out.push({field,url:safe,host:safe?hostOf(safe):'',quote:ev.quote})
    }
  }
  return out
}
let loadRequest=0
async function load(){
  const req=++loadRequest
  const targetTaskId=props.taskId
  loading.value=true;error.value='';selection.value=null
  try{
    const {data}=await getInternetReview(targetTaskId)
    if(req!==loadRequest||targetTaskId!==props.taskId)return
    review.value=data
  }
  catch(e:unknown){
    if(req!==loadRequest||targetTaskId!==props.taskId)return
    review.value=null;error.value=backendErrorMessage(e)??t('internetReview.loadFailed')
  }
  finally{if(req===loadRequest&&targetTaskId===props.taskId)loading.value=false}
}
async function decide(skip:boolean){
  if(!review.value||locked.value||!skip&&selection.value===null)return
  const targetTaskId=props.taskId
  busy.value=true;emit('busy',true);error.value=''
  try{
    const {data}=await decideInternetReview(targetTaskId,{decisionId:review.value.decisionId,fingerprint:review.value.fingerprint,candidateIndex:skip?null:selection.value,skip})
    if(targetTaskId!==props.taskId)return
    if(data.dispatchAccepted)emit('resolved',{queued:Boolean(data.queued)})
    else{saved.value=true;error.value=t('internetReview.resumeFailed');emit('dispatch-failed')}
  }catch(e:unknown){
    if(targetTaskId!==props.taskId)return
    // A write timeout does not prove rollback. Do not replay the selection automatically.
    const status=(e as {response?:{status?:number}}).response?.status
    if(status===undefined||status>=500){saved.value=true;if(status===503)emit('dispatch-failed')}
    error.value=status===503?t('internetReview.resumeFailed'):backendErrorMessage(e)??t('internetReview.saveFailed')
  }finally{if(targetTaskId===props.taskId){busy.value=false;emit('busy',false)}}
}
watch(()=>props.taskId,(id)=>{
  ++loadRequest
  review.value=null;error.value='';selection.value=null;saved.value=false;busy.value=false
  if(id)void load()
},{immediate:true})
</script>
<template>
  <component :is="embedded ? 'div' : 'v-card'" class="internet-review-panel" :class="{ 'internet-review-embedded': embedded }" data-test="internet-review-panel">
    <div :class="embedded ? '' : 'v-card-text'">
      <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-2"/>
      <v-alert v-if="error" type="error" variant="tonal" density="compact" class="mb-3" role="alert">{{error}}</v-alert>
      <v-btn v-if="!review&&!loading" variant="text" size="small" @click="load">{{t('common.retry')}}</v-btn>
      <template v-if="review">
        <div class="review-head">
          <div class="review-head-main">
            <span class="review-headline" data-testid="internet-review-headline">{{ headline }}</span>
            <span v-if="primaryTitle && !embedded" class="review-work-title">「{{ primaryTitle }}」</span>
          </div>
          <p class="review-subhint">{{ t('internetReview.hint') }}</p>
        </div>
        <v-radio-group v-model="selection" :disabled="locked" hide-details class="review-radio-group">
          <div v-for="(candidate,index) in review.candidates" :key="index" class="review-candidate" :class="{ selected: selection === index }">
            <v-radio :value="index" :label="candidateLabel(candidate, index)" density="compact" class="review-radio" />
            <div class="review-diff-list">
              <div v-for="[field,finding] in visibleFields(candidate)" :key="field" class="review-diff-row">
                <span class="review-diff-field">{{ t('internetReview.fields.'+field) }}</span>
                <div class="review-diff-values">
                  <span v-if="review.existing[field]!==undefined && display(review.existing[field])!==display(finding.value)" class="review-val-existing">
                    {{ t('internetReview.existingValue') }}：{{ display(review.existing[field]) }}
                  </span>
                  <v-icon v-if="review.existing[field]!==undefined && display(review.existing[field])!==display(finding.value)" icon="mdi-arrow-right" size="13" class="review-val-arrow" />
                  <span class="review-val-candidate" :class="{ conflict: review.conflictingFields.includes(field) }">
                    {{ display(finding.value) }}
                  </span>
                </div>
              </div>
            </div>
            <details v-if="evidenceEntries(candidate).length" class="review-evidence-details">
              <summary>{{ t('internetReview.evidenceCount', { count: evidenceEntries(candidate).length }) }}</summary>
              <div class="review-evidence-scroll">
                <div v-for="(ev,n) in evidenceEntries(candidate)" :key="n" class="review-evidence-item">
                  <a v-if="ev.url" :href="ev.url" target="_blank" rel="noopener noreferrer">{{ ev.host || ev.url }}</a>
                  <blockquote v-if="ev.quote">{{ ev.quote }}</blockquote>
                </div>
              </div>
            </details>
          </div>
        </v-radio-group>
      </template>
    </div>
    <div v-if="review || !embedded" :class="embedded ? 'review-actions-bar' : 'v-card-actions review-actions-bar'">
      <v-btn v-if="review" color="primary" variant="flat" size="small" :disabled="selection===null||locked" :loading="busy" data-testid="internet-review-adopt" @click="decide(false)">{{t('internetReview.adopt')}}</v-btn>
      <v-btn v-if="review" variant="tonal" size="small" :disabled="locked" data-testid="internet-review-skip" @click="decide(true)">{{t('internetReview.skip')}}</v-btn>
      <v-btn v-if="!embedded" variant="text" size="small" :disabled="locked" @click="emit('close')">{{t('common.close')}}</v-btn>
    </div>
  </component>
</template>
<style scoped>
.review-head{margin-bottom:10px}
.review-head-main{display:flex;align-items:baseline;gap:8px;flex-wrap:wrap}
.review-headline{font-size:15px;font-weight:650;color:rgb(var(--v-theme-on-surface))}
.review-work-title{font-size:13px;color:rgb(var(--v-theme-on-surface-variant))}
.review-subhint{margin:2px 0 0;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.review-radio-group :deep(.v-selection-control-group){gap:8px}
.review-candidate{min-width:0;padding:10px 12px;border:1px solid rgb(var(--v-theme-border-color));border-radius:10px;background:rgba(var(--v-theme-on-surface),.02);transition:border-color .15s,background .15s}
.review-candidate.selected{border-color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.05)}
.review-radio{margin-bottom:4px}
.review-radio :deep(.v-label){font-weight:600;font-size:13.5px;opacity:1}
.review-diff-list{display:flex;flex-direction:column;gap:6px;padding-left:28px}
.review-diff-row{display:flex;align-items:baseline;gap:8px;flex-wrap:wrap;font-size:13px;line-height:1.5}
.review-diff-field{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));min-width:36px;flex-shrink:0}
.review-diff-values{display:flex;align-items:center;gap:6px;flex-wrap:wrap;min-width:0;flex:1;overflow-wrap:anywhere}
.review-val-existing{font-size:12.5px;color:rgb(var(--v-theme-on-surface-variant));background:rgba(var(--v-theme-on-surface),.06);padding:1px 7px;border-radius:6px}
.review-val-arrow{color:rgb(var(--v-theme-on-surface-variant));opacity:.7;flex-shrink:0}
.review-val-candidate{font-weight:600;color:rgb(var(--v-theme-on-surface));background:rgba(var(--v-theme-primary),.12);padding:1px 7px;border-radius:6px}
.review-val-candidate.conflict{background:rgba(var(--v-theme-warning),.16);color:rgb(var(--v-theme-on-surface))}
.review-evidence-details{margin-top:8px;padding-left:28px}
.review-evidence-details summary{cursor:pointer;font-size:12px;color:rgb(var(--v-theme-primary));user-select:none}
.review-evidence-scroll{margin-top:6px;max-height:200px;overflow-y:auto;display:flex;flex-direction:column;gap:6px;padding-right:4px}
.review-evidence-item{font-size:12px;line-height:1.5}
.review-evidence-item a{color:rgb(var(--v-theme-primary));word-break:break-all}
.review-evidence-item blockquote{margin:3px 0 0;padding:4px 8px;border-left:2px solid rgb(var(--v-theme-border-color));color:rgb(var(--v-theme-on-surface-variant));overflow-wrap:anywhere}
.review-actions-bar{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-top:12px;padding-top:10px;border-top:1px solid rgb(var(--v-theme-border-color))}
@media(max-width:600px){
  .review-diff-list,.review-evidence-details{padding-left:4px}
  .review-actions-bar .v-btn{flex:1 1 auto}
}
</style>
