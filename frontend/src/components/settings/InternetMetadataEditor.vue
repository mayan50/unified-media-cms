<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import SourcePriorityCards from '../../components/settings/SourcePriorityCards.vue'
import SettingsSaveBar from '../../components/settings/SettingsSaveBar.vue'
import api from '../../api'
import { getInternetSettings, saveInternetSettings, testInternetSearch, type InternetConfiguration, type InternetSettings, type SearchOutcome, type SearchProvider } from '../../api/internetMetadata'
import { extractApiError } from '../../utils/apiError'
import { useToast } from '../../composables/useToast'
import WebSearchSettings from '../../components/settings/WebSearchSettings.vue'
import InternetExtractionPreview from '../../components/settings/InternetExtractionPreview.vue'

const props=defineProps<{embedded?:boolean;disabled?:boolean}>()
const emit=defineEmits<{state:[value:{configuration:InternetConfiguration|null;dirty:boolean;valid:boolean;busy:boolean;reason:string}]}>()
const { t } = useI18n(), { toast } = useToast(), route = useRoute(), router = useRouter()
const configuration = ref<InternetConfiguration | null>(null), providers = ref<SearchProvider[]>([])
const modelOptions = ref<{ title: string; value: string; id: string | null; serviceId: string; modelKey: string }[]>([])
const loading = ref(false), saving = ref(false), searching = ref(false), error = ref(''), modelError = ref(''), baseline = ref('')
const extracting=ref(false)
const query = ref(''), outcome = ref<SearchOutcome | null>(null), searchConfirm = ref(false)
const configuring = ref<SearchProvider | null>(null), providerBusy = ref(false), providerDirty = ref(false)
const discardConfirm = ref(false)
let confirmResolve: ((value: boolean) => void) | null = null
let alive = true
const busy = computed(() => !!props.disabled || loading.value || saving.value || searching.value || providerBusy.value || extracting.value)
const providerNames=computed(()=>Object.fromEntries(providers.value.map(p=>[p.id,p.name])))
const dirty = computed(() => !!configuration.value && JSON.stringify(configuration.value) !== baseline.value)
const enabled = computed(() => configuration.value?.providers.filter(choice => choice.enabled) ?? [])
const ready = computed(() => enabled.value.length > 0 && enabled.value.every(choice => providers.value.some(p => p.id === choice.providerId && p.available && (p.configured ?? p.keyConfigured))))
const modelValue = computed({ get: () => configuration.value?.modelSelection ? JSON.stringify([configuration.value.modelSelection.serviceId,configuration.value.modelSelection.modelKey]) : (configuration.value?.modelId ? modelOptions.value.find(m => m.id === configuration.value?.modelId)?.value ?? configuration.value.modelId : null), set: (value: string | null) => { if (!configuration.value) return; const model = modelOptions.value.find(m => m.value === value); configuration.value.modelId = model?.id ?? null; configuration.value.modelSelection = model ? {serviceId:model.serviceId,modelKey:model.modelKey} : null } })
const knownModel = computed(() => !modelValue.value || modelOptions.value.some(model => model.value === modelValue.value))
const rows = computed(() => configuration.value?.providers.map(choice => ({ choice, provider: providers.value.find(p => p.id === choice.providerId)! })) ?? [])
const announcement = ref('')
const sourceCards = computed(() => rows.value.map(({choice,provider}) => ({id:choice.providerId,name:provider.name,enabled:choice.enabled,disabled:!provider.available && !choice.enabled,configurationDisabled:!provider.available,selectionLabel:t('internetMetadata.enableProvider',{name:provider.name}),dragLabel:t('internetMetadata.reorder',{name:provider.name}),status:t(!provider.available ? 'internetMetadata.unavailable' : (provider.configured ?? provider.keyConfigured) ? 'pluginConfig.ready' : 'pluginConfig.incomplete'),warning:!provider.available || !(provider.configured ?? provider.keyConfigured)})))
function setEnabled(id: string,value: boolean) { const choice=configuration.value?.providers.find(p=>p.providerId===id); if(choice) choice.enabled=value }
function configureProvider(id: string) { configuring.value=providers.value.find(p=>p.id===id) ?? null }
function providerName(id: string) { return providers.value.find(p => p.id === id)?.name ?? id }
function accept(data: InternetSettings) { configuration.value = data.configuration; providers.value = data.providers; baseline.value = JSON.stringify(data.configuration) }
function fail(e: unknown) { error.value = extractApiError(e, t('internetMetadata.failed')).message }
async function loadModels() {
  modelError.value = ''
  try {
    const { data } = await api.get<{ services: { id: string; name: string; models: { id: string; name: string; modelKey: string }[]; modelCatalog?: {models: string[]} | null }[] }>('/ai')
    if (alive) modelOptions.value = data.services.flatMap(service => [...new Set([...(service.modelCatalog?.models ?? []),...service.models.map(m=>m.modelKey)])].map(key => { const model=service.models.find(m=>m.modelKey===key); return { value: JSON.stringify([service.id,key]),id:model?.id ?? null,serviceId:service.id,modelKey:key,title:service.name+' / '+(model?.name || key) } }))
  } catch { if (alive) modelError.value = t('internetMetadata.modelLoadFailed') }
}
async function load() {
  if (busy.value) return
  loading.value = true; error.value = ''
  try {
    const { data } = await getInternetSettings()
    if (!alive) return
    accept(data); await loadModels()
    const id = route.query.provider
    if (typeof id === 'string') configuring.value = providers.value.find(p => p.id === id && p.available) ?? null
  } catch (e) { if (alive) fail(e) }
  finally { loading.value = false }
}
async function save() {
  if (busy.value || !configuration.value || !knownModel.value || modelError.value) return
  saving.value = true; error.value = ''
  try { const { data } = await saveInternetSettings(configuration.value); if (alive) { accept(data); toast.success(t('webSearch.saved')) } }
  catch (e) { if (alive) fail(e) }
  finally { saving.value = false }
}
function move(id: string, target: number) {
  if (busy.value || !configuration.value || target < 0 || target >= configuration.value.providers.length) return
  const choices = [...configuration.value.providers], index = choices.findIndex(c => c.providerId === id)
  if (index === target || index < 0) return
  choices.splice(target, 0, ...choices.splice(index, 1)); configuration.value.providers = choices
  announcement.value = t('internetMetadata.moved', { name: providerName(id), position: target + 1 })
}
watch(() => JSON.stringify(configuration.value), () => { outcome.value = null })
watch(query, () => { outcome.value = null })
async function search() {
  searchConfirm.value = false
  if (busy.value || !configuration.value || !ready.value || !query.value.trim()) return
  searching.value = true; error.value = ''; outcome.value = null
  try { const { data } = await testInternetSearch(query.value.trim(), configuration.value); if (alive) outcome.value = data }
  catch (e) { if (alive) fail(e) }
  finally { searching.value = false }
}
function allowDiscard(): Promise<boolean> {
  discardConfirm.value = true
  return new Promise(resolve => { confirmResolve = resolve })
}
function discard(value: boolean) { discardConfirm.value = false; confirmResolve?.(value); confirmResolve = null }
async function closeProvider() {
  if (providerBusy.value || providerDirty.value && !await allowDiscard()) return
  configuring.value = null; providerDirty.value = false
  if (route.query.provider) { const query = { ...route.query }; delete query.provider; void router.replace({ query }) }
}
async function providerSaved() {
  // Only refresh status; never overwrite unsaved outer ordering/model/mode drafts.
  try { const { data } = await getInternetSettings(); if (alive) providers.value = data.providers }
  catch (e) { if (alive) fail(e) }
  outcome.value = null
}
if(!props.embedded)onBeforeRouteLeave(async () => {
  if (busy.value) return false
  return !dirty.value && !providerDirty.value || await allowDiscard()
})
function beforeUnload(event: BeforeUnloadEvent) { if (dirty.value || providerDirty.value || busy.value) { event.preventDefault(); event.returnValue = '' } }
onMounted(() => { if(!props.embedded)window.addEventListener('beforeunload', beforeUnload); void load() })
onBeforeUnmount(() => { alive = false; confirmResolve?.(false); window.removeEventListener('beforeunload', beforeUnload) })
const valid=computed(()=>!!configuration.value&&!loading.value&&knownModel.value&&!modelError.value&&(!enabled.value.length||ready.value))
const validityReason=computed(()=>loading.value?t('common.loading'):!configuration.value?t('organizerInternet.loadFailed'):modelError.value||(!knownModel.value?t('internetMetadata.modelMissing'):enabled.value.length&&!ready.value?t('internetMetadata.configureEnabled'):''))
watch([configuration,dirty,valid,busy,validityReason],()=>emit('state',{configuration:configuration.value?JSON.parse(JSON.stringify(configuration.value)):null,dirty:dirty.value,valid:valid.value,busy:busy.value,reason:validityReason.value}),{deep:true,immediate:true})
function acceptConfiguration(value:InternetConfiguration){configuration.value=JSON.parse(JSON.stringify(value));baseline.value=JSON.stringify(configuration.value)}
defineExpose({acceptConfiguration,load})
</script>

