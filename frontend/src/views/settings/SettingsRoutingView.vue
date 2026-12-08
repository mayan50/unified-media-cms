<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getStorageRoutings, createStorageRouting, updateStorageRouting, deleteStorageRouting } from '../../api/endpoints'
import { listLibraries, type MediaLibrary } from '../../api/resourceLibraries'
import type { StorageRouting } from '../../api/types'
import api from '../../api/index'
import { useToast } from '../../composables/useToast'
import { extractApiError } from '../../utils/apiError'
import RoutingVariableHelp from '../../components/settings/RoutingVariableHelp.vue'
import RoutingTemplateEditor from '../../components/settings/RoutingTemplateEditor.vue'
import RoutingTemplateAssistant from '../../components/settings/RoutingTemplateAssistant.vue'
import SettingsSection from '../../components/settings/SettingsSection.vue'
import { useDictStore } from '../../stores/dict'
const {t}=useI18n();const {toast}=useToast();const dict=useDictStore()
const rules=ref<StorageRouting[]>([]), libraries=ref<MediaLibrary[]>([])
const view=ref<'card'|'list'>('card')
const loading=ref(true), saving=ref(false), error=ref(''), dialog=ref(false), help=ref(false)
const rulePreviews=ref<Record<string,string>>({})
const editId=ref<string|null>(null), preview=ref(''), previewError=ref(''), previewBusy=ref(false)
const previewRevision = ref(0), saveError = ref('')
const sampleLibrary=ref<string|null>(null), sampleRevision=ref(0)
const sample=ref<{relativePath:string;template:string}|null>(null), sampleError=ref('')
const sampleTitle=computed(()=>t('routingRules.sampleBookTitle'))
const sampleAuthor=computed(()=>t('routingRules.sampleBookAuthor'))
const variables=ref<{name:string;scope:string;type:string}[]>([])
const form=ref({libraryId:null as string|null,mediaCategory:'ALL',pathTemplate:'{{asset.title}}/{{material.fileName}}',priority:0})
const scopes=computed(()=>[{title:t('routingRules.global'),value:null},...libraries.value.map(l=>({title:l.name,value:l.id}))])
const effective=computed(()=>({global:rules.value.filter(rule=>!rule.libraryId).length,library:rules.value.filter(rule=>!!rule.libraryId).length}))
const types=computed(()=>[{title:t('common.all'),value:'ALL'},...dict.getOptions('MediaCategory').filter(i=>['BOOK','COMIC','VIDEO','MUSIC','AUDIO','IMAGE'].includes(i.value)).map(i=>({title:i.label,value:i.value}))])
const duplicateRule=computed(()=>rules.value.find(r=>r.id!==editId.value&&(r.libraryId??null)===form.value.libraryId&&r.mediaCategory===form.value.mediaCategory&&r.attachmentRole==='ALL'))
const examples=[
 '{{asset.title}}/{{material.fileName}}',
 '{% if asset.author %}{{asset.author}}/{% endif %}{{asset.title}}/{{material.fileName}}',
 '{% if asset.series %}{{asset.series}}/{% endif %}{{asset.title}}/{{material.fileName}}',
 '{% if asset.categories %}{{asset.categories | first}}/{% endif %}{{asset.title}}/{{material.fileName}}',
 '{{asset.title}}/{% if comic.volume %}卷{{comic.volume}}/{% endif %}{{material.fileName}}',
]
function scopeName(id?:string|null){return id?libraries.value.find(l=>l.id===id)?.name??t('routingRules.unavailableLibrary'):t('routingRules.global')}
function typeName(value:string){return types.value.find(v=>v.value===value)?.title??value}
async function loadRulePreviews(list: StorageRouting[]) {
 const entries = await Promise.all(list.map(async rule => {
  try {
   const {data} = await api.post<{relativePath:string}>('/storage-routings/preview', {
    pathTemplate: rule.pathTemplate,
    mediaCategory: rule.mediaCategory === 'ALL' ? 'BOOK' : rule.mediaCategory,
   })
   return [rule.id, data.relativePath] as const
  } catch { return [rule.id, ''] as const }
 }))
 rulePreviews.value = Object.fromEntries(entries.filter(([, v]) => Boolean(v)))
}
async function load(){loading.value=true;error.value='';try{
 const [r,l,v]=await Promise.all([getStorageRoutings(),listLibraries(),api.get<typeof variables.value>('/storage-routings/variables')]);rules.value=r.data;libraries.value=l.data;variables.value=v.data
 if(sampleLibrary.value&&!libraries.value.some(library=>library.id===sampleLibrary.value))sampleLibrary.value=null
 void loadRulePreviews(rules.value)
}catch(e){error.value=extractApiError(e,t('settings.routingLoadFailed')).message}finally{loading.value=false}}
onMounted(()=>{void dict.fetchAll();void load()})
function open(rule?:StorageRouting){
 editId.value=rule?.id??null
 if(rule){
  form.value={libraryId:rule.libraryId??null,mediaCategory:rule.mediaCategory??'ALL',pathTemplate:rule.pathTemplate??examples[0]!,priority:rule.priority??0}
 }else{
  const taken=(libId:string|null,cat:string)=>rules.value.some(r=>(r.libraryId??null)===libId&&r.mediaCategory===cat&&r.attachmentRole==='ALL')
  let defaultLib:string|null=null, defaultCat='ALL'
  if(taken(null,'ALL')){
   const freeCat=types.value.find(item=>!taken(null,item.value))
   if(freeCat){defaultCat=freeCat.value}
   else{
    const freeLib=libraries.value.find(lib=>!taken(lib.id,'ALL'))
    if(freeLib){defaultLib=freeLib.id;defaultCat='ALL'}
   }
  }
  form.value={libraryId:defaultLib,mediaCategory:defaultCat,pathTemplate:examples[0]!,priority:0}
 }
 preview.value='';previewError.value='';saveError.value='';dialog.value=true
}
async function save(){if(saving.value)return;saving.value=true;saveError.value='';try{
 const payload={...form.value,attachmentRole:'ALL'}
 if(editId.value)await updateStorageRouting(editId.value,payload);else await createStorageRouting(payload)
 dialog.value=false;await load();toast.success(t('toast.saved'))
}catch(e){saveError.value=extractApiError(e,t('toast.saveFailed')).message}finally{saving.value=false}}
async function remove(rule:StorageRouting){if(!await toast.confirm(t('dialog.confirmDelete'),t('settings.deleteRoutingConfirm')))return
 try{await deleteStorageRouting(rule.id);await load()}catch(e){toast.error(extractApiError(e,t('toast.operationFailed')).message)}}
