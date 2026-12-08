<script setup lang="ts">
import {computed} from 'vue'
import {matchedText} from '@/utils/librarySearch'
const props=defineProps<{text:string;query:string}>()
const parts=computed(()=>matchedText(props.text,props.query))
</script>
<template><template v-for="(part,index) in parts" :key="index"><mark v-if="part.match">{{part.text}}</mark><template v-else>{{part.text}}</template></template></template>
<style scoped>mark{color:inherit;background:rgba(var(--v-theme-primary),.18);border-radius:2px;font-weight:650}</style>
