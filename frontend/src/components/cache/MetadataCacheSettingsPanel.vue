<script setup lang="ts">
import SettingsSection from '../settings/SettingsSection.vue'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getInternetCacheSummary, getMetadataCacheSettings, saveMetadataCacheSettings } from '../../api/endpoints'
import type { MetadataCacheSettings } from '../../api/types'
import { extractApiError } from '../../utils/apiError'
import { readMetadataCacheDraft, writeMetadataCacheDraft } from './metadataCacheDraft'
/**
 * 这里只放策略与连接摘要；清理入口统一在下方的缓存记录面板，避免同页两个同名全量清理。
 * refreshKey 变化（下层清理成功）时只重读摘要，未保存草稿保持原样。
 */
const props = defineProps<{ refreshKey?: number }>()
const { t } = useI18n()
const data = ref<MetadataCacheSettings | null>(null), enabled = ref(true), hours = ref<string | number>(24)
const busy = ref(false), error = ref(''), saved = ref(false)
const failedToSave = ref(false)
const ttl = computed(() => Math.round(Number(hours.value) * 3600))
const valid = computed(() => Number.isSafeInteger(ttl.value) && ttl.value >= 60 && ttl.value <= 2592000)
const dirty = computed(() => !!data.value && (data.value.policy.enabled !== enabled.value || data.value.policy.ttlSeconds !== ttl.value))
function apply(value: MetadataCacheSettings) { data.value = value; enabled.value = value.policy.enabled; hours.value = value.policy.ttlSeconds / 3600 }
/** 切页签会卸载面板：回到本页时优先恢复未保存的编辑值。 */
function restoreDraft() {
  const draft = readMetadataCacheDraft()
  if (!draft) return
  enabled.value = draft.enabled; hours.value = draft.hours
}
const internetCount=ref<number|null>(null)
async function load() {
  const keepDraft=dirty.value
  busy.value = true; error.value = ''; saved.value = false
  failedToSave.value = false
  try { const value=(await getMetadataCacheSettings()).data; if(keepDraft)data.value=value;else{apply(value);restoreDraft()} }
  catch (e: unknown) { error.value = extractApiError(e, t('metadataCache.loadFailed')).message }
  finally { busy.value = false;void getInternetCacheSummary().then(response=>{internetCount.value=Number.isSafeInteger(response.data?.count)&&response.data.count>=0?response.data.count:null}).catch(()=>{internetCount.value=null}) }
}
async function save() {
  if (!data.value || busy.value || !dirty.value || !valid.value) return
  busy.value = true; error.value = ''; saved.value = false
  try { apply((await saveMetadataCacheSettings({ enabled: enabled.value, ttlSeconds: ttl.value })).data); writeMetadataCacheDraft(null); saved.value = true }
  catch (e: unknown) {
    failedToSave.value = true
    error.value = extractApiError(e, t('cache.saveFailed')).message
  }
  finally { busy.value = false }
}
/** 清理成功后由页面上层触发，重读连接状态与互联网缓存计数；dirty 时保留用户正在编辑的值。 */
watch(() => props.refreshKey, () => { if (props.refreshKey) void load() })
onMounted(load)
onBeforeUnmount(() => { writeMetadataCacheDraft(dirty.value ? { enabled: enabled.value, hours: hours.value } : null) })
</script>
<template>
  <SettingsSection class="metadata-settings" data-testid="metadata-cache-settings" :title="t('metadataCache.title')" :description="t('metadataCache.scope')">
    <v-progress-linear v-if="busy" indeterminate color="primary" class="mt-3" />
    <v-alert v-if="error" type="error" variant="tonal" class="mt-4" role="alert">
      {{ error }}
      <template v-if="!failedToSave" #append><v-btn variant="text" size="small" :disabled="busy" @click="load">{{ t('cache.readCurrentSettings') }}</v-btn></template>
    </v-alert>
    <v-alert v-if="data" :type="data.policy.enabled&&data.connectionStatus === 'available' ? 'success' : 'info'" variant="tonal" class="mt-4" data-testid="metadata-cache-connection">
      {{ t(`metadataCache.connection_${data.policy.enabled?data.connectionStatus:'disabled'}`) }}
      <template v-if="!error" #append><v-btn variant="text" size="small" :disabled="busy" @click="load">{{ t('common.refresh') }}</v-btn></template>
    </v-alert>
    <p v-if="internetCount!==null" class="text-caption mt-3" data-testid="internet-cache-status">{{t('metadataCache.internetStatus',{count:internetCount})}}</p>
    <v-alert v-if="saved && !dirty" type="success" variant="tonal" class="mt-4">{{ t('metadataCache.saved') }}</v-alert>
    <div class="policy-fields">
      <v-switch v-model="enabled" :label="t('metadataCache.enabled')" :disabled="busy || !data" color="primary" hide-details data-testid="metadata-cache-enabled" />
      <v-text-field v-model="hours" type="number" variant="outlined" density="comfortable" :label="t('metadataCache.ttl')" :suffix="t('metadataCache.hours')" :disabled="busy || !data"
        :error-messages="data && !valid ? t('metadataCache.ttlInvalid') : []" :hint="t('metadataCache.ttlHint')" persistent-hint data-testid="metadata-cache-hours" />
    </div>
    <div class="actions">
      <v-btn color="primary" :loading="busy" :disabled="!data || !valid || !dirty || busy" @click="save">
        {{ t(error && failedToSave ? 'cache.retrySave' : 'metadataCache.save') }}
      </v-btn>
    </div>
  </SettingsSection>
</template>
<style scoped>
.metadata-settings { margin-bottom: 24px; }
p { line-height: 1.7; } .policy-fields { max-width: 560px; margin: 16px 0 24px; display: flex; flex-direction: column; gap: 12px; } .actions { display: flex; flex-wrap: wrap; gap: 12px; }
</style>
