<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { clearCapacityCache, getCapacityCacheSummary } from '../../api/endpoints'
import type { CapacityCacheSummary } from '../../api/types'
import { extractApiError } from '../../utils/apiError'

/**
 * 容量展示缓存接既有缓存管理入口：只显示用途、有效/过期状态、条目数与采集时间，
 * 支持清理/失效；不报告精确内存占用，也不影响发布前的实时容量校验。
 */
const { t, locale } = useI18n()
const data = ref<CapacityCacheSummary | null>(null)
const loading = ref(false)
const clearing = ref<string | null>(null)
const error = ref('')
const cleared = ref(false)
let seq = 0

async function load() {
  const current = ++seq
  loading.value = true
  error.value = ''
  try {
    const response = await getCapacityCacheSummary()
    if (current === seq) data.value = response.data
  } catch (cause) {
    if (current === seq) error.value = extractApiError(cause, t('capacityCache.loadFailed')).message
  } finally {
    if (current === seq) loading.value = false
  }
}

/** nodeId 为空表示清理全部；只丢弃展示结果，下次查询重新探测。 */
async function clear(nodeId?: string) {
  if (clearing.value) return
  clearing.value = nodeId ?? 'all'
  error.value = ''
  cleared.value = false
  try {
    data.value = (await clearCapacityCache(nodeId)).data
    cleared.value = true
  } catch (cause) {
    error.value = extractApiError(cause, t('capacityCache.clearFailed')).message
  } finally {
    clearing.value = null
  }
}

const ttlMinutes = computed(() => (data.value ? Math.max(1, Math.round(data.value.ttlSeconds / 60)) : 0))
function time(value: number) {
  if (!value) return '—'
  return new Date(value).toLocaleString(locale.value === 'zh' ? 'zh-CN' : 'en-US')
}

onMounted(load)
onBeforeUnmount(() => { seq++ })
</script>

<template>
  <section data-testid="capacity-cache-panel">
    <div class="d-flex align-center flex-wrap ga-3 mb-3">
      <h2 class="text-h6">{{ t('capacityCache.title') }}</h2>
      <v-chip v-if="data" size="small" variant="tonal">{{ t('capacityCache.ttl', { minutes: ttlMinutes }) }}</v-chip>
      <v-chip v-if="data" size="small" variant="outlined" data-testid="capacity-cache-entries">
        {{ t('capacityCache.entries', { count: data.entries }) }}
      </v-chip>
      <v-spacer />
      <v-btn variant="tonal" size="small" prepend-icon="mdi-refresh" :loading="loading" @click="load">
        {{ t('common.refresh') }}
      </v-btn>
      <v-btn variant="outlined" size="small" prepend-icon="mdi-delete-outline"
             :disabled="loading || !data?.entries || !!clearing" data-testid="capacity-cache-clear-all"
             @click="clear()">
        {{ t('capacityCache.clearAll') }}
      </v-btn>
    </div>
    <p class="text-body-2 text-medium-emphasis mb-3">{{ t('capacityCache.intro') }}</p>
    <v-alert v-if="error" type="error" variant="tonal" class="mb-3" role="alert">{{ error }}</v-alert>
    <v-alert v-else-if="cleared" type="success" variant="tonal" class="mb-3" role="status">{{ t('capacityCache.cleared') }}</v-alert>
    <div v-if="data" class="capacity-cache-summary text-caption text-medium-emphasis mb-2" data-testid="capacity-cache-summary">
      {{ t('capacityCache.validCount', { count: data.validEntries }) }} ·
      {{ t('capacityCache.expiredCount', { count: data.expiredEntries }) }}
    </div>
    <v-progress-linear v-if="loading" indeterminate />
    <p v-else-if="!error && !data?.items.length" class="py-6 text-medium-emphasis" data-testid="capacity-cache-empty">
      {{ t('capacityCache.empty') }}
    </p>
    <div v-if="data?.items.length" class="cap-rows">
      <article v-for="row in data.items" :key="row.nodeId" class="cap-row-card" data-testid="capacity-cache-row">
        <div class="cap-row-main">
          <div class="cap-row-top">
            <strong class="cap-row-name">{{ row.nodeName }}</strong>
            <v-chip size="x-small" :color="row.state === 'VALID' ? 'success' : 'warning'" variant="tonal"
                    data-testid="capacity-cache-state">
              {{ t(`capacityCache.state_${row.state}`) }}
            </v-chip>
            <span v-if="row.stale" class="text-caption text-warning">{{ t('capacityCache.staleHint') }}</span>
          </div>
          <p class="cap-row-meta">
            <span>{{ t('capacityCache.capturedAt') }} {{ time(row.capturedAt) }}</span>
            <span>·</span>
            <span>{{ t('capacityCache.expiresAt') }} {{ time(row.expiresAt) }}</span>
          </p>
        </div>
        <v-btn size="small" variant="tonal" :disabled="loading || !!clearing"
               :data-testid="`capacity-cache-clear-${row.nodeId}`"
               :aria-label="t('capacityCache.clearOneNamed', { name: row.nodeName })" @click="clear(row.nodeId)">
          {{ t('capacityCache.clearOne') }}
        </v-btn>
      </article>
    </div>
    <p v-if="data && !data.entries" class="text-caption text-medium-emphasis">{{ t('capacityCache.emptyHint') }}</p>
  </section>
</template>

<style scoped>
.cap-rows { display: flex; flex-direction: column; gap: 10px; }
.cap-row-card {
  display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap;
  padding: 14px 18px; border-radius: 12px;
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
  transition: border-color .15s ease;
}
.cap-row-card:hover { border-color: rgba(var(--v-theme-primary), .45); }
.cap-row-main { min-width: 0; flex: 1 1 260px; display: flex; flex-direction: column; gap: 4px; }
.cap-row-top { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.cap-row-name { font-size: 14.5px; font-weight: 600; color: rgb(var(--v-theme-on-surface)); }
.cap-row-meta {
  display: flex; align-items: center; gap: 6px; flex-wrap: wrap;
  margin: 0; font-size: 12px; color: rgb(var(--v-theme-on-surface-variant));
  font-variant-numeric: tabular-nums;
}
</style>