<template>
  <div :class="['internet-settings',{'page-view':!embedded,'internet-embedded':embedded}]">
<div :class="['internet-content',{'page-body':!embedded}]"><div class="settings-content"><header v-if="!embedded" class="internet-heading page-heading"><div><h1>{{ t('internetMetadata.title') }}</h1><p class="page-heading-description">{{ t('internetMetadata.hint') }}</p></div></header>
      <v-progress-linear v-if="busy" indeterminate color="primary" />
      <v-alert v-if="error" type="error" density="compact" variant="tonal" role="alert" class="mb-4">{{ error }}</v-alert>
      <v-btn v-if="!configuration && !loading" @click="load">{{ t('common.retry') }}</v-btn>
      <template v-if="configuration">
        <div class="internet-preferences">
        <section class="settings-section">
          <component :is="embedded?'h3':'h2'">{{ t('internetMetadata.extraction') }}</component>
          <v-autocomplete v-model="modelValue" :items="modelOptions" :label="t('internetMetadata.model')" variant="outlined" density="comfortable" clearable :disabled="busy || !!modelError" hide-details class="mt-4" />
          <p v-if="!knownModel" class="text-error text-caption mt-2" role="alert">{{ t('internetMetadata.modelMissing') }}</p>
          <div v-if="modelError" role="alert" class="text-error mt-2">{{ modelError }} <v-btn size="small" variant="text" :disabled="busy" @click="loadModels">{{ t('common.retry') }}</v-btn></div>
          <v-btn v-if="!modelOptions.length && !modelError" to="/settings/llm" variant="text" size="small" class="mt-2">{{ t('internetMetadata.manageModels') }}</v-btn>
          <p class="text-caption text-medium-emphasis mt-2">{{ t('internetExtraction.stageHint') }}</p>
        </section>
        <section class="settings-section">
          <component :is="embedded?'h3':'h2'">{{ t('internetMetadata.mode') }}</component>
          <v-radio-group v-model="configuration.mode" :disabled="busy" inline hide-details class="search-mode-options mt-2">
            <v-radio value="SEQUENTIAL" :label="t('internetMetadata.sequential')" />
            <v-radio value="ALL" :label="t('internetMetadata.all')" />
          </v-radio-group>
          <p class="text-caption text-medium-emphasis mt-2">{{ t(configuration.mode === 'ALL' ? 'internetMetadata.allHint' : 'internetMetadata.sequentialHint') }}</p>
        </section>
        </div>
        <section class="settings-section">
          <component :is="embedded?'h3':'h2'">{{ t('internetMetadata.providers') }}</component>
          <p class="text-caption text-medium-emphasis my-3">{{ t('internetMetadata.orderHint') }}</p>
          <SourcePriorityCards :items="sourceCards" :disabled="busy" search @enabled="setEnabled" @move="move" @configure="configureProvider" />
          <span class="sr-only" role="status" aria-live="polite">{{ announcement }}</span>
          <p v-if="!rows.length" class="text-caption text-medium-emphasis">{{ t('internetMetadata.noProviders') }}</p>
          <p v-if="enabled.length && !ready" class="text-caption text-warning mt-2">{{ t('internetMetadata.configureEnabled') }}</p>
        </section>
        <details class="internet-tests"><summary>{{t('internetMetadata.tests')}}</summary>
        <section class="settings-section">
          <component :is="embedded?'h3':'h2'">{{ t('webSearch.test') }}</component>
          <div class="internet-search-row mt-3"><v-text-field v-model="query" :label="t('webSearch.query')" maxlength="500" hide-details :disabled="busy" /><v-btn variant="tonal" :disabled="busy || !ready || !query.trim()" @click="searchConfirm = true">{{ t('webSearch.search') }}</v-btn></div>
          <p class="text-caption text-medium-emphasis mt-2">{{ t('internetMetadata.testHint') }}</p>
          <template v-if="outcome">
            <ol class="search-attempts mt-4" :aria-label="t('internetMetadata.attempts')"><li v-for="attempt in outcome.attempts" :key="attempt.providerId" :class="['FOUND','EMPTY'].includes(attempt.status) ? 'text-medium-emphasis' : 'text-warning'">{{ providerName(attempt.providerId) }}：{{ t('internetMetadata.status.' + attempt.status, { count: attempt.results }) }}</li></ol>
            <p v-if="!outcome.results.length" role="status" class="mt-3">{{ t(outcome.attempts.some(a => !['FOUND','EMPTY'].includes(a.status)) ? 'internetMetadata.noResultsWithFailure' : 'webSearch.empty') }}</p>
            <ol class="internet-results"><li v-for="result in outcome.results" :key="result.url"><a :href="result.url" target="_blank" rel="noopener noreferrer">{{ result.title }}</a><p>{{ result.description }}</p><p class="text-caption text-medium-emphasis">{{ result.providerIds.map(providerName).join(' · ') }}</p></li></ol>
          </template>
        </section>
        <section class="settings-section">
          <InternetExtractionPreview :configuration="configuration" :ready="ready&&!modelError&&knownModel" :disabled="loading||saving||searching||providerBusy" :provider-names="providerNames" @busy="extracting=$event" />
        </section>
        </details>
        <SettingsSaveBar v-if="!embedded" :dirty="dirty" :busy="saving" :disabled="busy || !dirty || !knownModel || !!modelError || enabled.length > 0 && !ready" :reason="!knownModel?t('internetMetadata.modelMissing'):modelError?modelError:enabled.length>0&&!ready?t('internetMetadata.configureEnabled'):''" @save="save"/>
      </template>
    </div></div>
    <v-dialog :model-value="configuring !== null" scrollable max-width="820" :persistent="providerBusy" @update:model-value="value => { if (!value) void closeProvider() }">
      <v-card v-if="configuring" class="configuration-dialog-card"><v-card-title class="configuration-dialog-title"><span>{{ t('coverStyle.configurePlugin', { name: configuring.name }) }}</span><v-btn icon="mdi-close" variant="text" size="small" :disabled="providerBusy" :aria-label="t('coverStyle.close')" @click="closeProvider" /></v-card-title><v-card-text class="configuration-dialog-content"><WebSearchSettings :key="configuring.id" :provider-id="configuring.id" @busy="providerBusy = $event" @dirty="providerDirty = $event" @saved="providerSaved" /></v-card-text></v-card>
    </v-dialog>
    <v-dialog v-model="searchConfirm" max-width="450"><v-card><v-card-title>{{ t('webSearch.confirmTitle') }}</v-card-title><v-card-text>{{ t(configuration?.mode === 'ALL' ? 'internetMetadata.confirmAll' : 'internetMetadata.confirmSequential', { count: enabled.length }) }}</v-card-text><v-card-actions><v-spacer /><v-btn @click="searchConfirm = false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="search">{{ t('webSearch.confirmSearch') }}</v-btn></v-card-actions></v-card></v-dialog>
    <v-dialog :model-value="discardConfirm" persistent max-width="420"><v-card><v-card-title>{{ t('internetMetadata.discardTitle') }}</v-card-title><v-card-text>{{ t('internetMetadata.discardHint') }}</v-card-text><v-card-actions><v-spacer /><v-btn @click="discard(false)">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="discard(true)">{{ t('internetMetadata.discard') }}</v-btn></v-card-actions></v-card></v-dialog>
  </div>
