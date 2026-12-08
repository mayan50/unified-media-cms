<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {useRouter} from 'vue-router'
import api from '../../api'
import {extractApiError} from '../../utils/apiError'
import {useToast} from '../../composables/useToast'
import {aiServicePresets,type AiServicePreset} from '../../utils/aiServicePresets'
type Model={id?:string;modelKey:string;name:string;contextWindow:number|null;maxOutputTokens:number|null;capabilities:string[];reasoningEffort:string;timeoutSeconds:number}
type ModelMetadata={contextWindow:number|null;maxOutputTokens:number|null}
type Service={id:string;revision:number;name:string;protocol:string;baseUrl:string;keyConfigured:boolean;models:Model[];selectedModelKey?:string|null;modelCatalog?:{models:string[];modelDetails:Record<string,ModelMetadata>;fetchedAt:string}|null}
type UsageRow={kind:string;pluginId:string|null;pluginName:string|null;nodeType:string|null;fieldKey:string|null;purpose:string|null}
type ModelUsage={id:string;modelKey:string;name:string;usages:UsageRow[]}
type Draft={id?:string;revision?:number;name:string;protocol:string;baseUrl:string;models:Model[];selectedModelKey?:string|null}
const {t}=useI18n(),{toast}=useToast()
const services=ref<Service[]>([])
const loading=ref(true),loaded=ref(false),busy=ref(false),error=ref(''),formError=ref('')
const saveError = ref('')
const refreshing = ref(false)
const refreshError = ref<'save' | 'delete' | null>(null)
const editor=ref(false),draft=ref<Draft>({name:'',protocol:'openai',baseUrl:'',models:[]})
const selectedPreset=ref<string|null>(null)
const presetItems=computed(()=>aiServicePresets.map(item=>({title:presetTitle(item),value:item.id})))
const currentPreset=computed(()=>aiServicePresets.find(item=>item.id===selectedPreset.value))
function presetTitle(item:AiServicePreset){return item.labelKey?t('aiCatalog.'+item.labelKey):item.name}
const password=ref(''),showPassword=ref(false),clearKey=ref(false),receipt=ref(''),connected=ref(false),answer=ref('')
const offered=ref<string[]>([]),removeTarget=ref<Service|null>(null),testModel=ref(''),testConfirm=ref(false)
const removeUsages=ref<ModelUsage[]>([]),usageLoading=ref(false)
const usageError = ref('')
const removeError = ref('')
const canRemove = computed(() => !!removeTarget.value && !busy.value && !refreshing.value && !usageLoading.value && !usageError.value && !removeUsages.value.length)
let usageRequest = 0
const modelDetails=ref<Record<string,ModelMetadata>>({})
const manualModelOpen=ref(false),manualModelKey=ref('')
const validManualModel=computed(()=>!!manualModelKey.value.trim()&&manualModelKey.value.trim().length<=250&&!/[\u0000-\u001f\u007f]/.test(manualModelKey.value))
// The custom-model module is retained for later work, but not part of the current UI.
const showModelEditor=false
const selectedModel=computed(()=>draft.value.models.find(model=>model.modelKey===draft.value.selectedModelKey))
const selectableModels=computed(()=>[...new Set([...offered.value,...draft.value.models.map(model=>model.modelKey).filter(Boolean)])])
const capabilityItems=computed(()=>['vision','tools','structured_output','thinking'].map(value=>({value,title:t('aiCatalog.capability.'+value)})))
const reasoningItems=computed(()=>['auto','none','low','medium','high'].map(value=>({value,title:t('aiCatalog.effort.'+value)})))
const editingService=computed(()=>services.value.find(service=>service.id===draft.value.id))
const connectionChanged=computed(()=>!editingService.value||draft.value.protocol!==editingService.value.protocol||draft.value.baseUrl.replace(/\/+$/,'')!==editingService.value.baseUrl||!!password.value)
const modelErrors=computed(()=>draft.value.models.map(model=>{
 if(!model.modelKey.trim())return t('aiCatalog.idRequired')
 if(draft.value.models.filter(other=>other.modelKey.trim()===model.modelKey.trim()).length>1)return t('aiCatalog.duplicateModel')
 if([model.contextWindow,model.maxOutputTokens].some(value=>value!==null&&(!Number.isInteger(value)||value<=0||value>2147483647)))return t('aiCatalog.tokenInvalid')
 if(model.contextWindow!==null&&model.maxOutputTokens!==null&&model.maxOutputTokens>model.contextWindow)return t('aiCatalog.outputTooLarge')
 if(!Number.isInteger(model.timeoutSeconds)||model.timeoutSeconds<5||model.timeoutSeconds>900)return t('aiCatalog.timeoutInvalid')
 return ''
}))
const canSave=computed(()=>!busy.value&&!refreshing.value&&!!draft.value.name.trim()&&!!draft.value.baseUrl.trim()&&!modelErrors.value.some(Boolean)&&(!connectionChanged.value||!!receipt.value))
let alive=true
watch([()=>draft.value.protocol,()=>draft.value.baseUrl,password,clearKey],()=>{receipt.value='';connected.value=false;answer.value='';const cached=!connectionChanged.value&&!clearKey.value?editingService.value?.modelCatalog:null;offered.value=cached?.models??[];modelDetails.value=cached?.modelDetails??{};formError.value=''}, {flush:'sync'})
watch(password,value=>{if(!value)showPassword.value=false})
onBeforeUnmount(()=>{alive=false;password.value=''})
function message(e:unknown, fallback=t('aiCatalog.failed')){const error=extractApiError(e,fallback);const keys:Record<string,string>={AI_AUTHENTICATION:'authError',AI_BILLING:'billingError',AI_MODEL_LIST_UNSUPPORTED:'listUnsupported',AI_INFERENCE_UNSUPPORTED:'inferenceUnsupported',AI_RATE_LIMITED:'rateError',AI_UPSTREAM_UNAVAILABLE:'serviceError',AI_REQUEST_REJECTED:'requestError',AI_INVALID_RESPONSE:'responseError',AI_OUTPUT_LIMIT:'outputLimitError',AI_EMPTY_RESPONSE:'emptyResponseError',AI_INTERRUPTED:'interruptedError',AI_TIMEOUT:'timeoutError',AI_CONNECTION:'connectionError'};return error.code&&keys[error.code]?t('aiCatalog.'+keys[error.code]):error.message}
async function load(){loading.value=true;error.value='';refreshError.value=null;try{const {data}=await api.get<{services:Service[];bindings:Record<string,string>}>('/ai');if(!alive)return;services.value=data.services;loaded.value=true}catch(e){if(alive)error.value=message(e)}finally{if(alive)loading.value=false}}
/** 只重读服务列表，不进入整页加载态：保存/删除已成功时，刷新失败不能盖掉成功反馈。 */
async function refreshList(operation: 'save' | 'delete') {
  if (refreshing.value) return
  refreshing.value = true
  try {
    const { data } = await api.get<{ services: Service[] }>('/ai')
    if (!alive) return
    services.value = data.services
    loaded.value = true
    refreshError.value = null
  } catch {
    if (alive) refreshError.value = operation
  } finally {
    if (alive) refreshing.value = false
  }
}
function catalogKeys(service:Service){return [...new Set([...(service.modelCatalog?.models??[]),...service.models.map(model=>model.modelKey)])]}
function edit(service?:Service){saveError.value='';manualModelOpen.value=false;manualModelKey.value='';selectedPreset.value=null;draft.value=service?{id:service.id,revision:service.revision,name:service.name,protocol:'openai',baseUrl:service.baseUrl,models:service.models.map(model=>({...model,capabilities:[...(model.capabilities??[])],contextWindow:model.contextWindow??null,maxOutputTokens:model.maxOutputTokens??null,reasoningEffort:model.reasoningEffort??'auto'}))}:{name:'',protocol:'openai',baseUrl:'',models:[]};password.value='';showPassword.value=false;clearKey.value=false;receipt.value='';connected.value=false;answer.value='';offered.value=service?.modelCatalog?.models??[];modelDetails.value=service?.modelCatalog?.modelDetails??{};formError.value='';draft.value.selectedModelKey=service?.selectedModelKey??service?.models[0]?.modelKey??null;editor.value=true}
function preset(id:string|null){if(draft.value.id||busy.value)return;const item=aiServicePresets.find(value=>value.id===id);if(!item)return;manualModelOpen.value=false;manualModelKey.value='';selectedPreset.value=item.id;password.value='';showPassword.value=false;clearKey.value=false;receipt.value='';connected.value=false;offered.value=[];answer.value='';formError.value='';draft.value.protocol=item.protocol;draft.value.baseUrl=item.baseUrl;draft.value.name=item.id==='custom'?'':presetTitle(item)}
function credential(){return {action:password.value?'REPLACE':clearKey.value?'CLEAR':'KEEP',value:password.value||null}}
function payload(){return {...draft.value,apiKey:credential(),verificationToken:receipt.value||null}}
async function probe(inference=false){if(busy.value)return;testConfirm.value=false;busy.value=true;formError.value='';receipt.value='';connected.value=false;answer.value='';try{const {data}=await api.post<{connected:boolean;models:string[];modelDetails?:Record<string,ModelMetadata>;verificationToken:string;answer:string|null}>('/ai/probe',{service:payload(),modelKey:inference?testModel.value:null,inference,confirmUsage:inference},{timeout:65000});if(!alive)return;receipt.value=data.verificationToken;connected.value=!inference&&data.connected;if(inference)answer.value=data.answer??'';else{offered.value=data.models;modelDetails.value=data.modelDetails??{};if(editingService.value&&!connectionChanged.value&&!clearKey.value)editingService.value.modelCatalog={models:data.models,modelDetails:data.modelDetails??{},fetchedAt:new Date().toISOString()}}}catch(e){if(alive)formError.value=message(e)}finally{if(alive)busy.value=false}}
function addModel(key=''){if(key&&draft.value.models.some(model=>model.modelKey===key))return;const detail=modelDetails.value[key];draft.value.models.push({modelKey:key,name:'',contextWindow:detail?.contextWindow??null,maxOutputTokens:detail?.maxOutputTokens??null,capabilities:[],reasoningEffort:'auto',timeoutSeconds:120})}
function setTokens(model:Model,field:'contextWindow'|'maxOutputTokens',value:string|number|null){model[field]=value===null||value===''?null:Number(value)}
function selectModel(key:string|null){if(!key||!selectableModels.value.includes(key))return;if(!draft.value.models.some(model=>model.modelKey===key))addModel(key);draft.value.selectedModelKey=key;answer.value=''}
function useManualModel(){if(busy.value||!validManualModel.value)return;const key=manualModelKey.value.trim();addModel(key);selectModel(key);manualModelOpen.value=false;manualModelKey.value=''}
function askTest(key:string){testModel.value=key;testConfirm.value=true}
async function save() {
  if (!canSave.value) return
  busy.value = true
  saveError.value = ''
  formError.value = ''
  try {
    await api.post('/ai/services', payload())
    if (!alive) return
    password.value = ''
    editor.value = false
    toast.success(t('aiCatalog.saved'))
    await refreshList('save')
  } catch (e) {
    if (alive) saveError.value = message(e, t('toast.saveFailed'))
  } finally {
    if (alive) busy.value = false
  }
}
async function remove() {
  const target = removeTarget.value
  if (!target || !canRemove.value) return
  busy.value = true
  removeError.value = ''
  try {
    await api.delete(`/ai/services/${target.id}`)
    if (!alive) return
    services.value = services.value.filter(service => service.id !== target.id)
    removeTarget.value = null
    toast.success(t('toast.deleted'))
    await refreshList('delete')
  } catch (e) {
    if (!alive) return
    const failure = extractApiError(e, t('toast.deleteFailed'))
    removeError.value = failure.message
    if (failure.status === 409) await checkUsages(target)
  } finally {
    if (alive) busy.value = false
  }
}

