<script setup lang="ts">
import {computed,onBeforeUnmount,ref,watch} from 'vue'
import type {ComponentPublicInstance} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '@/api'
import type {ScrapeSearchField,ScrapeSearchResult} from '@/api/types'
import type {ConfigurationValue,SecretUpdate} from './PluginConfigurationFields.vue'
import BookSearchPublication from '@/components/BookSearchPublication.vue'
import MetadataCandidateCover from '@/components/workshop/MetadataCandidateCover.vue'
import {extractApiError,metadataSourceErrorKey} from '@/utils/apiError'

export interface SourcePreviewDraft {
  values:Record<string,ConfigurationValue>
  cookieUpdate:SecretUpdate|null
  secretUpdates:Record<string,SecretUpdate>
}
const props=defineProps<{endpoint:string;fields:ScrapeSearchField[];draft:SourcePreviewDraft;disabled?:boolean;sourceLabel?:string}>()
const emit=defineEmits<{busy:[value:boolean]}>()
const {t}=useI18n()
const query=ref<Record<string,string>>({}),results=ref<ScrapeSearchResult[]>([])
/** B12 体检：已有来源条目编号（如晋江作品号、豆瓣条目 ID、ISBN）优先直达，未填时按声明字段搜索。 */
const identifier=ref('')
const busy=ref(false),attempted=ref(false),error=ref(''),resultsOpen=ref(false),expanded=ref<number|null>(null)
const submittedQuery=ref('')
const overflowing=ref(new Set<number>())
const summaries=new Map<number,HTMLElement>()
// Measure the rendered two-line excerpt: character count cannot tell whether a
// short Chinese introduction is clipped on a narrow screen, or fits on a wide one.
const summaryObserver=new ResizeObserver(entries=>{
  const next=new Set(overflowing.value)
  for(const {target} of entries) {
    const index=Number((target as HTMLElement).dataset.previewIndex)
    if(expanded.value===index)continue
    if(target.scrollHeight>target.clientHeight+1)next.add(index)
    else next.delete(index)
  }
  overflowing.value=next
})
function observeSummary(element:Element|ComponentPublicInstance|null,index:number) {
  const previous=summaries.get(index)
  if(previous===element)return
  if(previous)summaryObserver.unobserve(previous)
  if(element instanceof HTMLElement){summaries.set(index,element);summaryObserver.observe(element)}
  else summaries.delete(index)
}
onBeforeUnmount(()=>summaryObserver.disconnect())
const valid=computed(()=>!!identifier.value.trim()||(props.fields.every(field=>!field.required||!!query.value[field.key]?.trim())&&Object.values(query.value).some(value=>value.trim())))
const notices=computed(()=>[...new Set(results.value.flatMap(result=>result.warnings??[]))])
let revision=0
watch([()=>props.draft,query,identifier],()=>{revision++;results.value=[];attempted.value=false;error.value=''}, {deep:true,flush:'sync'})
async function search(){
  if(!valid.value||busy.value||props.disabled)return
  const current=revision
  expanded.value=null;overflowing.value=new Set()
  const trimmedIdentifier=identifier.value.trim()
  submittedQuery.value=trimmedIdentifier||Object.values(query.value).filter(value=>value.trim()).join(' · ')
  busy.value=true;emit('busy',true);error.value='';attempted.value=true;results.value=[]
  try {
    const {data}=await api.post<ScrapeSearchResult[]>(`${props.endpoint}/search`,
      {query:trimmedIdentifier?{...query.value,externalId:trimmedIdentifier}:{...query.value},configuration:props.draft},{timeout:90000})
    if(current===revision){results.value=data;resultsOpen.value=data.length>0}
  } catch(failure) {
    // 失败不打开结果弹窗：原因就地显示，已填输入保留，重试只需再点一次搜索。
    if(current===revision){
      resultsOpen.value=false
      const key=metadataSourceErrorKey(failure)
      if(key)error.value=t(key)
      else{
        // 浏览器到服务都连不上（无响应状态）与来源侧故障分开说，不把连接问题算成未命中。
        const info=extractApiError(failure,'')
        error.value=info.status===null?t('scrape.serviceUnreachable'):info.message||t('scrape.searchFailed')
      }
    }
  } finally {busy.value=false;emit('busy',false)}
}
</script>

