<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import api from '@/api'
import { metadataSourceCodeKey } from '@/utils/apiError'
const props=defineProps<{endpoint:string;revision:string;disabled?:boolean;cookieConfigured?:boolean;draft?:unknown}>()
const emit=defineEmits<{busy:[value:boolean]}>()
type Result={succeeded:boolean;code:string;checkLevel:string;checkedAt:string;cookieStatus?:string}
const {t}=useI18n(), checking=ref(false),result=ref<Result|null>(null),error=ref('')
let generation=0
watch(()=>props.revision,()=>{generation++;result.value=null;error.value=''})
watch(checking,value=>emit('busy',value))
const message=computed(()=>{
  if(!result.value) return ''
  const observation=result.value
  if(observation.code==='COOKIE_UNVERIFIED'||observation.cookieStatus==='UNKNOWN'&&observation.succeeded) return t('nodeDefaults.cookieUnverified')
  if(observation.succeeded) return t('nodeDefaults.checkSuccess')
  if(observation.code==='COOKIE_INVALID') return t('nodeDefaults.cookieUnusable')
  const key=metadataSourceCodeKey(observation.code)
  return t(key || (observation.code==='CONFIGURATION_ERROR'?'settingsFeedback.invalidConnection':observation.code==='CHECK_UNSUPPORTED'?'nodeDefaults.checkUnsupported':'nodeDefaults.checkFailed'))
})
async function check() {
  result.value=null;error.value='';const current=++generation;checking.value=true
  try {
    const response=(await api.post<Result>(props.endpoint,props.draft,{timeout:75000})).data
    if(current===generation) result.value=response
  } catch {if(current===generation) error.value=t('nodeDefaults.checkFailed')}
  finally {checking.value=false}
}
</script>
<template>
  <section class="mb-4">
    <v-btn variant="tonal" prepend-icon="mdi-connection" :loading="checking" :disabled="disabled || checking" @click="check()">{{ t('nodeDefaults.checkConnection') }}</v-btn>
    <v-alert v-if="result || error" :type="result?.succeeded&&result.cookieStatus!=='UNKNOWN'?'success':'warning'" variant="tonal" class="mt-3" role="status">
      <div>{{ error || message }}</div>
    </v-alert>
  </section>
</template>
