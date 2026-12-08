<template>
  <div class="page-view" data-testid="rl-settings-page">
    <!-- 接共同设置页标题几何（page-heading）：24px 主标题、14px 说明、与内容同宽；不再维护本页自家字号 -->
    <header class="page-toolbar page-heading rl-admin-heading">
      <div class="rl-admin-heading-text">
        <h1>{{ t('resourceLibraries.adminTitle') }}</h1>
        <p class="page-heading-description">{{ t('resourceLibraries.adminSubtitle') }}</p>
      </div>
      <div v-if="libraries.length" class="page-toolbar-right">
        <!-- 入口纠偏 A：管理对象是资源库本身；卡片/列表双视图共用同一批库数据与操作，选择按本页记住。
             工具栏控件统一高度与间距，窄屏 flex-wrap 换行，不出现横向滚动找操作 -->
        <v-btn-toggle :model-value="view" mandatory density="compact" variant="outlined" aria-label="视图切换"
                      @update:model-value="value => setView(value as 'card' | 'list')">
          <v-btn value="card" icon="mdi-view-grid" :aria-label="t('resourceLibraries.cardView')"
                 :title="t('resourceLibraries.cardView')" data-testid="rl-admin-view-card" />
          <v-btn value="list" icon="mdi-view-list" :aria-label="t('resourceLibraries.listView')"
                 :title="t('resourceLibraries.listView')" data-testid="rl-admin-view-list" />
        </v-btn-toggle>
        <!-- REQ-LIBRARY-01 2026-11-16：默认呈现是服务端持久化顺序；名称排序只是可清除的临时视图，
             不写回、与持久化排列显式区分（null=持久化顺序，asc/desc=临时） -->
        <v-btn variant="outlined" size="small"
               :aria-label="nameSort === 'desc' ? t('resourceLibraries.sortNameDesc') : t('resourceLibraries.sortNameAsc')"
               :title="nameSort === 'desc' ? t('resourceLibraries.sortNameDesc') : t('resourceLibraries.sortNameAsc')"
               data-testid="rl-admin-sort-name"
               @click="cycleNameSort">
          {{ t('resourceLibraries.nameShort') }}
          <v-icon size="14" class="ml-1">{{ nameSort === 'desc' ? 'mdi-arrow-down' : nameSort === 'asc' ? 'mdi-arrow-up' : 'mdi-sort' }}</v-icon>
        </v-btn>
        <v-chip v-if="isTemporarySort" size="small" color="warning" variant="tonal" closable
                :title="t('resourceLibraries.nameSortTemporary')"
                data-testid="rl-admin-temp-sort-chip" @click:close="clearNameSort">
          {{ t('resourceLibraries.nameSortTemporary') }}
        </v-chip>
        <v-btn color="primary" size="small" prepend-icon="mdi-plus" :disabled="!canConfigure"
               data-testid="rl-create-btn" @click="openCreate">
          {{ t('resourceLibraries.newLibrary') }}
        </v-btn>
      </div>
    </header>

    <div class="page-body rl-admin-body">
    <v-alert v-if="error" type="error" density="compact" class="mb-3">
      {{ error }}<v-btn variant="text" size="small" @click="load">{{ t('common.retry') }}</v-btn>
    </v-alert>
    <v-alert v-if="storageError" role="alert" type="warning" variant="tonal" density="compact" class="mb-3" data-testid="rl-storage-error">
      {{ storageError }}
      <template #append><v-btn variant="text" size="small" :loading="storageLoading" @click="retryStorage">{{ t('common.retry') }}</v-btn></template>
    </v-alert>
    <v-progress-linear v-if="loading" indeterminate class="mb-3" />
    <section v-if="!loading && !error && !libraries.length" class="rl-empty" data-testid="rl-admin-empty">
      <v-icon icon="mdi-folder-outline" size="36" aria-hidden="true" />
      <h2>{{ t('resourceLibraries.emptyAdminTitle') }}</h2>
      <p>{{ t('resourceLibraries.emptyAdminDescription') }}</p>
      <v-btn color="primary" prepend-icon="mdi-plus" :disabled="!canConfigure" data-testid="rl-create-btn" @click="openCreate">
        {{ t('resourceLibraries.newLibrary') }}
      </v-btn>
    </section>

    <!-- 卡片视图：库名称突出，类型/策略/位置摘要紧凑；完整路径按需查看（title 提示），不撑高卡片。
         EU-3：与列表共享名称排序、页大小、页码，呈现同一结果切片 -->
    <div v-if="libraries.length && view === 'card'" class="rl-admin-cardview">
      <div ref="cardGrid" class="rl-admin-cards" data-testid="rl-admin-cards">
      <!-- 共同对象卡片几何（page-card：宽屏18px圆角/24px内边距，窄屏14px/20×16），
           内部不再叠加 Vuetify 卡片默认内边距 -->
      <article v-for="item in pagedLibraries" :key="item.id" class="page-card rl-admin-card"
               data-testid="rl-admin-card" :data-library-id="item.id">
        <!-- 层级：库名最突出（截断时 title 可看全名）；右上为持久化优先级的上移/下移。
             临时名称排序期间禁用排序按钮，避免视觉次序与写回次序不一致。默认库星标已随概念撤下（2026-11-17）。 -->
        <div class="rl-admin-card-head">
          <div class="rl-admin-card-title-wrap">
            <span class="rl-card-icon"><v-icon icon="mdi-bookshelf" size="18" /></span>
            <h2 class="page-card-name rl-admin-card-name" :title="item.name">
              {{ item.name }}
            </h2>
            <span v-if="libraries.length > 1" class="rl-priority-badge" :title="t('resourceLibraries.persistedOrder')">
              #{{ persistedIndex(item.id) + 1 }}
            </span>
            <router-link
              v-if="activeScanOf(item)"
              class="rl-scanning-pill"
              :to="{ path: `/workshop/pipeline/jobs/${activeScanOf(item)!.jobId}`, query: { runId: activeScanOf(item)!.runId } }"
              title="点击查看后台扫描进度"
            >
              <v-progress-circular indeterminate size="11" width="2" color="primary" />
              <span>扫描中</span>
            </router-link>
          </div>
          <div class="rl-admin-card-order">
            <v-menu>
              <template #activator="{ props }">
                <v-btn v-bind="props" icon="mdi-dots-vertical" size="small" variant="text"
                       :aria-label="t('resourceLibraries.rowActions', { name: item.name })"
                       data-testid="rl-actions-btn" />
              </template>
              <v-list density="compact" data-testid="rl-actions-menu">
                <v-list-item prepend-icon="mdi-cog-outline" :disabled="!canConfigure"
                             @click="openEdit(item)">
                  <v-list-item-title>{{ t('resourceLibraries.actionConfigure') }}</v-list-item-title>
                </v-list-item>
                <v-list-item prepend-icon="mdi-magnify-scan" :disabled="!!scanningId || !!activeScanOf(item)"
                             data-testid="rl-scan-btn" @click="scan(item)">
                  <v-list-item-title>{{ t('resourceLibraries.scanAction') }}</v-list-item-title>
                </v-list-item>
                <v-list-item prepend-icon="mdi-delete-outline" base-color="error"
                             data-testid="rl-delete-btn" @click="deleting = item">
                  <v-list-item-title>{{ t('resourceLibraries.deleteAction') }}</v-list-item-title>
                </v-list-item>
              </v-list>
            </v-menu>
          </div>
        </div>
        <div class="rl-admin-card-meta">
          <v-chip v-if="!item.allowedMediaTypes.length" size="x-small" variant="tonal" color="primary">{{ t('resourceLibraries.allTypes') }}</v-chip>
          <v-chip v-for="ty in item.allowedMediaTypes" :key="ty" size="x-small" variant="tonal" color="primary">
            {{ mediaTypeLabel(t, ty) }}
          </v-chip>
          <span class="rl-work-stats">
            <template v-if="libraryStatsOf(item).total > 0">
              <strong>{{ libraryStatsOf(item).total }}</strong> 部作品
              <span v-if="libraryStatsOf(item).breakdown" class="rl-work-breakdown">（{{ libraryStatsOf(item).breakdown }}）</span>
            </template>
            <template v-else>暂无作品</template>
          </span>
        </div>

        <div class="rl-card-facts">
          <div class="rl-fact-row" :title="locationText(item)">
            <span class="rl-fact-label"><v-icon icon="mdi-folder-outline" size="14" /> 内容目录</span>
            <div class="rl-fact-path">
              <PathText
                v-if="item.contentStorageNodeId"
                :node-name="locationNodeLabel(item)"
                :path="locationPathOnly(item)"
                :copy-value="item.contentRoot || ''"
              />
              <span v-else class="rl-fact-value">{{ t('resourceLibraries.contentRootRequired') }}</span>
            </div>
          </div>
          <div class="rl-fact-row" :title="item.formalMetadataRoot || item.localMetadataRoot || formalDisplay(item)">
            <span class="rl-fact-label"><v-icon icon="mdi-file-document-outline" size="14" /> 正式资料</span>
            <span class="rl-fact-value">{{ formalDisplay(item) }}</span>
          </div>
          <div v-if="item.updatedAt" class="rl-fact-row">
            <span class="rl-fact-label"><v-icon icon="mdi-clock-outline" size="14" /> 最近更新</span>
            <span class="rl-fact-value">{{ new Date(item.updatedAt).toLocaleString() }}</span>
          </div>
        </div>

        <div class="rl-card-footer">
          <v-btn size="x-small" variant="tonal" color="primary" prepend-icon="mdi-open-in-new" :to="{ path: '/', query: { lib: item.id } }">
            进入书库
          </v-btn>
          <v-btn size="x-small" variant="text" prepend-icon="mdi-cog-outline" :disabled="!canConfigure"
                 data-testid="rl-edit-btn" @click="openEdit(item)">
            {{ t('resourceLibraries.actionConfigure') }}
          </v-btn>
          <v-btn size="x-small" variant="text" prepend-icon="mdi-magnify-scan"
                 :loading="scanningId === item.id || !!activeScanOf(item)"
                 :disabled="!!scanningId || !!activeScanOf(item)" @click="scan(item)">
            {{ activeScanOf(item) ? '扫描中' : t('resourceLibraries.scanAction') }}
          </v-btn>
          <div v-if="libraries.length > 1" class="rl-admin-card-drag">
            <v-btn icon="mdi-arrow-up" size="x-small" variant="text" density="compact"
                   :disabled="isTemporarySort || reorderBusy || persistedIndex(item.id) === 0"
                   :aria-label="t('resourceLibraries.moveUp')" :title="t('resourceLibraries.moveUp')"
                   data-testid="rl-admin-move-up" @click="moveLibrary(item, -1)" />
            <v-btn icon="mdi-arrow-down" size="x-small" variant="text" density="compact"
                   :disabled="isTemporarySort || reorderBusy || persistedIndex(item.id) === persistedLibraries.length - 1"
                   :aria-label="t('resourceLibraries.moveDown')" :title="t('resourceLibraries.moveDown')"
                   data-testid="rl-admin-move-down" @click="moveLibrary(item, 1)" />
            <button type="button" class="rl-admin-card-drag-handle"
                    :disabled="isTemporarySort || reorderBusy"
                    :aria-label="t('resourceLibraries.dragSort', { name: item.name })"
                    :title="t('resourceLibraries.dragSortHint')"
                    data-testid="rl-admin-drag-handle"
                    @keydown.up.prevent="moveLibrary(item, -1)" @keydown.down.prevent="moveLibrary(item, 1)">
              <v-icon icon="mdi-drag" size="18" aria-hidden="true" />
            </button>
          </div>
        </div>
      </article>
      </div>
      <div v-if="sortedLibraries.length > 10 || itemsPerPage !== 10" class="rl-admin-pager" data-testid="rl-admin-pager">
        <span class="rl-admin-pager-label text-caption text-medium-emphasis">{{ t('resourceLibraries.tableItemsPerPageText') }}</span>
        <v-select v-model="itemsPerPage" :items="sizeOptions" density="compact" variant="outlined" hide-details
                  class="rl-admin-page-size" data-testid="rl-admin-page-size" />
        <div class="rl-admin-pager-range">
          <v-btn v-if="itemsPerPage !== -1 && totalPages > 1" icon="mdi-chevron-left" size="small" variant="text"
                 :disabled="page <= 1" :aria-label="t('resourceLibraries.adminPreviousPage')" @click="page--" />
          <!-- 卡片侧用可插值文案；列表侧仍把字面模板交给 Vuetify 二次格式化，两个入口不能混用 -->
          <span class="text-caption text-medium-emphasis" data-testid="rl-admin-pager-range">{{ pagerSummary }}</span>
          <v-btn v-if="itemsPerPage !== -1 && totalPages > 1" icon="mdi-chevron-right" size="small" variant="text"
                 :disabled="page >= totalPages" :aria-label="t('resourceLibraries.adminNextPage')" @click="page++" />
        </div>
      </div>
    </div>

    <!-- 列表视图：与卡片共用同一批库数据、同一组操作；EU-3：排序/页码/页大小为共享单一事实来源；
         接共同表格容器几何（page-table-wrap：18px圆角，窄屏14px），表格仍在内部横向滚动 -->
    <div v-else-if="libraries.length" class="page-table-wrap rl-admin-table-wrap">
      <v-data-table :headers="headers" :items="sortedLibraries" :loading="loading" density="comfortable"
                    :page="page" :items-per-page="itemsPerPage" no-data-text="" data-testid="rl-admin-table"
                    class="rl-min-width-table"
                    @update:page="value => page = value"
                    @update:items-per-page="onItemsPerPageChange"
                    :items-per-page-text="t('resourceLibraries.tableItemsPerPageText')"
                    :page-text="t('resourceLibraries.tablePageText')"
                    :items-per-page-options="[10, 25, 50, 100, { value: -1, title: t('resourceLibraries.tablePageAll') }]">
        <template #top><span /></template>
        <template #header.name="{ column }">
          <button type="button" class="rl-admin-name-sort" data-testid="rl-admin-name-sort"
                  :aria-sort="nameSort === 'asc' ? 'ascending' : nameSort === 'desc' ? 'descending' : 'none'"
                  :aria-label="t('resourceLibraries.name')" @click="cycleNameSort">
            {{ column.title }}
            <v-icon size="14">{{ nameSort === 'desc' ? 'mdi-arrow-down' : nameSort === 'asc' ? 'mdi-arrow-up' : 'mdi-sort' }}</v-icon>
          </button>
        </template>
        <template #item.name="{ item }">
          <strong>
            {{ item.name }}
          </strong>
        </template>
        <!-- 持久化优先级：上/下移写回服务端，只改 displayOrder；临时名称排序期间禁用。默认库星标已撤下 -->
        <template #item.ordering="{ item }">
          <div class="d-flex align-center gap-1">
            <v-btn icon="mdi-arrow-up" size="x-small" variant="text" density="compact"
                   :disabled="isTemporarySort || reorderBusy || persistedIndex(item.id) === 0"
                   :aria-label="t('resourceLibraries.moveUp')" :title="t('resourceLibraries.moveUp')"
                   data-testid="rl-admin-move-up" @click="moveLibrary(item, -1)" />
            <v-btn icon="mdi-arrow-down" size="x-small" variant="text" density="compact"
                   :disabled="isTemporarySort || reorderBusy || persistedIndex(item.id) === persistedLibraries.length - 1"
                   :aria-label="t('resourceLibraries.moveDown')" :title="t('resourceLibraries.moveDown')"
                   data-testid="rl-admin-move-down" @click="moveLibrary(item, 1)" />
          </div>
        </template>
        <template #item.allowedMediaTypes="{ item }">
          <v-chip v-for="ty in item.allowedMediaTypes" :key="ty" size="small" variant="outlined" class="mr-1">
            {{ mediaTypeLabel(t, ty) }}
          </v-chip>
          <span v-if="!item.allowedMediaTypes.length">{{ t('resourceLibraries.allTypes') }}</span>
        </template>
        <template #item.contentRoot="{ item }"><span class="rl-path-cell" :title="locationText(item)">{{ locationDisplay(item) }}</span></template>
        <template #item.formal="{ item }">
          <span class="rl-path-cell" :title="item.formalMetadataNodeId ? `${nodeName(item.formalMetadataNodeId)} · ${item.formalMetadataRoot}` : undefined">{{ formalDisplay(item) }}</span>
        </template>
        <template #item.actions="{ item }">
          <v-menu>
            <template #activator="{ props }">
              <v-btn v-bind="props" icon="mdi-dots-vertical" size="small" variant="text"
                     :aria-label="t('resourceLibraries.rowActions', { name: item.name })"
                     data-testid="rl-actions-btn" />
            </template>
            <v-list density="compact" data-testid="rl-actions-menu">
              <v-list-item prepend-icon="mdi-cog-outline" :disabled="!canConfigure" data-testid="rl-edit-btn" @click="openEdit(item)">
                <v-list-item-title>{{ t('resourceLibraries.actionConfigure') }}</v-list-item-title>
              </v-list-item>
              <v-list-item prepend-icon="mdi-magnify-scan" :disabled="!!scanningId || !!activeScanOf(item)"
                           data-testid="rl-scan-btn" @click="scan(item)">
                <v-list-item-title>{{ t('resourceLibraries.scanAction') }}</v-list-item-title>
              </v-list-item>
              <v-list-item prepend-icon="mdi-delete-outline" base-color="error"
                           data-testid="rl-delete-btn" @click="deleting = item">
                <v-list-item-title>{{ t('resourceLibraries.deleteAction') }}</v-list-item-title>
              </v-list-item>
            </v-list>
          </v-menu>
        </template>
      </v-data-table>
    </div>
    </div>

    <LibraryConfigDialog v-model="dialogOpen" :existing="editing" :nodes="nodes" @saved="load" />

    <!-- 删除确认：库内仍有资料时后端拒绝并原样保留；物理文件从不被系统删除 -->
    <v-dialog :model-value="!!deleting" max-width="480" :persistent="deleteBusy"
              @update:model-value="value => { if (!value && !deleteBusy) deleting = null }">
      <v-card data-testid="rl-delete-dialog">
        <v-card-title>{{ t('resourceLibraries.deleteConfirmTitle', { name: deleting?.name ?? '' }) }}</v-card-title>
        <v-card-text class="text-body-2 text-medium-emphasis">
          {{ t('resourceLibraries.deleteConfirmHint') }}
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn :disabled="deleteBusy" @click="deleting = null">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" variant="tonal" :loading="deleteBusy" data-testid="rl-delete-confirm"
                 @click="confirmDelete">{{ t('resourceLibraries.deleteAction') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import Sortable from 'sortablejs'
import { useI18n } from 'vue-i18n'
import { getStorageNodes } from '../../api/endpoints'
import type { StorageNode } from '../../api/types'
import { extractApiError } from '../../utils/apiError'
import { useToast } from '../../composables/useToast'
import { deleteLibrary, listAllGroups, listLibraries, reorderLibraries, scanLibraryDirectory, updateLibraryDirectoryDisplayName, type MediaLibrary } from '../../api/resourceLibraries'
import { mediaTypeLabel } from '../../utils/rlLabels'
import { readableCloudDirectory, resolveDirectoryDisplayPath } from '../../utils/directoryDisplay'
import { isCloudStorageNode } from '../../utils/storageNodes'
import { getRlViewPreference, setRlViewPreference } from '../../utils/libraryPreferences'
import LibraryConfigDialog from '../../components/resource-libraries/LibraryConfigDialog.vue'
import PathText from '@/components/ui/PathText.vue'

const { t, locale } = useI18n()
/** 公共词条由 Gemini 串行合入；合入前按当前语言兜底，避免首屏出现裸 i18n key。 */
function directoryNameUnavailable() {
  const key = 'resourceLibraries.directoryNameUnavailable'
  const value = t(key)
  return value === key ? (locale.value === 'en' ? 'Directory name unavailable' : '目录名称暂不可用') : value
}
const { toast } = useToast()
const libraries = ref<MediaLibrary[]>([])
const nodes = ref<StorageNode[]>([])
const loading = ref(true)
const error = ref('')
const storageLoading = ref(true)
const storageError = ref('')
const canConfigure = computed(() => !storageLoading.value && !storageError.value)
const dialogOpen = ref(false)
const editing = ref<MediaLibrary | null>(null)

// R8：扫描降为常规行按钮，一键提交后台任务、留在本页，并在卡片上实时展示后台扫描状态与作品统计。
const scanningId = ref('')
const fallbackCounts = ref<Record<string, { total: number; types: Record<string, number> }>>({})
let scanPollTimer: ReturnType<typeof setTimeout> | null = null
let unmounted = false
let libraryViewRevision = 0

function activeScanOf(lib: MediaLibrary): { jobId: string; runId: string } | null {
  if (lib.activeScanJobId && lib.activeScanRunId) return { jobId: lib.activeScanJobId, runId: lib.activeScanRunId }
  return null
}

function libraryStatsOf(lib: MediaLibrary): { total: number; breakdown: string } {
  const hasServerStats = typeof lib.workCount === 'number'
  const total = hasServerStats ? lib.workCount! : (fallbackCounts.value[lib.id]?.total ?? 0)
  const types = hasServerStats ? (lib.typeCounts ?? {}) : (fallbackCounts.value[lib.id]?.types ?? {})
  const breakdown = Object.entries(types)
    .filter(([, count]) => count > 0)
    .map(([type, count]) => `${mediaTypeLabel(t, type)} ${count}`)
    .join(' · ')
  return { total, breakdown }
}

function syncScanPolling() {
  if (unmounted || scanPollTimer !== null || !libraries.value.some(activeScanOf)) return
  scanPollTimer = setTimeout(async () => {
    if (libraries.value.some(activeScanOf)) await loadLibraries(true)
    scanPollTimer = null
    syncScanPolling()
  }, 3000)
}

async function scan(lib: MediaLibrary) {
  if (scanningId.value || activeScanOf(lib)) return
  scanningId.value = lib.id
  try {
    const { data } = await scanLibraryDirectory(lib.id)
    const item = libraries.value.find(item => item.id === lib.id)
    if (item && data?.jobId && data?.runId) {
      item.activeScanJobId = data.jobId
      item.activeScanRunId = data.runId
      libraryViewRevision++
      syncScanPolling()
    }
    toast.successLink(t('resourceLibraries.scanSubmitted'), {
      label: t('resourceLibraries.openTaskCenter'),
      to: data?.jobId && data?.runId
        ? `/workshop/pipeline/jobs/${data.jobId}?runId=${data.runId}`
        : '/workshop/pipeline/jobs',
    })
  } catch (e) {
    toast.error(extractApiError(e, t('resourceLibraries.scanFailed')).message)
  } finally {
    scanningId.value = ''
  }
}

// 本页视图选择（scope 'admin'）：显式切换时持久化，刷新与重进恢复；默认卡片
const view = ref<'card' | 'list'>(getRlViewPreference('admin'))
function setView(mode: 'card' | 'list') {
  view.value = mode
  setRlViewPreference('admin', mode)
}

// EU-3：名称排序/页码/页大小为卡片与列表共享的单一事实来源；
// REQ-LIBRARY-01 2026-11-16：null=服务端持久化顺序（默认）；asc/desc 是不写回的临时名称排序，
// 用警示 chip 显式区别，清除后回到持久化顺序。
const nameSort = ref<'asc' | 'desc' | null>(null)
const page = ref(1)
const itemsPerPage = ref(10)
const sizeOptions = [10, 25, 50, 100, { value: -1, title: t('resourceLibraries.tablePageAll') }]

function cycleNameSort() {
  nameSort.value = nameSort.value === null ? 'asc' : nameSort.value === 'asc' ? 'desc' : null
}
function clearNameSort() {
  nameSort.value = null
}
const isTemporarySort = computed(() => nameSort.value !== null)

/** 持久化顺序的本地事实来源：后端已按 displayOrder 返回，这里再按序号兜底排序一次。 */
const persistedLibraries = computed(() =>
  [...libraries.value].sort((a, b) => a.displayOrder - b.displayOrder || a.id.localeCompare(b.id)))
function persistedIndex(id: string) {
  return persistedLibraries.value.findIndex(l => l.id === id)
}

const sortedLibraries = computed(() => {
  if (nameSort.value === null) return persistedLibraries.value
  const arr = [...libraries.value]
  const dir = nameSort.value === 'asc' ? 1 : -1
  arr.sort((a, b) => dir * (a.name.localeCompare(b.name, 'zh') || a.id.localeCompare(b.id)))
  return arr
})

// 持久化优先级写回：进行中禁用同类按钮，失败时整页重载与服务端重新对齐。
const reorderBusy = ref(false)

async function persistOrder(moved: string[]) {
  reorderBusy.value = true
  try {
    const res = await reorderLibraries(moved)
    libraries.value = res.data
    libraryViewRevision++
    syncScanPolling()
    toast.success(t('resourceLibraries.reorderSuccess'))
  } catch (e) {
    toast.error(extractApiError(e, t('resourceLibraries.reorderFailed')).message)
    await load()
  } finally {
    reorderBusy.value = false
  }
}

async function moveLibrary(item: MediaLibrary, delta: -1 | 1) {
  if (reorderBusy.value || isTemporarySort.value) return
  const order = persistedLibraries.value.map(l => l.id)
  const from = order.indexOf(item.id)
  const to = from + delta
  if (from < 0 || to < 0 || to >= order.length) return
  const moved = [...order]
  moved[from] = moved[to]!
  moved[to] = item.id
  await persistOrder(moved)
}

// R10：右下角拖动把手排序（SortableJS，沿用来源优先级卡的 forceFallback 惯例，浏览器自动化可驱动）。
// 写回语义与上/下移完全一致：完整 ID 序列一次性 POST；分页切片下用页起点换算绝对位次。
async function dragReorder(id: string, oldIndex: number, targetIndex: number) {
  if (reorderBusy.value || isTemporarySort.value || oldIndex === targetIndex) return
  const order = persistedLibraries.value.map(l => l.id)
  const from = order.indexOf(id)
  const pageBase = itemsPerPage.value === -1 ? 0 : (page.value - 1) * itemsPerPage.value
  const to = pageBase + targetIndex
  if (from < 0 || to < 0 || to >= order.length) return
  const moved = [...order]
  moved.splice(from, 1)
  moved.splice(to, 0, id)
  await persistOrder(moved)
}

const cardGrid = ref<HTMLElement | null>(null)
let dragController: Sortable | null = null
watch(cardGrid, element => {
  dragController?.destroy(); dragController = null
  if (!element) return
  dragController = new Sortable(element, {
    draggable: '.rl-admin-card', handle: '.rl-admin-card-drag-handle',
    animation: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 180,
    easing: 'cubic-bezier(.2,0,0,1)', forceFallback: true, fallbackTolerance: 4, swapThreshold: .65,
    disabled: isTemporarySort.value || reorderBusy.value,
    ghostClass: 'rl-sortable-placeholder', chosenClass: 'rl-sortable-chosen', fallbackClass: 'rl-sortable-floating',
    onEnd(event) {
      const id = event.item.dataset.libraryId, oldIndex = event.oldDraggableIndex, target = event.newDraggableIndex
      // Sortable 先动 DOM；恢复原位再让 Vue 按写回结果重渲染（与来源优先级卡同一做法）。
      if (oldIndex !== undefined) {
        event.item.remove()
        const rows = element.querySelectorAll('.rl-admin-card:not(.rl-sortable-floating)')
        element.insertBefore(event.item, rows[oldIndex] ?? null)
      }
      if (id && oldIndex !== undefined && target !== undefined) dragReorder(id, oldIndex, target)
    },
  })
}, { flush: 'post' })
watch(() => [isTemporarySort.value, reorderBusy.value], () =>
  dragController?.option('disabled', isTemporarySort.value || reorderBusy.value))
onBeforeUnmount(() => {
  unmounted = true
  dragController?.destroy()
  if (scanPollTimer !== null) clearTimeout(scanPollTimer)
})

const totalPages = computed(() =>
  itemsPerPage.value === -1 ? 1 : Math.max(1, Math.ceil(sortedLibraries.value.length / itemsPerPage.value)))
const pagedLibraries = computed(() =>
  itemsPerPage.value === -1
    ? sortedLibraries.value
    : sortedLibraries.value.slice((page.value - 1) * itemsPerPage.value, page.value * itemsPerPage.value))
const pagerFirst = computed(() =>
  itemsPerPage.value === -1 ? (sortedLibraries.value.length ? 1 : 0) : (page.value - 1) * itemsPerPage.value + 1)
const pagerLast = computed(() =>
  itemsPerPage.value === -1 ? sortedLibraries.value.length : Math.min(sortedLibraries.value.length, page.value * itemsPerPage.value))
/** 卡片分页自己插值出真实范围与总数；不再复用 tablePageText 的字面花括号模板。 */
const pagerSummary = computed(() => t('resourceLibraries.tablePageSummary', {
  first: pagerFirst.value, last: pagerLast.value, total: sortedLibraries.value.length,
}))

// 库数量变化（删除/刷新）时页码按真实结果数量收敛，不出现空页
watch(totalPages, value => { if (page.value > value) page.value = value })
// 页大小为共享状态：变更后回到第 1 页（与表格页脚行为一致）
watch(itemsPerPage, () => { page.value = 1 })

function onItemsPerPageChange(value: number) {
  itemsPerPage.value = value
}

const headers = [
  { key: 'ordering', title: t('resourceLibraries.persistedOrder'), sortable: false },
  { key: 'name', title: t('resourceLibraries.name'), sortable: false },
  { key: 'allowedMediaTypes', title: t('resourceLibraries.colMediaTypes'), sortable: false },
  { key: 'contentRoot', title: t('resourceLibraries.contentRootTitle'), sortable: false },
  { key: 'formal', title: t('resourceLibraries.colFormal'), sortable: false },
  { key: 'actions', title: t('resourceLibraries.colConfig'), sortable: false },
]

function nodeName(id: string) {
  return nodes.value.find(n => n.id === id)?.name ?? t('resourceLibraries.storageNameUnavailable')
}

function locationText(item: MediaLibrary) {
  return item.contentStorageNodeId ? `${nodeName(item.contentStorageNodeId)} · ${item.contentRoot}` : t('resourceLibraries.contentRootRequired')
}

function locationNodeLabel(item: MediaLibrary): string {
  if (!item.contentStorageNodeId) return ''
  return nodeName(item.contentStorageNodeId)
}

function locationPathOnly(item: MediaLibrary): string {
  if (!item.contentStorageNodeId) return t('resourceLibraries.contentRootRequired')
  if (!nodes.value.some(node => node.id === item.contentStorageNodeId))
    return item.contentDisplayPath || item.contentRoot || ''
  const readable = isCloudNode(item.contentStorageNodeId)
    ? readableCloudDirectory(item.contentRoot, item.contentDisplayPath, displayRoots.value[item.id])
    : item.contentRoot
  return readable ?? directoryNameUnavailable()
}

/** 可见目录行：网盘库显示面包屑可读名称（“115 云盘 · 书籍”），本地/WebDAV 原样；title 与复制仍是原始路径。 */
function locationDisplay(item: MediaLibrary) {
  if (!item.contentStorageNodeId) return t('resourceLibraries.contentRootRequired')
  if (!nodes.value.some(node => node.id === item.contentStorageNodeId))
    return item.contentDisplayPath || nodeName(item.contentStorageNodeId)
  const readable = isCloudNode(item.contentStorageNodeId)
    ? readableCloudDirectory(item.contentRoot, item.contentDisplayPath, displayRoots.value[item.id])
    : item.contentRoot
  return `${nodeName(item.contentStorageNodeId)} · ${readable ?? directoryNameUnavailable()}`
}

/** 浏览入口已砍（前台首页自带库切换器，管理页菜单只留配置/扫描/删除）。 */

async function loadLibraries(background = false) {
  const revision = libraryViewRevision
  if (!background) {
    loading.value = true
    error.value = ''
  }
  try {
    const { data } = await listLibraries()
    if (unmounted || (background && revision !== libraryViewRevision)) return
    const nextById = new Map(data.map(item => [item.id, item]))
    for (const item of libraries.value) {
      const next = nextById.get(item.id)
      if (next?.contentStorageNodeId !== item.contentStorageNodeId || next?.contentRoot !== item.contentRoot)
        delete displayRoots.value[item.id]
      if (next?.formalMetadataNodeId !== item.formalMetadataNodeId || next?.formalMetadataRoot !== item.formalMetadataRoot)
        delete displayFormalRoots.value[item.id]
    }
    libraries.value = data
    libraryViewRevision++
    syncScanPolling()
    if (background) void resolveCloudDisplayPaths()
    if (!background && libraries.value.some(l => typeof l.workCount !== 'number')) {
      void listAllGroups().then(({ data }) => {
        const map: Record<string, { total: number; types: Record<string, number> }> = {}
        for (const g of data || []) {
          const entry = map[g.libraryId] ?? (map[g.libraryId] = { total: 0, types: {} })
          entry.total += 1
          const ty = g.mediaType || 'BOOK'
          entry.types[ty] = (entry.types[ty] ?? 0) + 1
        }
        fallbackCounts.value = map
      }).catch(() => { /* 非关键统计，失败不阻断列表 */ })
    }
  } catch (e) {
    if (!background) error.value = extractApiError(e, t('resourceLibraries.adminLoadFailed')).message
  } finally {
    if (!background) loading.value = false
  }
}

async function loadStorage() {
  storageLoading.value = true
  storageError.value = ''
  try {
    nodes.value = (await getStorageNodes()).data
  } catch (e) {
    storageError.value = extractApiError(e, t('settings.storageLoadFailed')).message
  } finally {
    storageLoading.value = false
  }
}

async function load() {
  await Promise.all([loadLibraries(), loadStorage()])
  void resolveCloudDisplayPaths()
}

async function retryStorage() {
  await loadStorage()
  if (!storageError.value) void resolveCloudDisplayPaths()
}

/**
 * 网盘（115/夸克等）库的目录回显：canonical 路径是平台文件 ID，直接显示就是一串数字。
 * 走浏览接口解析面包屑可读名称链，失败回退原始路径（title/复制仍是原始值）。
 * LOCAL/WEBDAV 路径本身就是名称，不需要解析。
 */
const displayRoots = ref<Record<string, string>>({})
const displayFormalRoots = ref<Record<string, string>>({})
/** 正式位置列与卡片：网盘上的显式正式位置回显可读名称，title 保持原始路径。 */
function formalDisplay(item: MediaLibrary): string {
  if (!item.formalMetadataNodeId) return t('resourceLibraries.formalDefaultArea')
  if (!nodes.value.some(node => node.id === item.formalMetadataNodeId))
    return nodeName(item.formalMetadataNodeId)
  const readable = isCloudNode(item.formalMetadataNodeId)
    ? readableCloudDirectory(item.formalMetadataRoot, displayFormalRoots.value[item.id])
    : item.formalMetadataRoot
  return `${nodeName(item.formalMetadataNodeId)} · ${readable ?? directoryNameUnavailable()}`
}
function isCloudNode(id: string): boolean {
  return isCloudStorageNode(nodes.value.find(n => n.id === id))
}
function resolvableCloudLibrary(item: MediaLibrary): boolean {
  return !!item.contentStorageNodeId && !!item.contentRoot && isCloudNode(item.contentStorageNodeId)
    && !readableCloudDirectory(item.contentRoot, item.contentDisplayPath, displayRoots.value[item.id])
}
async function resolveCloudDisplayPaths() {
  for (const item of libraries.value) {
    if (resolvableCloudLibrary(item)) {
      const resolved = await resolveDirectoryDisplayPath(item.contentStorageNodeId!, item.contentRoot!)
      if (resolved && resolved !== item.contentRoot && libraries.value.includes(item)) {
        displayRoots.value = { ...displayRoots.value, [item.id]: resolved }
        if (item.contentDirectoryId)
          void updateLibraryDirectoryDisplayName(item.id, item.contentDirectoryId, resolved).catch(() => {})
      }
    }
    // 显式指定的网盘正式位置同样回显可读名称；未解析前与失败时回退原始路径
    if (item.formalMetadataNodeId && item.formalMetadataRoot && !displayFormalRoots.value[item.id]
        && isCloudNode(item.formalMetadataNodeId)) {
      const formal = await resolveDirectoryDisplayPath(item.formalMetadataNodeId, item.formalMetadataRoot)
      if (formal && libraries.value.includes(item)) displayFormalRoots.value = { ...displayFormalRoots.value, [item.id]: formal }
    }
  }
}

function openCreate() {
  if (!canConfigure.value) return
  editing.value = null
  dialogOpen.value = true
}
function openEdit(lib: MediaLibrary) {
  if (!canConfigure.value) return
  editing.value = lib
  dialogOpen.value = true
}

/** 删除空资源库：后端拒绝时（库内仍有资料）原样保留并如实提示，不吞错误。 */
const deleting = ref<MediaLibrary | null>(null)
const deleteBusy = ref(false)
async function confirmDelete() {
  const target = deleting.value
  if (!target || deleteBusy.value) return
  deleteBusy.value = true
  try {
    await deleteLibrary(target.id)
    toast.success(t('resourceLibraries.deleteSuccess'))
    deleting.value = null
    await load()
  } catch (e) {
    // 失败也收起对话框：确认框遮罩会盖住底部提示条，留在原地只会挡住错误原因
    deleting.value = null
    toast.error(extractApiError(e, t('resourceLibraries.deleteFailed')).message)
  } finally {
    deleteBusy.value = false
  }
}

onMounted(load)
</script>

<style scoped>
/* width:100% + min-width:0：纵向 flex 容器中 auto 横向外边距会取消拉伸、使页面按内容宽度
   （被宽表撑到视口外）排版；显式宽度让页面贴合视口，宽表改由 .v-table__wrapper 内部滚动 */
/* 标题、内容留白与内容宽度沿用共同设置页规则（page-heading + page-body + global-page-layout.css），
   本页只保留自身的网格与工具条细节，不再自定义字号、整页 padding 或最大宽度 */
.rl-admin-heading-text { min-width: 0; }
.rl-admin-heading :deep(.v-btn-group) { height: 32px; }
.rl-admin-body { min-width: 0; }
.rl-empty { display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 12px; min-height: clamp(230px, 32vh, 360px); width: 100%; padding: 32px 16px; text-align: center;
  color: rgb(var(--v-theme-on-surface-variant)); }
.rl-empty h2 { font-size: 18px; font-weight: 500; color: rgb(var(--v-theme-on-surface)); }
.rl-empty p { max-width: 38em; font-size: 13px; line-height: 1.7; margin: 0 0 6px; }
.rl-path-cell { word-break: break-all; font-size: .82rem; }
/* 卡片视图：管理卡片套用共同对象卡片几何（page-card），名称最突出，类型/策略次之，
   目录信息弱化，完整路径在 title 提示或复制按钮；操作区三按钮等宽对齐，卡片高度一致 */
.rl-admin-cardview { min-width: 0; }
.rl-admin-cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(340px, 1fr)); gap: 16px; }
.rl-admin-card { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
/* 名称行：图标 + 库名 + 优先级序号，右侧操作不被挤落行 */
.rl-admin-card-head { display: flex; align-items: center; gap: 8px; min-width: 0; }
.rl-admin-card-title-wrap { display: flex; align-items: center; gap: 8px; min-width: 0; flex: 1; }
.rl-card-icon { width: 32px; height: 32px; border-radius: 9px; display: grid; place-items: center; flex-shrink: 0;
  background: rgba(var(--v-theme-primary), .14); color: rgb(var(--v-theme-primary)); }
.rl-priority-badge { font-size: 11px; font-weight: 600; padding: 1px 6px; border-radius: 999px;
  background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant)); flex-shrink: 0; }
