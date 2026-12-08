<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import api from '@/api'
import { extractApiError, pluginCredentialErrorKey } from '@/utils/apiError'
import ConnectivityCheck from './ConnectivityCheck.vue'
import SettingsSaveBar from './SettingsSaveBar.vue'
import AiModelPicker from './AiModelPicker.vue'
import PluginConfigurationFields,{type SecretState,type SecretUpdate} from './PluginConfigurationFields.vue'
import {useToast} from '@/composables/useToast'
import ScopedConfigurationFields,{type ConfigurationScope} from './ScopedConfigurationFields.vue'
import MetadataSourcePreview from './MetadataSourcePreview.vue'
import type {ScrapeSearchField} from '@/api/types'
const props=defineProps<{ pluginId: string; typeId: string; label?:string }>()
const emit=defineEmits<{ busy: [value: boolean] }>()
type Value=string|number|boolean|string[]
type Field={key:string;label:string;type:string;options:string[]}
type View={fields:Field[];values:Record<string,Value>;overriddenFields:string[];scopes?:ConfigurationScope[];secrets?:SecretState[];required?:string[];connectionCheckSupported?:boolean;searchFields?:ScrapeSearchField[];cookie:{supported:boolean;configured:boolean;error:boolean;required?:boolean}}
const searchFields=ref<ScrapeSearchField[]>([]),previewing=ref(false)
const scopes=ref<ConfigurationScope[]>([])
const extraSecrets=ref<SecretState[]>([]),secretUpdates=ref<Record<string,SecretUpdate>>({})
const sourceCheckSupported=ref(false)
const baselineValues=ref('')
const dirty=computed(()=>JSON.stringify(values.value)!==baselineValues.value||cookieAction.value!=='KEEP'||Object.values(secretUpdates.value).some(v=>v.action!=='KEEP'))
const draftCheck=computed(()=>({values:values.value,cookieUpdate:cookie.value.supported?{action:cookieAction.value,value:cookieAction.value==='REPLACE'?cookieValue.value:null}:null,secretUpdates:secretUpdates.value}))
function updateSecret(key:string,update:SecretUpdate){secretUpdates.value[key]=update;clearCheck();saved.value=false}
const {t,te}=useI18n()
function optionLabel(value:string){return te('aiAnalysis.fields.'+value)?t('aiAnalysis.fields.'+value):value}
const fields=ref<Field[]>([]), values=ref<Record<string,Value>>({}), overrides=ref<Set<string>>(new Set())
const loading=ref(true),saving=ref(false),error=ref(''),saved=ref(false)
watch(saved,value=>{if(value)useToast().toast.success(t('coverStyle.saved'))})
const checking=ref(false),checkGeneration=ref(0)
function clearCheck() {checkGeneration.value++}
const checkRevision=computed(()=>String(checkGeneration.value))
const cookie=ref<View['cookie']>({supported:false,configured:false,error:false}),cookieAction=ref<'KEEP'|'REPLACE'|'CLEAR'>('KEEP'),cookieValue=ref('')
const editable=computed(()=>fields.value.some(field=>field.key!=='sourcePriority')||extraSecrets.value.length>0||cookie.value.supported)
const showCookie=ref(false)
const revealedBaseline=ref<string|null>(null),revealing=ref(false)
let revealGeneration=0
watch(cookieValue,()=>{
  revealGeneration++;revealing.value=false
  const previous=cookieAction.value
  if(cookieValue.value.trim() && cookieValue.value!==revealedBaseline.value) cookieAction.value='REPLACE'
  else if(cookieAction.value==='REPLACE') cookieAction.value='KEEP'
  if(cookieAction.value==='REPLACE' || previous!==cookieAction.value) clearCheck()
})
async function revealCookie() {
  if(cookieValue.value || !cookie.value.configured) {showCookie.value=true;return}
  const generation=++revealGeneration;revealing.value=true;error.value=''
  try {
    const response=(await api.post<{value:string}>(`${endpoint()}/cookie/reveal`)).data
    if(generation!==revealGeneration)return
    revealedBaseline.value=response.value;cookieValue.value=response.value;showCookie.value=true
  } catch(failure) {
    if(generation===revealGeneration) error.value=t('nodeDefaults.cookieRevealFailed')
  } finally {if(generation===revealGeneration)revealing.value=false}
}
function hideCookie() {
  showCookie.value=false
  if(cookieAction.value==='KEEP') {revealedBaseline.value=null;cookieValue.value=''}
}
function clearCookie() {revealGeneration++;revealing.value=false;revealedBaseline.value=null;cookieValue.value='';cookieAction.value='CLEAR';showCookie.value=false;clearCheck();saved.value=false}
function keepCookie() {revealGeneration++;revealing.value=false;revealedBaseline.value=null;cookieValue.value='';cookieAction.value='KEEP';showCookie.value=false;clearCheck();saved.value=false}
const endpoint=()=>`/plugins/${props.pluginId}/nodes/${props.typeId}/configuration`
watch(()=>saving.value||checking.value||previewing.value,value=>emit('busy',value))
function adopt(data:View) {revealGeneration++;revealing.value=false;revealedBaseline.value=null; fields.value=data.fields;scopes.value=data.scopes??[];values.value=data.values;baselineValues.value=JSON.stringify(data.values);overrides.value=new Set(data.overriddenFields);cookie.value=data.cookie;cookieAction.value='KEEP';cookieValue.value='';showCookie.value=false;extraSecrets.value=data.secrets??[];secretUpdates.value={};sourceCheckSupported.value=!!data.connectionCheckSupported;searchFields.value=data.searchFields??[] }
async function load() {
  revealGeneration++;revealing.value=false;revealedBaseline.value=null
  clearCheck()
  loading.value=true;error.value='';fields.value=[];cookieValue.value='';cookie.value={supported:false,configured:false,error:false}
  try {adopt((await api.get<View>(endpoint())).data)}
  catch(failure) {error.value=extractApiError(failure,t('nodeDefaults.loadFailed')).message}
  finally {loading.value=false}
}
function change(field:Field,value:unknown) {
  clearCheck()
  if(field.type==='number') values.value[field.key]=Number(value)
  else if(field.type==='toggle') values.value[field.key]=Boolean(value)
  else if(field.type==='multi_select'&&Array.isArray(value)) values.value[field.key]=value.map(String)
  else if(typeof value==='string') values.value[field.key]=value
  overrides.value=new Set([...overrides.value,field.key]);saved.value=false
}
async function save(restore=false) {
  revealGeneration++;revealing.value=false
  clearCheck()
  saving.value=true;error.value='';saved.value=false
  try {
    const changes=restore?{}:Object.fromEntries(fields.value.filter(field=>overrides.value.has(field.key)).map(field=>[field.key,values.value[field.key]]))
    const cookieUpdate=cookie.value.supported?{action:restore?'KEEP':cookieAction.value,value:!restore&&cookieAction.value==='REPLACE'?cookieValue.value:null}:null
    adopt((await api.put<View>(endpoint(),{values:changes,cookieUpdate,secretUpdates:restore?{}:secretUpdates.value})).data);saved.value=true
  } catch(failure) {
    const key=pluginCredentialErrorKey(failure)
    error.value=key?t(key):extractApiError(failure,t('nodeDefaults.saveFailed')).message
  }
  finally {saving.value=false}
}
onBeforeUnmount(()=>{revealGeneration++;revealedBaseline.value=null;cookieValue.value='';showCookie.value=false;secretUpdates.value={}})
onMounted(load)
</script>
<template>
  <v-progress-linear v-if="loading" indeterminate color="primary" />
  <template v-else>
    <v-alert v-if="error" type="error" variant="tonal" class="mb-4">{{ error }}
      <v-btn v-if="!fields.length" variant="text" @click="load">{{ t('coverStyle.reload') }}</v-btn>
    </v-alert>
    <ScopedConfigurationFields v-if="scopes.length" :scopes="scopes" :fields="fields" :values="values" :disabled="saving" @value="(key,value)=>{const field=fields.find(field=>field.key===key);if(field)change(field,value)}"/>
    <div v-for="field in (scopes.length?[]:fields.filter(field=>field.key!=='sourcePriority'))" :key="field.key" class="node-default-field">
      <AiModelPicker v-if="field.type==='ai_model'" :model-value="String(values[field.key]??'')" :label="field.label" :empty-label="t('scopedConfiguration.noModel')" :disabled="saving" @update:model-value="value=>change(field,value)"/>
      <v-select v-else-if="field.type==='multi_select'" :model-value="Array.isArray(values[field.key])?values[field.key]:[]" :items="field.options.map(value=>({value,title:optionLabel(value)}))" :label="field.label" multiple chips variant="outlined" density="comfortable" hide-details :disabled="saving" @update:model-value="value=>change(field,value)"/>
      <v-switch v-else-if="field.type==='toggle'" :model-value="!!values[field.key]" :label="field.label" :disabled="saving" color="primary" hide-details density="compact" class="compact-toggle"
        @update:model-value="value=>change(field,value)" />
      <v-select v-else-if="field.type==='select'" :model-value="String(values[field.key] ?? '')" :items="field.options" :label="field.label"
        variant="outlined" density="comfortable" hide-details :disabled="saving" @update:model-value="value=>change(field,value)" />
      <v-textarea v-else-if="field.type==='textarea'" :model-value="String(values[field.key]??'')" :label="field.label" rows="3" variant="outlined" density="comfortable" hide-details :disabled="saving" @update:model-value="value=>change(field,value)"/>
      <v-text-field v-else :model-value="String(values[field.key] ?? '')" :label="field.label" :type="field.type==='number'?'number':'text'"
        variant="outlined" density="comfortable" hide-details :disabled="saving" @update:model-value="value=>change(field,value)" />
    </div>
    <PluginConfigurationFields :fields="[]" :values="{}" :secrets="extraSecrets" :updates="secretUpdates" :disabled="saving" @secret="updateSecret"/>
    <section v-if="cookie.supported" class="mb-5">
      <div class="d-flex align-center ga-3 mb-3">
        <span class="text-subtitle-2">Cookie</span>
        <v-chip size="small" :color="cookie.error?'error':cookie.configured?'primary':undefined" variant="tonal">{{ t(cookie.error?'nodeDefaults.cookieInvalid':cookie.configured?'nodeDefaults.cookieConfigured':'nodeDefaults.cookieAbsent') }}</v-chip>
      </div>
      <p class="text-caption text-medium-emphasis mb-3">{{ t(cookie.required?'nodeDefaults.cookieRequiredHint':'nodeDefaults.cookieHint') }}</p>
      <v-alert v-if="cookie.error" type="warning" variant="tonal" class="mb-3">{{ t('nodeDefaults.cookieRepair') }}</v-alert>
      <v-text-field v-if="!showCookie" v-model="cookieValue" label="Cookie" type="password" autocomplete="new-password"
        persistent-placeholder
        :placeholder="t(cookieAction==='CLEAR'?'nodeDefaults.cookieWillClear':cookie.configured?'nodeDefaults.cookieSavedPlaceholder':'nodeDefaults.cookieEmptyPlaceholder')"
        :disabled="saving" :readonly="cookieAction==='CLEAR'" variant="outlined" density="comfortable" hide-details @update:model-value="saved=false">
        <template #append-inner>
          <v-btn v-if="cookieAction!=='CLEAR' && (cookieValue || cookie.configured)" icon="mdi-eye-outline" size="small" variant="text" :loading="revealing" :disabled="saving" :aria-label="t('nodeDefaults.showCookie')" :title="t('nodeDefaults.showCookie')" @click="revealCookie" />
          <v-btn v-if="cookieAction==='CLEAR'" icon="mdi-undo" size="small" variant="text" :disabled="saving" :aria-label="t('webSearch.undoClear')" :title="t('webSearch.undoClear')" @click="keepCookie" />
          <v-btn v-else-if="cookieValue" icon="mdi-close" size="small" variant="text" :disabled="saving" :aria-label="t('webSearch.discardKey')" :title="t('webSearch.discardKey')" @click="keepCookie" />
          <v-btn v-else-if="cookie.configured || cookie.error" icon="mdi-delete-outline" size="small" variant="text" :disabled="saving" :aria-label="t('nodeDefaults.cookieClear')" :title="t('nodeDefaults.cookieClear')" @click="clearCookie" />
        </template>
      </v-text-field>
      <v-textarea v-else v-model="cookieValue" label="Cookie" rows="3" auto-grow autocomplete="off" spellcheck="false"
        :placeholder="t(cookie.configured?'nodeDefaults.cookieSavedPlaceholder':'nodeDefaults.cookieEmptyPlaceholder')"
        :disabled="saving || cookieAction==='CLEAR'" variant="outlined" density="comfortable" hide-details @update:model-value="saved=false">
        <template #append-inner>
          <v-btn icon="mdi-eye-off-outline" size="small" variant="text" :disabled="saving" :aria-label="t('nodeDefaults.hideCookie')" :title="t('nodeDefaults.hideCookie')" @click="hideCookie" />
          <v-btn v-if="cookieAction==='REPLACE'" icon="mdi-close" size="small" variant="text" :disabled="saving" :aria-label="t('webSearch.discardKey')" :title="t('webSearch.discardKey')" @click="keepCookie" />
          <v-btn v-else-if="cookie.configured || cookie.error" icon="mdi-delete-outline" size="small" variant="text" :disabled="saving" :aria-label="t('nodeDefaults.cookieClear')" :title="t('nodeDefaults.cookieClear')" @click="clearCookie" />
        </template>
      </v-textarea>
    </section>
    <p v-if="editable && (cookie.supported || sourceCheckSupported)" class="text-caption text-medium-emphasis mb-3">{{ t('settingsFeedback.checkDraft') }}</p>
    <ConnectivityCheck v-if="cookie.supported || sourceCheckSupported"
      :endpoint="`${endpoint()}/check`" :draft="draftCheck"
      :cookie-configured="cookie.configured" :revision="checkRevision" :disabled="saving || previewing || (cookie.required && (cookieAction==='CLEAR' || (!cookie.configured && !cookieValue.trim())))" @busy="checking=$event" />
    <MetadataSourcePreview v-if="searchFields.length" :key="typeId" :endpoint="endpoint()" :fields="searchFields" :draft="draftCheck" :source-label="label"
      :disabled="saving||checking||(cookie.required&&(cookieAction==='CLEAR'||(!cookie.configured&&!cookieValue.trim())))" @busy="previewing=$event"/>
    <SettingsSaveBar v-if="editable" :dirty="dirty" :saved="saved" :busy="saving" :disabled="checking || previewing || (cookieAction==='REPLACE'&&!cookieValue.trim()) || (cookie.required && (cookieAction==='CLEAR' || (!cookie.configured && !cookieValue.trim())))" :label="t('coverStyle.save')" :reason="cookie.required&&(cookieAction==='CLEAR'||(!cookie.configured&&!cookieValue.trim()))?t('nodeDefaults.cookieRequiredHint'):''" @save="save()"><v-btn variant="text" :disabled="saving||checking||previewing" @click="save(true)">{{ t(scopes.length?'scopedConfiguration.restoreAll':'nodeDefaults.restore') }}</v-btn></SettingsSaveBar>
  </template>
</template>
<style scoped>
.node-default-field {margin-bottom:16px;}
.compact-toggle :deep(.v-input__control) {min-height:36px;}
.compact-toggle :deep(.v-selection-control) {min-height:36px;}
.ai-connection {display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;padding:10px 12px;background:rgba(var(--v-theme-on-surface),.035);border-radius:8px;}
</style>
