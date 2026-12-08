<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getAssetDetail, adoptBookMetadata, type MetadataAdoptionResult } from '@/api/endpoints'
import type { AssetDetailResponse, ScrapeSearchResult } from '@/api/types'
import { buildMetadataCompareRows } from '@/utils/metadataComparison'
import { extractApiError } from '@/utils/apiError'
import { sourceLabel } from '@/utils/bookSourcePresentation'

/**
 * 候选对照与按字段采用：当前值来自对应作品/版本的实际资料（/assets/{id}/detail），
 * 不是搜索输入；勾选字段后确认才写入，未选字段保持不变。仅用于版本资料编辑场景；
 * 任务中的身份候选裁决走 ScrapeSearchPanel 的仲裁面板，语义不同，不复用此弹窗。
 */
const props = defineProps<{
  show: boolean
  assetId: string
  versionId: string
  expectedRowVersion: number
  result: ScrapeSearchResult | null
  assetTitle?: string
}>()
const emit = defineEmits<{
  'update:show': [boolean]
  adopted: [MetadataAdoptionResult]
}>()
const { t } = useI18n()
const dialog = computed({
  get: () => props.show,
  set: (v: boolean) => emit('update:show', v),
})
const detail = ref<AssetDetailResponse | null>(null)
const loading = ref(false), loadError = ref('')
const selected = ref<string[]>([])
const adopting = ref(false), adoptError = ref('')
const conflicted = ref(false)
// session 作废在途「详情加载」响应；submitId 标识提交请求，只有最新提交能清除 adopting。
// 两者分离：409 后刷新当前值不推进 session，也不会让 finally 漏清提交状态。
let session = 0
let submitId = 0

const rows = computed(() =>
  detail.value && props.result ? buildMetadataCompareRows(detail.value, props.result, t) : [])
const changedCount = computed(() => rows.value.filter(r => r.changed).length)
const selectedCount = computed(() => selected.value.length)
// 以服务端刚返回的版本修订为准；加载前回退到打开时记录的修订。
const currentRevision = computed(() => detail.value?.contentVersionRevision ?? props.expectedRowVersion)

function isSelected(key: string) { return selected.value.includes(key) }
function toggle(key: string, yes: boolean) {
  selected.value = yes ? [...new Set([...selected.value, key])] : selected.value.filter(k => k !== key)
}
function selectAllChanged() {
  selected.value = rows.value.filter(r => r.changed).map(r => r.key)
}

/** 首次打开/切换候选/版本/作品：推进上下文世代，清空选择与提示，作废在途提交与响应。 */
async function load() {
  const current = ++session
  ++submitId
  selected.value = []; adoptError.value = ''; conflicted.value = false
  adopting.value = false
  detail.value = null; loadError.value = ''
  loading.value = true
  try {
    const { data } = await getAssetDetail(props.assetId, props.versionId)
    if (current !== session) return
    detail.value = data
  } catch (e: unknown) {
    if (current === session) loadError.value = extractApiError(e, t('metadataCompare.loadFailed')).message
  } finally { if (current === session) loading.value = false }
}

/** 409 后只刷新当前值供重新核对：不推进上下文世代、不改提交状态、不清勾选与冲突原因。
 *  迟到响应仍由 session 作废，避免覆盖切换候选后的新对照。 */
async function refreshDetail() {
  const current = session
  loading.value = true
  try {
    const { data } = await getAssetDetail(props.assetId, props.versionId)
    if (current !== session) return
    detail.value = data
    loadError.value = ''
  } catch (e: unknown) {
    if (current === session) loadError.value = extractApiError(e, t('metadataCompare.loadFailed')).message
  } finally { if (current === session) loading.value = false }
}
// immediate：弹窗由 v-if 首次创建时 show 已为 true，watch 须立即执行才会加载。
watch(() => props.show, open => {
  if (open) void load()
  else { ++session; ++submitId; adopting.value = false }
}, { immediate: true })
// 切换候选/版本/作品时作废在途响应并重新对照（新上下文清空选择）。
watch(() => [props.result, props.versionId, props.assetId], () => { if (props.show) void load() })

async function adopt() {
  if (adopting.value || !selected.value.length || !props.result) return
  const current = session
  const submit = ++submitId
  adopting.value = true; adoptError.value = ''; conflicted.value = false
  try {
    const { data } = await adoptBookMetadata(props.assetId, props.versionId, currentRevision.value, props.result, [...selected.value])
    if (current !== session || submit !== submitId) return
    emit('adopted', data)
    dialog.value = false
  } catch (e: unknown) {
    if (current !== session || submit !== submitId) return
    const err = extractApiError(e, t('scrape.applyFailed'))
    if (err.status === 409) {
      // 版本资料在对照期间被他人修改，或来源身份已属另一图书：保留用户选择，刷新当前值供重新核对，
      // 由用户再次确认写入；不静默重试，也不清空选择。原因原样取服务端，身份冲突不被改写成修订冲突。
      conflicted.value = true
      adoptError.value = err.message || t('metadataCompare.conflict')
      void refreshDetail()
    } else {
      adoptError.value = err.message
    }
  } finally {
    // 提交状态只归属本次请求：切换候选/关闭重开不会让旧请求卡住 adopting，
    // 409 后也照常解除，用户可取消、关闭或重新确认。
    if (submit === submitId) adopting.value = false
  }
}
</script>

