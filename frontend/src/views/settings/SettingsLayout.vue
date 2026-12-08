<script setup lang="ts">
import {provide,ref} from 'vue'
import {settingsSaveHost} from '../../components/settings/saveBarHost'
import CredentialHealthNotice from '../../components/CredentialHealthNotice.vue'
const saveHost=ref<HTMLElement|null>(null)
provide(settingsSaveHost,saveHost)
</script>
<template>
  <div class="workspace-layout settings-layout">
    <div class="workspace-main sl-main"><CredentialHealthNotice/><router-view/><div ref="saveHost" class="settings-footer-host"/></div>
  </div>
</template>
<style scoped>
.settings-footer-host{flex:0 0 auto;min-width:0;background:rgb(var(--v-theme-background))}
.settings-footer-host:empty{display:none}
.settings-footer-host :deep(.settings-save-dock){max-width:100%;margin:0;padding:14px 0}
.settings-footer-host:not(:empty){border-top:1px solid rgb(var(--v-theme-border-color));padding-inline:var(--settings-gutter,32px)}
.settings-footer-host :deep(.settings-save-dock){border-top:0}
</style>
