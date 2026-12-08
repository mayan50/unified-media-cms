<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {cronFieldBounds,parseCronField,serializeCronField,type CronFieldMode} from '@/utils/cronBuilder'
const props=defineProps<{modelValue:string;disabled?:boolean}>()
const emit=defineEmits<{'update:modelValue':[value:string];valid:[value:boolean];close:[]}>()
const {t}=useI18n(),active=ref(0)
const fields=ref(Array.from({length:6},(_,i)=>parseCronField('*',i)))
const malformed=ref(false)
const field=computed(()=>fields.value[active.value]!)
const bounds=computed(()=>cronFieldBounds[active.value]!)
const choices=computed(()=>Array.from({length:bounds.value[1]-bounds.value[0]+1},(_,i)=>i+bounds.value[0]))
const modes=computed<CronFieldMode[]>(()=>['every','range','step','specific',...(active.value===3?['unspecified','last','weekday','lastWeekday'] as const:active.value===5?['unspecified','nth','lastOfWeek'] as const:[]),'custom'])
const output=computed(()=>fields.value.map(serializeCronField))
let emitted='',syncing=false,initial=true
watch(()=>props.modelValue,value=>{
 if(value===emitted){emitted='';return}
 const tokens=value.trim().split(/\s+/);malformed.value=tokens.length!==6
 syncing=true
 if(!malformed.value)fields.value=tokens.map(parseCronField)
 syncing=false
},{immediate:true})
watch(output,tokens=>{
 const valid=!malformed.value&&tokens.every(token=>token!==null);emit('valid',valid)
 if(initial){initial=false;return}
 if(valid&&!syncing){emitted=tokens.join(' ');if(emitted!==props.modelValue)emit('update:modelValue',emitted)}
},{flush:'sync',immediate:true})
watch(malformed,value=>emit('valid',!value&&output.value.every(token=>token!==null)))
function valueLabel(value:number){return active.value===5?t('cronBuilder.weekday'+value):String(value)}
</script>
<template>
 <div class="cron-builder" :aria-label="t('cronBuilder.title')">
  <div class="builder-heading"><span>{{t('cronBuilder.title')}}</span><v-btn icon="mdi-close" size="x-small" variant="text" :aria-label="t('cronBuilder.close')" @click="emit('close')"/></div>
  <p v-if="malformed" class="text-caption text-warning" role="alert">{{t('cronBuilder.sixFields')}}</p>
  <template v-else>
   <v-tabs v-model="active" color="primary" density="compact" show-arrows :aria-label="t('cronBuilder.fields')"><v-tab v-for="index in 6" :key="index" :value="index-1">{{t('cronBuilder.field'+(index-1))}}</v-tab></v-tabs>
   <div class="builder-controls" role="group" :aria-label="t('cronBuilder.field'+active)">
    <v-radio-group v-model="field.mode" class="builder-modes" :aria-label="t('cronBuilder.method')" :disabled="disabled" inline hide-details density="compact">
     <v-radio v-for="mode in modes" :key="mode" :value="mode" :label="mode==='every'?t('cronEveryField',{field:t('cronBuilder.field'+active)}):t('cronBuilder.mode_'+mode)" color="primary"/>
    </v-radio-group>
    <div v-if="field.mode==='range'" class="builder-numbers"><template v-if="active===5"><v-select v-model="field.start" :items="choices.map(value=>({value,title:valueLabel(value)}))" :label="t('cronBuilder.from')" :disabled="disabled" hide-details density="compact" variant="outlined"/><span>—</span><v-select v-model="field.end" :items="choices.map(value=>({value,title:valueLabel(value)}))" :label="t('cronBuilder.to')" :disabled="disabled" hide-details density="compact" variant="outlined"/></template><template v-else><v-text-field v-model.number="field.start" type="number" :min="bounds[0]" :max="bounds[1]" :label="t('cronBuilder.from')" :disabled="disabled" hide-details density="compact" variant="outlined"/><span>—</span><v-text-field v-model.number="field.end" type="number" :min="bounds[0]" :max="bounds[1]" :label="t('cronBuilder.to')" :disabled="disabled" hide-details density="compact" variant="outlined"/></template></div>
    <div v-else-if="field.mode==='step'" class="builder-numbers"><v-text-field v-model.number="field.start" type="number" :min="bounds[0]" :max="bounds[1]" :label="t('cronBuilder.start')" :disabled="disabled" hide-details density="compact" variant="outlined"/><v-text-field v-model.number="field.step" type="number" min="1" :max="bounds[1]-bounds[0]+1" :label="t('cronBuilder.step')" :disabled="disabled" hide-details density="compact" variant="outlined"/></div>
    <div v-else-if="field.mode==='specific'" class="builder-values"><label v-for="value in choices" :key="value"><input v-model="field.values" type="checkbox" :value="value" :disabled="disabled">{{valueLabel(value)}}</label></div>
    <v-text-field v-else-if="field.mode==='weekday'" v-model.number="field.start" type="number" min="1" max="31" :label="t('cronBuilder.day')" :disabled="disabled" hide-details density="compact" variant="outlined"/>
    <div v-else-if="field.mode==='nth'||field.mode==='lastOfWeek'" class="builder-numbers"><v-select v-model="field.start" :items="choices.map(value=>({value,title:valueLabel(value)}))" :label="t('cronBuilder.weekday')" :disabled="disabled" hide-details density="compact" variant="outlined"/><v-text-field v-if="field.mode==='nth'" v-model.number="field.nth" type="number" min="1" max="5" :label="t('cronBuilder.nth')" :disabled="disabled" hide-details density="compact" variant="outlined"/></div>
    <v-text-field v-else-if="field.mode==='custom'" v-model="field.raw" :label="t('cronBuilder.fieldValue')" :disabled="disabled" hide-details density="compact" variant="outlined"/>
    <p v-if="output[active]===null" role="alert" class="text-caption text-error">{{t('cronBuilder.invalid',{min:bounds[0],max:bounds[1]})}}</p>
   </div>
  </template>
 </div>
</template>
<style scoped>
.cron-builder{margin-top:12px;padding:12px;border:1px solid rgba(var(--v-theme-primary),.35);border-radius:10px;background:rgba(var(--v-theme-primary),.035);min-width:0}.builder-heading{display:flex;align-items:center;justify-content:space-between;font-size:13px;font-weight:600;margin-bottom:6px}.builder-controls{display:grid;gap:14px;padding:10px 0 4px;min-width:0}.builder-modes :deep(.v-selection-control-group){flex-wrap:wrap;gap:2px 16px}.builder-modes :deep(.v-selection-control){flex:0 0 auto;min-height:36px;max-width:100%}.builder-modes :deep(.v-label){font-size:13px;opacity:1;white-space:normal}.builder-numbers{display:flex;gap:10px;align-items:center}.builder-numbers>.v-input{flex:1;min-width:0}.builder-values{display:grid;grid-template-columns:repeat(auto-fit,minmax(46px,1fr));gap:4px}.builder-values label{display:flex;align-items:center;gap:5px;min-height:30px;font-size:13px;cursor:pointer}.builder-values input{accent-color:rgb(var(--v-theme-primary));width:16px;height:16px}.cron-builder :deep(.v-tab){min-width:50px;padding:0 12px}
</style>
