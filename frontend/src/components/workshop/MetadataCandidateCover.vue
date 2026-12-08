<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {getPlaceholderCoverUrl} from '@/utils/format'

const props=defineProps<{url?:string|null;title:string}>()
const {t}=useI18n()
const failed=ref(false)
const source=computed(()=>{
  if(!props.url)return ''
  try {
    const url=new URL(props.url)
    return ['http:','https:'].includes(url.protocol)&&!url.username&&!url.password?url.href:''
  }catch{return ''}
})
watch(source,()=>{failed.value=false})
function onError(event:Event){
  // Ignore a late error from an image that was replaced by a newer candidate URL.
  if((event.target as HTMLImageElement).getAttribute('src')===source.value)failed.value=true
}
const placeholder=computed(()=>({backgroundImage:`url("${getPlaceholderCoverUrl(props.title,160,224)}")`}))
</script>

<template>
  <div class="candidate-cover">
    <img v-if="source&&!failed" :key="source" :src="source" :alt="t('metadataCandidate.coverAlt',{title})"
      loading="lazy" decoding="async" referrerpolicy="no-referrer" @error="onError"/>
    <div v-else class="candidate-cover-placeholder" :style="placeholder" role="img"
      :aria-label="t('metadataCandidate.coverUnavailable')" :title="t('metadataCandidate.coverUnavailable')"/>
  </div>
</template>

<style scoped>
.candidate-cover{width:72px;aspect-ratio:5/7;flex-shrink:0;align-self:flex-start;overflow:hidden;border-radius:5px;background:rgba(var(--v-theme-on-surface),.035)}
.candidate-cover img{display:block;width:100%;height:100%;object-fit:contain}
.candidate-cover-placeholder{width:100%;height:100%;background-size:contain;background-position:center;background-repeat:no-repeat;opacity:.8}
@media(max-width:480px){.candidate-cover{width:56px}}
</style>