async function checkUsages(service: Service) {
  const request = ++usageRequest
  removeUsages.value = []
  usageLoading.value = true
  usageError.value = ''
  try {
    const { data } = await api.get<ModelUsage[]>(`/ai/services/${service.id}/usages`)
    if (alive && request === usageRequest && removeTarget.value?.id === service.id) removeUsages.value = data
  } catch (e) {
    if (alive && request === usageRequest && removeTarget.value?.id === service.id)
      usageError.value = extractApiError(e, t('aiCatalog.usageCheckFailed')).message
  } finally {
    if (alive && request === usageRequest) usageLoading.value = false
  }
}

function openRemove(service: Service) {
  removeTarget.value = service
  removeError.value = ''
  void checkUsages(service)
}

function recheckUsages() {
  if (removeTarget.value && !usageLoading.value) {
    removeError.value = ''
    void checkUsages(removeTarget.value)
  }
}
const purposeLabels:Record<string,string>={default:'defaultModel',book_analysis:'bookAnalysis',web_metadata:'webMetadata',text_extraction:'textExtraction'}
function usageRowLabel(row:UsageRow){
 if(row.kind==='plugin')return `${row.pluginName}${row.nodeType?` · ${row.nodeType}`:''}`
 if(row.kind==='internet')return t('aiCatalog.usageInternet')
 return t('aiCatalog.'+(purposeLabels[row.purpose??'']??'featureModels'))
}
const router=useRouter()
function goUsageConfig(row:UsageRow){removeTarget.value=null;if(row.kind==='internet')void router.push('/settings/internet-metadata');else if(row.kind==='plugin'&&row.pluginId)void router.push({path:'/settings/plugins',query:{configure:row.pluginId}})}
watch(editor,value=>{if(!value){password.value='';showPassword.value=false;receipt.value=''}})
onMounted(load)
</script>
<template>
 <div class="page-view ai-page">
  <header class="page-toolbar page-heading"><div><h1>{{t('settings.aiConfig')}}</h1><p class="page-heading-description">{{t('aiCatalog.intro')}}</p></div><v-btn v-if="services.length || !loaded" color="primary" prepend-icon="mdi-plus" :disabled="!loaded||busy||refreshing" @click="edit()">{{t('aiCatalog.addService')}}</v-btn></header>
  <div class="page-body">
   <v-progress-linear v-if="loading" indeterminate color="primary"/>
   <v-alert v-if="error" type="error" variant="tonal" class="mb-4" role="alert">{{error}}<v-btn variant="text" @click="load">{{t('common.retry')}}</v-btn></v-alert>
   <v-alert v-if="refreshError" type="warning" variant="tonal" class="mb-4" role="alert" data-testid="ai-list-refresh-failed">
    {{t(refreshError === 'delete' ? 'aiCatalog.refreshListAfterDeleteFailed' : 'aiCatalog.refreshListFailed')}}
    <v-btn variant="text" :loading="refreshing" :disabled="busy || refreshing" @click="refreshList(refreshError)">{{t('aiCatalog.refreshList')}}</v-btn>
   </v-alert>
   <template v-if="loaded">
    <section class="ai-services" :aria-label="t('aiCatalog.services')">
     <div v-if="!services.length" class="ai-empty"><v-icon size="32" color="primary">mdi-connection</v-icon><h3>{{t('aiCatalog.empty')}}</h3><p class="ai-muted">{{t('aiCatalog.emptyHint')}}</p><v-btn color="primary" prepend-icon="mdi-plus" :disabled="busy||refreshing" @click="edit()">{{t('aiCatalog.addService')}}</v-btn></div>
     <div v-for="service in services" :key="service.id" class="ai-service">
      <div class="ai-service-icon"><v-icon size="20">mdi-connection</v-icon></div>
      <div class="ai-service-description"><div class="ai-name">{{service.name}}</div><p class="ai-muted ai-address">{{service.baseUrl}}</p><div class="ai-model-names">{{catalogKeys(service).length?t('aiCatalog.modelCount',{count:catalogKeys(service).length}):t('aiCatalog.noModels')}}<span v-for="key in catalogKeys(service).slice(0,3)" :key="key" class="ai-model-name">{{service.models.find(model=>model.modelKey===key)?.name || key}}</span></div></div>
      <div class="ai-row-actions"><v-btn variant="text" size="small" :disabled="busy||refreshing" @click="edit(service)">{{t('common.edit')}}</v-btn><v-btn variant="text" color="error" size="small" :disabled="busy||refreshing" :aria-label="t('aiCatalog.deleteService',{name:service.name})" @click="openRemove(service)">{{t('common.delete')}}</v-btn></div>
     </div>
    </section>
   </template>
  </div>
  <v-dialog v-model="editor" max-width="900" :persistent="busy" scrollable><v-card class="ai-editor">
   <v-card-title class="ai-dialog-title"><span>{{t(draft.id?'aiCatalog.editService':'aiCatalog.addService')}}</span><v-btn icon="mdi-close" variant="text" size="small" :disabled="busy" :aria-label="t('common.cancel')" @click="editor=false"/></v-card-title>
   <v-card-text>
    <v-alert v-if="formError" type="error" variant="tonal" role="alert" class="mb-4">{{formError}}</v-alert>
    <div v-if="!draft.id" class="ai-preset-selector"><label class="ai-field-label">{{t('aiCatalog.servicePreset')}}</label><v-autocomplete :model-value="selectedPreset" :items="presetItems" :aria-label="t('aiCatalog.servicePreset')" :placeholder="t('aiCatalog.searchPreset')" variant="outlined" density="comfortable" hide-details :disabled="busy" @update:model-value="preset"/><div class="ai-preset-help"><p class="ai-muted ai-small">{{t('aiCatalog.'+(currentPreset?.hintKey||(currentPreset?.id==='custom'?'customPresetHint':'standardPresetHint')))}}</p><a v-if="currentPreset?.docsUrl" :href="currentPreset.docsUrl" target="_blank" rel="noopener noreferrer" class="ai-small">{{t('aiCatalog.officialGuide')}}<v-icon size="14">mdi-open-in-new</v-icon></a></div></div>
    <div class="ai-form-grid">
     <div class="ai-wide"><label class="ai-field-label">{{t('aiCatalog.serviceName')}}</label><v-text-field v-model="draft.name" :aria-label="t('aiCatalog.serviceName')" :placeholder="t('aiCatalog.nameExample')" maxlength="120" variant="outlined" density="comfortable" hide-details :disabled="busy"/></div>
     <div class="ai-wide"><label class="ai-field-label">{{t('aiCatalog.address')}}</label><v-text-field v-model="draft.baseUrl" :aria-label="t('aiCatalog.address')" placeholder="https://example.com/v1" variant="outlined" density="comfortable" hide-details :disabled="busy"/><p class="ai-muted ai-small">{{t('aiCatalog.compatibleHint')}}</p></div>
     <div class="ai-wide"><label class="ai-field-label">API Key <span class="ai-muted ai-small">{{clearKey?t('webSearch.willClear'):editingService?.keyConfigured?t('webSearch.configured'):t('aiCatalog.optionalKey')}}</span></label><v-text-field v-model="password" aria-label="API Key" :type="showPassword?'text':'password'" :readonly="clearKey" :placeholder="t(clearKey?'webSearch.willClear':editingService?.keyConfigured?'webSearch.savedKeyPlaceholder':'webSearch.emptyKeyPlaceholder')" autocomplete="new-password" persistent-placeholder variant="outlined" density="comfortable" hide-details :disabled="busy">
      <template #append-inner><v-btn v-if="password" :icon="showPassword?'mdi-eye-off-outline':'mdi-eye-outline'" variant="text" size="small" :disabled="busy" :aria-label="t(showPassword?'webSearch.hideKey':'webSearch.showKey')" @click="showPassword=!showPassword"/><v-btn v-if="password" icon="mdi-close" variant="text" size="small" :disabled="busy" :aria-label="t('webSearch.discardKey')" @click="password=''"/><v-btn v-else-if="clearKey" icon="mdi-undo" variant="text" size="small" :disabled="busy" :aria-label="t('webSearch.undoClear')" @click="clearKey=false"/><v-btn v-else-if="editingService?.keyConfigured" icon="mdi-delete-outline" variant="text" size="small" :disabled="busy" :aria-label="t('webSearch.clear')" @click="clearKey=true"/></template>
     </v-text-field></div>
    </div>
    <div class="mt-5"><label class="ai-field-label">{{t('aiCatalog.selectModel')}}</label><v-autocomplete :model-value="draft.selectedModelKey" @update:model-value="selectModel" :items="selectableModels" :aria-label="t('aiCatalog.selectModel')" :placeholder="t('aiCatalog.chooseModelPlaceholder')" persistent-placeholder :return-object="false" variant="outlined" density="comfortable" hide-details :disabled="busy" :menu-props="{maxHeight:260}" :no-data-text="t('aiCatalog.noFetchedModels')"><template #append-inner><v-btn icon="mdi-refresh" variant="text" size="small" :aria-label="t('aiCatalog.refreshModels')" :title="t('aiCatalog.refreshModels')" :loading="busy" :disabled="busy||!draft.baseUrl.trim()" @mousedown.stop.prevent @click.stop="probe()"/></template></v-autocomplete></div>
    <p class="ai-muted ai-small">{{t('aiCatalog.testModelHint')}}</p>
    <p v-if="connected" class="text-success ai-small" role="status"><v-icon size="16">mdi-check-circle-outline</v-icon> {{t('aiCatalog.modelsUpdated')}}</p>
    <p v-else-if="!answer" class="ai-muted ai-small">{{t(offered.length?'aiCatalog.cachedModelsHint':'aiCatalog.refreshModelsHint')}}</p>
    <form v-if="manualModelOpen" class="ai-manual-model" @submit.prevent="useManualModel">
     <v-text-field v-model="manualModelKey" :aria-label="t('aiCatalog.modelId')" :label="t('aiCatalog.modelId')" placeholder="model-id" maxlength="250" variant="outlined" density="compact" hide-details :disabled="busy" autofocus/>
     <v-btn type="submit" variant="tonal" color="primary" :disabled="busy||!validManualModel">{{t('aiCatalog.useModel')}}</v-btn>
     <v-btn icon="mdi-close" variant="text" size="small" :disabled="busy" :aria-label="t('aiCatalog.cancelManualModel')" @click="manualModelOpen=false;manualModelKey=''"/>
    </form>
    <div class="ai-selected-actions"><v-btn v-if="!manualModelOpen" variant="text" size="small" :disabled="busy" @click="manualModelOpen=true">{{t('aiCatalog.enterModelId')}}</v-btn><v-spacer/><template v-if="selectedModel"><v-btn variant="text" size="small" :disabled="busy" @click="askTest(selectedModel.modelKey)">{{t('aiCatalog.testAnswer')}}</v-btn></template></div>
    <template v-if="showModelEditor">
    <div class="ai-model-heading"><h3 class="ai-title">{{t('aiCatalog.models')}}</h3><v-btn prepend-icon="mdi-plus" size="small" variant="text" :disabled="busy" @click="addModel()">{{t('aiCatalog.addManual')}}</v-btn></div>
    <div v-for="(model,index) in draft.models" :key="index" class="ai-model-editor"><div class="ai-model-fields">
     <div><label class="ai-field-label">{{t('aiCatalog.modelId')}}</label><v-text-field v-model="model.modelKey" :aria-label="t('aiCatalog.modelId')" placeholder="model-id" maxlength="250" variant="outlined" density="comfortable" hide-details :disabled="busy"/></div>
     <div><label class="ai-field-label">{{t('aiCatalog.modelName')}}</label><v-text-field v-model="model.name" :aria-label="t('aiCatalog.modelName')" :placeholder="t('aiCatalog.nameOptional')" maxlength="120" variant="outlined" density="comfortable" hide-details :disabled="busy"/></div>
     <div><label class="ai-field-label">{{t('aiCatalog.contextWindow')}}</label><v-text-field :model-value="model.contextWindow" @update:model-value="setTokens(model,'contextWindow',$event)" type="number" min="1" step="1" :aria-label="t('aiCatalog.contextWindow')" :placeholder="t('aiCatalog.serviceDefault')" suffix="Token" variant="outlined" density="comfortable" hide-details :disabled="busy"/><p class="ai-muted ai-small">{{t('aiCatalog.contextHint')}}</p></div>
     <div><label class="ai-field-label">{{t('aiCatalog.maxOutputTokens')}}</label><v-text-field :model-value="model.maxOutputTokens" @update:model-value="setTokens(model,'maxOutputTokens',$event)" type="number" min="1" step="1" :aria-label="t('aiCatalog.maxOutputTokens')" :placeholder="t('aiCatalog.serviceDefault')" suffix="Token" variant="outlined" density="comfortable" hide-details :disabled="busy"/><p class="ai-muted ai-small">{{t('aiCatalog.outputHint')}}</p></div></div>
     <details class="ai-model-advanced"><summary>{{t('aiCatalog.advanced')}}</summary>
      <label class="ai-field-label">{{t('aiCatalog.capabilities')}}</label><div class="ai-capabilities"><v-checkbox v-for="item in capabilityItems" :key="item.value" v-model="model.capabilities" :value="item.value" :label="item.title" density="compact" hide-details :disabled="busy" @update:model-value="value=>{if(!value?.includes('thinking'))model.reasoningEffort='auto'}"/></div>
      <p class="ai-muted ai-small">{{t('aiCatalog.capabilitiesHint')}}</p>
      <div class="ai-model-fields mt-3"><div v-if="model.capabilities.includes('thinking')"><label class="ai-field-label">{{t('aiCatalog.reasoningEffort')}}</label><v-select v-model="model.reasoningEffort" :items="reasoningItems" :aria-label="t('aiCatalog.reasoningEffort')" variant="outlined" density="comfortable" hide-details :disabled="busy"/><p class="ai-muted ai-small">{{t('aiCatalog.reasoningHint')}}</p></div>
      <div><label class="ai-field-label">{{t('aiCatalog.timeout')}}</label><v-text-field v-model.number="model.timeoutSeconds" type="number" min="5" max="900" :aria-label="t('aiCatalog.timeout')" :suffix="t('aiCatalog.seconds')" variant="outlined" density="comfortable" hide-details :disabled="busy"/></div></div>
     </details>
     <p v-if="modelErrors[index]&&(model.modelKey.trim()||model.contextWindow!==null||model.maxOutputTokens!==null)" class="text-error ai-small mt-3" role="alert">{{modelErrors[index]}}</p>
     <div class="ai-model-options"><v-spacer/><v-btn variant="text" size="small" :disabled="busy||!!modelErrors[index]" @click="askTest(model.modelKey)">{{t('aiCatalog.testAnswer')}}</v-btn><v-btn icon="mdi-close" variant="text" size="small" :disabled="busy" :aria-label="t('aiCatalog.removeModel',{name:model.name||model.modelKey})" @click="draft.models.splice(index,1)"/></div>
    </div>
    </template>
    <p v-if="answer" class="ai-answer" role="status">{{t('aiCatalog.answer')}} {{answer}}</p>
   </v-card-text>
   <v-alert v-if="saveError" role="alert" type="error" variant="tonal" density="compact" class="flex-grow-0 flex-shrink-0 mx-4 mb-2" data-testid="ai-save-error">{{saveError}}</v-alert>
   <v-card-actions class="ai-dialog-actions"><v-spacer/><v-btn variant="text" :disabled="busy" @click="editor=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" variant="flat" :disabled="!canSave" :loading="busy" @click="save">{{t('common.save')}}</v-btn></v-card-actions>
  </v-card></v-dialog>
  <v-dialog v-model="testConfirm" max-width="430"><v-card><v-card-title>{{t('aiCatalog.testAnswer')}}</v-card-title><v-card-text>{{t('aiCatalog.testCost')}}</v-card-text><v-card-actions><v-spacer/><v-btn @click="testConfirm=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" @click="probe(true)">{{t('aiCatalog.continueTest')}}</v-btn></v-card-actions></v-card></v-dialog>
  <v-dialog :model-value="!!removeTarget" max-width="520" :persistent="busy" scrollable @update:model-value="value=>{if(!value&&!busy)removeTarget=null}"><v-card class="configuration-dialog-card">
   <v-card-title>{{t('aiCatalog.removeTitle')}}</v-card-title>
   <v-card-text>
    <p v-if="usageLoading" class="ai-muted">{{t('aiCatalog.usageChecking',{name:removeTarget?.name})}}</p>
    <v-alert v-else-if="usageError" role="alert" type="warning" variant="tonal" density="compact" data-testid="ai-usage-check-error">{{usageError}}</v-alert>
    <template v-else-if="!removeUsages.length">{{t('aiCatalog.removeHint',{name:removeTarget?.name})}}</template>
    <template v-else>
     <p class="ai-muted">{{t('aiCatalog.usageBlocked')}}</p>
     <div v-for="usage in removeUsages" :key="usage.id" class="ai-usage-model" data-testid="ai-usage-model">
      <div class="fw-medium">{{usage.name||usage.modelKey}}</div>
      <div v-for="(row,rowIndex) in usage.usages" :key="rowIndex" class="ai-usage-row">
       <span class="ai-usage-row-label">{{usageRowLabel(row)}}</span>
       <v-btn v-if="row.kind==='plugin'||row.kind==='internet'" size="x-small" variant="tonal" data-testid="ai-usage-go" @click="goUsageConfig(row)">{{t('aiCatalog.usageGoConfigure')}}</v-btn>
      </div>
     </div>
     <p class="ai-muted ai-small mt-2">{{t('aiCatalog.usageAfterClear')}}</p>
    </template>
   </v-card-text>
   <v-alert v-if="removeError" role="alert" type="error" variant="tonal" density="compact" class="flex-grow-0 flex-shrink-0 mx-4 mb-2">{{removeError}}</v-alert>
   <v-card-actions><v-spacer/><v-btn :disabled="busy" @click="removeTarget=null">{{t('common.cancel')}}</v-btn><v-btn v-if="usageError || removeUsages.length" :disabled="busy||usageLoading" variant="text" @click="recheckUsages">{{t('aiCatalog.usageRecheck')}}</v-btn><v-btn color="error" :disabled="!canRemove" @click="remove">{{t('common.delete')}}</v-btn></v-card-actions>
  </v-card></v-dialog>
 </div>