watch([loading,error,sampleLibrary,sampleTitle,sampleAuthor,sampleRevision],async([busy,failure,libraryId,title,author],_,onCleanup)=>{
  sample.value=null;sampleError.value=''
  if(busy||failure)return
  const controller=new AbortController()
  onCleanup(()=>controller.abort())
  try{
    const {data}=await api.post<{relativePath:string;template:string}>('/storage-routings/preview',{
      libraryId,mediaCategory:'BOOK',title,author,fileName:`${title}.txt`,
    },{signal:controller.signal})
    if(!controller.signal.aborted)sample.value=data
  }catch(e){if(!controller.signal.aborted)sampleError.value=extractApiError(e,t('routingRules.sampleFailed')).message}
})
// Preview is pure, debounced, and bound to this editor generation. Stale replies cannot repaint a newer draft.
watch(()=>[dialog.value,form.value.pathTemplate,form.value.mediaCategory,previewRevision.value],([opened],_,onCleanup)=>{
 let current=true;const controller=new AbortController()
 onCleanup(()=>{current=false;controller.abort();clearTimeout(timer)})
 preview.value='';previewError.value='';previewBusy.value=!!opened
 const timer=setTimeout(async()=>{
  if(!opened)return
  if(!form.value.pathTemplate.trim()){previewBusy.value=false;return}
  try{const {data}=await api.post<{relativePath:string}>('/storage-routings/preview',{pathTemplate:form.value.pathTemplate,mediaCategory:form.value.mediaCategory==='ALL'?'BOOK':form.value.mediaCategory},{signal:controller.signal});if(current)preview.value=data.relativePath}
  catch(e){if(current)previewError.value=extractApiError(e,t('routingRules.sampleFailed')).message}
  finally{if(current)previewBusy.value=false}
 },300)
})
</script>

