<script setup lang="ts">
import {computed,onMounted,onBeforeUnmount,nextTick,ref,watch} from 'vue'
import {onBeforeRouteLeave,useRoute} from 'vue-router'
import SourcePriorityCards from '../../components/settings/SourcePriorityCards.vue'
import OrganizerConfigurationSection from '../../components/settings/OrganizerConfigurationSection.vue'
import BasicMetadataExtractionSection from '../../components/settings/BasicMetadataExtractionSection.vue'
import OrganizerTextAnalysisOptions from '../../components/settings/OrganizerTextAnalysisOptions.vue'
import SettingsSaveBar from '../../components/settings/SettingsSaveBar.vue'
import PluginConfigurationDialog from '../../components/settings/PluginConfigurationDialog.vue'
import {type PluginConfigurationTarget} from '../../components/settings/pluginConfigurationEditors'
import InternetMetadataEditor from '../../components/settings/InternetMetadataEditor.vue'
import type {InternetConfiguration} from '../../api/internetMetadata'
import type {InternetSupplementPolicy,TargetConflictPolicy} from '../../api/endpoints'
import {useToast} from '@/composables/useToast'
import {useI18n} from 'vue-i18n'
import {getOrganizerCapabilities,getOrganizerDefaultPolicy,getStorageRoutings,saveOrganizerDefaults,type OrganizerCapability} from '../../api/endpoints'
import {extractApiError} from '../../utils/apiError'
import {moveSource,orderedSources,prioritiesForOrder} from '../../utils/sourceOrder'
import {ENRICHMENT_CATEGORY,categoryDefinition,sourceCategoriesFor,sourceCategoryFor,type SourceCategoryDefinition} from '../../utils/sourceCategories'
const {t,locale}=useI18n(),loading=ref(true),loaded=ref(false),saving=ref(false),error=ref(''),saved=ref(false)
const errorOperation=ref<'load'|'save'>('load')
watch(saved,value=>{if(value)useToast().toast.success(t('organizer.settingsSaved'))})
const capabilities=ref<OrganizerCapability[]>([]),selected=ref<Record<string,boolean>>({}),retries=ref(3),exhausted=ref<'continue'|'stop'>('continue'),targetConflictPolicy=ref<TargetConflictPolicy>('ASK')
const ruleCounts=ref<{global:number;library:number}|null>(null)
const rulesLoading=ref(true), rulesError=ref('')
const conflictPolicyItems=computed(()=>([
  {title:t('targetConflict.policies.ASK'),value:'ASK'},
  {title:t('targetConflict.policies.SKIP'),value:'SKIP'},
  {title:t('targetConflict.policies.OVERWRITE'),value:'OVERWRITE'},
  {title:t('targetConflict.policies.LARGER'),value:'LARGER'},
  {title:t('targetConflict.policies.NEWER'),value:'NEWER'},
  {title:t('targetConflict.policies.LATEST'),value:'LATEST'},
]))
const baseline=ref('')
const identityAi=ref(true)
const recognizeFragments=ref(true),compareTexts=ref(true)
const internetSupplement=ref<InternetSupplementPolicy>({enabled:false,requiredFields:['summary','tags','categories']})
const internetEditor=ref<InstanceType<typeof InternetMetadataEditor>|null>(null)
const internetState=ref<{configuration:InternetConfiguration|null;dirty:boolean;valid:boolean;busy:boolean;reason?:string}>({configuration:null,dirty:false,valid:false,busy:true,reason:t('common.loading')})
const route=useRoute(),discardConfirm=ref(false)
let discardResolve:((value:boolean)=>void)|null=null
onBeforeRouteLeave(()=>{
  if(saving.value)return false
  if(!dirty.value)return true
  if(internetState.value.busy)return false
  discardConfirm.value=true;return new Promise<boolean>(resolve=>{discardResolve=resolve})
})
function discard(value:boolean){discardConfirm.value=false;discardResolve?.(value);discardResolve=null}
function beforeUnload(event:BeforeUnloadEvent){if(dirty.value||saving.value){event.preventDefault();event.returnValue=''}}
const extensionOrder=ref<string[]>([])
const extensions=computed(()=>extensionOrder.value.flatMap(id=>capabilities.value.filter(item=>item.id===id)))
const configuring=ref<PluginConfigurationTarget|null>(null),configurationError=ref(false)
const extensionCards=computed(()=>extensions.value.map(item=>({id:item.id,name:item.name,enabled:!!selected.value[item.id],status:item.configured?item.description:item.reason,warning:!item.configured,category:'enrichment',categoryLabel:categoryLabel(ENRICHMENT_CATEGORY)})))
async function refreshExtensions(){try{capabilities.value=(await getOrganizerCapabilities()).data;configurationError.value=false}catch{configurationError.value=true}}
const draft=()=>JSON.stringify({selected:selected.value,identityAi:identityAi.value,retries:retries.value,exhausted:exhausted.value,targetConflictPolicy:targetConflictPolicy.value,order:sourceOrder.value,extensions:extensionOrder.value,internetSupplement:internetSupplement.value,recognizeFragments:recognizeFragments.value,compareTexts:compareTexts.value})
const dirty=computed(()=>loaded.value&&(draft()!==baseline.value||internetState.value.dirty))
const sourceOrder=ref<string[]>([]),originalOrder=ref<string[]>([]),orderAnnouncement=ref('')
const sources=computed(()=>sourceOrder.value.flatMap(id=>capabilities.value.filter(item=>item.id===id)))
/** 公共词条尚未合入时按当前语言显示内置文案，绝不显示裸 i18n key。 */
const categoryLabel=(def:SourceCategoryDefinition)=>{const value=t(def.i18nKey);return value===def.i18nKey?(locale.value==='en'?def.labelEn:def.label):value}
const categoryOptions=(defs:SourceCategoryDefinition[])=>defs.map(def=>({id:def.id,label:categoryLabel(def)}))
const sourceCategoryDefs=computed(()=>sourceCategoriesFor(sources.value))
const sourceCards=computed(()=>sources.value.map(source=>{
  const category=sourceCategoryFor(source)
  return {id:source.id,name:source.name,enabled:!!selected.value[source.id],category,categoryLabel:categoryLabel(categoryDefinition(category))}
}))
const priorities=ref<Record<string,number>>({})
const retryValid=computed(()=>Number.isSafeInteger(Number(retries.value))&&Number(retries.value)>=0&&Number(retries.value)<=10&&String(retries.value).trim()!=='')
const priorityValid=(value:unknown)=>Number.isSafeInteger(value)&&Number(value)>=-1000&&Number(value)<=1000
const valid=computed(()=>!configurationError.value&&internetState.value.valid&&retryValid.value&&Object.values(priorities.value).every(priorityValid)&&extensions.value.every(item=>!selected.value[item.id]||item.configured))
/** 保存不可用的原因：读失败、互联网配置待完善、重试次数非法、已选能力未配置，分别说明。 */
const saveReason=computed(()=>configurationError.value?t('organizer.statusReadFailed'):!internetState.value.valid?internetState.value.reason:!retryValid.value?t('organizer.retryInvalid'):!valid.value?t('organizerExtensions.configureFirst'):'')
function reorder(id:string,target:number){
  if(saving.value||target<0||target>=sourceOrder.value.length||sourceOrder.value.indexOf(id)===target)return
  sourceOrder.value=moveSource(sourceOrder.value,id,target)
  orderAnnouncement.value=t('organizer.sourceMoved',{name:capabilities.value.find(item=>item.id===id)?.name,position:target+1})
}
async function loadRuleCounts(){
  rulesLoading.value=true;rulesError.value=''
  try{const {data}=await getStorageRoutings();ruleCounts.value={global:data.filter(rule=>!rule.libraryId).length,library:data.filter(rule=>rule.libraryId).length}}
  catch(e){rulesError.value=extractApiError(e,t('organizer.currentRulesUnavailable')).message}
  finally{rulesLoading.value=false}
}
async function load(){loading.value=true;loaded.value=false;error.value='';try{
  const [sources,defaults]=await Promise.all([getOrganizerCapabilities(),getOrganizerDefaultPolicy()])
  capabilities.value=sources.data;selected.value=Object.fromEntries(sources.data.filter(source=>source.group!=='extraction').map(source=>[source.id,defaults.data.capabilities?.[source.id]??source.enabledByDefault]))
  priorities.value=Object.fromEntries(sources.data.filter(source=>source.id.startsWith('metadata.')).map(source=>[source.id,defaults.data.sourcePriorities?.[source.id]??0]))
  sourceOrder.value=orderedSources(sources.data.filter(source=>source.id.startsWith('metadata.')),priorities.value).map(source=>source.id)
  const available=sources.data.filter(item=>item.group==='enrichment').map(item=>item.id)
  extensionOrder.value=[...new Set([...(defaults.data.extensionOrder??[]).filter(id=>available.includes(id)),...available])]
  originalOrder.value=[...sourceOrder.value];orderAnnouncement.value=''
  internetSupplement.value=defaults.data.internetSupplement??{enabled:false,requiredFields:['summary','tags','categories']}
  identityAi.value=defaults.data.capabilities?.identityAi??defaults.data.identityAi??true
  recognizeFragments.value=defaults.data.recognizeFragments??true;compareTexts.value=defaults.data.compareTexts??true
  retries.value=defaults.data.retries;exhausted.value=defaults.data.exhausted;targetConflictPolicy.value=defaults.data.targetConflictPolicy??'ASK';loaded.value=true;baseline.value=draft()
}catch(e){errorOperation.value='load';error.value=extractApiError(e,t('organizer.settingsLoadFailed')).message}finally{loading.value=false}}
async function save(){if(!valid.value||saving.value||internetState.value.busy||!loaded.value)return;saving.value=true;error.value='';saved.value=false;try{
  const savedOrder=[...sourceOrder.value]
  const nextPriorities=prioritiesForOrder(sourceOrder.value,originalOrder.value,priorities.value)
  const result=await saveOrganizerDefaults({capabilities:{...selected.value,identityAi:identityAi.value},retries:Number(retries.value),exhausted:exhausted.value,targetConflictPolicy:targetConflictPolicy.value,sourcePriorities:nextPriorities,extensionOrder:extensionOrder.value,internetSupplement:internetSupplement.value,recognizeFragments:recognizeFragments.value,compareTexts:compareTexts.value,...(internetState.value.dirty?{internetConfiguration:internetState.value.configuration!}:{})})
  if(result.data.internetConfiguration)internetEditor.value?.acceptConfiguration(result.data.internetConfiguration)
  priorities.value=nextPriorities;originalOrder.value=savedOrder;baseline.value=draft();saved.value=true
}catch(e){errorOperation.value='save';error.value=extractApiError(e,t('organizer.settingsSaveFailed')).message}finally{saving.value=false}}
function jumpToSection(id: string) {
  document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
onMounted(()=>{window.addEventListener('beforeunload',beforeUnload);void load();void loadRuleCounts()})
watch([loaded,()=>route.hash],async([ready,hash])=>{
  if(!ready||hash!=='#internet')return
  await nextTick()
  document.getElementById('internet')?.scrollIntoView()
})
onBeforeUnmount(()=>{window.removeEventListener('beforeunload',beforeUnload);discardResolve?.(false)})
</script>
<template>
  <div class="page-view organizer-settings">
    <div class="page-body settings-body"><div class="settings-content">
      <header class="organizer-heading page-heading"><div><h1>{{t('organizer.settingsTitle')}}</h1><p class="page-heading-description">{{t('organizer.settingsHint')}}</p></div></header>
      <nav v-if="!loading&&loaded" class="organizer-anchor-nav" aria-label="配置分区跳转">
        <button type="button" class="org-anchor-pill" @click="jumpToSection('section-rules')">规则与冲突</button>
        <button type="button" class="org-anchor-pill" @click="jumpToSection('basic-extraction')">基础提取</button>
        <button type="button" class="org-anchor-pill" @click="jumpToSection('sources-heading')">来源优先级</button>
        <button type="button" class="org-anchor-pill" @click="jumpToSection('internet')">联网补充</button>
        <button type="button" class="org-anchor-pill" @click="jumpToSection('enrichment-heading')">扩展能力</button>
        <button type="button" class="org-anchor-pill" @click="jumpToSection('failure-heading')">失败策略</button>
      </nav>
      <section id="section-rules" class="organizer-effective" data-testid="organizer-effective-rules">
        <div class="organizer-effective-head">
          <h2>{{t('organizer.currentRulesTitle')}}</h2>
          <div class="organizer-links">
            <v-btn variant="text" size="small" to="/settings/routing" data-testid="organizer-open-routing">{{t('organizer.manageRouting')}}</v-btn>
            <v-btn variant="text" size="small" to="/settings/resource-libraries" data-testid="organizer-open-libraries">{{t('organizer.manageLibraries')}}</v-btn>
          </div>
        </div>
        <p v-if="rulesLoading" class="organizer-effective-count" role="status">{{t('organizer.currentRulesLoading')}}</p>
        <div v-else-if="rulesError" class="organizer-effective-count" role="status">{{rulesError}} <v-btn variant="text" size="small" @click="loadRuleCounts">{{t('common.retry')}}</v-btn></div>
        <p v-else-if="ruleCounts" class="organizer-effective-count">{{ruleCounts.global||ruleCounts.library?t('organizer.currentRules',{global:ruleCounts.global,library:ruleCounts.library}):t('organizer.currentRulesEmpty')}}</p>
        <p class="organizer-effective-hint">{{t('organizer.currentRulesHint')}}</p>
        <div v-if="loaded" class="organizer-conflict">
          <v-select v-model="targetConflictPolicy" :disabled="saving" variant="outlined" density="comfortable" hide-details="auto" :label="t('targetConflict.policyLabel')" :items="conflictPolicyItems" data-testid="global-conflict-policy-select"/>
          <p class="organizer-effective-hint">{{t('targetConflict.policyHint')}}</p>
        </div>
      </section>
      <v-progress-linear v-if="loading" indeterminate/>
      <p v-if="loading" class="settings-loading" role="status" data-testid="organizer-loading">{{t('organizer.settingsLoading')}}</p>
      <v-alert v-if="error" type="error" variant="tonal" class="mb-4" data-testid="organizer-error">{{error}}<v-btn variant="text" :disabled="loading||saving||(errorOperation==='save'&&!valid)" @click="errorOperation==='save'?save():load()">{{errorOperation==='save'?t('organizer.retrySave'):t('organizer.retryLoad')}}</v-btn></v-alert>
      <v-alert v-if="!loading&&loaded&&!valid&&saveReason&&!configurationError" type="warning" variant="tonal" class="mb-4" data-testid="organizer-incomplete">{{t('organizer.incompleteHint',{reason:saveReason})}}</v-alert>
      <template v-if="!loading&&loaded">
        <BasicMetadataExtractionSection v-model:identity-ai="identityAi" show-identity-ai :items="capabilities.filter(item=>item.group==='extraction')" :disabled="saving" @configure="item=>configuring=item"/>
        <OrganizerTextAnalysisOptions v-model:recognize-fragments="recognizeFragments" v-model:compare-texts="compareTexts" :disabled="saving"/>
        <v-alert v-if="configurationError" type="warning" variant="tonal" class="mb-4">{{t('organizer.statusReadFailed')}}<v-btn variant="text" @click="refreshExtensions">{{t('common.retry')}}</v-btn></v-alert>
        <OrganizerConfigurationSection heading-id="sources-heading" :title="t('organizer.sourcesTitle')" :description="t('organizer.sourcesHint')"><SourcePriorityCards :items="sourceCards" :disabled="saving" batch :categories="categoryOptions(sourceCategoryDefs)" @configure="id=>configuring=sources.find(item=>item.id===id)??null" @enabled="(id,value)=>selected[id]=value" @move="reorder" /><div v-if="!sources.length" class="source-empty"><span>{{t('organizer.noSources')}}</span><v-btn size="small" variant="text" to="/settings/plugins">{{t('settings.pluginManagement')}}</v-btn></div><p class="sr-only" role="status" aria-live="polite">{{orderAnnouncement}}</p></OrganizerConfigurationSection>
        <OrganizerConfigurationSection id="internet" heading-id="internet-heading" :title="t('internetMetadata.title')"><div class="internet-enablement"><v-switch v-model="internetSupplement.enabled" :disabled="saving" :label="t('organizerInternet.enabled')" color="primary" hide-details density="compact"/><p class="section-description">{{t('organizerInternet.hint')}}</p></div><InternetMetadataEditor ref="internetEditor" embedded :disabled="saving" @state="internetState=$event"/></OrganizerConfigurationSection>
        <OrganizerConfigurationSection class="enrichment-section" heading-id="enrichment-heading" :title="t('organizerExtensions.title')" :description="t('organizerExtensions.hint')">
          <SourcePriorityCards :items="extensionCards" :disabled="saving" batch :categories="categoryOptions([ENRICHMENT_CATEGORY])" @configure="id=>configuring=extensions.find(item=>item.id===id)??null" @enabled="(id,value)=>selected[id]=value" @move="(id,index)=>{if(index>=0&&index<extensionOrder.length)extensionOrder=moveSource(extensionOrder,id,index)}">
          </SourcePriorityCards>
          <p v-if="extensions.some(item=>selected[item.id]&&!item.configured)" role="status" class="text-caption text-warning mt-2">{{t('organizerExtensions.configureFirst')}}</p>
        </OrganizerConfigurationSection>
        <OrganizerConfigurationSection heading-id="failure-heading" :title="t('organizer.failurePolicy')" :description="t('organizer.retryMeaning')">
          <div class="policy-fields"><v-text-field v-model.number="retries" :disabled="saving" variant="outlined" density="comfortable" type="number" min="0" max="10" :label="t('organizer.retryCount')" :error-messages="retryValid?[]:t('organizer.retryInvalid')" hide-details="auto"/>
            <v-select v-model="exhausted" :disabled="saving" variant="outlined" density="comfortable" hide-details="auto" :label="t('organizer.exhausted')" :items="[{title:t('organizer.continue'),value:'continue'},{title:t('organizer.stop'),value:'stop'}]"/>
          </div>
        </OrganizerConfigurationSection>
        <SettingsSaveBar :dirty="dirty" :saved="saved" :busy="saving" :disabled="!valid||!loaded||internetState.busy||!dirty" :reason="saveReason" @save="save"/>
      </template>
    </div></div>
    <PluginConfigurationDialog v-model="configuring" @updated="refreshExtensions"/>
    <v-dialog :model-value="discardConfirm" persistent max-width="420"><v-card><v-card-title>{{t('internetMetadata.discardTitle')}}</v-card-title><v-card-text>{{t('internetMetadata.discardHint')}}</v-card-text><v-card-actions><v-spacer/><v-btn @click="discard(false)">{{t('common.cancel')}}</v-btn><v-btn color="primary" @click="discard(true)">{{t('internetMetadata.discard')}}</v-btn></v-card-actions></v-card></v-dialog>
  </div>
</template>
<style scoped>
.organizer-settings{min-height:0;flex:1}.settings-body{max-width:none!important;width:100%;align-self:stretch!important;padding:24px 32px 40px}.settings-content{max-width:var(--settings-content-width);width:100%}.organizer-heading{display:flex;align-items:flex-start;justify-content:space-between;gap:16px;margin-bottom:16px}.organizer-heading h1{font-size:22px;font-weight:600;line-height:1.35;margin:0 0 6px}.organizer-heading p{font-size:13.5px;color:rgb(var(--v-theme-on-surface-variant));margin:0}.organizer-heading>.v-btn{flex-shrink:0;margin-top:4px}
.organizer-anchor-nav{display:flex;align-items:center;gap:6px;flex-wrap:wrap;margin-bottom:18px;padding-bottom:12px;border-bottom:1px solid rgb(var(--v-theme-border-color))}
.org-anchor-pill{padding:4px 11px;border-radius:999px;font-size:12px;font-weight:500;color:rgb(var(--v-theme-on-surface-variant));background:rgb(var(--v-theme-surface));border:1px solid rgb(var(--v-theme-border-color));cursor:pointer;transition:border-color .14s,color .14s,background .14s}
.org-anchor-pill:hover{color:rgb(var(--v-theme-on-surface));border-color:rgba(var(--v-theme-primary),.5);background:rgba(var(--v-theme-primary),.08)}
.organizer-links{display:flex;flex-wrap:wrap;gap:4px;justify-content:flex-end}
.organizer-effective{border:1px solid rgb(var(--v-theme-border-color));border-radius:12px;padding:16px 20px;margin-bottom:20px;background:rgb(var(--v-theme-surface));scroll-margin-block:20px}
.organizer-effective-head{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.organizer-effective-head h2{font-size:16px;font-weight:600}
.organizer-effective-count{margin:6px 0 0;font-size:13px;color:rgb(var(--v-theme-on-surface))}
.organizer-effective-hint{margin:6px 0 0;font-size:12px;line-height:1.7;color:rgb(var(--v-theme-on-surface-variant))}
.organizer-conflict{margin-top:16px;padding-top:16px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}
.organizer-conflict :deep(.v-select){max-width:400px}
.organizer-configuration-section{margin-bottom:24px}
.organizer-configuration-section:last-of-type{margin-bottom:0}
.section-description{font-size:13px;line-height:1.7;color:rgb(var(--v-theme-on-surface-variant));margin:6px 0 20px}
.internet-enablement{margin:12px 0 24px}.internet-enablement .section-description{margin:4px 0 0}
.policy-fields{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:20px}
.source-empty{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px;font-size:13px;color:rgb(var(--v-theme-on-surface-variant))}
.sr-only{position:absolute;width:1px;height:1px;padding:0;margin:-1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap;border:0}
.settings-loading{margin:12px 0 0;font-size:13px;color:rgb(var(--v-theme-on-surface-variant))}
@media(max-width:650px){.settings-body{padding:24px 20px}.organizer-heading{flex-wrap:wrap;margin-bottom:24px}.organizer-heading h1{font-size:22px}.organizer-configuration-section{margin-bottom:20px}.policy-fields{grid-template-columns:minmax(0,1fr)}.section-description{margin-bottom:18px}}
</style>
