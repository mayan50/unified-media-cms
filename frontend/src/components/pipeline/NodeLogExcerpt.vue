<script setup lang="ts">
import {nextTick,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{text:string;label:string;expanded:boolean}>()
const emit=defineEmits<{toggle:[]}>(),{t}=useI18n()
const textElement=ref<HTMLElement>(),overflowing=ref(false)
let observer:ResizeObserver|undefined,frame=0
function measure(){
 cancelAnimationFrame(frame)
 frame=requestAnimationFrame(()=>{
  const el=textElement.value
  // Keep the close action while expanded; remeasure after collapsing/resizing.
  if(el&&!props.expanded)overflowing.value=el.scrollHeight>el.clientHeight+1
 })
}
onMounted(()=>{observer=new ResizeObserver(measure);if(textElement.value)observer.observe(textElement.value);measure()})
watch([()=>props.text,()=>props.expanded],async()=>{await nextTick();measure()})
onBeforeUnmount(()=>{observer?.disconnect();cancelAnimationFrame(frame)})
</script>
<template>
 <div class="nat-log" :class="{collapsed:!expanded}" role="region" :aria-label="label" tabindex="0"><pre ref="textElement" class="nat-log-text">{{text}}</pre></div>
 <button v-if="overflowing||expanded" type="button" class="nat-hint" :aria-expanded="expanded" @click="emit('toggle')">{{t(expanded?'taskDetail.collapse':'taskDetail.expandAll')}}</button>
</template>
<style scoped>
.nat-log{margin-top:4px;background:rgba(var(--v-theme-on-surface),.035);border-radius:6px;padding:8px;max-height:300px;overflow-y:auto;font-size:12px;line-height:1.65}
.nat-log-text{color:rgb(var(--v-theme-on-surface-variant));white-space:pre-wrap;overflow-wrap:anywhere;word-break:break-word;margin:0}
.nat-log.collapsed{background:none;padding:0;max-height:none;overflow:hidden}
.collapsed .nat-log-text{font-family:inherit;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}
.nat-hint{display:block;background:none;border:0;padding:3px 0;text-align:left;font:inherit;font-size:12px;color:rgb(var(--v-theme-primary));cursor:pointer}
.nat-log:focus-visible,.nat-hint:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px;border-radius:4px}
</style>
