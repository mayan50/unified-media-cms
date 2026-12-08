<script setup lang="ts">
import {ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import type {SearchProvider} from '@/api/internetMetadata'
import WebSearchSettings from './WebSearchSettings.vue'
const props=defineProps<{modelValue:SearchProvider|null}>()
const emit=defineEmits<{'update:modelValue':[value:null];updated:[]}>()
const {t}=useI18n(),busy=ref(false),dirty=ref(false),discard=ref(false)
watch(()=>props.modelValue,()=>{busy.value=false;dirty.value=false;discard.value=false})
function close(){if(busy.value)return;if(dirty.value){discard.value=true;return}finish()}
function finish(){discard.value=false;emit('update:modelValue',null);emit('updated')}
</script>
<template>
  <v-dialog :model-value="!!modelValue" scrollable max-width="820" :persistent="busy" @update:model-value="value=>{if(!value)close()}">
    <v-card v-if="modelValue" class="configuration-dialog-card">
      <v-card-title class="configuration-dialog-title"><span>{{t('coverStyle.configurePlugin',{name:modelValue.name})}}</span><v-btn icon="mdi-close" variant="text" size="small" :disabled="busy" :aria-label="t('coverStyle.close')" @click="close"/></v-card-title>
      <v-card-text class="configuration-dialog-content"><WebSearchSettings :key="modelValue.id" :provider-id="modelValue.id" @busy="busy=$event" @dirty="dirty=$event" @saved="emit('updated')"/></v-card-text>
    </v-card>
  </v-dialog>
  <v-dialog v-model="discard" persistent max-width="420"><v-card><v-card-title>{{t('internetMetadata.discardTitle')}}</v-card-title><v-card-text>{{t('internetMetadata.discardHint')}}</v-card-text><v-card-actions><v-spacer/><v-btn @click="discard=false">{{t('common.cancel')}}</v-btn><v-btn color="primary" @click="finish">{{t('internetMetadata.discard')}}</v-btn></v-card-actions></v-card></v-dialog>
</template>
