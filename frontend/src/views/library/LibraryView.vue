<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, computed, nextTick, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter, useRoute } from 'vue-router'
import { getAssetSummaries, deleteAsset, batchDeleteAssets } from '@/api/endpoints'
import { useToast } from '@/composables/useToast'
import { formatWordCount as formatWordCountUtil } from '@/utils/format'
import MergeDialog from '@/components/MergeDialog.vue'

const { t } = useI18n()

const { toast } = useToast()
const router = useRouter()
const route = useRoute()

interface AssetSummary {
  id: string
  title: string
  coverUrl: string | null
  coverProxyUrl?: string | null
  mediaType: string | null
  publishYear: number | null
  authors: string | null
  wordCount: number | null
  completionStatus: string | null
  categoryNames: string[] | null
  tagNames: string[] | null
}

const assets = ref<AssetSummary[]>([])
const search = ref('')
const loading = ref(false)

// ─── Selection ───
const selectedIds = ref<Set<string>>(new Set())
const selectMode = computed(() => selectedIds.value.size > 0)

function toggleSelect(id: string, e?: MouseEvent) {
  if (e) { e.stopPropagation(); e.preventDefault() }
  if (selectedIds.value.has(id)) selectedIds.value.delete(id)
  else selectedIds.value.add(id)
}

function isSelected(id: string) { return selectedIds.value.has(id) }

const isAllSelected = computed(() => filtered.value.length > 0 && filtered.value.every(a => selectedIds.value.has(a.id)))
const isPartialSelected = computed(() => !isAllSelected.value && filtered.value.some(a => selectedIds.value.has(a.id)))

function toggleSelectAll() {
  if (isAllSelected.value) {
    selectedIds.value.clear()
  } else {
    filtered.value.forEach(a => selectedIds.value.add(a.id))
  }
}

function clearSelection() { selectedIds.value.clear() }

// ─── Batch actions ───
const batchMenu = ref(false)
const batchDeleting = ref(false)
const confirmBatchDeleteVisible = ref(false)

// ─── Merge ───
const mergeDialogVisible = ref(false)
const mergeTargetId = ref('')
const mergeSourceIds = ref<string[]>([])

function openMergeDialog() {
  const ids = Array.from(selectedIds.value)
  if (ids.length < 2) { toast.warning(t('library.selectAtLeast2')); return }
  mergeTargetId.value = ids[0]
  mergeSourceIds.value = ids.slice(1)
  mergeDialogVisible.value = true
  batchMenu.value = false
}

async function doBatchDelete() {
  batchDeleting.value = true
  try {
    const ids = Array.from(selectedIds.value)
    await batchDeleteAssets(ids)
    toast.success(t('library.deleteNAssets', { count: ids.length }))
    assets.value = assets.value.filter(a => !selectedIds.value.has(a.id))
    selectedIds.value.clear()
    confirmBatchDeleteVisible.value = false
  } catch (e: any) {
    toast.error(e?.response?.data?.message || t('toast.deleteFailed'))
  } finally { batchDeleting.value = false }
}

// ─── Context menu ───
const ctxMenuVisible = ref(false)
const ctxMenuX = ref(0)
const ctxMenuY = ref(0)
const ctxAsset = ref<AssetSummary | null>(null)

function onContextMenu(e: MouseEvent, a: AssetSummary) {
  e.preventDefault()
  ctxAsset.value = a
  ctxMenuX.value = e.clientX
  ctxMenuY.value = e.clientY
  ctxMenuVisible.value = true
}

function closeCtxMenu() { ctxMenuVisible.value = false; ctxAsset.value = null }

function ctxEdit() {
  if (!ctxAsset.value) return
  closeCtxMenu()
  router.push(`/asset/${ctxAsset.value.id}`)
}

function ctxScrape() {
  if (!ctxAsset.value) return
  closeCtxMenu()
  // 跳转到资产详情页，在那里可以搜索元数据
  router.push(`/asset/${ctxAsset.value.id}`)
}

function ctxDelete() {
  if (!ctxAsset.value) return
  const a = ctxAsset.value
  closeCtxMenu()
  deleteTarget.value = a
  confirmDeleteVisible.value = true
}

// ─── Single delete ───
const deleteTarget = ref<AssetSummary | null>(null)
const confirmDeleteVisible = ref(false)
const deleting = ref(false)

