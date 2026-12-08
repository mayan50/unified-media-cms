<script setup lang="ts">
import { useI18n } from 'vue-i18n'
const { t } = useI18n()
const dialog = defineModel<boolean>({ default: false })

defineProps<{
  assetTitle?: string
  loading?: boolean
  /**
   * 后端拒绝移除的具体原因（如：作品文件仍被其他收藏组引用）。
   * 只在当前对话框就地说明，不弹到对话框外面，用户不用重开一次才知道为什么。
   */
  errorMessage?: string
  /** 后端附带的可执行下一步；只展示后端确有的内容，不自造操作建议。 */
  errorHint?: string
}>()

const emit = defineEmits<{ confirm: [] }>()
</script>

<template>
  <v-dialog v-model="dialog" :persistent="loading" max-width="440">
    <v-card class="premium-dialog-card delete-warning">
      <v-card-title class="dialog-header-custom text-error">
        {{ t('assetDelete.dangerTitle') }}
      </v-card-title>
      <v-card-text class="dialog-body-custom">
        <p>{{ t('assetDelete.question', { name: assetTitle }) }}</p>
        <p class="text-medium-emphasis mt-3">{{ t('assetDelete.scope') }}</p>
        <!-- 被拒绝时：原因就在确认按钮上方，用户不用关掉重来或自己猜 -->
        <v-alert
          v-if="errorMessage"
          type="warning"
          variant="tonal"
          density="compact"
          class="mt-4"
          role="alert"
          data-testid="asset-delete-error"
        >
          <p class="dialog-reason">{{ errorMessage }}</p>
          <p v-if="errorHint" class="dialog-hint">{{ errorHint }}</p>
        </v-alert>
      </v-card-text>
      <v-card-actions class="dialog-footer-custom bg-black/40">
        <v-spacer />
        <button class="dialog-btn-secondary" :disabled="loading" @click="dialog = false">{{ t('common.cancel') }}</button>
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
.dialog-reason { font-size: 13px; line-height: 1.6; }
.dialog-hint { font-size: 12px; line-height: 1.6; margin-top: 6px; opacity: .9; }
</style>
