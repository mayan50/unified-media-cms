<script setup lang="ts">
import {computed,ref} from 'vue'
import {useI18n} from 'vue-i18n'
/** 说明与语法参考：独立弹窗中只读复制；在编辑器右侧抽屉中支持一键插入变量或套用示例。 */
const props=defineProps<{variables:{name:string;scope:string;type:string}[];examples:string[];compact?:boolean;insertable?:boolean;examplesOnly?:boolean}>()
const emit=defineEmits<{insertVariable:[name:string];applyExample:[template:string]}>()
const {t}=useI18n();const search=ref<string|null>('')
const copied=ref<number|null>(null)
let copiedTimer:ReturnType<typeof setTimeout>|undefined
const visible=computed(()=>props.variables.filter(v=>(v.name+' '+t('routingRules.vars.'+v.name.split('.').pop())).toLocaleLowerCase().includes((search.value??'').toLocaleLowerCase())))
function variableLabel(name:string){return t(`routingRules.vars.${name.split('.').pop()}`)}
async function copyExample(example:string,index:number){
 try{
  if(navigator.clipboard?.writeText)await navigator.clipboard.writeText(example)
  else{
   const el=document.createElement('textarea');el.value=example;el.setAttribute('readonly','readonly')
   el.style.position='fixed';el.style.opacity='0';document.body.appendChild(el);el.select()
   const ok=document.execCommand('copy');document.body.removeChild(el);if(!ok)throw new Error('copy rejected')
  }
  copied.value=index;clearTimeout(copiedTimer);copiedTimer=setTimeout(()=>copied.value=null,1600)
 }catch{copied.value=null}
}
</script>
<template>
 <div class="variable-guide" :class="{'is-compact':compact}" data-testid="routing-variable-guide">
  <p v-if="!compact" class="guide-intro">{{t('routingRules.helpIntro')}}</p>
  <div class="guide-columns">
   <aside class="guide-syntax">
    <h3>{{t('routingRules.syntax')}}</h3>
    <p>{{t('routingRules.syntaxHint')}} {{t('routingRules.optionalHint')}}</p>
    <div v-for="(example,index) in examples" :key="example" class="routing-example">
     <div class="routing-example-head">
      <strong>{{t(`routingRules.examples.e${index}`)}}</strong>
      <div class="routing-example-btns">
       <v-btn v-if="insertable" size="x-small" variant="tonal" color="primary" @click="emit('applyExample', example)">套用</v-btn>
       <v-btn size="x-small" variant="text" :data-testid="`routing-copy-example-${index}`" @click="copyExample(example,index)">{{copied===index?t('routingRules.copied'):t('routingRules.copyExample')}}</v-btn>
      </div>
     </div>
     <code>{{example}}</code>
    </div>
    <p class="mt-2">{{t('routingRules.listHint')}}</p>
   </aside>
   <section v-if="!examplesOnly" class="guide-vars-sec">
    <div class="guide-vars-head">
     <h3>可用变量</h3>
     <v-text-field v-model="search" :placeholder="t('routingRules.findVariable')" prepend-inner-icon="mdi-magnify" density="compact" variant="outlined" hide-details clearable class="guide-search" @click:clear="search=''" />
    </div>
    <v-table density="compact" class="variable-table">
     <thead><tr><th>{{t('routingRules.variable')}}</th><th>{{t('routingRules.meaning')}}</th><th v-if="!compact">{{t('routingRules.appliesTo')}}</th></tr></thead>
     <tbody>
      <tr v-for="field in visible" :key="field.name" :class="{'is-clickable':insertable}" @click="insertable && emit('insertVariable', field.name)">
       <td><code>{{field.name}}</code></td>
       <td>{{variableLabel(field.name)}}<small v-if="field.type==='list'">{{t('routingRules.listValue')}}</small></td>
       <td v-if="!compact"><span class="scope-label">{{t(`routingRules.groups.${field.scope}`)}}</span></td>
      </tr>
      <tr v-if="!visible.length"><td :colspan="compact?2:3">{{t('routingRules.noVariables')}}</td></tr>
     </tbody>
    </v-table>
   </section>
  </div>
 </div>
</template>
<style scoped>
.guide-intro{font-size:13px;color:rgb(var(--v-theme-on-surface-variant));margin-bottom:14px}
.guide-columns{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1.4fr);gap:24px;align-items:start}
.variable-guide.is-compact .guide-columns{grid-template-columns:1fr;gap:16px}
.guide-vars-sec,.guide-syntax{min-width:0}
.guide-vars-head{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:8px}
.guide-vars-head h3,.guide-syntax h3{font-size:13.5px;font-weight:600;margin:0}
.guide-search{flex:0 1 200px;max-width:220px}
.variable-table{margin-top:6px;border:1px solid rgb(var(--v-theme-border-color));border-radius:8px;overflow:hidden}
.variable-table :deep(th){font-weight:600;white-space:nowrap}
.variable-table :deep(td),.variable-table :deep(th){padding:6px 10px!important;height:auto!important;font-size:12px!important}
.variable-table :deep(tr:nth-child(even)){background:rgba(var(--v-theme-on-surface),.025)}
.variable-table :deep(tr.is-clickable){cursor:pointer}
.variable-table :deep(tr.is-clickable:hover){background:rgba(var(--v-theme-primary),.09)}
.variable-table code{font-size:11.5px;white-space:nowrap}
.variable-table small{display:block;color:rgb(var(--v-theme-on-surface-variant));font-size:10px}
.scope-label{font-size:11px;white-space:nowrap;color:rgb(var(--v-theme-on-surface-variant))}
.guide-syntax p{font-size:12px;line-height:1.55;color:rgb(var(--v-theme-on-surface-variant));margin:6px 0 10px}
.routing-example{margin:10px 0}
.routing-example-head{display:flex;justify-content:space-between;gap:8px;align-items:center}
.routing-example-btns{display:inline-flex;align-items:center;gap:4px}
.routing-example strong{font-size:12px;font-weight:500}
.routing-example code{display:block;padding:6px 8px;margin-top:4px;border-radius:6px;background:rgba(var(--v-theme-on-surface),.05);font-size:11px;overflow-wrap:anywhere;font-family:var(--font-mono,monospace)}
@media(max-width:800px){.guide-columns{grid-template-columns:1fr;gap:18px}}
</style>