<template>
 <div class="page-view routing-settings">
  <header class="page-toolbar page-heading">
   <div><h1>{{t('routingRules.title')}}</h1><p class="page-heading-description">{{t('routingRules.subtitle')}}</p></div>
   <div class="page-toolbar-right"><v-btn variant="text" append-icon="mdi-arrow-top-right" to="/settings/organizer" data-testid="routing-open-organizer">{{t('routingRules.openOrganizer')}}</v-btn><v-btn variant="text" append-icon="mdi-arrow-top-right" to="/settings/resource-libraries" data-testid="routing-open-libraries">{{t('routingRules.openLibraries')}}</v-btn><v-btn-toggle v-model="view" mandatory density="compact" variant="outlined"><v-btn value="card" icon="mdi-view-grid-outline" :aria-label="t('resourceLibraries.cardView')" /><v-btn value="list" icon="mdi-view-list-outline" :aria-label="t('resourceLibraries.listView')" /></v-btn-toggle><v-btn variant="text" prepend-icon="mdi-help-circle-outline" @click="help=true" data-testid="routing-help">{{t('routingRules.help')}}</v-btn><v-btn color="primary" prepend-icon="mdi-plus" @click="open()" data-testid="routing-new">{{t('routingRules.new')}}</v-btn></div>
  </header>
  <div class="page-body routing-body">
  <div v-if="!loading&&!error" class="routing-summary-bar">
   <p class="routing-effective" data-testid="routing-effective">
     <strong>{{t('routingRules.effective')}}</strong>
     <span v-if="rules.length">{{t('routingRules.effectiveCounts',{global:effective.global,library:effective.library})}}</span>
     <span v-else>{{t('routingRules.effectiveEmpty')}}</span>
   </p>
   <span class="routing-inheritance-note">{{t('routingRules.inheritance')}}</span>
  </div>
  <v-alert v-if="error" type="error" density="compact" data-test="routing-load-error">{{error}}<v-btn variant="text" @click="load">{{t('common.retry')}}</v-btn></v-alert>
  <v-progress-linear v-if="loading" indeterminate />
  <SettingsSection v-if="!loading&&!error" :title="t('routingRules.sampleTitle')" class="routing-sample" data-testid="routing-sample">
   <div class="routing-sample-row">
    <v-select v-model="sampleLibrary" :items="scopes" :label="t('routingRules.scope')" hide-details density="compact" variant="outlined" class="routing-sample-select" data-testid="routing-sample-scope" />
    <div class="routing-sample-output" aria-live="polite" :aria-busy="!sample&&!sampleError">
     <div v-if="sample" class="sample-path">
      <code data-testid="routing-sample-path">{{sample.relativePath}}</code>
      <code v-if="sample.template" class="sample-template" :aria-label="t('routingRules.template')">{{sample.template}}</code>
     </div>
     <p v-else-if="sampleError" class="sample-status">{{sampleError}} <v-btn variant="text" size="small" @click="sampleRevision++">{{t('common.retry')}}</v-btn></p>
     <p v-else class="sample-status">{{t('common.loading')}}</p>
    </div>
   </div>
  </SettingsSection>
  <v-table v-if="view==='list'" class="routing-table"><thead><tr><th>{{t('assetDetail.mediaType')}}</th><th>{{t('routingRules.scope')}}</th><th>{{t('routingRules.template')}}</th><th>归档示例</th><th>{{t('settings.priority')}}</th><th></th></tr></thead><tbody><tr v-for="rule in rules" :key="rule.id"><td>{{typeName(rule.mediaCategory)}}</td><td>{{scopeName(rule.libraryId)}}</td><td><code>{{rule.pathTemplate}}</code></td><td><code class="routing-example-inline">{{rulePreviews[rule.id] || '—'}}</code></td><td>{{rule.priority}}</td><td><v-btn variant="text" size="small" @click="open(rule)">{{t('common.edit')}}</v-btn><v-btn variant="text" size="small" color="error" @click="remove(rule)">{{t('common.delete')}}</v-btn></td></tr></tbody></v-table>
  <div v-else class="routing-grid">
   <v-card v-for="rule in rules" :key="rule.id" variant="flat" class="page-card routing-rule-card" data-testid="routing-card">
    <div class="routing-card-head">
     <div class="routing-card-title">
      <strong>{{typeName(rule.mediaCategory)}}</strong>
      <v-chip size="x-small" variant="tonal">{{scopeName(rule.libraryId)}}</v-chip>
      <span class="routing-card-priority">{{t('settings.priority')}} {{rule.priority}}</span>
     </div>
     <div class="routing-card-actions">
      <v-btn variant="text" size="small" @click="open(rule)">{{t('common.edit')}}</v-btn>
      <v-btn variant="text" size="small" color="error" @click="remove(rule)">{{t('common.delete')}}</v-btn>
     </div>
    </div>
    <code class="routing-template">{{rule.pathTemplate}}</code>
    <div v-if="rulePreviews[rule.id]" class="routing-card-preview">
     <span class="routing-card-preview-k">示例效果</span>
     <code>{{rulePreviews[rule.id]}}</code>
    </div>
   </v-card>
  </div>
  <p v-if="!loading&&!error&&!rules.length" class="routing-empty">{{t('routingRules.empty')}}</p>
  </div>
  <v-dialog v-model="dialog" max-width="1240" scrollable :persistent="saving">
   <v-card data-testid="routing-dialog">
    <v-card-title class="routing-dialog-title">
     <span>{{editId?t('routingRules.edit'):t('routingRules.new')}}</span>
    </v-card-title>
    <v-card-text class="routing-dialog-body">
     <div class="routing-dialog-split">
      <div class="routing-form">
       <div class="routing-form-row"><v-select :disabled="saving" v-model="form.libraryId" :items="scopes" :label="t('routingRules.scope')" data-testid="routing-scope" density="compact" hide-details /><v-select :disabled="saving" v-model="form.mediaCategory" :items="types" :label="t('assetDetail.mediaType')" density="compact" hide-details data-testid="routing-media-category" /><v-text-field :disabled="saving" v-model.number="form.priority" type="number" :label="t('settings.priority')" density="compact" hide-details class="routing-priority-input" :title="t('routingRules.priorityHint')" /></div>
       <v-alert v-if="duplicateRule" type="info" variant="tonal" density="compact">{{t('routingRules.duplicate')}} <v-btn size="small" variant="text" @click="open(duplicateRule)">{{t('common.edit')}}</v-btn></v-alert>
       <RoutingTemplateEditor v-if="dialog" v-model="form.pathTemplate" :variables="variables" :presets="examples" :disabled="saving">
        <template #after-template>
         <div class="routing-result" aria-live="polite" :aria-busy="previewBusy">
          <span class="routing-result-label">{{t('routingRules.result')}}</span>
          <v-progress-linear v-if="previewBusy" indeterminate height="2" />
          <code v-else-if="preview" data-testid="routing-preview">{{preview}}</code>
          <span v-else-if="!previewError" class="text-caption">{{t('routingRules.relativeHint')}}</span>
          <v-alert v-if="previewError" role="alert" type="error" variant="tonal" density="compact" data-testid="routing-preview-error">
           {{previewError}}
           <template #append><v-btn variant="text" size="small" @click="previewRevision++">{{t('common.retry')}}</v-btn></template>
          </v-alert>
         </div>
        </template>
       </RoutingTemplateEditor>
       <RoutingTemplateAssistant v-if="dialog" :media-category="form.mediaCategory" @apply="form.pathTemplate=$event" />
      </div>
      <aside class="routing-help-drawer">
       <RoutingVariableHelp
        compact
        insertable
        examples-only
        :variables="variables"
        :examples="examples"
        @apply-example="tpl => { form.pathTemplate = tpl }"
       />
      </aside>
     </div>
    </v-card-text>
    <v-alert v-if="saveError" role="alert" type="error" variant="tonal" density="compact" class="flex-grow-0 flex-shrink-0 mx-4 mb-2">{{saveError}}</v-alert>
    <v-card-actions><v-spacer /><v-btn :disabled="saving" @click="dialog=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" :loading="saving" :disabled="!form.pathTemplate.trim() || !!duplicateRule || previewBusy || !!previewError" @click="save" data-testid="routing-save">{{t('common.save')}}</v-btn></v-card-actions>
   </v-card>
  </v-dialog>
  <v-dialog v-model="help" max-width="1080" scrollable>
   <v-card data-testid="routing-help-dialog"><v-card-title>{{t('routingRules.help')}}</v-card-title><v-card-text>
    <RoutingVariableHelp :variables="variables" :examples="examples" />
   </v-card-text><v-card-actions><v-spacer /><v-btn @click="help=false">{{t('common.close')}}</v-btn></v-card-actions></v-card>
  </v-dialog>
 </div>