.rl-scanning-pill { display: inline-flex; align-items: center; gap: 5px; font-size: 11px; font-weight: 600;
  padding: 2px 8px; border-radius: 999px; text-decoration: none; flex-shrink: 0;
  background: rgba(var(--v-theme-primary), .14); color: rgb(var(--v-theme-primary)); }
.rl-scanning-pill:hover { background: rgba(var(--v-theme-primary), .22); }
.rl-admin-card-order { display: inline-flex; align-items: center; gap: 4px; flex: none; margin-left: auto; }
.rl-admin-card-order :deep(.v-btn--icon) { inline-size: 30px; block-size: 30px; }
.rl-admin-card-name { margin: 0; min-width: 0; overflow: hidden;
  text-overflow: ellipsis; white-space: nowrap; }
.rl-admin-card-meta { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 10px; min-height: 22px; }
.rl-work-stats { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); font-variant-numeric: tabular-nums; margin-left: auto; }
.rl-work-stats strong { color: rgb(var(--v-theme-on-surface)); font-weight: 600; }
.rl-work-breakdown { opacity: .82; }
.rl-admin-card-policy { margin-left: auto; }
.rl-card-facts { display: flex; flex-direction: column; gap: 7px; padding: 10px 12px; border-radius: 10px;
  background: rgb(var(--v-theme-surface-variant)); border: 1px solid rgba(var(--v-theme-border-color), .55); }
