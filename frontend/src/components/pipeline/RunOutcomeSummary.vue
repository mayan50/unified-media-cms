<script setup lang="ts">
import {computed} from 'vue'
import {useI18n} from 'vue-i18n'
import {getTaskStatusConfig} from '@/constants/status'
import {completedFileCount,outcomeCounts} from '@/utils/taskReminders'
const props=defineProps<{counts:Record<string,number>;interactive?:boolean;compact?:boolean}>()
const emit=defineEmits<{select:[status:string]}>(),{t,te}=useI18n()
const entries=computed(()=>Object.entries(outcomeCounts(props.counts)).filter(([,count])=>Number.isFinite(count)&&count>0).map(([status,count])=>{
 const config=getTaskStatusConfig(status)
 return {status,count,...config,label:config.label!==status?config.label:te('run.status.'+status)?t('run.status.'+status):status}
}))
const total=computed(()=>entries.value.reduce((sum,item)=>sum+item.count,0))
const completed=computed(()=>completedFileCount(props.counts))
</script>
<template>
 <section class="outcome-summary" :class="{compact}" :aria-label="t('recordExperience.results')">
  <div class="outcome-heading"><span>{{t('recordExperience.results')}}</span><strong>{{t('recordExperience.files',{count:total})}}</strong></div>
  <p v-if="total" class="outcome-completed" data-testid="completed-file-count">{{t('recordExperience.completedFiles',{count:completed,total})}}</p>
  <div v-if="total" class="outcome-bar" aria-hidden="true"><span v-for="item in entries" :key="item.status" :style="{flex:item.count,background:item.color}"/></div>
  <div class="outcome-legend"><component :is="interactive?'button':'span'" v-for="item in entries" :key="item.status" :type="interactive?'button':undefined" :class="{clickable:interactive}" @click="interactive && ($event.stopPropagation(), emit('select', item.status))"><i :style="{background:item.color}"/>{{item.label}} <b>{{item.count}}</b></component></div>
 </section>
</template>
<style scoped>
.outcome-completed{margin:0 0 8px;font-size:13px;font-weight:600;color:rgb(var(--v-theme-on-surface))}.compact .outcome-completed{font-size:12px;margin-bottom:6px}
.outcome-summary{margin:18px 0;min-width:0}.outcome-heading{display:flex;justify-content:space-between;gap:12px;align-items:baseline;font-size:13px;color:rgb(var(--v-theme-on-surface-variant));margin-bottom:10px}.outcome-heading strong{font-size:14px;font-weight:600;color:rgb(var(--v-theme-on-surface))}.outcome-bar{display:flex;gap:3px;height:7px;overflow:hidden;border-radius:4px;background:rgba(var(--v-theme-on-surface),.06)}.outcome-bar span{min-width:3px}.outcome-legend{display:flex;flex-wrap:wrap;gap:8px 18px;margin-top:10px}.outcome-legend>span,.outcome-legend>button{display:inline-flex;gap:6px;align-items:center;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));background:none;border:0}.outcome-legend i{width:6px;height:6px;border-radius:50%}.outcome-legend b{color:rgb(var(--v-theme-on-surface));font-weight:600}.clickable{cursor:pointer;padding:3px 0}.clickable:hover{color:rgb(var(--v-theme-primary))}.clickable:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:4px}.compact{margin:14px 0 0}.compact .outcome-heading{font-size:11px;margin-bottom:7px}.compact .outcome-heading strong{font-size:12px}.compact .outcome-bar{height:4px}.compact .outcome-legend{gap:6px 12px;margin-top:7px}
</style>
