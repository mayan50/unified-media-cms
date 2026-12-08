<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
const props=defineProps<{choices:readonly string[];value:string;title:string;selectedLabel:string;disabled?:boolean}>()
const emit=defineEmits<{'random':[]}>()
const {t}=useI18n()
const root=ref<HTMLElement>(),page=ref(0),size=ref(6)
const pages=computed(()=>Math.max(1,Math.ceil(props.choices.length/size.value)))
const visible=computed(()=>props.choices.slice(page.value*size.value,(page.value+1)*size.value))
function locate(){page.value=Math.max(0,Math.floor(props.choices.indexOf(props.value)/size.value))}
watch([()=>props.value,()=>props.choices,size],locate,{immediate:true})
let observer:ResizeObserver|undefined
onMounted(()=>{
 observer=new ResizeObserver(entries=>{size.value=Math.min(6,Math.max(2,Math.floor((entries[0]!.contentRect.width+8)/88)))})
 if(root.value)observer.observe(root.value)
})
onBeforeUnmount(()=>observer?.disconnect())
</script>
<template>
 <div ref="root" class="choice-row" :aria-label="title">
  <div class="row-toolbar">
   <strong>{{title}}</strong><span class="current-choice" :title="selectedLabel">{{selectedLabel}}</span>
   <label class="random-choice"><input type="radio" :checked="value==='RANDOM'" :disabled="disabled" :aria-label="t('coverStyle.randomChoice',{name:title})" @change="emit('random')">{{t('coverStyle.randomChoice',{name:title})}}</label>
   <div v-if="pages>1" class="row-pages">
    <button type="button" :disabled="disabled||page===0" :aria-label="title+' · '+t('coverStyle.previousPage')" @click="page--">‹</button>
    <span aria-live="polite">{{page+1}} / {{pages}}</span>
    <button type="button" :disabled="disabled||page===pages-1" :aria-label="title+' · '+t('coverStyle.nextPage')" @click="page++">›</button>
   </div>
  </div>
  <div class="choice-grid" :style="{'--columns':size}"><template v-for="choice in visible" :key="choice"><slot :choice="choice" /></template></div>
 </div>
</template>
<style scoped>
.choice-row { min-width:0; }
.row-toolbar { display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:6px;font-size:.75rem;min-height:28px; }
.current-choice { color:rgb(var(--v-theme-on-surface));opacity:.65;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:150px; }
.random-choice { display:flex;align-items:center;gap:5px;margin-left:auto;white-space:nowrap;cursor:pointer; }
.row-pages { display:flex;align-items:center;gap:5px;font-variant-numeric:tabular-nums; }
.row-pages button { width:28px;height:28px;border-radius:6px;font-size:22px;line-height:1;background:rgba(var(--v-theme-on-surface),.06); }
.row-pages button:disabled { opacity:.3;cursor:default; }
.row-pages button:focus-visible { outline:2px solid rgb(var(--v-theme-primary)); }
.choice-grid { display:grid;grid-template-columns:repeat(var(--columns),minmax(0,1fr));gap:8px; }
</style>