</template>
<style scoped>
.ai-services{display:flex;flex-direction:column;gap:10px;margin-bottom:24px}
.ai-services .ai-service{padding:16px 18px;border:1px solid rgb(var(--v-theme-border-color));border-radius:12px;background:rgb(var(--v-theme-surface));transition:border-color .15s ease}
.ai-services .ai-service:hover{border-color:rgba(var(--v-theme-primary),.4)}
.ai-name{overflow-wrap:anywhere;line-height:1.45;font-size:15px}
.ai-editor{border-radius:18px!important}.ai-editor :deep(.v-field--variant-outlined){border-radius:10px}
@media(max-width:650px){.ai-services .ai-service{padding:12px}.ai-editor{border-radius:14px!important}}
.ai-manual-model{display:flex;align-items:center;gap:8px;margin-top:12px}.ai-manual-model :deep(.v-input){flex:1;min-width:0}
@media(max-width:450px){.ai-manual-model{flex-wrap:wrap}.ai-manual-model :deep(.v-input){flex-basis:100%}}
.ai-selected-actions{display:flex;justify-content:flex-end;margin-top:8px}
.ai-model-advanced{margin-top:16px}.ai-model-advanced summary{cursor:pointer;font-size:13px;font-weight:500;padding:8px 0}.ai-model-advanced[open] summary{margin-bottom:8px}.ai-model-advanced summary:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px}.ai-capabilities{display:flex;gap:4px 16px;flex-wrap:wrap}.ai-capabilities :deep(.v-input){flex:none}
.ai-preset-selector{margin-bottom:20px}.ai-preset-help{display:flex;align-items:baseline;justify-content:space-between;gap:8px;flex-wrap:wrap}.ai-preset-help a{color:rgb(var(--v-theme-primary));text-decoration:none;white-space:nowrap}
.ai-usage-model{margin:12px 0;padding:10px 12px;border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:8px}.ai-usage-model .fw-medium{font-weight:600;font-size:13px}.ai-usage-row{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-top:6px}.ai-usage-row-label{font-size:13px;color:rgb(var(--v-theme-on-surface-variant));overflow-wrap:anywhere}
.ai-page .page-toolbar{align-items:center;gap:16px;flex-wrap:wrap}.ai-muted{color:rgb(var(--v-theme-on-surface-variant));margin:6px 0;line-height:1.6}.ai-small{font-size:12px}.ai-title{font-size:16px;font-weight:600;margin:0 0 16px}.ai-empty{text-align:center;padding:32px 16px}.ai-empty h3{font-size:16px;margin-top:12px}.ai-service{display:flex;align-items:center;gap:16px;padding:20px 0;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}.ai-service-icon{display:grid;place-items:center;width:42px;height:42px;background:rgba(var(--v-theme-primary),.1);color:rgb(var(--v-theme-primary));border-radius:10px;flex:none}.ai-service-description{min-width:0;flex:1}.ai-name{font-weight:600}.ai-address{overflow-wrap:anywhere;font-size:13px}.ai-row-actions{display:flex;align-items:center;gap:4px}.ai-model-names{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));display:flex;gap:8px;flex-wrap:wrap}.ai-model-name{display:inline-flex;gap:3px;align-items:center}.ai-bindings,.ai-form-grid,.ai-model-fields{display:grid;grid-template-columns:1fr 1fr;gap:20px}.ai-field-label{display:block;font-size:13px;font-weight:500;margin-bottom:8px}.ai-wide{grid-column:1/-1}.ai-dialog-title{display:flex;align-items:center;justify-content:space-between;padding:20px 24px}.ai-presets,.ai-check-row,.ai-catalog-choice{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:20px}.ai-check-row{margin:20px 0}.ai-catalog-choice :deep(.v-input){min-width:180px;flex:1}.ai-model-heading{display:flex;align-items:center;justify-content:space-between;margin-top:24px}.ai-model-heading .ai-title{margin:0}.ai-model-editor{margin-top:16px;padding:16px;border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:8px}.ai-model-options{display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin-top:12px}.ai-model-options :deep(.v-input){flex:1;min-width:115px}.ai-dialog-actions{border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));padding:12px 24px}.ai-answer{overflow-wrap:anywhere;font-size:13px;margin-top:16px}.ai-editor{max-height:90vh}
@media(max-width:600px){.ai-bindings,.ai-form-grid,.ai-model-fields{grid-template-columns:1fr;gap:16px}.ai-service{gap:10px;align-items:flex-start;flex-wrap:wrap}.ai-row-actions{margin-left:auto}.ai-dialog-title{padding:16px}.ai-model-editor{padding:12px}.ai-model-options :deep(.v-input){min-width:105px}}
</style>
