<script setup lang="ts">
import {computed,nextTick,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import type {StorageBreadcrumb} from '../../api/types'
import {hiddenBreadcrumbIndexes} from '../../utils/fileBreadcrumbLayout'
const props=defineProps<{path:string;disabled?:boolean;breadcrumbs?:StorageBreadcrumb[]}>()
const emit=defineEmits<{navigate:[path:string]}>()
const {t,locale}=useI18n()
const segments=computed(()=>props.breadcrumbs?.length
  ?props.breadcrumbs.map((item,index,all)=>({title:item.name,path:item.path,displayPath:'/'+all.slice(0,index+1).map(b=>b.name).join('/')}))
  :props.path.split('/').filter(Boolean).map((title,index,parts)=>({title,path:'/'+parts.slice(0,index+1).join('/'),displayPath:'/'+parts.slice(0,index+1).join('/')})))
const current=computed(()=>segments.value.at(-1))
const navigation=ref<HTMLElement|null>(null),measurement=ref<HTMLElement|null>(null)
const hidden=ref<number[]>([]),labelLimit=ref(288),menuOpen=ref(false)
const folded=computed(()=>segments.value.filter((_,index)=>hidden.value.includes(index)))
const visible=computed(()=>segments.value.flatMap((segment,index)=>hidden.value.includes(index)?[]:[{...segment,index}]))
const overflowBefore=computed(()=>hidden.value.length?hidden.value[hidden.value.length-1]!+1:-1)
let observer:ResizeObserver|undefined,frame=0,alive=false
function measure(){
  const nav=navigation.value,probe=measurement.value
  if(!alive||!nav||!probe)return
  const width=nav.clientWidth
  if(!width)return
  const style=getComputedStyle(nav),fontSize=parseFloat(style.fontSize)||14
  // A single long label should not consume the entire row before its siblings can be shown.
  labelLimit.value=Math.max(40,Math.min(18*fontSize,width*.32))
  const labels=Array.from(probe.querySelectorAll<HTMLElement>('[data-measure-segment]'))
  const widths=labels.map((item,index)=>index===labels.length-1?Math.min(Math.ceil(item.getBoundingClientRect().width),Math.max(80,width*.65)):Math.min(Math.ceil(item.getBoundingClientRect().width),labelLimit.value))
  const rootWidth=probe.querySelector<HTMLElement>('[data-measure-root]')!.offsetWidth
  const overflowWidth=probe.querySelector<HTMLElement>('[data-measure-overflow]')!.offsetWidth
  const separator=probe.querySelector<HTMLElement>('[data-measure-separator]')!.offsetWidth
  const step=separator+2*(parseFloat(style.columnGap)||0)
  const next=hiddenBreadcrumbIndexes(widths,width-2,rootWidth,overflowWidth,step)
  if(next.join()!==hidden.value.join()){hidden.value=next;menuOpen.value=false}
}
function scheduleMeasure(){if(alive){cancelAnimationFrame(frame);frame=requestAnimationFrame(measure)}}
watch(()=>[props.path,props.breadcrumbs,locale.value],()=>{menuOpen.value=false;void nextTick(scheduleMeasure)},{flush:'post'})
watch(()=>props.disabled,value=>{if(value)menuOpen.value=false})
onMounted(()=>{
  alive=true;observer=new ResizeObserver(scheduleMeasure)
  if(navigation.value)observer.observe(navigation.value)
  // Font loads and browser zoom can change label widths without changing the path.
  document.fonts?.addEventListener('loadingdone',scheduleMeasure)
  void document.fonts?.ready.then(scheduleMeasure)
  measure()
})
onBeforeUnmount(()=>{alive=false;observer?.disconnect();cancelAnimationFrame(frame);document.fonts?.removeEventListener('loadingdone',scheduleMeasure)})
</script>
<template>
  <nav ref="navigation" class="path-breadcrumbs" :style="{'--crumb-label-limit':labelLimit+'px'}" :aria-label="t('fileManager.path')" :title="disabled&&!breadcrumbs?.length?undefined:current?.displayPath??path">
    <span v-if="disabled&&!breadcrumbs?.length" class="text-medium-emphasis">{{t('common.loading')}}</span>
    <template v-else>
    <button class="root-crumb" type="button" :aria-label="t('fileManager.root')" :title="'/'" :aria-current="!current?'location':undefined" :disabled="disabled" @click="emit('navigate','/')"><span class="root-label">{{t('fileManager.root')}}</span><v-icon class="root-icon" icon="mdi-folder-outline" size="16"/></button>
    <template v-for="segment in visible" :key="segment.path">
      <span v-if="segment.index===overflowBefore" class="crumb-item overflow-item">
        <v-icon class="crumb-separator" size="15" aria-hidden="true">mdi-chevron-right</v-icon>
        <v-menu v-model="menuOpen" :disabled="disabled" max-height="360" location="bottom start">
          <template #activator="{props:menuProps}"><button v-bind="menuProps" class="parent-crumb" type="button" :aria-label="t('fileManagerLayout.ancestors')" :disabled="disabled">…</button></template>
          <v-list class="ancestor-menu" density="compact" :aria-label="t('fileManagerLayout.ancestors')">
            <v-list-item v-for="parent in folded" :key="parent.path" :title="parent.title" :subtitle="parent.displayPath" @click="emit('navigate',parent.path)"/>
          </v-list>
        </v-menu>
      </span>
      <span class="crumb-item" :class="{'current-item':segment.index===segments.length-1}">
        <v-icon class="crumb-separator" size="15" aria-hidden="true">mdi-chevron-right</v-icon>
        <button class="directory-crumb" :class="{'current-crumb':segment.index===segments.length-1}" type="button" :data-path="segment.path" :aria-current="segment.index===segments.length-1?'location':undefined" :title="segment.displayPath" :disabled="disabled" @click="emit('navigate',segment.path)">{{segment.title}}</button>
      </span>
    </template>
    </template>
  </nav>
  <div class="breadcrumb-measurement" aria-hidden="true" inert>
    <div ref="measurement">
      <button data-measure-root class="root-crumb" tabindex="-1">{{t('fileManager.root')}}</button>
      <button data-measure-overflow class="parent-crumb" tabindex="-1">…</button>
      <span data-measure-separator class="crumb-separator"/>
      <button v-for="(segment,index) in segments" :key="segment.path" data-measure-segment :class="{'current-crumb':index===segments.length-1}" tabindex="-1">{{segment.title}}</button>
    </div>
  </div>
</template>
<style scoped>
.path-breadcrumbs{display:flex;align-items:center;gap:2px;flex:1;min-width:0;max-width:100%;white-space:nowrap}
.crumb-item{display:inline-flex;align-items:center;gap:2px;min-width:0;flex:none}.current-item{flex:0 1 auto;overflow:hidden}.overflow-item{flex:none}
.crumb-separator{display:inline-block;width:15px;min-width:15px;flex:none;opacity:.45}
button{padding:6px 4px;border-radius:6px;text-align:left;color:rgb(var(--v-theme-on-surface-variant));min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font:inherit}
button:hover:not(:disabled){background:rgba(var(--v-theme-primary),.08)}
button:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:-2px}
.root-crumb,.parent-crumb{flex:none}.root-icon{display:none}.parent-crumb{min-width:28px;text-align:center}
.directory-crumb{flex:0 1 auto;min-width:24px;max-width:var(--crumb-label-limit)}
.current-crumb{color:rgb(var(--v-theme-on-surface));font-weight:600}.directory-crumb.current-crumb{min-width:0;max-width:none}
.breadcrumb-measurement{position:fixed;left:0;top:0;width:0;height:0;overflow:hidden;visibility:hidden;pointer-events:none}
.breadcrumb-measurement>div{display:flex;width:max-content}.breadcrumb-measurement button{flex:none;max-width:none}
.ancestor-menu{max-width:min(480px,calc(100vw - 40px))}.ancestor-menu :deep(.v-list-item-title),.ancestor-menu :deep(.v-list-item-subtitle){white-space:normal;overflow-wrap:anywhere}
@media(max-width:800px){.path-breadcrumbs{order:3;flex-basis:100%}}
</style>

<style scoped>
@media(max-width:400px){.root-crumb{width:28px;min-width:28px}.root-label{display:none}.root-icon{display:inline-flex}}
</style>
