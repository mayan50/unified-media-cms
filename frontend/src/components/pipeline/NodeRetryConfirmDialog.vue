<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { NodeAttempt } from '@/api/types'

const { t } = useI18n()

defineProps<{
  modelValue: boolean
  loading: boolean
  error: string
  attempt: NodeAttempt | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'confirm'): void
}>()

function close() { emit('update:modelValue', false) }
</script>

<template>
  <v-dialog :model-value="modelValue" max-width="480" @update:model-value="emit('update:modelValue', $event)">
    <v-card data-testid="node-retry-dialog">
      <v-card-title class="text-h6">{{ t('nodeAttempt.retryFromNode') }}</v-card-title>
      <v-card-text>
        <div v-if="attempt" class="mb-3">
          <div class="text-body-2">
            <strong>{{ attempt.nodeLabel || attempt.nodeName }}</strong>
            <span class="text-disabled ml-2">{{ attempt.nodeId }}</span>
          </div>
          <div class="text-body-2 text-medium-emphasis mt-2">
            {{ t('nodeAttempt.retryStarted') }}
          </div>
        </div>
        <v-alert v-if="error" type="error" variant="tonal" density="compact" data-testid="node-retry-error">
          {{ error }}
        </v-alert>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn :disabled="loading" @click="close">{{ t('common.cancel') }}</v-btn>
        <v-btn color="warning" :loading="loading" data-testid="node-retry-confirm" @click="emit('confirm')">
          {{ t('nodeAttempt.retryFromNode') }}
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>
