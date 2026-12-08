<script setup lang="ts">
import type {OrganizerCapability} from '../../api/endpoints'
import PluginConfigurationDialog from './PluginConfigurationDialog.vue'
defineProps<{modelValue:OrganizerCapability|null}>()
const emit=defineEmits<{'update:modelValue':[value:OrganizerCapability|null];updated:[]}>()
</script>
<template>
  <PluginConfigurationDialog :model-value="modelValue" @update:model-value="emit('update:modelValue',null)" @updated="emit('updated')"/>
</template>
