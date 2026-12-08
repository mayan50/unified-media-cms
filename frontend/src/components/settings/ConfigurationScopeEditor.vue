<script setup lang="ts">
import {computed} from 'vue'
import {useI18n} from 'vue-i18n'
import AiModelPicker from './AiModelPicker.vue'
import PluginConfigurationFields,{type ConfigurationField,type ConfigurationValue} from './PluginConfigurationFields.vue'
import type {ConfigurationScope,ScopedField} from './ScopedConfigurationFields.vue'
const props=defineProps<{scopeId:string;scopes:ConfigurationScope[];fields:ConfigurationField[];values:Record<string,ConfigurationValue>;disabled?:boolean}>()
const emit=defineEmits<{value:[key:string,value:ConfigurationValue]}>()
const {t}=useI18n()
const scope=computed(()=>props.scopes.find(item=>item.id===props.scopeId)!)
const parent=computed(()=>props.scopes.find(item=>item.id===scope.value.parentId))
const children=computed(()=>props.scopes.filter(item=>item.parentId===props.scopeId))
const rows=computed(()=>scope.value.fields.flatMap(binding=>{const field=props.fields.find(item=>item.key===binding.valueKey);return field?[{binding,field}]:[]}))
const allInherited=computed(()=>scope.value.fields.every(binding=>inherited(binding)))
function inherited(binding:ScopedField){return !!binding.inheritKey&&props.values[binding.inheritKey]!==false}
function value(binding:ScopedField):ConfigurationValue{
 let current:ConfigurationScope|undefined=scope.value
 const seen=new Set<string>()
 while(current&&!seen.has(current.id)){
  seen.add(current.id)
  const field=current.fields.find(item=>item.key===binding.key)
  if(field&&!inherited(field))return props.values[field.valueKey]??''
  current=props.scopes.find(item=>item.id===current?.parentId)
 }
 return ''
}
function change(binding:ScopedField,next:ConfigurationValue){
 if(binding.inheritKey)emit('value',binding.inheritKey,false)
 emit('value',binding.valueKey,next)
}
function restore(binding:ScopedField){if(binding.inheritKey)emit('value',binding.inheritKey,true)}
</script>
<template>
 <component :is="parent?'details':'section'" class="scope-editor" :class="{'scope-editor--child':parent}" :data-scope="scopeId">
  <summary v-if="parent" class="scope-summary">
   <v-icon icon="mdi-chevron-right" size="18" class="scope-chevron"/>
   <span class="scope-name">{{scope.label}}</span>
   <span class="scope-state">{{allInherited?t('scopedConfiguration.inherit',{scope:parent.label}):t('scopedConfiguration.customized')}}</span>
  </summary>
  <header v-else class="scope-header"><h3>{{t('scopedConfiguration.commonTitle')}}</h3><p>{{t('scopedConfiguration.commonHint')}}</p></header>
  <div class="scope-fields">
   <div v-for="row in rows" :key="row.binding.valueKey" class="scoped-field">
    <AiModelPicker v-if="row.field.type==='ai_model'" :model-value="String(value(row.binding))" :label="row.field.label" :empty-label="t('scopedConfiguration.noModel')" :inherit-label="row.binding.inheritKey?t('scopedConfiguration.inherit',{scope:parent?.label??''}):undefined" :inherited="inherited(row.binding)" :disabled="disabled" @inherit="restore(row.binding)" @update:model-value="next=>change(row.binding,next)"/>
    <template v-else>
     <div v-if="row.binding.inheritKey" class="field-inheritance">
      <span>{{inherited(row.binding)?t('scopedConfiguration.inherit',{scope:parent?.label??''}):t('scopedConfiguration.customized')}}</span>
      <v-btn variant="text" size="x-small" :disabled="disabled" @click="inherited(row.binding)?change(row.binding,value(row.binding)):restore(row.binding)">{{t(inherited(row.binding)?'scopedConfiguration.customize':'scopedConfiguration.restore')}}</v-btn>
     </div>
     <PluginConfigurationFields :fields="[row.field]" :values="{[row.field.key]:value(row.binding)}" :secrets="[]" :updates="{}" :disabled="disabled||inherited(row.binding)" @value="(_key,next)=>change(row.binding,next)"/>
    </template>
   </div>
   <p v-if="!parent&&rows.some(row=>row.field.type==='ai_model')" class="scope-model-hint">{{t('scopedConfiguration.modelHint')}}</p>
  </div>
  <div v-if="children.length" class="scope-children">
   <h4 v-if="!parent">{{t('scopedConfiguration.specificTitle')}}</h4>
   <ConfigurationScopeEditor v-for="child in children" :key="child.id" :scope-id="child.id" :scopes="scopes" :fields="fields" :values="values" :disabled="disabled" @value="(key,next)=>emit('value',key,next)"/>
  </div>
 </component>
</template>
<style scoped>
.scope-header h3{font-size:15px;font-weight:600;margin:0}.scope-header p,.scope-model-hint{font-size:12px;line-height:1.7;color:rgb(var(--v-theme-on-surface-variant));margin:6px 0 0}
.scope-fields{display:grid;gap:16px;min-width:0;margin-top:16px}.scoped-field{min-width:0}.scoped-field :deep(.v-label){white-space:normal;overflow-wrap:anywhere}
.scope-children{margin-top:24px;display:grid;gap:8px}.scope-children h4{font-size:13px;font-weight:600;margin:0 0 4px}
.scope-editor--child{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:12px;min-width:0}.scope-editor--child>.scope-fields{padding:0 16px 16px}.scope-editor--child>.scope-children{margin:0;padding:0 12px 12px}
.scope-summary{display:flex;align-items:center;gap:8px;padding:14px 16px;cursor:pointer;list-style:none;min-width:0}.scope-summary::-webkit-details-marker{display:none}.scope-summary:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:-2px;border-radius:12px}.scope-chevron{flex:none;transition:transform .15s}details[open]>.scope-summary>.scope-chevron{transform:rotate(90deg)}
.scope-name{font-size:13px;font-weight:500}.scope-state{margin-left:auto;font-size:11px;line-height:1.5;color:rgb(var(--v-theme-on-surface-variant));text-align:right}.field-inheritance{display:flex;align-items:center;justify-content:space-between;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-bottom:6px}
@media(max-width:480px){.scope-summary{padding:12px}.scope-editor--child>.scope-fields{padding:0 12px 12px}.scope-editor--child>.scope-children{padding:0 8px 8px}.scope-state{max-width:44%;font-size:11px}}
</style>
