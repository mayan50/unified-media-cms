<script setup lang="ts">
import SettingsSection from './SettingsSection.vue'
defineProps<{title:string;description?:string;headingId?:string}>()
</script>
<template>
  <SettingsSection class="organizer-configuration-section" :title="title" :description="description" :heading-id="headingId">
    <slot/>
  </SettingsSection>
</template>
<style scoped>
.organizer-configuration-section :deep(.metadata-source-row){padding:16px;border-radius:12px}
@media(max-width:650px){.organizer-configuration-section :deep(.metadata-source-row){padding:12px}}
</style>
