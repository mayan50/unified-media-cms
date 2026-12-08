<script setup lang="ts">
import { computed, ref, onMounted, onBeforeUnmount, nextTick, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { searchKey } from '@/utils/librarySearch'

const props=defineProps<{label:string;options:string[];modelValue:string[]}>()
const emit=defineEmits<{ 'update:modelValue':[value:string[]] }>()
const {t}=useI18n()
const expanded=ref(false),overflow=ref(false),list=ref<HTMLElement|null>(null)
const firstRow=ref<string[]>([])
const selectedKeys=computed(()=>new Set(props.modelValue.map(searchKey)))
const ordered=computed(()=>[...props.modelValue,...props.options.filter(value=>!selectedKeys.value.has(searchKey(value)))])
let observer:ResizeObserver|undefined
function measure(){
  overflow.value=(list.value?.scrollHeight||0)>38
  firstRow.value=[...(list.value?.querySelectorAll<HTMLButtonElement>('button')||[])].filter(button=>button.offsetTop<38).map(button=>button.dataset.key!)
}
watch(ordered,async()=>{await nextTick();measure()})
onMounted(()=>{observer=new ResizeObserver(measure);if(list.value)observer.observe(list.value);measure()})
onBeforeUnmount(()=>observer?.disconnect())
async function toggle(value:string){
  const selected=selectedKeys.value.has(searchKey(value))
  emit('update:modelValue',selected?props.modelValue.filter(item=>searchKey(item)!==searchKey(value)):[...props.modelValue,value])
  await nextTick()
  const buttons=[...(list.value?.querySelectorAll<HTMLButtonElement>('button')||[])]
  const target=selected&&!expanded.value?buttons[0]:buttons.find(button=>button.dataset.key===searchKey(value))
  target?.focus({preventScroll:true})
}
</script>

<template>
  <section class="facet-row" :aria-label="label">
    <h2 class="facet-label">{{label}}<span v-if="modelValue.length" class="facet-count" :aria-label="t('search.selectedCount',{count:modelValue.length})">{{modelValue.length}}</span></h2>
    <div class="facet-viewport" :class="{'is-expanded':expanded}">
      <div ref="list" class="facet-options">
        <button v-for="value in ordered" :key="searchKey(value)" type="button" :data-key="searchKey(value)" :title="value" :aria-hidden="!expanded&&!firstRow.includes(searchKey(value))?true:undefined" :tabindex="expanded||firstRow.includes(searchKey(value))?0:-1" :aria-pressed="selectedKeys.has(searchKey(value))" class="facet-chip" @click="toggle(value)">{{value}}</button>
      </div>
    </div>
    <button type="button" class="facet-expand" :class="{'is-hidden':!overflow}" :disabled="!overflow" :tabindex="overflow?0:-1" :aria-expanded="expanded" @click="expanded=!expanded">{{t(expanded?'search.collapse':'search.expand')}}</button>
  </section>
</template>

<style scoped>
.facet-row{display:grid;grid-template-columns:64px minmax(0,1fr) 42px;gap:8px;align-items:start;}
.facet-label{height:36px;display:flex;gap:5px;align-items:center;font-size:12px;font-weight:500;color:rgb(var(--v-theme-on-surface-variant));}
.facet-count{font-size:11px;color:rgb(var(--v-theme-primary));font-weight:600;}
.facet-viewport{max-height:36px;overflow:hidden;min-width:0;}
.facet-viewport.is-expanded{max-height:none;}
.facet-options{position:relative;display:flex;flex-wrap:wrap;gap:8px;padding:2px;}
.facet-chip{max-width:100%;height:32px;padding:0 12px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font:inherit;font-size:12px;border-radius:17px;border:1px solid rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-surface-variant));color:rgb(var(--v-theme-on-surface));cursor:pointer;}
.facet-chip[aria-pressed=true]{color:rgb(var(--v-theme-primary));border-color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.12);}
.facet-chip:hover{border-color:rgb(var(--v-theme-primary));}
.facet-expand{height:36px;font:inherit;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));cursor:pointer;}
.facet-expand.is-hidden{visibility:hidden;}
button:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:1px;}
@media(max-width:480px){.facet-row{grid-template-columns:52px minmax(0,1fr) 34px;gap:4px;}.facet-chip{padding:0 9px;}}
</style>
