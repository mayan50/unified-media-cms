<script setup lang="ts">
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {useI18n} from 'vue-i18n'
import {automaticSchedulePreview} from '@/api/automaticOrganizer'
import {extractApiError} from '@/utils/apiError'
import CronExpressionBuilder from './CronExpressionBuilder.vue'
const props=defineProps<{modelValue:string;timeZone:string;disabled?:boolean}>()
const emit=defineEmits<{'update:modelValue':[value:string];'update:timeZone':[value:string];valid:[value:boolean];preview:[value:string[]]}>()
const {t,locale}=useI18n(),loading=ref(false),error=ref(''),times=ref<string[]>([])
const expanded=ref(false),builderValid=ref(true),previewValid=ref(false)
const zoneItems=computed(()=>{
 const intl=Intl as typeof Intl & {supportedValuesOf?:(key:string)=>string[]}
 const zones=intl.supportedValuesOf?.('timeZone')??['Asia/Shanghai','Asia/Hong_Kong','Asia/Tokyo','Asia/Singapore','Europe/London','Europe/Berlin','America/New_York','America/Los_Angeles','Australia/Sydney']
 return [...new Set(['Asia/Shanghai','UTC',props.timeZone,...zones])].filter(Boolean).map(value=>({value,title:value==='Asia/Shanghai'?t('cronBuilder.shanghai'):value}))
})
watch(()=>previewValid.value&&(!expanded.value||builderValid.value),value=>emit('valid',value),{immediate:true})
function closeBuilder(){expanded.value=false;builderValid.value=true}
let timer:ReturnType<typeof setTimeout>|undefined,controller:AbortController|undefined,generation=0
async function preview(current=++generation){
  if(timer)clearTimeout(timer)
  controller?.abort();controller=new AbortController();loading.value=true;error.value='';times.value=[];emit('preview',[]);previewValid.value=false
  try{
    const {data}=await automaticSchedulePreview(props.modelValue,props.timeZone,controller.signal)
    if(current!==generation)return
    if(!Array.isArray(data.nextRuns)||!data.nextRuns.length)throw new Error()
    times.value=data.nextRuns;previewValid.value=true;emit('preview',times.value)
  }catch(failure){if(current===generation){error.value=extractApiError(failure,t('automatic.cronPreviewFailed')).message;previewValid.value=false}}
  finally{if(current===generation)loading.value=false}
}
watch(()=>[props.modelValue,props.timeZone],()=>{
  const current=++generation;controller?.abort();if(timer)clearTimeout(timer)
  times.value=[];emit('preview',[]);error.value='';previewValid.value=false;loading.value=false
  if(!props.modelValue.trim()||!props.timeZone.trim()){error.value=t('automatic.cronRequired');return}
  loading.value=true;timer=setTimeout(()=>void preview(current),350)
},{immediate:true})
function date(value:string){try{return new Intl.DateTimeFormat(locale.value,{timeZone:props.timeZone,year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false}).format(new Date(value))}catch{return ''}}
onBeforeUnmount(()=>{generation++;controller?.abort();if(timer)clearTimeout(timer);emit('valid',false);emit('preview',[])})
</script>
<template>
 <section class="cron-editor" :aria-label="t('automatic.mode_CRON')">
  <div class="cron-fields"><v-text-field :model-value="modelValue" :label="t('automatic.cronExpression')" :disabled="disabled" maxlength="200" class="cron-expression" variant="outlined" density="comfortable" hide-details @focus="expanded=true" @click="expanded=true" @update:model-value="emit('update:modelValue',String($event??''))"><template #append-inner><v-btn icon="mdi-tune-variant" variant="text" size="x-small" :disabled="disabled" :aria-label="t('cronBuilder.title')" :aria-expanded="expanded" @click.stop="expanded=!expanded"/></template></v-text-field><v-autocomplete :model-value="timeZone" :items="zoneItems" :label="t('automatic.zone')" :disabled="disabled" auto-select-first variant="outlined" density="comfortable" hide-details @update:model-value="emit('update:timeZone',String($event??''))"/></div>
  <CronExpressionBuilder v-if="expanded" :model-value="modelValue" :disabled="disabled" @update:model-value="emit('update:modelValue',$event)" @valid="builderValid=$event" @close="closeBuilder"/>
  <p class="text-caption text-medium-emphasis mt-2">{{t('automatic.cronHint')}}</p>
  <div class="cron-preview" aria-live="polite" :aria-busy="loading">
   <div class="cron-preview-heading"><span class="text-caption font-weight-medium">{{t('automatic.cronNext')}}</span><v-progress-circular v-if="loading" indeterminate size="14" width="2" color="primary"/></div>
   <p v-if="error" role="alert" class="text-caption text-error">{{error}}<v-btn variant="text" size="x-small" :disabled="disabled||loading" @click="preview()">{{t('common.retry')}}</v-btn></p>
   <ol v-else-if="times.length"><li v-for="time in times" :key="time">{{date(time)}}</li></ol>
   <p v-else class="text-caption text-medium-emphasis">{{t('automatic.cronCalculating')}}</p>
  </div>
 </section>
</template>
<style scoped>
.cron-editor {margin-top:16px;min-width:0}.cron-fields {display:grid;grid-template-columns:minmax(0,1.7fr) minmax(0,1fr);gap:12px}.cron-expression :deep(input) {font-family:ui-monospace,SFMono-Regular,monospace;font-size:14px}.cron-preview {margin-top:14px;padding:12px 14px;border:1px solid rgb(var(--v-theme-border-color));border-radius:10px}.cron-preview-heading {display:flex;align-items:center;gap:8px;margin-bottom:6px}.cron-preview ol {margin:0;padding-left:20px;display:grid;grid-template-columns:repeat(2,minmax(0,1fr));column-gap:20px;font-size:12px;line-height:1.9;font-variant-numeric:tabular-nums}.cron-preview li {overflow-wrap:anywhere}@media(max-width:600px){.cron-fields,.cron-preview ol {grid-template-columns:1fr}}
</style>
