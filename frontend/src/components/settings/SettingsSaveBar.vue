<script setup lang="ts">
import {useI18n} from 'vue-i18n'
import {computed,inject,onMounted,ref,useSlots} from 'vue'
import {settingsSaveHost} from './saveBarHost'
const props=defineProps<{dirty?:boolean;saved?:boolean;busy?:boolean;disabled?:boolean;reason?:string;label?:string}>()
defineEmits<{save:[]}>()
const {t}=useI18n()
const slots=useSlots()
const marker=ref<HTMLElement|null>(null),inDialog=ref(true)
const host=inject(settingsSaveHost,ref<HTMLElement|null>(null))
const target=computed(()=>!inDialog.value?host.value:null)
const isIdle=computed(()=>!props.dirty&&!props.saved&&!props.busy&&!(props.disabled&&props.reason)&&!slots.default)
onMounted(()=>{inDialog.value=!!marker.value?.closest('.v-dialog')})
</script>
<template>
 <span ref="marker" hidden/>
 <Teleport :to="target||'body'" :disabled="!target"><footer v-if="!isIdle || inDialog" class="settings-save-dock" :class="{'is-idle':isIdle}">
  <span role="status" class="save-status" :class="{'text-warning':disabled&&reason}">{{disabled&&reason?reason:dirty?t('settingsFeedback.unsaved'):saved?t('settingsFeedback.saved'):t('settingsFeedback.unchanged')}}</span>
  <div class="save-actions"><slot/><v-btn color="primary" :disabled="disabled||busy" :loading="busy" @click="$emit('save')">{{label||t('common.save')}}</v-btn></div>
 </footer></Teleport>
</template>
<style scoped>
.settings-save-dock{position:static;display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:10px 16px;padding:14px 0;margin-top:20px;border-top:1px solid rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-background));box-shadow:none;flex-shrink:0}
.save-status{font-size:13px;line-height:1.5;color:rgb(var(--v-theme-on-surface-variant));flex:1;min-width:0;overflow-wrap:anywhere}
.save-actions{display:flex;align-items:center;gap:8px;margin-left:auto;flex-wrap:wrap;max-width:100%}
/* Keep the entire selector global: splitting :global() from its target leaks styles onto dialog bodies. */
:global(.v-dialog .settings-save-dock){background:rgb(var(--v-theme-surface))}
@media(max-width:640px){.settings-save-dock.is-idle{display:none}}
@media(max-width:480px){.save-status{flex-basis:100%}.save-actions{width:100%;justify-content:flex-end}}
</style>