.rl-fact-row { display: flex; align-items: center; gap: 8px; min-width: 0; font-size: 12.5px; }
.rl-fact-label { display: inline-flex; align-items: center; gap: 5px; flex-shrink: 0; width: 74px;
  color: rgb(var(--v-theme-on-surface-variant)); font-size: 12px; }
.rl-fact-path { flex: 1; min-width: 0; overflow: hidden; }
.rl-fact-value { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  color: rgb(var(--v-theme-on-surface)); font-variant-numeric: tabular-nums; }
.rl-fact-row :deep(.v-btn) { flex: none; }
.rl-card-footer { display: flex; align-items: center; gap: 6px; margin-top: auto; padding-top: 8px;
  border-top: 1px solid rgba(var(--v-theme-border-color), .5); flex-wrap: wrap; }
/* R10：右下角拖动排序把手与上下移按钮紧凑收拢，不再挤压顶部库名宽度 */
.rl-admin-card-drag { display: inline-flex; align-items: center; gap: 2px; margin-left: auto; }
.rl-admin-card-drag-handle { display: inline-flex; align-items: center; justify-content: center;
  width: 30px; height: 26px; border: none; border-radius: 6px; background: transparent; cursor: grab;
  color: rgb(var(--v-theme-on-surface-variant)); opacity: .45; transition: opacity .15s ease, background .15s ease; }
