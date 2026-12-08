<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import {
  evictLibraryCache, getLibraryCachePolicy, listLibraryCacheUsage, saveLibraryCachePolicy,
  type LibraryCachePolicy, type LibraryCacheSweep, type LibraryCacheUsage,
} from '../../api/resourceLibraries'
import { cacheBytes } from '../../utils/cache'
import { extractApiError } from '../../utils/apiError'

const { t } = useI18n()
const router = useRouter()
const items = ref<LibraryCacheUsage[]>([])
const loading = ref(false)
const error = ref('')
const selected = ref<LibraryCacheUsage | null>(null)
const submitting = ref(false)

const policy = ref<LibraryCachePolicy>({ enabled: true, maxBytes: 268435456, retentionDays: 30, autoCleanupEnabled: true })
const policyMaxMb = ref(256)
const policyLoading = ref(false)
const policySaving = ref(false)
const policyMessage = ref('')
const policyError = ref('')
/** 最近一次保存附带即时回收的结果状态：FAILED 时反馈框按警告样式突出，不当普通完成提示。 */
const policySweepState = ref<string | null>(null)

/**
 * 统计完整时才有可信的合计；任一库不完整就显式说明，不把未知当 0。
 * 一个库都没有是“确实为 0”，与“还没读到 / 读失败”区分开，不误报统计不完整。
 */
const complete = computed(() => !loading.value && !error.value
  && items.value.every(row => row.state === 'COMPLETE'))
const totals = computed(() => items.value.reduce((sum, row) => ({
  bytes: sum.bytes + (row.bytes ?? 0),
  files: sum.files + row.files,
  protectedBytes: sum.protectedBytes + (row.protectedBytes ?? 0),
  reclaimableBytes: sum.reclaimableBytes + (row.reclaimableBytes ?? 0),
}), { bytes: 0, files: 0, protectedBytes: 0, reclaimableBytes: 0 }))
/** 系统统一预算：合计占用超过额度就如实标出，不因“可释放为 0”而看起来正常。 */
const overBudget = computed(() => complete.value && totals.value.bytes > policy.value.maxBytes)

let generation = 0
let active = true

async function loadPolicy() {
  try {
    const { data } = await getLibraryCachePolicy()
    policy.value = data
    policyMaxMb.value = Math.max(1, Math.round(data.maxBytes / (1024 * 1024)))
  } catch (cause) {
    policyError.value = extractApiError(cause, t('libraryCache.policyLoadFailed')).message
  }
}

async function load() {
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const { data } = await listLibraryCacheUsage()
    if (current === generation) items.value = data
  } catch (cause) {
    if (current === generation) error.value = extractApiError(cause, t('libraryCache.loadFailed')).message
  } finally {
    if (current === generation) loading.value = false
  }
}

async function savePolicy() {
  policyError.value = ''
  policyMessage.value = ''
  if (!Number.isFinite(policyMaxMb.value) || policyMaxMb.value <= 0) {
    policyError.value = t('libraryCache.maxInvalid')
    return
  }
  policySaving.value = true
  try {
    const body: LibraryCachePolicy = {
      enabled: policy.value.enabled,
      autoCleanupEnabled: policy.value.autoCleanupEnabled,
      retentionDays: policy.value.retentionDays,
      maxBytes: Math.round(policyMaxMb.value) * 1024 * 1024,
    }
    const { data } = await saveLibraryCachePolicy(body)
    if (!active) return
    policy.value = data.policy
    policyMaxMb.value = Math.max(1, Math.round(data.policy.maxBytes / (1024 * 1024)))
    policySweepState.value = data.sweep?.state ?? null
    policyMessage.value = describeSweep(data.sweep)
    await load()
  } catch (cause) {
    policyError.value = extractApiError(cause, t('libraryCache.saveFailed')).message
  } finally {
    policySaving.value = false
  }
}

/**
 * 保存后的反馈：策略保存与即时回收分开如实展示。
 * FAILED 不写成“回收完成”：给出原始失败原因、已释放的数量与剩余占用。
 * PARTIAL 回收完成的部分如实展示，被跳过的库单独说明，不混成“全部完成”。
 * 超额提示只报当前占用、系统额度和超出量：DONE 只代表本轮回收执行完毕，
 * 超额可能来自删除失败、被跳过的库或尚未轮到的副本——不归因受保护副本；
 * 受保护副本的统计在合计行单独显示。
 */
