<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '../../api'
import {extractApiError,pluginCredentialErrorKey} from '../../utils/apiError'
import SettingsSaveBar from './SettingsSaveBar.vue'
import PluginConfigurationFields,{type ConfigurationField,type ConfigurationValue,type SecretState,type SecretUpdate} from './PluginConfigurationFields.vue'
const props=defineProps<{providerId:string}>(),emit=defineEmits<{busy:[boolean];dirty:[boolean];saved:[]}>(),{t}=useI18n()
interface Settings {engine:string;engines:string[];engineLabels:Record<string,string>;monthlyRequestLimit:number|null;used:number;connectionCheckSupported:boolean;connectionCheckConsumesSearch:boolean;fields:ConfigurationField[];values:Record<string,ConfigurationValue>;secrets:SecretState[];required:string[];configured:boolean}
interface Check {status:string;account:{remaining:number|null;monthlyLimit:number|null;renewsAt:string|null}|null;verificationToken:string|null}
interface Result {title:string;url:string;description:string;snippets:string[]}
const saved=ref<Settings|null>(null),engine=ref(''),limit=ref<string|number>(''),values=ref<Record<string,ConfigurationValue>>({}),updates=ref<Record<string,SecretUpdate>>({})
const busy=ref(false),error=ref(''),success=ref(''),query=ref(''),results=ref<Result[]>([]),searched=ref(false),check=ref<Check|null>(null),pending=ref<'check'|'search'|null>(null),counterStale=ref(false)
let alive=true
const path=`/web-search/providers/${encodeURIComponent(props.providerId)}`
const cap=computed(()=>limit.value===''?null:Number(limit.value))
const valid=computed(()=>cap.value===null||Number.isInteger(cap.value)&&cap.value>0&&cap.value<=2147483647)
const configurationChanged=computed(()=>JSON.stringify(values.value)!==JSON.stringify(saved.value?.values??{}))
const needsCheck=computed(()=>configurationChanged.value||Object.values(updates.value).some(v=>v.action==='REPLACE'))
const dirty=computed(()=>!!saved.value&&(engine.value!==saved.value.engine||cap.value!==saved.value.monthlyRequestLimit||configurationChanged.value||Object.values(updates.value).some(v=>v.action!=='KEEP')))
const ordinaryReady=computed(()=>!saved.value||saved.value.fields.every(f=>!saved.value?.required.includes(f.key)||values.value[f.key]!==undefined&&String(values.value[f.key]).trim()!==''))
const ready=computed(()=>!!saved.value&&ordinaryReady.value&&saved.value.secrets.every(s=>{const u=updates.value[s.key];return !s.required||u?.action==='REPLACE'&&!!u.value?.trim()||u?.action!=='CLEAR'&&s.configured&&!s.error}))
const canSave=computed(()=>!busy.value&&!pending.value&&valid.value&&dirty.value&&ordinaryReady.value&&(!needsCheck.value||!!check.value?.verificationToken))
watch(dirty,v=>emit('dirty',v),{flush:'sync'});watch([busy,pending],()=>emit('busy',busy.value||pending.value!==null),{flush:'sync'})
watch(()=>JSON.stringify([values.value,updates.value,engine.value]),()=>{check.value=null;results.value=[];searched.value=false;success.value='';error.value=''}, {flush:'sync'})
watch(query,()=>{results.value=[];searched.value=false})
function accept(data:Settings){saved.value=data;engine.value=data.engine;limit.value=data.monthlyRequestLimit??'';values.value={...data.values};updates.value={};counterStale.value=false}
function fail(e:unknown){const key=pluginCredentialErrorKey(e),info=extractApiError(e,t('webSearch.failed'));error.value=key?t(key):info.code?.startsWith('WEB_SEARCH_')?t('webSearch.'+info.code):info.message}
async function load(){busy.value=true;try{const {data}=await api.get<Settings>(`${path}/settings`);if(alive)accept(data)}catch(e){if(alive)fail(e)}finally{busy.value=false}}
function draft(){return {values:values.value,secretUpdates:updates.value}}
async function save(){if(!canSave.value)return;busy.value=true;error.value='';try{const cleared=Object.values(updates.value).some(u=>u.action==='CLEAR'),observation={check:check.value,results:results.value,searched:searched.value};const {data}=await api.put<Settings>(`${path}/settings`,{engine:engine.value,monthlyRequestLimit:cap.value,verificationToken:check.value?.verificationToken??null,...draft()});if(alive){accept(data);if(!cleared){check.value=observation.check;results.value=observation.results;searched.value=observation.searched}success.value=t('webSearch.saved');emit('saved')}}catch(e){if(alive)fail(e)}finally{busy.value=false}}
async function refreshCounter(){try{const {data}=await api.get<Settings>(`${path}/settings`);if(alive&&saved.value)saved.value.used=data.used}catch{counterStale.value=true}}
async function perform(action:'check'|'search',confirmed=false){
  if(busy.value||!ready.value||action==='search'&&!query.value.trim())return
  if(!confirmed&&(action==='search'||saved.value?.connectionCheckConsumesSearch)){pending.value=action;return}
  pending.value=null;busy.value=true;error.value='';success.value=''
  try{if(action==='check'){check.value=null;const {data}=await api.post<Check>(`${path}/check`,{confirmUsage:confirmed,...draft()});if(alive)check.value=data}
    else{results.value=[];searched.value=false;const {data}=await api.post<Result[]>(`${path}/search`,{query:query.value.trim(),engine:engine.value,confirmUsage:true,...draft()});if(alive){results.value=data;searched.value=true}}
  }catch(e){if(alive)fail(e)}finally{if(action==='search'||saved.value?.connectionCheckConsumesSearch)await refreshCounter();busy.value=false}
}
function confirm(){const action=pending.value;pending.value=null;if(action)void perform(action,true)}
onMounted(load);onBeforeUnmount(()=>{alive=false;updates.value={};emit('busy',false)})
</script>
<template>
 <div class="web-search-settings">
  <v-defaults-provider :defaults="{VTextField:{variant:'outlined',density:'comfortable'},VSelect:{variant:'outlined',density:'comfortable'}}">
  <v-alert v-if="error" type="error" variant="tonal" density="compact" class="mb-4" role="alert">{{ error }}</v-alert><p v-if="success" role="status" class="text-success mb-3">{{ success }}</p>
  <v-progress-linear v-if="busy" indeterminate color="primary" class="mb-4"/><v-btn v-if="!saved&&!busy" @click="load">{{ t('common.retry') }}</v-btn>
  <template v-if="saved">
   <v-select v-if="saved.engines.length>1" v-model="engine" :items="saved.engines.map(value=>({value,title:saved?.engineLabels[value]??value}))" :label="t('webSearch.engine')" :disabled="busy||!!pending" hide-details class="mb-4"/>
   <PluginConfigurationFields :fields="saved.fields" :values="values" :secrets="saved.secrets" :updates="updates" :required="saved.required" :disabled="busy||!!pending" @value="(key,value)=>values[key]=value" @secret="(key,value)=>updates[key]=value"/>
   <v-text-field v-model="limit" type="number" min="1" :label="t('webSearch.limit')" :disabled="busy||!!pending" :hint="t('webSearch.capHint')" persistent-hint/>
   <p v-if="!valid" class="text-caption text-error">{{ t('webSearch.invalidLimit') }}</p><p v-if="saved.used>0" class="text-caption text-medium-emphasis">{{ t('webSearch.counter',{used:saved.used}) }}</p><p v-if="counterStale" class="text-caption text-warning">{{ t('webSearch.counterStale') }}</p>
   <SettingsSaveBar :dirty="dirty" :busy="busy" :disabled="!canSave" :reason="!valid?t('webSearch.invalidLimit'):!ordinaryReady?t('settingsFeedback.completeRequired'):needsCheck&&!check?.verificationToken?t('webSearch.checkBeforeSave'):''" @save="save"><v-btn v-if="saved.connectionCheckSupported" variant="tonal" :disabled="busy||!!pending||!ready" @click="perform('check')">{{ t('webSearch.checkConnection') }}</v-btn></SettingsSaveBar>
   <p v-if="saved.connectionCheckSupported" class="text-caption text-medium-emphasis mt-3">{{ t(saved.connectionCheckConsumesSearch?'webSearch.paidCheckHint':'webSearch.freeCheckHint') }}</p><p v-if="needsCheck&&!check?.verificationToken" class="text-caption text-medium-emphasis mt-2">{{ t('webSearch.checkBeforeSave') }}</p>
   <section v-if="check?.status==='CONNECTED'" class="mt-4" role="status"><v-icon color="success" size="18" class="mr-1">mdi-check-circle-outline</v-icon><span>{{ t('webSearch.connected') }}</span><p v-if="check.account?.remaining!=null">{{ t('webSearch.remaining',{count:check.account.remaining}) }}</p><p v-if="check.account?.monthlyLimit!=null" class="text-caption">{{ t('webSearch.planLimit',{count:check.account.monthlyLimit}) }}</p><p v-if="check.account?.renewsAt" class="text-caption">{{ t('webSearch.renews',{date:check.account.renewsAt}) }}</p><p v-if="check.account?.remaining===0" class="text-caption text-warning">{{ t('webSearch.exhausted') }}</p></section>
   <div class="search-row mt-5"><v-text-field v-model="query" :label="t('webSearch.query')" :placeholder="t('webSearch.example')" maxlength="500" :disabled="busy||!!pending" hide-details/><v-btn variant="tonal" color="primary" :disabled="busy||!!pending||!ready||!query.trim()||check?.account?.remaining===0" @click="perform('search')">{{ t('webSearch.search') }}</v-btn></div>
   <p class="text-caption text-medium-emphasis mt-2">{{ t('webSearch.searchHint') }}</p><p v-if="searched&&!results.length" role="status" class="mt-4">{{ t('webSearch.empty') }}</p>
   <ol v-if="results.length" class="search-results mt-4"><li v-for="(result,index) in results" :key="index"><a :href="result.url" target="_blank" rel="noopener noreferrer">{{ result.title }}</a><p class="text-caption text-medium-emphasis">{{ result.url }}</p><p>{{ result.description }}</p><p v-for="(snippet,n) in result.snippets" :key="n" class="text-caption">{{ snippet }}</p></li></ol>
   <v-dialog :model-value="!!pending" max-width="430" @update:model-value="v=>{if(!v)pending=null}"><v-card><v-card-title>{{ t(pending==='check'?'webSearch.checkConnection':'webSearch.confirmTitle') }}</v-card-title><v-card-text>{{ t('webSearch.confirmText') }}</v-card-text><v-card-actions><v-spacer/><v-btn @click="pending=null">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="confirm">{{ t(pending==='check'?'webSearch.confirmCheck':'webSearch.confirmSearch') }}</v-btn></v-card-actions></v-card></v-dialog>
  </template>
  </v-defaults-provider>
 </div>
</template>
<style scoped>
.web-search-settings{min-width:0}.config-actions,.search-row{display:flex;gap:12px;align-items:center;flex-wrap:wrap}.search-row>.v-input{flex:1 1 240px}.search-results{padding-inline-start:24px;overflow-wrap:anywhere}.search-results li{margin-bottom:16px}
.web-search-settings :deep(.v-field--variant-outlined){border-radius:10px}
</style>