</template>

<style scoped>
.routing-summary-bar{display:flex;align-items:baseline;justify-content:space-between;flex-wrap:wrap;gap:6px 16px;margin-bottom:14px;font-size:12.5px;color:rgb(var(--v-theme-on-surface-variant))}
.routing-effective{display:flex;flex-wrap:wrap;gap:8px;align-items:baseline;margin:0}
.routing-effective strong{color:rgb(var(--v-theme-on-surface));font-weight:600}
.routing-inheritance-note{font-size:12px;opacity:.72}
.routing-sample{margin-bottom:16px}
.routing-sample-row{display:flex;align-items:center;flex-wrap:wrap;gap:12px 18px;margin-top:10px}
.routing-sample-select{flex:0 0 220px;max-width:240px}
.routing-sample-output{min-width:0;flex:1 1 280px}
.sample-path{display:flex;align-items:baseline;flex-wrap:wrap;gap:4px 14px;overflow-wrap:anywhere;font-size:13.5px}
.sample-status,.sample-template{color:rgb(var(--v-theme-on-surface-variant));font-size:12px;opacity:.8}
.routing-grid{display:flex;flex-direction:column;gap:10px}
.routing-rule-card{background:rgb(var(--v-theme-surface))!important;border:1px solid rgb(var(--v-theme-border-color))!important;border-radius:10px!important;padding:14px 18px!important}
.routing-card-head{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.routing-card-title{display:inline-flex;align-items:center;gap:10px;flex-wrap:wrap}
.routing-card-title strong{font-size:14.5px;font-weight:600}
.routing-card-priority{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));font-variant-numeric:tabular-nums}
.routing-card-actions{display:inline-flex;align-items:center;gap:2px}
.routing-template{display:block;margin-top:8px;padding:7px 10px;border-radius:6px;background:rgba(var(--v-theme-on-surface),.035);overflow-wrap:anywhere;font-size:12.5px;font-family:var(--font-mono,monospace);color:rgb(var(--v-theme-on-surface))}
.routing-card-preview{display:flex;align-items:baseline;gap:8px;margin-top:8px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.routing-card-preview-k{flex-shrink:0;opacity:.72}
.routing-card-preview code,.routing-example-inline{font-family:var(--font-mono,monospace);font-size:12px;color:rgb(var(--v-theme-on-surface));opacity:.88;overflow-wrap:anywhere}
.routing-empty{text-align:center;padding:40px}
.routing-dialog-title{display:flex!important;align-items:center;justify-content:space-between;gap:12px}
.routing-dialog-body{padding-top:10px!important}
.routing-dialog-split{display:grid;grid-template-columns:minmax(0,1fr) 390px;gap:20px;align-items:start}
.routing-help-drawer{min-width:0;padding-left:20px;border-left:1px solid rgb(var(--v-theme-border-color))}
.routing-form{display:flex;flex-direction:column;gap:14px;min-width:0}
.routing-form > * { flex-shrink: 0; }
.routing-form-row{display:flex;gap:12px;align-items:flex-start}
.routing-form-row>*{flex:1;min-width:0}
.routing-priority-input{flex:0 0 120px!important}
.routing-result{display:flex;align-items:baseline;flex-wrap:wrap;gap:6px 12px;padding:8px 12px;background:rgba(var(--v-theme-on-surface),.04);border-radius:8px;border:1px solid rgba(var(--v-theme-on-surface),.06)}
.routing-result-label{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));flex-shrink:0}
.routing-result>code{font-size:12.5px;overflow-wrap:anywhere;font-family:var(--font-mono,monospace);color:rgb(var(--v-theme-on-surface))}
@media(max-width:960px){.routing-dialog-split{grid-template-columns:1fr}.routing-help-drawer{padding-left:0;padding-top:16px;border-left:0;border-top:1px solid rgb(var(--v-theme-border-color))}}
@media(max-width:600px){.routing-form-row{flex-direction:column;align-items:stretch}.routing-form-row>*,.routing-priority-input{width:100%;flex:auto!important}.routing-sample-select{flex:1 1 100%;max-width:none}}
</style>
