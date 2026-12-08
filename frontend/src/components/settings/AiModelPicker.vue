<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '@/api'
const props=defineProps<{modelValue:string;label:string;disabled?:boolean;emptyLabel?:string;inheritLabel?:string;inherited?:boolean}>()
const emit=defineEmits<{'update:modelValue':[value:string];inherit:[]}>()
const {t}=useI18n()
const items=ref<{value:string;title:string}[]>([]),loading=ref(false),error=ref(false)
const inheritValue='__inherit__'
const choices=computed(()=>[
  ...(props.inheritLabel?[{value:inheritValue,title:props.inheritLabel}]:[]),
  ...(props.emptyLabel?[{value:'',title:props.emptyLabel}]:[]),...items.value,
  ...(props.modelValue&&!items.value.some(item=>item.value===props.modelValue)?[{value:props.modelValue,title:t(loading.value?'common.loading':'scopedConfiguration.unavailableTitle')}]:[]),
])
const selected=computed(()=>props.inherited?inheritValue:(props.modelValue||(props.emptyLabel?'':null)))
const effective=computed(()=>props.modelValue?(items.value.find(item=>item.value===props.modelValue)?.title??t('scopedConfiguration.unavailableModel')):(props.emptyLabel??''))
function change(value:string|null){if(value===inheritValue)emit('inherit');else emit('update:modelValue',value??'')}
async function load(){loading.value=true;error.value=false
  try{const {data}=await api.get<{services:{id:string;name:string;models:{name:string;modelKey:string}[];modelCatalog?:{models:string[]}|null}[]}>('/ai')
    items.value=data.services.flatMap(service=>[...new Set([...(service.modelCatalog?.models??[]),...(service.models??[]).map(model=>model.modelKey)])].map(key=>({value:service.id+'/'+key,title:service.name+' / '+((service.models??[]).find(model=>model.modelKey===key)?.name||key)})))
  }catch{error.value=true}finally{loading.value=false}
}
onMounted(load)
</script>
<template>
  <v-autocomplete :model-value="selected" :items="choices" :label="label" :loading="loading" :disabled="disabled" variant="outlined" density="comfortable" :clearable="!inherited&&!!modelValue" hide-details @update:model-value="change"/>
  <p v-if="inherited&&!loading&&!error" class="model-effective">{{t('scopedConfiguration.effective',{value:effective})}}</p>
  <p v-else-if="modelValue&&!loading&&!error&&!items.some(item=>item.value===modelValue)" class="text-caption text-warning mt-2">{{t('scopedConfiguration.unavailableModel')}}</p>
  <p v-if="error" class="text-caption text-error mt-2">{{t('aiAnalysis.catalogFailed')}} <v-btn variant="text" size="small" @click="load">{{t('common.retry')}}</v-btn></p>
  <p v-else-if="!loading&&!items.length" class="text-caption text-medium-emphasis mt-2">{{t('aiAnalysis.noModels')}} <router-link to="/settings/llm">{{t('organizer.modelSettings')}}</router-link></p>
</template>
<style scoped>
.model-effective{font-size:12px;line-height:1.6;margin:6px 0 0;color:rgb(var(--v-theme-on-surface-variant));overflow-wrap:anywhere}
</style>