<template>
  <section class="source-preview" :aria-label="t('nodeDefaults.previewSearch')">
    <h3 class="text-subtitle-1 mb-3">{{t('nodeDefaults.previewSearch')}}</h3>
    <form @submit.prevent="search">
      <div class="preview-identifier-row">
        <v-text-field :model-value="identifier" @update:model-value="value=>identifier=String(value??'')" :label="t('nodeDefaults.previewIdentifier')"
          :placeholder="t('nodeDefaults.previewIdentifierPlaceholder')" variant="outlined" density="compact" hide-details :disabled="busy||disabled"/>
        <p class="text-caption text-medium-emphasis">{{ t('nodeDefaults.previewIdentifierHint') }}</p>
      </div>
      <div class="preview-fields">
        <v-text-field v-for="field in fields" :key="field.key" :model-value="query[field.key]??''" @update:model-value="value=>query[field.key]=String(value??'')" :label="field.label"
          :placeholder="field.placeholder??undefined" :required="field.required&&!identifier.trim()" :type="field.type.toLowerCase()==='number'?'number':'text'"
          variant="outlined" density="compact" hide-details :disabled="busy||disabled"/>
      </div>
      <div class="preview-toolbar">
        <v-btn type="submit" color="primary" variant="tonal" prepend-icon="mdi-magnify" :loading="busy" :disabled="!valid||disabled">{{t('common.search')}}</v-btn>
        <!-- 确实未命中就地说明，不再弹窗打断重试。 -->
        <span v-if="attempted&&!busy&&!error" role="status" class="text-caption text-medium-emphasis">{{t('nodeDefaults.previewCount',{count:results.length})}}<template v-if="!results.length"> · {{t('scrape.noResults')}}</template></span>
      </div>
      <!-- 失败就地说明具体原因：不弹结果窗，重试只隔一次点击。 -->
      <v-alert v-if="attempted&&!busy&&error" type="error" variant="tonal" density="compact" class="mt-3" role="alert" data-testid="source-preview-error">{{error}}</v-alert>
    </form>
    <v-btn v-if="!busy&&results.length" class="mt-2" variant="text" size="small" @click="resultsOpen=true">{{t('nodeDefaults.previewResults')}}</v-btn>
    <v-dialog v-model="resultsOpen" max-width="1100" scrollable :aria-label="t('nodeDefaults.previewResults')">
      <v-card class="preview-dialog" data-testid="source-preview-results">
        <div class="preview-header">
          <div><h2 class="text-h6">{{sourceLabel?sourceLabel+' · ':''}}{{t('nodeDefaults.previewResults')}}</h2><div class="text-caption text-medium-emphasis">{{submittedQuery}}</div></div>
          <v-btn icon="mdi-close" variant="text" size="small" :aria-label="t('common.close')" @click="resultsOpen=false"/>
        </div>
        <v-card-text class="preview-results">
          <p role="status" class="text-caption text-medium-emphasis mb-3">{{t('nodeDefaults.previewCount',{count:results.length})}}</p>
            <p v-if="!results.length" class="text-medium-emphasis">{{t('scrape.noResults')}}</p>
            <p v-for="notice in notices" :key="notice" class="text-caption text-medium-emphasis mb-3">{{notice}}</p>
            <article v-for="(result,index) in results" :key="result.source+':'+result.externalId+':'+index" class="preview-result" :class="{'is-expanded':expanded===index}">
              <MetadataCandidateCover :url="result.assetDraft?.coverUrl" :title="result.assetDraft?.title||result.title||''"/>
              <div class="preview-content">
                <div class="preview-heading">
                  <a v-if="result.externalUrl" :href="result.externalUrl" target="_blank" rel="noopener noreferrer" class="preview-title">{{result.assetDraft?.title||result.title}}</a>
                  <h3 v-else class="preview-title">{{result.assetDraft?.title||result.title}}</h3>
                  <span v-if="(result.assetDraft?.pendingCreators?.AUTHOR??result.authors??[]).length" class="preview-author">{{(result.assetDraft?.pendingCreators?.AUTHOR??result.authors??[]).join('、')}}</span>
                  <BookSearchPublication :result="result" compact/>
                </div>
                <p v-if="result.assetDraft?.summary" :ref="element=>observeSummary(element,index)" :data-preview-index="index" class="preview-summary" :class="{'is-expanded':expanded===index}">{{result.assetDraft.summary}}</p>
                <div class="preview-footer">
                  <div v-if="result.assetDraft?.pendingCategoryNames?.length||result.assetDraft?.pendingTagNames?.length" class="preview-chips">
                    <v-chip v-for="category in result.assetDraft?.pendingCategoryNames??[]" :key="category" size="x-small" variant="tonal">{{category}}</v-chip>
                    <v-chip v-for="tag in result.assetDraft?.pendingTagNames??[]" :key="tag" size="x-small" variant="outlined">{{tag}}</v-chip>
                  </div>
                  <div class="preview-actions">
                    <v-btn v-if="overflowing.has(index)||expanded===index" variant="text" size="x-small" :aria-expanded="expanded===index" @click="expanded=expanded===index?null:index">{{t(expanded===index?'nodeDefaults.previewCollapse':'nodeDefaults.previewExpand')}}</v-btn>
                    <a v-if="result.externalUrl" :href="result.externalUrl" target="_blank" rel="noopener noreferrer" class="text-caption preview-source-link">{{t('nodeDefaults.previewSource')}}</a>
                  </div>
                </div>
              </div>
            </article>
        </v-card-text>
      </v-card>
    </v-dialog>
  </section>
