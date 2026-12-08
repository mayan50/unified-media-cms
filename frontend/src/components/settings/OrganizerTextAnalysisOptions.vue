<script setup lang="ts">
import {useI18n} from 'vue-i18n'
import OrganizerConfigurationSection from './OrganizerConfigurationSection.vue'
defineProps<{recognizeFragments:boolean;compareTexts:boolean;disabled?:boolean}>()
const emit=defineEmits<{'update:recognizeFragments':[boolean];'update:compareTexts':[boolean]}>()
const {t}=useI18n()
</script>
<template>
  <OrganizerConfigurationSection :title="t('organizerTextAnalysis.title')" :description="t('organizerTextAnalysis.hint')">
    <v-switch :model-value="recognizeFragments" :disabled="disabled" color="primary" hide-details density="compact" :label="t('organizerTextAnalysis.fragments')" @update:model-value="emit('update:recognizeFragments',!!$event)"/>
    <p class="text-body-2 text-medium-emphasis mb-3">{{t('organizerTextAnalysis.fragmentsHint')}}</p>
    <v-switch :model-value="compareTexts" :disabled="disabled" color="primary" hide-details density="compact" :label="t('organizerTextAnalysis.compare')" @update:model-value="emit('update:compareTexts',!!$event)"/>
    <p class="text-body-2 text-medium-emphasis">{{t('organizerTextAnalysis.compareHint')}}</p>
  </OrganizerConfigurationSection>
</template>
