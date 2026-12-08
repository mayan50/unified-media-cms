<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
import AiModelPicker from './AiModelPicker.vue'
export type ConfigurationValue=string|number|boolean|string[]
export interface ConfigurationField {key:string;label:string;type:string;options?:string[]|null}
export interface SecretState {key:string;label:string;configured:boolean;error:boolean;required:boolean}
export interface SecretUpdate {action:'KEEP'|'REPLACE'|'CLEAR';value:string|null}
const props=defineProps<{fields:ConfigurationField[];values:Record<string,ConfigurationValue>;secrets:SecretState[];updates:Record<string,SecretUpdate>;required?:string[];disabled?:boolean}>()
const emit=defineEmits<{value:[key:string,value:ConfigurationValue];secret:[key:string,update:SecretUpdate]}>()
const {t}=useI18n(),shown=ref<Record<string,boolean>>({})
function update(key:string,value:string){emit('secret',key,{action:value?'REPLACE':'KEEP',value:value||null});if(!value)shown.value[key]=false}
function value(field:ConfigurationField,input:unknown){
  const result=field.type==='number'?Number(input):field.type==='toggle'?Boolean(input):Array.isArray(input)?input.map(String):String(input??'')
  emit('value',field.key,result)
}
</script>
<template>
 <v-defaults-provider :defaults="{VTextField:{variant:'outlined',density:'comfortable'},VTextarea:{variant:'outlined',density:'comfortable'},VSelect:{variant:'outlined',density:'comfortable'}}">
  <div v-for="field in fields" :key="field.key" class="mb-4">
    <AiModelPicker v-if="field.type==='ai_model'" :model-value="String(values[field.key]??'')" :label="field.label" :disabled="disabled" @update:model-value="v=>value(field,v)"/>
    <v-switch v-else-if="field.type==='toggle'" :model-value="!!values[field.key]" :label="field.label" :disabled="disabled" hide-details color="primary" @update:model-value="v=>value(field,v)"/>
    <v-select v-else-if="['select','multi_select'].includes(field.type)" :model-value="field.type==='multi_select'?(Array.isArray(values[field.key])?values[field.key] as string[]:[]):String(values[field.key]??'')" :items="field.options??[]" :multiple="field.type==='multi_select'" :label="field.label" :disabled="disabled" hide-details @update:model-value="v=>value(field,v)"/>
    <v-textarea v-else-if="field.type==='textarea'" :model-value="String(values[field.key]??'')" :label="field.label" :disabled="disabled" rows="3" hide-details @update:model-value="v=>value(field,v)"/>
    <v-text-field v-else :model-value="String(values[field.key]??'')" :label="field.label" :type="field.type==='number'?'number':'text'" :disabled="disabled" :required="required?.includes(field.key)" hide-details @update:model-value="v=>value(field,v)"/>
  </div>
  <div v-for="secret in secrets" :key="secret.key" class="mb-4">
    <div class="d-flex ga-2 align-center mb-2"><span>{{ secret.label }}</span><span class="text-caption text-medium-emphasis">{{ t(secret.error?'pluginConfig.secretError':updates[secret.key]?.action==='CLEAR'?'pluginConfig.willClear':updates[secret.key]?.action==='REPLACE'&&updates[secret.key]?.value?'pluginConfig.willReplace':secret.configured?'webSearch.configured':'webSearch.missing') }}</span></div>
    <v-text-field :model-value="updates[secret.key]?.value??''" :label="secret.label" :type="shown[secret.key]?'text':'password'" autocomplete="new-password" :disabled="disabled" :readonly="updates[secret.key]?.action==='CLEAR'" persistent-placeholder hide-details
      :placeholder="t(updates[secret.key]?.action==='CLEAR'?'pluginConfig.willClear':secret.configured?'pluginConfig.savedPlaceholder':'pluginConfig.emptyPlaceholder')" @update:model-value="v=>update(secret.key,v)">
      <template #append-inner>
        <v-btn v-if="updates[secret.key]?.value" :icon="shown[secret.key]?'mdi-eye-off-outline':'mdi-eye-outline'" variant="text" size="small" :disabled="disabled" :aria-label="t(shown[secret.key]?'pluginConfig.hide':'pluginConfig.show')" @click="shown[secret.key]=!shown[secret.key]"/>
        <v-btn v-if="updates[secret.key]?.action==='CLEAR'" icon="mdi-undo" variant="text" size="small" :disabled="disabled" :aria-label="t('webSearch.undoClear')" @click="update(secret.key,'')"/>
        <v-btn v-else-if="updates[secret.key]?.value" icon="mdi-close" variant="text" size="small" :disabled="disabled" :aria-label="t('webSearch.discardKey')" @click="update(secret.key,'')"/>
        <v-btn v-else-if="secret.configured||secret.error" icon="mdi-delete-outline" variant="text" size="small" :disabled="disabled" :aria-label="t('pluginConfig.clear')" @click="emit('secret',secret.key,{action:'CLEAR',value:null})"/>
      </template>
    </v-text-field>
  </div>
 </v-defaults-provider>
</template>