<template>
  <v-dialog v-model="dialog" max-width="760" scrollable :persistent="adopting">
    <v-card data-testid="metadata-compare-dialog">
      <v-card-title class="d-flex align-center flex-wrap ga-2">
        <v-icon icon="mdi-compare-horizontal" size="20" class="mr-1" />{{ t('metadataCompare.title') }}
        <span v-if="result" class="text-body-2 text-medium-emphasis ml-2">
          {{ t('metadataCompare.candidateFrom', { source: sourceLabel(result.source) }) }}
        </span>
      </v-card-title>
      <v-card-text class="pa-4">
        <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-3" />
        <v-alert v-if="loadError" type="error" variant="tonal" class="mb-3">{{ loadError }}</v-alert>
        <template v-else-if="rows.length">
          <p class="text-caption text-medium-emphasis mb-1">{{ t('metadataCompare.hint') }}</p>
          <p class="text-caption text-medium-emphasis mb-3">{{ t('metadataCompare.listReplaceHint') }}</p>
          <div class="compare-tools">
            <span class="text-caption">{{ t('metadataCompare.changedCount', { count: changedCount }) }}</span>
            <v-btn size="x-small" variant="text" :disabled="!changedCount" @click="selectAllChanged">
              {{ t('metadataCompare.selectAllChanged') }}
            </v-btn>
            <v-btn size="x-small" variant="text" :disabled="!selectedCount" @click="selected = []">{{ t('metadataCompare.clearSelection') }}</v-btn>
          </div>
          <v-table density="compact" class="compare-table" data-testid="metadata-compare-table">
            <thead>
              <tr>
                <th class="pr-1" style="width:44px" />
                <th>{{ t('metadataCompare.field') }}</th>
                <th>{{ t('metadataCompare.currentValue') }}</th>
                <th>{{ t('metadataCompare.candidateValue') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.key" :class="{ 'compare-changed': row.changed }">
                <td class="pr-1">
                  <v-checkbox-btn
                    :model-value="isSelected(row.key)"
                    :disabled="adopting || (!row.changed && !row.candidate)"
                    :aria-label="t('metadataCompare.selectField', { field: row.label })"
                    data-testid="metadata-compare-select"
                    @update:model-value="toggle(row.key, $event)" />
                </td>
                <td class="compare-label">
                  {{ row.label }}
                  <v-tooltip v-if="row.locked" location="top">
                    <template #activator="{ props: tipProps }">
                      <v-icon v-bind="tipProps" icon="mdi-lock" size="13" class="ml-1" color="warning" />
                    </template>
                    {{ t('metadataCompare.lockedHint') }}
                  </v-tooltip>
                </td>
                <td class="compare-value">{{ row.current || '—' }}</td>
                <td class="compare-value compare-candidate">{{ row.candidate || '—' }}</td>
              </tr>
            </tbody>
          </v-table>
        </template>
        <v-alert v-if="adoptError" :type="conflicted ? 'warning' : 'error'" variant="tonal" class="mt-3" role="alert">{{ adoptError }}</v-alert>
      </v-card-text>
      <v-card-actions>
        <span class="text-caption text-medium-emphasis ml-2">{{ t('metadataCompare.selectedCount', { count: selectedCount }) }}</span>
        <v-spacer />
        <v-btn variant="text" :disabled="adopting" @click="dialog = false">{{ t('common.close') }}</v-btn>
        <v-btn color="primary" :loading="adopting" :disabled="!selectedCount || loading" data-testid="metadata-compare-adopt" @click="adopt">
          {{ t('metadataCompare.adoptSelected') }}
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.compare-tools { display: flex; align-items: center; gap: 4px; margin-bottom: 8px; }
.compare-table :deep(td), .compare-table :deep(th) { padding: 6px 8px !important; vertical-align: top; }
.compare-label { white-space: nowrap; font-size: 12px; }
.compare-value { max-width: 240px; overflow-wrap: anywhere; font-size: 12px; white-space: pre-wrap; }
.compare-candidate { color: rgb(var(--v-theme-primary)); }
.compare-changed td { background: rgba(var(--v-theme-primary), 0.045); }
@media (max-width: 600px) {
  .compare-value { max-width: 120px; }
  .compare-label { white-space: normal; }
}
</style>