function describeSweep(sweep: LibraryCacheSweep | null | undefined) {
  if (!sweep) return t('libraryCache.saved')
  if (sweep.state === 'SKIPPED') return t('libraryCache.sweepSkipped', { reason: sweep.detail ?? '' })
  const overBudgetHint = sweep.overBudget ? ` ${t('libraryCache.overBudget', {
    over: cacheBytes(sweep.overBudgetBytes ?? 0),
    size: cacheBytes(sweep.remainingBytes ?? 0),
    budget: cacheBytes(sweep.budgetBytes ?? 0),
  })}` : ''
  if (sweep.state === 'FAILED') {
    return t('libraryCache.sweepFailed', {
      reason: sweep.detail ?? '', groups: sweep.evictedGroups,
      size: cacheBytes(sweep.evictedBytes), files: sweep.evictedFiles,
      remaining: cacheBytes(sweep.remainingBytes ?? 0),
    }) + overBudgetHint
  }
  const summary = t('libraryCache.sweepDone', {
    groups: sweep.evictedGroups, size: cacheBytes(sweep.evictedBytes),
    files: sweep.evictedFiles, protectedGroups: sweep.protectedGroups,
  })
  const partialNote = sweep.state === 'PARTIAL' && sweep.detail
    ? ` ${t('libraryCache.sweepPartial', { reason: sweep.detail })}` : ''
  return summary + partialNote + overBudgetHint
}

async function release() {
  const row = selected.value
  if (!row) return
  submitting.value = true
  error.value = ''
  try {
    const { data } = await evictLibraryCache(row.libraryId)
    if (!active) return
    selected.value = null
    await router.push({ path: `/workshop/pipeline/jobs/${data.jobId}`, query: { runId: data.runId } })
  } catch (cause) {
    error.value = extractApiError(cause, t('libraryCache.releaseFailed')).message
  } finally {
    submitting.value = false
  }
}

