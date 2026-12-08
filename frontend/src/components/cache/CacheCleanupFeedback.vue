<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { CacheCleanupResult } from '../../api/types'
defineProps<{ result: CacheCleanupResult | null; kind?: 'files' | 'metadata' }>()
const { t } = useI18n()
</script>
<template>
  <v-alert v-if="result" :type="result.failed || result.ignored ? 'info' : 'success'" variant="tonal" data-testid="cache-cleanup-feedback" role="status">
    {{ t(kind === 'metadata' ? 'metadataCache.cleanupResult' : 'cache.cleanupResult', { deleted: result.deleted, failed: result.failed, ignored: result.ignored }) }}
    <div v-if="result.ignored && kind !== 'metadata'" class="mt-1">{{ t('cache.deferredHint') }}</div>
    <div v-if="result.failed" class="mt-1">{{ t('cache.retryHint') }}</div>
  </v-alert>
</template>
