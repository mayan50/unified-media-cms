<script setup lang="ts">
import {ref,watch,onBeforeUnmount} from 'vue'
import {useI18n} from 'vue-i18n'
import type {CoverStyleOptions} from '@/api/types'
import {coverThumbnail} from './coverThumbnailCache'
const props=defineProps<{pluginId:string;title:string;author:string;options:CoverStyleOptions}>()
const {t}=useI18n()
const source=ref(''),failed=ref(false)
let sequence=0,timer:ReturnType<typeof setTimeout>
watch(()=>JSON.stringify([props.pluginId,props.title,props.author,props.options]),()=>{
 const current=++sequence;clearTimeout(timer);source.value='';failed.value=false
 timer=setTimeout(async()=>{try{const image=await coverThumbnail(props.pluginId,props.title,props.author,props.options);if(current===sequence)source.value=image}catch{if(current===sequence)failed.value=true}},180)
},{immediate:true})
onBeforeUnmount(()=>{sequence++;clearTimeout(timer)})
</script>
<template><span class="cover-thumbnail" :title="failed?t('coverStyle.previewFailed'):undefined">
 <img v-if="source" :src="source" alt="" aria-hidden="true"><span v-else aria-hidden="true">{{failed?'!':'…'}}</span>
</span></template>
<style scoped>
.cover-thumbnail{display:flex;align-items:center;justify-content:center;aspect-ratio:5/7;overflow:hidden;border-radius:3px;background:rgba(var(--v-theme-on-surface),.04);width:100%}
.cover-thumbnail img{display:block;width:100%;height:100%;object-fit:contain}
</style>
