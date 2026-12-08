<script setup lang="ts">
import {useId} from 'vue'
defineProps<{title:string;description?:string;headingId?:string}>()
const generatedId=useId()
</script>
<template>
  <section class="settings-section settings-section-card" :aria-labelledby="headingId||generatedId">
    <h2 :id="headingId||generatedId">{{title}}</h2>
    <p v-if="description" class="section-description">{{description}}</p>
    <slot/>
  </section>
</template>
<style scoped>
.settings-section-card{padding:20px 22px;background:rgb(var(--v-theme-surface));border:1px solid rgb(var(--v-theme-border-color));border-radius:12px;min-width:0;scroll-margin-block:20px}
h2{font-family:inherit;font-size:16px;line-height:1.4;font-weight:600;margin:0;color:rgb(var(--v-theme-on-surface))}
.section-description{font-size:12.5px;line-height:1.6;color:rgb(var(--v-theme-on-surface-variant));margin:5px 0 16px}
.settings-section-card :deep(.v-field--variant-outlined){border-radius:8px}
@media(max-width:650px){.settings-section-card{padding:16px;border-radius:10px}.section-description{margin-bottom:14px}}
</style>
