<script setup lang="ts">
import {computed} from 'vue'
import {useI18n} from 'vue-i18n'
import type {ConfigurationField,ConfigurationValue} from './PluginConfigurationFields.vue'
import ConfigurationScopeEditor from './ConfigurationScopeEditor.vue'
export interface ScopedField {key:string;valueKey:string;inheritKey:string|null}
export interface ConfigurationScope {id:string;label:string;parentId:string|null;fields:ScopedField[]}
const props=defineProps<{scopes:ConfigurationScope[];fields:ConfigurationField[];values:Record<string,ConfigurationValue>;disabled?:boolean}>()
const emit=defineEmits<{value:[key:string,value:ConfigurationValue]}>()
const {t}=useI18n()
const root=computed(()=>props.scopes.find(scope=>!scope.parentId))
</script>
<template>
 <div v-if="root" class="scoped-configuration">
  <ConfigurationScopeEditor :scope-id="root.id" :scopes="scopes" :fields="fields" :values="values" :disabled="disabled" @value="(key,value)=>emit('value',key,value)"/>
  <p class="scope-save-hint">{{t('scopedConfiguration.saveHint')}}</p>
 </div>
</template>
<style scoped>
.scope-save-hint{font-size:12px;line-height:1.7;color:rgb(var(--v-theme-on-surface-variant));margin:20px 0 0}
</style>