async function doDelete() {
  if (!deleteTarget.value) return
  deleting.value = true
  try {
    await deleteAsset(deleteTarget.value.id)
    toast.success(t('toast.deleted'))
    assets.value = assets.value.filter(a => a.id !== deleteTarget.value.id)
    selectedIds.value.delete(deleteTarget.value.id)
  } catch (e: any) {
    toast.error(e?.response?.data?.message || t('common.deleteFailed'))
  } finally {
    deleting.value = false
    confirmDeleteVisible.value = false
    deleteTarget.value = null
  }
}

// ─── Data ───
const filtered = computed(() => {
  if (!search.value) return assets.value
  const q = search.value.toLowerCase()
  return assets.value.filter(a =>
    a.title?.toLowerCase().includes(q) ||
    a.authors?.toLowerCase().includes(q)
  )
})

function formatWordCount(n: number | null): string { return formatWordCountUtil(n) }

const completionLabels: Record<string, string> = {
  completed: t('library.completionCompleted'),
  ongoing: t('library.completionOngoing'),
}

function goToDetail(id: string) {
  if (selectMode.value) {
    toggleSelect(id)
  } else {
    router.push(`/asset/${id}`)
  }
}

async function fetchData() {
  loading.value = true
  try {
    const { data } = await getAssetSummaries()
    assets.value = data || []
  } catch (e) {
    // 错误已由全局拦截器处理
  } finally { loading.value = false }
}

// Close context menu on click elsewhere
function onDocClick() { closeCtxMenu() }

onMounted(async () => {
  await fetchData()
  document.addEventListener('click', onDocClick)
  // 从 URL query 参数读取搜索关键词（全局搜索栏跳转）
  if (route.query.q) {
    search.value = route.query.q as string
  }
})
// URL query 变化时同步搜索框（全局搜索栏跳转时）
watch(() => route.query.q, (q) => {
  if (q !== undefined) search.value = (q as string) || ''
})
onBeforeUnmount(() => {
  document.removeEventListener('click', onDocClick)
})
</script>

