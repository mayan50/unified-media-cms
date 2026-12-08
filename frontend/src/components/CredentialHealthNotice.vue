<script setup lang="ts">
import {ref,watch,onUnmounted} from 'vue'
import {useRoute} from 'vue-router'
import {useI18n} from 'vue-i18n'
import api from '@/api'
const {t}=useI18n(),route=useRoute()
interface Health {available:boolean;code:string;unreadable:number;keyFileMissing:boolean}
const health=ref<Health|null>(null)
let generation=0
async function refresh() {
 const request=++generation
 try {
  const {data}=await api.get<Health>('/settings/credentials/status')
  if(request===generation && typeof data?.available==='boolean')health.value=data
 } catch { /* A status read must never block unrelated settings or library pages. */ }
}
watch(()=>route.path,()=>{void refresh()},{immediate:true})
onUnmounted(()=>{++generation})
</script>
<template>
 <v-alert v-if="health && health.code!=='INITIALIZING' && (!health.available || health.keyFileMissing)" type="warning" variant="tonal" class="mb-4" data-test="credential-health-notice">
  {{t(health.available?'credentialHealth.fileMissingWhileRunning':'credentialHealth.unavailable')}}
  <div class="text-body-2 mt-1">{{t('credentialHealth.recovery')}}</div>
  <v-btn variant="text" size="small" @click="refresh">{{t('common.refresh')}}</v-btn>
 </v-alert>
</template>