.rl-admin-card-drag-handle:hover { opacity: 1; background: rgba(var(--v-theme-on-surface), .08); }
.rl-admin-card-drag-handle:focus-visible { opacity: 1; outline: 2px solid rgb(var(--v-theme-primary)); }
.rl-admin-card-drag-handle:disabled { opacity: .35; cursor: default; }
.rl-sortable-placeholder { opacity: .4; }
.rl-sortable-chosen { background: rgba(var(--v-theme-primary), .04); }
.rl-sortable-floating { cursor: grabbing !important; }
/* 窄屏不挤压列：保持表格最小宽度，在 v-table 包装器内横向滚动，表头/单元格不再逐字换行 */
.rl-min-width-table :deep(table) { min-width: 960px; }
.rl-min-width-table :deep(th) { white-space: nowrap; }
/* EU-3：共享名称排序（列表表头按钮）与卡片分页条 */
.rl-admin-name-sort { display: inline-flex; align-items: center; gap: 2px; background: none;
  border: 0; padding: 0; font: inherit; cursor: pointer; color: inherit; }
/* 分页独立整行：宽屏靠右，窄屏整体换行；标签/数字范围/按钮不拆成零碎字块 */
.rl-admin-pager { display: flex; flex-wrap: wrap; align-items: center; justify-content: flex-end;
  gap: 8px 12px; margin-top: 14px; }
.rl-admin-pager-label { white-space: nowrap; }
.rl-admin-pager-range { display: inline-flex; align-items: center; gap: 2px; flex: none; white-space: nowrap; }
.rl-admin-page-size { width: 104px; max-width: 104px; flex: none; }
/* 列表页脚同样按整块换行，避免窄屏把统计数字拆行 */
.rl-min-width-table :deep(.v-data-table-footer) { flex-wrap: wrap; gap: 6px 16px; }
.rl-min-width-table :deep(.v-data-table-footer > *) { white-space: nowrap; }
/* 让包装器成为真正的横向滚动容器，而不是被表格撑宽后由外层隐藏裁剪 */
.rl-min-width-table :deep(.v-table__wrapper) { min-width: 0; max-width: 100%; }
@media (max-width: 600px) {
  .rl-admin-cards { grid-template-columns: 1fr; }
  .rl-admin-pager { justify-content: flex-start; }
}
</style>
