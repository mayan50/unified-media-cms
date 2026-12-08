<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
import type {PipelineTask} from '@/api/types'
import {acknowledgeTaskWarnings,getTask} from '@/api/endpoints'
import {useToast} from '@/composables/useToast'
import {extractApiError} from '@/utils/apiError'
import {formatDate} from '@/utils/format'
const props=defineProps<{task:PipelineTask;compact?:boolean;history?:boolean}>()
const emit=defineEmits<{refresh:[]}>()
const {t}=useI18n(),{toast}=useToast(),busy=ref(false)
async function acknowledge(){
  if(busy.value||!props.task.warning?.fingerprint)return
  const observed={taskId:props.task.id,fingerprint:props.task.warning.fingerprint}
  busy.value=true
  try{
    await acknowledgeTaskWarnings([observed])
    toast.success(t('taskWarnings.cleared'));emit('refresh')
  }catch(error){
    const failure=extractApiError(error,t('taskWarnings.failed'))
    let confirmed=false
    if(failure.status===null||failure.status>=500){try{const {data}=await getTask(observed.taskId);confirmed=data.warning?.fingerprint===observed.fingerprint&&!!data.warning.acknowledgedAt}catch{/* Do not replay an uncertain write. */}}
    if(confirmed)toast.success(t('taskWarnings.cleared'));else toast.error(failure.message)
    emit('refresh')
  }
  finally{busy.value=false}
}
</script>
<template>
 <template v-if="task.status==='WARN'&&!task.warning?.acknowledgedAt">
  <v-btn v-if="compact" icon="mdi-check-circle-outline" size="x-small" variant="text" color="warning" :disabled="!task.warning?.fingerprint" :loading="busy" :aria-label="t('taskWarnings.clearOne')" :title="t('taskWarnings.clearOne')" @click.stop="acknowledge"/>
  <v-btn v-else prepend-icon="mdi-check-circle-outline" size="small" variant="text" color="warning" :disabled="!task.warning?.fingerprint" :loading="busy" :aria-label="t('taskWarnings.clearOne')" :title="t('taskWarnings.clearOne')" @click.stop="acknowledge">{{t('taskWarnings.clearOne')}}</v-btn>
 </template>
 <span v-else-if="history&&task.status==='WARN'&&task.warning?.acknowledgedAt" class="warning-history">{{t('taskWarnings.history',{time:formatDate(task.warning.acknowledgedAt,'full')})}}</span>
</template>
<style scoped>.warning-history{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));line-height:1.5}</style>
