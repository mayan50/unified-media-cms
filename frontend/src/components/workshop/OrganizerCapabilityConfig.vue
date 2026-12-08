<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import api from '@/api'
import CoverBackgroundPicker from '@/components/settings/CoverBackgroundPicker.vue'
import CoverStyleFields from '@/components/settings/CoverStyleFields.vue'
import type { CoverStyleOptions } from '@/api/types'
import PluginConfigurationDialog from '@/components/settings/PluginConfigurationDialog.vue'
import type {PluginConfigurationTarget} from '@/components/settings/pluginConfigurationEditors'
const props=defineProps<{plugin:string;type:string;enabled:boolean;endpoint?:string;sourcePriority?:number;configurationTarget?:PluginConfigurationTarget}>()
const emit=defineEmits<{change:[value:Record<string,string|number|boolean>];valid:[value:boolean];updated:[]}>()
type Field={key:string;label:string;type:string;options:string[]}
const {t}=useI18n(),open=ref(false),mode=ref('inherit'),loading=ref(false),error=ref(false)
const fields=ref<Field[]>([]),globalValues=ref<Record<string,string|number|boolean>>({}),overrides=ref<Record<string,string|number|boolean>>({})
const globalConfiguration=ref<PluginConfigurationTarget|null>(null)
const coverOptions=computed<CoverStyleOptions>(()=>{
  const values={...globalValues.value,...overrides.value}
  return {layout:String(values.coverLayout??'CLASSIC') as CoverStyleOptions['layout'],palette:String(values.coverPalette??'INK') as CoverStyleOptions['palette'],
    backgroundId:String(values.coverBackgroundId??'')||null,
    titleFont:(values.coverTitleFont||null) as CoverStyleOptions['titleFont'],authorFont:(values.coverAuthorFont||null) as CoverStyleOptions['authorFont'],
    composition:(values.coverComposition||null) as CoverStyleOptions['composition'],decoration:(values.coverDecoration||null) as CoverStyleOptions['decoration']}
})
function changeCover(value:CoverStyleOptions){
  const previous=coverOptions.value
  const changed={...overrides.value}
  for(const [key,field] of [['layout','coverLayout'],['palette','coverPalette'],['backgroundId','coverBackgroundId'],['composition','coverComposition'],['decoration','coverDecoration'],['titleFont','coverTitleFont'],['authorFont','coverAuthorFont']] as const) {
    if((value[key]??'')!==(previous[key]??''))changed[field]=value[key]??''
  }
  overrides.value=changed;publish()
}
function configureGlobal(){globalConfiguration.value=props.configurationTarget??{pluginId:props.plugin,nodeType:props.type}}
async function refreshGlobal(){await load();emit('updated')}
function validOverrides(){return Object.entries(overrides.value).every(([key,value])=>{
  const field=fields.value.find(item=>item.key===key)
  if(!field) return false
  if(field.type==='number') return typeof value==='number'&&Number.isSafeInteger(value)&&(key==='sourcePriority'?value>=-1000&&value<=1000:value>0)
  if(field.type==='toggle') return typeof value==='boolean'
  if(field.type==='select') return typeof value==='string'&&field.options.includes(value)
  return typeof value==='string'&&value.length<=8192&&!value.includes('\0')
})}
function publish(){emit('change',mode.value==='inherit'?{}:{...overrides.value});emit('valid',mode.value==='inherit'||(!error.value&&!loading.value&&validOverrides()))}
watch(()=>props.enabled,publish)
watch(()=>props.sourcePriority,value=>{if(value!==undefined)globalValues.value.sourcePriority=value})
watch(mode,()=>{if(mode.value==='inherit') overrides.value={};publish()})
async function load(){
  loading.value=true;error.value=false;publish()
  try {
    const response=(await api.get<{fields:Field[];values:Record<string,string|number|boolean>}>(props.endpoint??`/plugins/${props.plugin}/nodes/${props.type}/configuration`)).data
    fields.value=response.fields.filter(field=>field.key!=='provider');globalValues.value=response.values
    if(props.sourcePriority!==undefined) globalValues.value.sourcePriority=props.sourcePriority
  }catch{error.value=true}finally{loading.value=false;publish()}
}
async function show(){open.value=true;await load()}
function change(field:Field,value:unknown){
  const next=field.type==='number'?Number(value):field.type==='toggle'?Boolean(value):String(value??'')
  overrides.value={...overrides.value,[field.key]:next};publish()
}
</script>
<template>
  <div class="d-flex align-center ga-2 flex-wrap">
    <v-chip v-if="mode !== 'inherit'" size="x-small" color="primary" variant="tonal">{{ t('organizer.customCapability') }}</v-chip>
    <v-btn size="small" variant="text" prepend-icon="mdi-cog-outline" @click="show">{{ t('coverStyle.configure') }}</v-btn>
  </div>
  <v-dialog v-model="open" :max-width="configurationTarget?.configurationEditor==='cover-style'?860:620">
    <v-card rounded="lg">
      <v-card-title>{{ t('organizer.capabilityConfig') }}</v-card-title>
      <v-card-text>
        <p class="text-body-2 mb-4">{{ t('organizer.capabilityConfigHint') }}</p>
        <v-btn size="small" variant="text" @click="configureGlobal">{{t('organizer.globalSettings')}}</v-btn>
        <v-alert v-if="mode==='custom'&&!loading&&!error&&!validOverrides()" type="warning" variant="tonal">{{ t('organizer.invalidCapabilityConfig') }}</v-alert>
        <v-radio-group v-model="mode" inline><v-radio value="inherit" :label="t('organizer.inheritCapability')"/><v-radio value="custom" :label="t('organizer.customCapability')"/></v-radio-group>
        <v-progress-linear v-if="loading" indeterminate/>
        <v-alert v-if="error" type="warning" variant="tonal">{{ t('nodeDefaults.loadFailed') }}<v-btn variant="text" @click="load">{{ t('common.refresh') }}</v-btn></v-alert>
        <template v-if="!loading&&!error">
          <CoverStyleFields v-if="configurationTarget?.configurationEditor==='cover-style'" :model-value="coverOptions" :disabled="mode==='inherit'" @update:model-value="changeCover" />
          <template v-else><div v-for="field in fields" :key="field.key" class="mb-4">
            <CoverBackgroundPicker v-if="field.type==='background'||(configurationTarget?.configurationEditor==='cover-style'&&field.key==='coverBackgroundId')" :model-value="String(overrides[field.key]??globalValues[field.key]??'') || null" :disabled="mode==='inherit'" @update:model-value="value => change(field,value ?? '')" />
            <v-switch v-else-if="field.type==='toggle'" :model-value="Boolean(overrides[field.key]??globalValues[field.key])" :label="field.label" :disabled="mode==='inherit'" hide-details @update:model-value="change(field,$event)"/>
            <v-select v-else-if="field.type==='select'" :model-value="String(overrides[field.key]??globalValues[field.key]??'')" :items="field.options.map(value=>({value,title:configurationTarget?.configurationEditor==='cover-style'?t(`coverStyle.${value}`):value}))" :label="field.label" :disabled="mode==='inherit'" variant="outlined" hide-details @update:model-value="change(field,$event)"/>
            <v-text-field v-else :model-value="String(overrides[field.key]??globalValues[field.key]??'')" :type="field.type==='number'?'number':'text'" :label="field.label" :disabled="mode==='inherit'" variant="outlined" hide-details @update:model-value="change(field,$event)"/>
          </div></template>
        </template>
      </v-card-text>
      <v-card-actions><v-spacer/><v-btn @click="open=false">{{ t('coverStyle.close') }}</v-btn></v-card-actions>
    </v-card>
  </v-dialog>
  <PluginConfigurationDialog v-model="globalConfiguration" @updated="refreshGlobal"/>
</template>