<template>
  <div class="lib-page" @click="onDocClick">
    <!-- Header -->
    <div class="lib-header">
      <h1 class="lib-title">📚 {{ t('library.title') }}</h1>
      <v-text-field
        v-model="search"
        :placeholder="t('library.searchPlaceholder')"
        prepend-inner-icon="mdi-magnify"
        density="compact"
        variant="outlined"
        hide-details
        class="lib-search"
        clearable
      />
      <!-- Batch actions area -->
      <div class="lib-batch-area">
        <v-checkbox
          :model-value="isAllSelected"
          :indeterminate="isPartialSelected"
          density="compact"
          hide-details
          color="primary"
          @click.stop="toggleSelectAll"
          :title="t('common.all')"
          class="lib-select-all-cb"
        />
        <template v-if="selectMode">
          <span class="lib-sel-count">{{ t('library.selected', { count: selectedIds.size }) }}</span>
          <v-menu v-model="batchMenu" :close-on-content-click="true">
            <template v-slot:activator="{ props }">
              <v-btn icon="mdi-dots-vertical" size="small" variant="tonal" v-bind="props" />
            </template>
            <v-list density="compact" min-width="140">
              <v-list-item @click="openMergeDialog">
                <template v-slot:prepend><v-icon icon="mdi-merge" color="primary" /></template>
                <v-list-item-title>{{ t('library.merge') }}</v-list-item-title>
              </v-list-item>
              <v-list-item @click="confirmBatchDeleteVisible = true; batchMenu = false">
                <template v-slot:prepend><v-icon icon="mdi-delete" color="error" /></template>
                <v-list-item-title>{{ t('library.batchDelete') }}</v-list-item-title>
              </v-list-item>
            </v-list>
          </v-menu>
          <v-btn icon="mdi-close" size="x-small" variant="text" @click="clearSelection" :title="t('library.cancelSelection')" />
        </template>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-4" />

    <!-- Grid -->
    <div class="lib-grid">
      <div
        v-for="a in filtered"
        :key="a.id"
        class="lib-card"
        :class="{ 'lib-card-selected': isSelected(a.id) }"
        @click="goToDetail(a.id)"
        @contextmenu="onContextMenu($event, a)"
      >
        <!-- Checkbox overlay -->
        <div class="lib-card-check" :class="{ 'lib-card-check-visible': selectMode || isSelected(a.id) }">
          <v-checkbox
            :model-value="isSelected(a.id)"
            density="compact"
            hide-details
            color="primary"
            @click.stop="toggleSelect(a.id)"
            class="lib-card-cb"
          />
        </div>

        <!-- Cover -->
        <div class="lib-card-cover">
          <img
            v-if="a.coverProxyUrl || a.coverUrl"
            :src="a.coverProxyUrl || a.coverUrl"
            :alt="a.title"
            referrerpolicy="no-referrer"
          />
          <div v-else class="lib-card-placeholder">
            <v-icon icon="mdi-book-open-page-variant-outline" size="36" color="white" />
          </div>
          <div class="lib-card-gradient" />
          <span v-if="a.completionStatus" class="lib-card-badge">
            {{ completionLabels[a.completionStatus] || a.completionStatus }}
          </span>
        </div>

        <!-- Info -->
        <div class="lib-card-body">
          <div class="lib-card-title" :title="a.title || ''">{{ a.title || t('library.untitled') }}</div>
          <div class="lib-card-author">
            <v-icon icon="mdi-account-edit" size="13" color="secondary" />
            <span>{{ a.authors || t('library.anonymous') }}</span>
          </div>
          <div class="lib-card-words">
            <v-icon icon="mdi-text-box-outline" size="13" color="secondary" />
            {{ a.wordCount ? formatWordCount(a.wordCount) : t('library.noWordCount') }}
          </div>
          <div class="lib-card-tags">
            <template v-if="a.categoryNames?.length">
              <span v-for="cat in a.categoryNames.slice(0, 3)" :key="cat" class="lib-card-tag">{{ cat }}</span>
            </template>
            <span v-else class="lib-card-tag lib-card-tag-empty">{{ t('library.uncategorized') }}</span>
          </div>
        </div>
      </div>

      <!-- Empty states -->
      <div v-if="filtered.length === 0 && assets.length > 0" class="lib-empty">
        <v-icon icon="mdi-magnify-close" size="48" color="secondary" />
        <p>{{ t('library.noMatch') }}</p>
      </div>
      <div v-if="assets.length === 0" class="lib-empty">
        <v-icon icon="mdi-bookshelf" size="48" color="secondary" />
        <p>{{ t('library.emptyLibrary') }}</p>
      </div>
    </div>

    <!-- Context menu -->
    <v-menu v-model="ctxMenuVisible" :position-x="ctxMenuX" :position-y="ctxMenuY" absolute offset-y>
      <v-list density="compact" min-width="160">
        <v-list-item @click="ctxEdit">
          <template v-slot:prepend><v-icon icon="mdi-pencil" /></template>
          <v-list-item-title>{{ t('common.edit') }}</v-list-item-title>
        </v-list-item>
        <v-list-item @click="ctxScrape">
          <template v-slot:prepend><v-icon icon="mdi-magnify" /></template>
          <v-list-item-title>{{ t('library.scrapeMetadata') }}</v-list-item-title>
        </v-list-item>
        <v-divider />
        <v-list-item @click="ctxDelete" class="text-error">
          <template v-slot:prepend><v-icon icon="mdi-delete" color="error" /></template>
          <v-list-item-title>{{ t('common.delete') }}</v-list-item-title>
        </v-list-item>
      </v-list>
    </v-menu>

    <!-- Confirm single delete -->
    <v-dialog v-model="confirmDeleteVisible" max-width="420" persistent>
      <v-card>
        <v-card-title>{{ t('dialog.confirmDelete') }}</v-card-title>
        <v-card-text>
          {{ t('common.confirm') }}{{ t('common.delete') }}「<strong>{{ deleteTarget?.title }}</strong>」？
          <v-alert type="warning" variant="tonal" class="mt-3" density="compact">
            {{ t('library.deleteSingleMessage') }}
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmDeleteVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="deleting" @click="doDelete">{{ t('common.delete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm batch delete -->
    <v-dialog v-model="confirmBatchDeleteVisible" max-width="480" persistent>
      <v-card>
        <v-card-title>{{ t('library.batchDeleteConfirm') }}</v-card-title>
        <v-card-text>
          {{ t('library.batchDelete') }} <strong>{{ selectedIds.size }}</strong> {{ t('common.confirm').toLowerCase() }}？
          <v-alert type="warning" variant="tonal" class="mt-3" density="compact">
            {{ t('library.batchDeleteMessage') }}
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmBatchDeleteVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="batchDeleting" @click="doBatchDelete">{{ t('common.delete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Merge Dialog -->
    <MergeDialog
      v-model="mergeDialogVisible"
      :target-id="mergeTargetId"
      :source-ids="mergeSourceIds"
      @merged="clearSelection(); fetchAssets()"
    />
  </div>
</template>

<style scoped>
.lib-page { max-width: 100%; margin: 0; padding: 24px; }

.lib-header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
.lib-title { font-size: 24px; font-weight: 700; white-space: nowrap; }
.lib-search { max-width: 320px; }

.lib-batch-area {
  display: flex; align-items: center; gap: 6px; margin-left: auto;
}
.lib-sel-count { font-size: 13px; color: rgb(var(--v-theme-primary)); font-weight: 600; white-space: nowrap; }

/* ── Grid ── */
.lib-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 20px;
}

/* ── Card ── */
.lib-card {
  position: relative;
  border-radius: 12px;
  overflow: hidden;
  background: rgb(var(--v-theme-surface));
  box-shadow: 0 2px 8px rgba(0,0,0,.08);
  cursor: pointer;
  transition: transform .2s, box-shadow .2s, outline .15s;
  outline: 2px solid transparent;
}
.lib-card:hover { transform: translateY(-4px); box-shadow: 0 8px 24px rgba(0,0,0,.15); }
.lib-card-selected { outline: 2px solid rgb(var(--v-theme-primary)); }

/* ── Checkbox overlay ── */
.lib-card-check {
  position: absolute; top: 4px; left: 4px; z-index: 2;
  opacity: 0; transition: opacity .15s;
  background: rgba(255,255,255,0.85); border-radius: 6px;
}
.lib-card:hover .lib-card-check,
.lib-card-check-visible { opacity: 1; }

/* Card checkbox — ensure visible check mark */
.lib-card-cb {
  margin: 0 !important;
  padding: 0 !important;
}
.lib-card-cb :deep(.v-selection-control) {
  min-height: 28px !important;
  height: 28px !important;
}
.lib-card-cb :deep(.v-selection-control__input) {
  width: 20px !important;
  height: 20px !important;
}
.lib-card-cb :deep(.v-selection-control__input .v-icon) {
  font-size: 20px !important;
}

/* Select-all header checkbox */
.lib-select-all-cb {
  margin: 0 !important;
  padding: 0 !important;
}
.lib-select-all-cb :deep(.v-selection-control) {
  min-height: 32px !important;
}
.lib-select-all-cb :deep(.v-selection-control__input .v-icon) {
  font-size: 22px !important;
}

/* ── Cover ── */
.lib-card-cover {
  position: relative;
  aspect-ratio: 3 / 4;
  overflow: hidden;
  background: linear-gradient(135deg, var(--info) 0%, var(--accent) 100%);
}
.lib-card-cover img { width: 100%; height: 100%; object-fit: cover; display: block; }

.lib-card-placeholder {
  position: absolute; inset: 0;
  display: flex; align-items: center; justify-content: center;
  background: linear-gradient(135deg, var(--info) 0%, var(--accent) 100%);
}

.lib-card-gradient {
  position: absolute; bottom: 0; left: 0; right: 0; height: 50%;
  background: linear-gradient(to top, rgba(0,0,0,.55), transparent);
  pointer-events: none;
}

.lib-card-badge {
  position: absolute; top: 8px; right: 8px;
  font-size: 10px; font-weight: 600;
  padding: 2px 8px; border-radius: 4px;
  background: rgba(0,0,0,.5); color: #fff;
  backdrop-filter: blur(4px);
}

/* ── Body ── */
.lib-card-body { padding: 12px; display: flex; flex-direction: column; gap: 6px; }
.lib-card-title {
  font-size: 14px; font-weight: 600; line-height: 1.3;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.lib-card-author {
  font-size: 12px; color: rgb(var(--v-theme-secondary));
  display: flex; align-items: center; gap: 4px;
  overflow: hidden; white-space: nowrap; text-overflow: ellipsis;
}
.lib-card-words {
  font-size: 11px; color: rgb(var(--v-theme-secondary));
  display: flex; align-items: center; gap: 3px; white-space: nowrap;
}
.lib-card-tags { display: flex; gap: 4px; flex-wrap: wrap; }
.lib-card-tag {
  font-size: 10px; font-weight: 600; padding: 1px 6px; border-radius: 3px;
  background: rgba(124,92,252,.12); color: rgb(var(--v-theme-primary));
  border: 1px solid rgba(124,92,252,.25); white-space: nowrap;
  overflow: hidden; text-overflow: ellipsis; max-width: 72px;
}
.lib-card-tag-empty {
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-secondary));
  border-color: rgb(var(--v-theme-border-color));
  opacity: .65;
}

/* ── Empty ── */
.lib-empty {
  grid-column: 1 / -1; display: flex; flex-direction: column;
  align-items: center; gap: 8px; padding: 60px 0;
  color: rgb(var(--v-theme-secondary)); font-size: 14px;
}
</style>
