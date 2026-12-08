<script setup lang="ts">
import {useI18n} from 'vue-i18n'
import {computed,onMounted,onBeforeUnmount,ref} from 'vue'
import type {InternetSupplementPolicy} from '@/api/endpoints'
import {getInternetSettings,type InternetSettings,type SearchProvider} from '@/api/internetMetadata'
import SourcePriorityCards from './SourcePriorityCards.vue'
import WebSearchConfigurationDialog from './WebSearchConfigurationDialog.vue'
const props=defineProps<{modelValue:InternetSupplementPolicy;disabled?:boolean}>()
const emit=defineEmits<{'update:modelValue':[value:InternetSupplementPolicy]}>()
const {t}=useI18n()
const settings=ref<InternetSettings|null>(null),loading=ref(false),failed=ref(false)
const configuring=ref<SearchProvider|null>(null)
let alive=true
const modelSelected=computed(()=>!!(settings.value?.configuration.modelSelection||settings.value?.configuration.modelId))
const selectedProviders=computed(()=>settings.value?.configuration.providers.filter(item=>item.enabled).map(item=>item.providerId)??[])
const selectionReady=computed(()=>modelSelected.value&&selectedProviders.value.length>0&&selectedProviders.value.every(id=>settings.value?.providers.some(p=>p.id===id&&p.available&&(p.configured??p.keyConfigured))))
function providerStatus(provider:SearchProvider){
 if(!provider.available)return t('organizerInternet.notLoaded')
 if(!(provider.configured??provider.keyConfigured))return t('organizerInternet.needsConfiguration')
 return t(selectedProviders.value.includes(provider.id)?'organizerInternet.selected':'organizerInternet.notSelected')
}
const providerCards=computed(()=>settings.value?.providers.map(provider=>({id:provider.id,name:provider.name,enabled:selectedProviders.value.includes(provider.id),status:providerStatus(provider),warning:!provider.available||!(provider.configured??provider.keyConfigured),configurationDisabled:!provider.available}))??[])
async function load(){
 loading.value=true;failed.value=false
 try{
  const {data}=await getInternetSettings()
  if(!data.configuration||!Array.isArray(data.configuration.providers)||!Array.isArray(data.providers))throw new Error('Invalid settings')
  if(alive)settings.value=data
 }catch{if(alive)failed.value=true}finally{if(alive)loading.value=false}
}
onMounted(load)
onBeforeUnmount(()=>{alive=false})
function toggle(value:unknown){emit('update:modelValue',{...props.modelValue,enabled:!!value})}
</script>
<template>
  <div class="internet-options">
    <div class="internet-options-heading"><v-switch :model-value="modelValue.enabled" :disabled="disabled" :label="t('organizerInternet.enabled')" color="primary" hide-details density="compact" @update:model-value="toggle"/><v-btn variant="text" size="small" prepend-icon="mdi-cog-outline" to="/settings/organizer#internet">{{t('organizerInternet.configure')}}</v-btn></div>
    <p class="text-caption text-medium-emphasis">{{t('organizerInternet.hint')}}</p>
    <v-progress-linear v-if="loading" indeterminate class="mt-3"/>
    <div v-else-if="failed" class="internet-load-error text-caption" role="status">{{t('organizerInternet.loadFailed')}}<v-btn variant="text" size="small" @click="load">{{t('common.retry')}}</v-btn></div>
    <div v-else-if="settings" class="internet-service-status">
      <h3>{{t('organizerInternet.services')}}</h3>
      <SourcePriorityCards class="internet-services" :items="providerCards" selection-read-only :sortable="false" :disabled="disabled" @configure="id=>configuring=settings?.providers.find(provider=>provider.id===id)??null"/>
      <p v-if="!settings.providers.length" class="text-caption text-medium-emphasis">{{t('organizerInternet.noServices')}}</p>
      <p class="text-caption" :class="modelValue.enabled&&!selectionReady?'text-warning':'text-medium-emphasis'" role="status">
        <template v-if="selectionReady">{{t('organizerInternet.selectionReady')}}</template>
        <template v-else>{{!modelSelected?t('organizerInternet.noModel'):''}} {{!selectedProviders.length?t('organizerInternet.noSelection'):''}}<template v-if="modelSelected&&selectedProviders.length">{{t('organizerInternet.selectedUnavailable')}}</template></template>
      </p>
    </div>
  </div>
  <WebSearchConfigurationDialog v-model="configuring" @updated="load"/>
</template>
<style scoped>.internet-options-heading{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px 12px;margin-top:12px}.internet-options-heading :deep(.v-switch){flex:0 1 auto}.internet-options p{line-height:1.7}.internet-service-status{margin-top:24px}.internet-service-status h3{font-size:15px;line-height:1.5;font-weight:600;margin:0 0 12px}.internet-services{margin:8px 0 12px}.internet-load-error{display:flex;align-items:center;flex-wrap:wrap;gap:8px;margin-top:12px}</style>
