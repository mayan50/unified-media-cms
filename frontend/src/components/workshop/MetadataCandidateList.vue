<script setup lang="ts">
import type {ScrapeSearchResult} from '@/api/types'
import {useI18n} from 'vue-i18n'
import MetadataCandidateCover from './MetadataCandidateCover.vue'
defineProps<{items:ScrapeSearchResult[];selected?:number|null;selectable?:boolean}>()
const emit=defineEmits<{select:[index:number]}>(),{t}=useI18n()
function creators(item:ScrapeSearchResult){return Object.values(item.assetDraft?.pendingCreators??{}).flat().join('、')}
function sourceName(source:string){return ({douban:'豆瓣',jjwxc:'晋江文学城',internet:t('metadataLookup.internet')} as Record<string,string>)[source]??source}
function summary(item:ScrapeSearchResult){
 const value=item.assetDraft?.summary?.trim()??''
 return ['简介待补充','暂无简介','暂无简介。'].includes(value)?'':value
}
</script>
<template>
 <ul class="metadata-candidates">
  <li v-for="(item,index) in items" :key="`${item.source}-${item.externalId}-${index}`" :class="{selected:selected===index}">
   <MetadataCandidateCover :url="item.assetDraft?.coverUrl" :title="item.assetDraft?.title||item.title||''"/>
   <div class="candidate-content"><div class="candidate-heading"><h3 :title="item.assetDraft?.title||item.title">{{item.assetDraft?.title||item.title}}</h3><span v-if="creators(item)||item.assetDraft?.publishYear" class="candidate-byline" :title="creators(item)">{{[creators(item),item.assetDraft?.publishYear].filter(Boolean).join(' · ')}}</span></div>
    <p v-if="summary(item)" class="candidate-summary" :title="summary(item)">{{summary(item)}}</p>
    <div class="candidate-footer"><span class="candidate-source">{{sourceName(item.source)}}</span><span v-if="item.assetDraft?.pendingCategoryNames?.length" class="candidate-tags" :title="item.assetDraft.pendingCategoryNames.join(' · ')">{{item.assetDraft.pendingCategoryNames.join(' · ')}}</span></div>
   </div>
   <v-btn v-if="selectable" class="candidate-select" size="small" :variant="selected===index?'flat':'tonal'" color="primary" :aria-pressed="selected===index" @click="emit('select',index)">{{t(selected===index?'metadataLookup.selected':'metadataLookup.choose')}}</v-btn>
  </li>
 </ul>
</template>
<style scoped>
.metadata-candidates{padding:0;list-style:none;margin:0;min-width:0}
.metadata-candidates li{display:flex;gap:16px;padding:14px 0;min-width:0;position:relative;align-items:flex-start}
.metadata-candidates li+li{border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}
.metadata-candidates li.selected{background:rgba(var(--v-theme-primary),.06);box-shadow:inset 3px 0 rgb(var(--v-theme-primary));padding-inline:12px;border-radius:6px}
.candidate-content{flex:1;min-width:0;min-height:100px;display:flex;flex-direction:column;gap:7px}.candidate-heading{display:flex;gap:12px;align-items:baseline;min-width:0}
h3{font-size:16px;font-weight:650;line-height:24px;min-width:0;max-width:68%;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.candidate-byline{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));min-width:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.candidate-source{font-size:11px;line-height:18px;color:rgb(var(--v-theme-on-surface-variant));background:rgba(var(--v-theme-on-surface),.05);padding:1px 6px;border-radius:4px;flex-shrink:0}
.candidate-footer{display:flex;gap:9px;align-items:center;min-width:0;margin-top:auto}.candidate-tags{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.candidate-summary{font-size:13px;line-height:20px;margin:0;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.candidate-select{flex-shrink:0;align-self:flex-start;margin-top:1px}
@media(max-width:600px){.metadata-candidates li{display:grid;grid-template-columns:auto minmax(0,1fr);column-gap:12px;row-gap:8px}.candidate-select{grid-column:2;justify-self:start}.candidate-content{min-height:84px;gap:4px}.candidate-heading{flex-wrap:wrap;gap:0 8px}h3{font-size:15px;max-width:100%;line-height:22px}.candidate-byline{line-height:18px}.candidate-footer{margin-top:2px}.candidate-source{font-size:10px}.candidate-tags{font-size:11px}.candidate-summary{font-size:12px;line-height:18px}}
</style>