</template>

<style scoped>
.source-preview {margin-top:20px;padding-top:20px;border-top:1px solid rgb(var(--v-theme-border-color));}
.preview-fields {display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;}
.preview-identifier-row {display:flex;flex-direction:column;gap:4px;margin-bottom:12px;}
.preview-identifier-row p {margin:0;}
.preview-toolbar {display:flex;align-items:center;gap:12px;margin-top:12px;}
.preview-result {display:flex;gap:14px;margin-top:10px;padding:14px;border:1px solid rgb(var(--v-theme-border-color));border-radius:10px;overflow-wrap:anywhere;align-items:flex-start;}
.preview-result :deep(.candidate-cover){width:84px;}
.preview-content {min-width:0;flex:1;display:flex;flex-direction:column;gap:8px;}
.preview-heading {display:flex;flex-wrap:wrap;gap:2px 10px;align-items:baseline;min-width:0;}
.preview-title {min-width:0;max-width:100%;margin:0;font-size:16px;font-weight:650;line-height:24px;text-decoration:none;color:rgb(var(--v-theme-on-surface));}
.preview-header {display:flex;justify-content:space-between;align-items:flex-start;gap:16px;padding:20px 24px;border-bottom:1px solid rgb(var(--v-theme-border-color));}
.preview-results {padding:16px 24px 24px!important;}
.preview-dialog {max-height:85dvh;}
.preview-author {font-size:12px;line-height:20px;color:rgb(var(--v-theme-on-surface-variant));}
.preview-summary {white-space:normal;font-size:13px;line-height:20px;margin:0;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;color:rgb(var(--v-theme-on-surface-variant));}
.preview-summary.is-expanded {display:block;white-space:pre-wrap;}
.preview-footer{display:flex;flex-wrap:wrap;gap:6px 12px;align-items:center;min-width:0;}
.preview-actions{display:flex;gap:10px;align-items:center;margin-left:auto;flex-shrink:0;}.preview-source-link{white-space:nowrap;}.preview-chips {display:flex;flex-wrap:wrap;gap:4px;min-width:0;}
.preview-result.is-expanded {display:flow-root;}
.is-expanded :deep(.candidate-cover){float:left;margin:0 14px 6px 0;}
.is-expanded .preview-content{display:block;}.is-expanded .preview-heading{margin-bottom:8px;}.is-expanded .preview-summary{overflow:visible;}.is-expanded .preview-footer{clear:both;margin-top:8px;}
@media(max-width:500px){.preview-fields {grid-template-columns:1fr;}.preview-header{padding:16px;}.preview-results{padding:12px!important;}.preview-result{gap:10px;padding:12px;}.preview-result :deep(.candidate-cover){width:64px;}.preview-content{gap:6px;}.preview-heading{gap:0 8px;}.preview-title{font-size:15px;line-height:22px;}.is-expanded :deep(.candidate-cover){margin-right:10px;}.preview-footer{gap:6px;}.preview-chips{flex-basis:100%;}.preview-actions{margin-left:0;}}
</style>
