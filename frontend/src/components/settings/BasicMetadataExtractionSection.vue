<script setup lang="ts">
import {useI18n} from 'vue-i18n'
import type {OrganizerCapability} from '../../api/endpoints'
import OrganizerConfigurationSection from './OrganizerConfigurationSection.vue'
import SourcePriorityCards from './SourcePriorityCards.vue'
const props=withDefaults(defineProps<{items:OrganizerCapability[];disabled?:boolean;identityAi?:boolean;showIdentityAi?:boolean}>(),{identityAi:true,showIdentityAi:false})
const emit=defineEmits<{configure:[item:OrganizerCapability];'update:identityAi':[value:boolean]}>()
const {t}=useI18n()
function configure(id:string){const item=props.items.find(item=>item.id===id);if(item)emit('configure',item)}
</script>
<template>
  <OrganizerConfigurationSection v-if="items.length||showIdentityAi" id="basic-extraction" class="basic-extraction-section" :title="t('basicExtraction.title')">
    <div v-if="showIdentityAi" class="identity-ai-toggle">
      <v-switch :model-value="identityAi" :disabled="disabled" :label="t('basicExtraction.identityAiLabel')" color="primary" hide-details density="compact" data-testid="identity-ai-switch" @update:model-value="emit('update:identityAi', Boolean($event))"/>
      <p class="extraction-scope identity-ai-hint">{{t('basicExtraction.identityAiHint')}}</p>
    </div>
    <div v-if="items.length === 1" class="extraction-inline-row">
      <div class="extraction-inline-copy">
        <span class="extraction-inline-status" :class="{ 'is-warn': !items[0]!.configured }">{{ items[0]!.configured ? items[0]!.description : items[0]!.reason }}</span>
        <span class="extraction-inline-scope">{{ t('basicExtraction.globalScope') }}</span>
      </div>
      <v-btn variant="tonal" size="small" prepend-icon="mdi-cog-outline" :disabled="disabled" @click="configure(items[0]!.id)">{{t('basicExtraction.configure')}}</v-btn>
    </div>
    <template v-else-if="items.length > 1">
      <SourcePriorityCards :items="items.map(item=>({id:item.id,name:item.name,enabled:true,status:item.configured?item.description:item.reason,warning:!item.configured}))" fixed-capability :sortable="false" :disabled="disabled" @configure="configure">
        <template #actions="{item}"><v-btn variant="text" size="small" prepend-icon="mdi-cog-outline" :disabled="disabled" @click="configure(item.id)">{{t('basicExtraction.configure')}}</v-btn></template>
      </SourcePriorityCards>
      <p class="extraction-scope">{{t('basicExtraction.globalScope')}}</p>
    </template>
  </OrganizerConfigurationSection>
</template>
<style scoped>
.identity-ai-toggle{margin:4px 0 12px}
.identity-ai-hint{margin:4px 0 0}
.extraction-inline-row{display:flex;align-items:center;justify-content:space-between;gap:14px;flex-wrap:wrap;padding:10px 14px;border-radius:8px;background:rgba(var(--v-theme-on-surface),.03);border:1px solid rgb(var(--v-theme-border-color))}
.extraction-inline-copy{display:flex;flex-direction:column;gap:2px;min-width:0;flex:1}
.extraction-inline-status{font-size:13px;color:rgb(var(--v-theme-on-surface))}
.extraction-inline-status.is-warn{color:rgb(var(--v-theme-warning))}
.extraction-inline-scope{font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.extraction-scope{font-size:12px;line-height:1.6;margin:10px 0 0;color:rgb(var(--v-theme-on-surface-variant))}
</style>
