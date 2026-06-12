<script setup lang="ts">
import { useI18n } from 'vue-i18n'
const { t } = useI18n()
const dialog = defineModel<boolean>({ default: false })

defineProps<{
  assetTitle?: string
  loading?: boolean
}>()

const emit = defineEmits<{ confirm: [] }>()
</script>

<template>
  <v-dialog v-model="dialog" max-width="400">
    <v-card class="premium-dialog-card delete-warning">
      <v-card-title class="dialog-header-custom text-error">
        <v-icon icon="mdi-alert-octagon-outline" size="22" class="mr-2" />
        {{ t('assetDelete.dangerTitle') }}
      </v-card-title>
      <v-card-text class="dialog-body-custom">
        {{ t('assetDelete.confirmMessage') }}<strong>「{{ assetTitle }}」</strong>{{ t('assetDelete.confirmSuffix') }}
      </v-card-text>
      <v-card-actions class="dialog-footer-custom bg-black/40">
        <v-spacer />
        <button class="dialog-btn-secondary" @click="dialog = false">{{ t('assetDelete.keep') }}</button>
        <button class="dialog-btn-primary delete-btn" :disabled="loading" @click="emit('confirm')">{{ t('assetDelete.permanentDelete') }}</button>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.premium-dialog-card { border-radius: 16px !important; overflow: hidden; }
.dialog-header-custom { font-size: 16px; font-weight: 700; padding: 20px 24px 12px; }
.dialog-body-custom { padding: 8px 24px 20px; font-size: 14px; line-height: 1.6; }
.dialog-footer-custom { padding: 12px 24px 16px; }
.dialog-btn-secondary { padding: 8px 20px; border-radius: 8px; font-size: 13px; font-weight: 600; background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface)); border: 1px solid rgb(var(--v-theme-border-color)); cursor: pointer; transition: all 0.2s; }
.dialog-btn-secondary:hover { background: rgb(var(--v-theme-surface)); }
.dialog-btn-primary { padding: 8px 20px; border-radius: 8px; font-size: 13px; font-weight: 600; cursor: pointer; transition: all 0.2s; }
.delete-btn { background: var(--danger); color: var(--text-primary); border: none; }
.delete-btn:hover { background: var(--danger); }
.delete-btn:disabled { opacity: 0.5; cursor: not-allowed; }
</style>