</template>

<style scoped>
.internet-settings { --settings-content-width:864px; }
.internet-content { max-width:none!important; width:100%; align-self:stretch!important; padding:32px; }
.settings-content { max-width:864px; width:100%; }
.internet-heading { margin-bottom:36px; }
.internet-heading h1 { font-size:24px; font-weight:600; margin-bottom:8px; }
.settings-section { margin-bottom:28px; min-width:0; }
.settings-section h2 {font-size:18px;line-height:1.5;font-weight:600}
.settings-section h3 {font-size:15px;line-height:1.5;font-weight:600}
.internet-preferences{display:grid;grid-template-columns:minmax(0,1.1fr) minmax(0,1fr);gap:24px}
.search-mode-options :deep(.v-selection-control-group){flex-wrap:wrap;column-gap:24px}
.search-mode-options :deep(.v-selection-control){flex:0 0 auto}
.internet-heading p {font-size:14px!important}
.internet-save, .internet-search-row { display: flex; align-items: center; gap: 16px; }
.internet-save { margin: 12px 0 30px; }
.internet-search-row :deep(.v-input) { flex: 1; min-width: 0; }
.search-attempts, .internet-results { padding-inline-start: 24px; }
.internet-results li { padding: 12px 0; overflow-wrap: anywhere; }
.internet-results a { color: rgb(var(--v-theme-primary)); }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
@media (max-width:800px) { .internet-preferences{grid-template-columns:minmax(0,1fr);gap:0} }
@media (max-width:650px) { .internet-content {padding:24px 20px} .internet-search-row {flex-wrap:wrap} .internet-search-row :deep(.v-input) {flex-basis:100%} }
.internet-embedded .internet-content{padding:0!important;max-width:none!important;width:100%}.internet-embedded .settings-content{max-width:none}.internet-embedded{min-width:0}
.internet-tests{background:rgb(var(--v-theme-surface-variant));border-radius:10px;margin-top:4px;padding:0 16px}
.internet-tests>summary{font-size:14px;font-weight:600;line-height:1.5;cursor:pointer;padding:14px 0;min-height:48px}
.internet-tests>summary:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:4px;border-radius:4px}
.internet-tests[open]>summary{margin-bottom:8px}.internet-tests>.settings-section:last-child{margin-bottom:0;padding-bottom:20px}
.internet-tests :deep(.extraction-preview){margin-top:0}
.internet-embedded .settings-section{margin-bottom:24px}
</style>