onMounted(() => { void loadPolicy(); void load() })
onBeforeUnmount(() => { active = false; generation++ })
</script>
<template>
  <section class="lib-cache" data-testid="library-cache-panel">
    <div class="lc-header">
      <div class="lc-title-group">
        <h2>资源库资料缓存</h2>
        <v-tooltip location="bottom" max-width="380">
          <template #activator="{ props: tip }">
            <v-btn v-bind="tip" icon="mdi-help-circle-outline" size="x-small" variant="text" aria-label="缓存范围说明" />
          </template>
          资源库的可重建资料副本由系统统一管理位置、容量与回收；正式资料、原书、使用中及待同步资料始终受保护，不在清理范围内。
        </v-tooltip>
      </div>
      <v-btn variant="tonal" size="small" prepend-icon="mdi-refresh" :loading="loading" @click="load">{{ t('common.refresh') }}</v-btn>
    </div>

    <!-- MoviePilot 风格 4 格 KPI 指标条 -->
    <div class="lc-kpi-grid" data-testid="library-cache-total">
      <div class="lc-kpi-card">
        <div class="lc-kpi-icon is-primary"><v-icon icon="mdi-database-outline" size="20" /></div>
        <div class="lc-kpi-copy">
          <span class="lc-kpi-label">总占用 / 预算</span>
          <strong class="lc-kpi-value">
            <template v-if="complete">{{ cacheBytes(totals.bytes) }}</template>
            <template v-else>统计不完整</template>
            <small>/ {{ cacheBytes(policy.maxBytes) }}</small>
          </strong>
        </div>
      </div>
      <div class="lc-kpi-card">
        <div class="lc-kpi-icon is-info"><v-icon icon="mdi-file-multiple-outline" size="20" /></div>
        <div class="lc-kpi-copy">
          <span class="lc-kpi-label">可重建副本</span>
          <strong class="lc-kpi-value">{{ complete ? totals.files : '—' }} <small>个文件</small></strong>
        </div>
      </div>
      <div class="lc-kpi-card">
        <div class="lc-kpi-icon is-success"><v-icon icon="mdi-broom" size="20" /></div>
        <div class="lc-kpi-copy">
          <span class="lc-kpi-label">可释放空间</span>
          <strong class="lc-kpi-value">{{ complete ? cacheBytes(totals.reclaimableBytes) : '—' }}</strong>
        </div>
      </div>
      <div class="lc-kpi-card">
        <div class="lc-kpi-icon is-warning"><v-icon icon="mdi-shield-lock-outline" size="20" /></div>
        <div class="lc-kpi-copy">
          <span class="lc-kpi-label">受保护副本</span>
          <strong class="lc-kpi-value">{{ complete ? cacheBytes(totals.protectedBytes) : '—' }}</strong>
        </div>
      </div>
    </div>

    <v-alert v-if="overBudget" type="warning" density="compact" variant="tonal" class="mb-4"
             data-testid="library-cache-over-budget">
      {{ t('libraryCache.overBudget', { over: cacheBytes(totals.bytes - policy.maxBytes),
        size: cacheBytes(totals.bytes), budget: cacheBytes(policy.maxBytes) }) }}
    </v-alert>

    <!-- 系统回收策略卡片 -->
    <div class="lc-panel mb-5" data-testid="library-cache-policy">
      <div class="lc-panel-head">
        <div class="lc-panel-title">
          <v-icon icon="mdi-tune-variant" size="18" color="primary" />
          <span>{{ t('libraryCache.policyTitle') }}</span>
        </div>
        <v-tooltip location="bottom" max-width="360">
          <template #activator="{ props: tip }">
            <v-btn v-bind="tip" icon="mdi-information-outline" size="x-small" variant="text" data-testid="library-cache-scope-hint" aria-label="回收说明" />
          </template>
          {{ t('libraryCache.scopeHint') }}
        </v-tooltip>
      </div>
      <div class="policy-grid">
        <v-switch v-model="policy.enabled" density="compact" color="primary" hide-details
                  :label="t('libraryCache.enabled')" data-testid="library-cache-enabled" />
        <v-switch v-model="policy.autoCleanupEnabled" density="compact" color="primary" hide-details
                  :disabled="!policy.enabled" :label="t('libraryCache.autoCleanup')"
                  data-testid="library-cache-auto" />
        <v-text-field v-model.number="policyMaxMb" type="number" min="1" density="compact" hide-details
                      :disabled="!policy.enabled" :label="t('libraryCache.maxMb')" suffix="MiB"
                      data-testid="library-cache-max" />
        <v-text-field v-model.number="policy.retentionDays" type="number" min="0" density="compact" hide-details
                      :disabled="!policy.enabled" :label="t('libraryCache.retentionDays')" suffix="天"
                      data-testid="library-cache-retention" />
        <v-btn color="primary" variant="flat" :loading="policySaving" :disabled="policyLoading"
               data-testid="library-cache-save" @click="savePolicy">{{ t('common.save') }}</v-btn>
      </div>
      <v-alert v-if="policyError" type="error" density="compact" variant="tonal" class="mt-3"
               data-testid="library-cache-policy-error">{{ policyError }}</v-alert>
      <v-alert v-if="policyMessage" :type="policySweepState === 'FAILED' ? 'warning' : 'info'"
               density="compact" variant="tonal" class="mt-3"
               data-testid="library-cache-policy-result">{{ policyMessage }}</v-alert>
    </div>

    <v-alert v-if="error" type="error" variant="tonal" class="mb-3">{{ error }}</v-alert>
    <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-3" />
    <p v-else-if="!error && !items.length" class="py-6 text-medium-emphasis text-center">{{ t('libraryCache.noLibraries') }}</p>

    <div class="lc-rows">
      <article v-for="row in items" :key="row.libraryId" class="lc-row-card">
        <div class="lc-row-icon"><v-icon icon="mdi-bookshelf" size="20" /></div>
        <div class="lc-row-main">
          <div class="lc-row-top">
            <strong>{{ row.name }}</strong>
            <v-chip v-if="row.state !== 'COMPLETE'" size="x-small" color="warning" variant="tonal" data-testid="library-cache-incomplete">
              {{ t('libraryCache.incomplete') }}
            </v-chip>
            <v-chip v-if="row.pendingGroups" size="x-small" color="warning" variant="tonal">
              {{ t('libraryCache.pendingGroups', { count: row.pendingGroups }) }}
            </v-chip>
          </div>
          <div class="lc-row-metrics">
            <template v-if="row.state === 'COMPLETE'">
              <span class="lc-metric-chip"><v-icon icon="mdi-harddisk" size="13" /> {{ cacheBytes(row.bytes ?? 0) }} · {{ row.files }} 文件</span>
              <span class="lc-metric-chip is-success"><v-icon icon="mdi-broom" size="13" /> 可释放 {{ cacheBytes(row.reclaimableBytes ?? 0) }}</span>
              <span class="lc-metric-chip"><v-icon icon="mdi-shield-outline" size="13" /> 受保护 {{ cacheBytes(row.protectedBytes ?? 0) }}</span>
            </template>
            <span v-else class="text-caption text-medium-emphasis">{{ row.detail || t('libraryCache.incomplete') }}</span>
          </div>
          <div class="lc-row-path" :title="[row.cachePath, row.legacyCachePath].filter(Boolean).join('\n')">
            <v-icon icon="mdi-folder-outline" size="13" />
            <span>{{ row.cachePath || t('libraryCache.noPath') }}</span>
          </div>
        </div>
        <v-btn size="small" variant="tonal" color="primary" prepend-icon="mdi-broom"
               :disabled="loading || row.state !== 'COMPLETE' || !row.files"
               @click="selected = row">{{ t('libraryCache.release') }}</v-btn>
      </article>
    </div>

    <v-dialog :model-value="!!selected" max-width="520" @update:model-value="value => { if (!value && !submitting) selected = null }">
      <v-card :title="t('libraryCache.releaseTitle')">
        <v-card-text>{{ t('libraryCache.releaseHint', { name: selected?.name ?? '' }) }}</v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn :disabled="submitting" @click="selected = null">{{ t('common.cancel') }}</v-btn>
          <v-btn color="primary" :loading="submitting" data-testid="library-cache-release-confirm"
                 @click="release">{{ t('libraryCache.releaseSubmit') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </section>
</template>
<style scoped>
.lc-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.lc-title-group { display: flex; align-items: center; gap: 6px; }
.lc-title-group h2 { font-family: inherit; font-size: 17px; font-weight: 600; margin: 0; }
.lc-kpi-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); gap: 12px; margin-bottom: 18px; }
.lc-kpi-card {
  display: flex; align-items: center; gap: 12px; padding: 14px 16px;
  border-radius: 14px; background: rgb(var(--v-theme-surface)); border: 1px solid rgb(var(--v-theme-border-color));
}
.lc-kpi-icon { width: 40px; height: 40px; border-radius: 11px; display: grid; place-items: center; flex-shrink: 0; }
.lc-kpi-icon.is-primary { background: rgba(var(--v-theme-primary), .14); color: rgb(var(--v-theme-primary)); }
.lc-kpi-icon.is-info { background: rgba(var(--v-theme-info), .14); color: rgb(var(--v-theme-info)); }
.lc-kpi-icon.is-success { background: rgba(var(--v-theme-success), .14); color: rgb(var(--v-theme-success)); }
.lc-kpi-icon.is-warning { background: rgba(var(--v-theme-warning), .14); color: rgb(var(--v-theme-warning)); }
.lc-kpi-copy { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.lc-kpi-label { font-size: 11.5px; color: rgb(var(--v-theme-on-surface-variant)); }
.lc-kpi-value { font-size: 17px; font-weight: 700; font-variant-numeric: tabular-nums; line-height: 1.25; }
.lc-kpi-value small { font-size: 12px; font-weight: 500; color: rgb(var(--v-theme-on-surface-variant)); }
.lc-panel { padding: 18px 20px; border-radius: 14px; background: rgb(var(--v-theme-surface)); border: 1px solid rgb(var(--v-theme-border-color)); }
.lc-panel-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; }
.lc-panel-title { display: inline-flex; align-items: center; gap: 8px; font-size: 14px; font-weight: 600; }
.policy-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 12px 16px; align-items: center; }
.lc-rows { display: flex; flex-direction: column; gap: 12px; }
.lc-row-card {
  display: flex; align-items: center; gap: 16px; flex-wrap: wrap; padding: 16px 18px;
  border-radius: 14px; background: rgb(var(--v-theme-surface)); border: 1px solid rgb(var(--v-theme-border-color));
  transition: border-color .16s ease;
}
.lc-row-card:hover { border-color: rgba(var(--v-theme-primary), .45); }
.lc-row-icon { width: 42px; height: 42px; border-radius: 11px; display: grid; place-items: center; background: rgba(var(--v-theme-primary), .12); color: rgb(var(--v-theme-primary)); flex-shrink: 0; }
.lc-row-main { flex: 1; min-width: 220px; display: flex; flex-direction: column; gap: 6px; }
.lc-row-top { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 15px; }
.lc-row-metrics { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.lc-metric-chip {
  display: inline-flex; align-items: center; gap: 4px; font-size: 12px;
  padding: 2px 9px; border-radius: 999px; background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant));
}
.lc-metric-chip.is-success { background: rgba(var(--v-theme-success), .12); color: rgb(var(--v-theme-success)); }
.lc-row-path { display: flex; align-items: center; gap: 5px; font-size: 11.5px; font-family: var(--font-mono, monospace); color: rgb(var(--v-theme-on-surface-variant)); opacity: .75; overflow: hidden; }
.lc-row-path span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
