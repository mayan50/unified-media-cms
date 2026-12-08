<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  batchConvertAssets,
  batchUpdateAssetTags,
  getTags,
  type BatchConvertResponse,
  type BatchTagResponse,
} from '@/api/endpoints'
import type { Tag } from '@/api/types'
import { extractApiError } from '@/utils/apiError'

const props = defineProps<{
  selectedIds: string[]
  selectionScopeText: string
  tagDialogOpen: boolean
  convertDialogOpen: boolean
}>()

const emit = defineEmits<{
  'update:tagDialogOpen': [value: boolean]
  'update:convertDialogOpen': [value: boolean]
  completed: []
}>()

const router = useRouter()

function mergeRetriedResults<T extends BatchTagResponse | BatchConvertResponse>(previous: T | null, latest: T): T {
  if (!previous) return latest
  const updatedIds = new Set([...latest.succeeded, ...latest.failed].map(item => item.assetId))
  const succeeded = [...previous.succeeded.filter(item => !updatedIds.has(item.assetId)), ...latest.succeeded]
  const failed = [...previous.failed.filter(item => !updatedIds.has(item.assetId)), ...latest.failed]
  return { ...latest, total: previous.total, succeeded, failed, succeededCount: succeeded.length, failedCount: failed.length }
}

// ── 批量打标签 ──────────────────────────────────────────────────────────
const allTags = ref<Tag[]>([])
const loadingTags = ref(false)
const tagMode = ref<'add' | 'remove'>('add')
const selectedAddItems = ref<(Tag | string)[]>([])
const selectedRemoveIds = ref<string[]>([])
const tagBusy = ref(false)
const tagError = ref('')
const tagResult = ref<BatchTagResponse | null>(null)

watch(() => props.tagDialogOpen, async (open) => {
  if (!open) return
  tagError.value = ''
  tagResult.value = null
  selectedAddItems.value = []
  selectedRemoveIds.value = []
  tagMode.value = 'add'
  loadingTags.value = true
  try {
    const { data } = await getTags()
    allTags.value = Array.isArray(data) ? data : []
  } catch (e) {
    tagError.value = extractApiError(e, '加载标签列表失败').message
  } finally {
    loadingTags.value = false
  }
})

const canSubmitTags = computed(() => {
  if (tagBusy.value || !props.selectedIds.length) return false
  return tagMode.value === 'add' ? selectedAddItems.value.length > 0 : selectedRemoveIds.value.length > 0
})

async function submitTags(targetIds: string[] = props.selectedIds, retry = false) {
  if (!targetIds.length || tagBusy.value) return
  tagBusy.value = true
  tagError.value = ''
  try {
    const addTagIds: string[] = []
    const addTagNames: string[] = []
    if (tagMode.value === 'add') {
      for (const item of selectedAddItems.value) {
        if (typeof item === 'string') {
          const trimmed = item.trim()
          if (trimmed) addTagNames.push(trimmed)
        } else if (item?.id) {
          addTagIds.push(item.id)
        }
      }
    }
    const { data } = await batchUpdateAssetTags({
      ids: targetIds,
      addTagIds: tagMode.value === 'add' ? addTagIds : [],
      addTagNames: tagMode.value === 'add' ? addTagNames : [],
      removeTagIds: tagMode.value === 'remove' ? selectedRemoveIds.value : [],
    })
    tagResult.value = mergeRetriedResults(retry ? tagResult.value : null, data)
    if (data.succeededCount > 0) emit('completed')
  } catch (e) {
    tagError.value = extractApiError(e, '批量更新标签失败').message
  } finally {
    tagBusy.value = false
  }
}

function retryFailedTags() {
  if (!tagResult.value?.failed.length) return
  void submitTags(tagResult.value.failed.map((f) => f.assetId), true)
}

// ── 批量转 EPUB ─────────────────────────────────────────────────────────
const convertBusy = ref(false)
const convertError = ref('')
const convertResult = ref<BatchConvertResponse | null>(null)

watch(() => props.convertDialogOpen, (open) => {
  if (!open) return
  convertError.value = ''
  convertResult.value = null
})

async function submitConvert(targetIds: string[] = props.selectedIds, retry = false) {
  if (!targetIds.length || convertBusy.value) return
  convertBusy.value = true
  convertError.value = ''
  try {
    const { data } = await batchConvertAssets(targetIds, 'EPUB')
    convertResult.value = mergeRetriedResults(retry ? convertResult.value : null, data)
    if (data.succeededCount > 0) emit('completed')
  } catch (e) {
    convertError.value = extractApiError(e, '批量转换 EPUB 失败').message
  } finally {
    convertBusy.value = false
  }
}

/**
 * 只重试"真的没有开始转换"的条目。
 * 已经建出运行的（runCreated）再提交一次会为同一部作品多建一个运行，
 * 这类条目只给「查看运行」，不参与重试。
 */
const convertRetryable = computed(() =>
  (convertResult.value?.failed ?? []).filter((f) => !f.runCreated && !f.runId))
const convertRunCreated = computed(() =>
  (convertResult.value?.failed ?? []).filter((f) => f.runCreated || f.runId))

function retryFailedConvert() {
  if (!convertRetryable.value.length) return
  void submitConvert(convertRetryable.value.map((f) => f.assetId), true)
}

/**
 * 转 EPUB 的运行就在整理记录里：落到该作业并选中这一次运行。
 * 路径与参数沿用全站其它「查看运行」入口（/workshop/pipeline/jobs/:id?runId=），
 * 不能写成 /workshop/jobs?run=，那个地址没有对应路由。
 */
function openRun(jobId: string, runId: string) {
  emit('update:convertDialogOpen', false)
  void router.push({ path: `/workshop/pipeline/jobs/${jobId}`, query: { runId } })
}
</script>

<template>
  <!-- 批量打标签 -->
  <v-dialog
    :model-value="tagDialogOpen"
    :persistent="tagBusy"
    max-width="520"
    @update:model-value="(v: boolean) => { if (!tagBusy) emit('update:tagDialogOpen', v) }"
  >
    <v-card data-testid="batch-tag-dialog">
      <v-card-title>批量管理标签</v-card-title>
      <v-card-text>
        <div class="text-body-2 mb-3" data-testid="batch-tag-scope">
          <strong>{{ selectionScopeText }}</strong>（共 {{ selectedIds.length }} 部）
        </div>
        <v-btn-toggle v-model="tagMode" mandatory density="compact" color="primary" class="mb-4">
          <v-btn value="add" size="small" data-testid="batch-tag-mode-add">添加标签</v-btn>
          <v-btn value="remove" size="small" data-testid="batch-tag-mode-remove">移除标签</v-btn>
        </v-btn-toggle>

        <v-combobox
          v-if="tagMode === 'add'"
          v-model="selectedAddItems"
          :items="allTags"
          item-title="name"
          item-value="id"
          return-object
          multiple
          chips
          closable-chips
          :loading="loadingTags"
          label="选择已有标签或直接输入新标签名后回车"
          variant="outlined"
          density="comfortable"
          data-testid="batch-tag-add-input"
        />
        <v-autocomplete
          v-else
          v-model="selectedRemoveIds"
          :items="allTags"
          item-title="name"
          item-value="id"
          multiple
          chips
          closable-chips
          :loading="loadingTags"
          label="选择要移除的标签"
          variant="outlined"
          density="comfortable"
          data-testid="batch-tag-remove-input"
        />

        <v-alert v-if="tagError" type="error" variant="tonal" class="mt-3">{{ tagError }}</v-alert>

        <div v-if="tagResult" class="mt-3" data-testid="batch-tag-result">
          <v-alert :type="tagResult.failedCount > 0 ? 'warning' : 'success'" variant="tonal" density="compact">
            已完成 {{ tagResult.succeededCount }} / {{ tagResult.total }} 部作品
            <span v-if="tagResult.failedCount > 0">，失败 {{ tagResult.failedCount }} 部</span>
          </v-alert>
          <!-- 逐件结果：成功的也要点名，用户才知道哪几部真的加上了标签 -->
          <v-list v-if="tagResult.succeeded.length" density="compact" class="mt-2" data-testid="batch-tag-succeeded">
            <v-list-subheader>已应用</v-list-subheader>
            <v-list-item v-for="item in tagResult.succeeded" :key="item.assetId">
              <v-list-item-title class="text-body-2">{{ item.title || item.assetId }}</v-list-item-title>
              <v-list-item-subtitle class="text-medium-emphasis">
                <span v-if="item.added">新增 {{ item.added }}</span>
                <span v-if="item.added && item.removed"> · </span>
                <span v-if="item.removed">移除 {{ item.removed }}</span>
              </v-list-item-subtitle>
            </v-list-item>
          </v-list>
          <v-list v-if="tagResult.failed.length" density="compact" class="mt-2" data-testid="batch-tag-failed">
            <v-list-subheader>未完成</v-list-subheader>
            <v-list-item v-for="item in tagResult.failed" :key="item.assetId">
              <v-list-item-title class="text-body-2">{{ item.title || item.assetId }}</v-list-item-title>
              <v-list-item-subtitle class="text-error">{{ item.reason }}</v-list-item-subtitle>
            </v-list-item>
          </v-list>
        </div>
      </v-card-text>
      <v-card-actions>
        <v-btn v-if="tagResult?.failed.length" variant="tonal" color="warning" :loading="tagBusy"
               data-testid="batch-tag-retry-failed" @click="retryFailedTags">
          仅重试失败项（{{ tagResult.failed.length }}）
        </v-btn>
        <v-spacer />
        <v-btn variant="text" :disabled="tagBusy" @click="emit('update:tagDialogOpen', false)">关闭</v-btn>
        <v-btn color="primary" variant="flat" :loading="tagBusy" :disabled="!canSubmitTags"
               data-testid="batch-tag-submit" @click="submitTags()">
          {{ tagMode === 'add' ? '应用添加' : '应用移除' }}
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>

  <!-- 批量转 EPUB -->
  <v-dialog
    :model-value="convertDialogOpen"
    :persistent="convertBusy"
    max-width="560"
    @update:model-value="(v: boolean) => { if (!convertBusy) emit('update:convertDialogOpen', v) }"
  >
    <v-card data-testid="batch-convert-dialog">
      <v-card-title>批量转换为 EPUB</v-card-title>
      <v-card-text>
        <div class="text-body-2 mb-3" data-testid="batch-convert-scope">
          <strong>{{ selectionScopeText }}</strong>（共 {{ selectedIds.length }} 部）。已有 EPUB 会直接复用，需要生成的作品可在整理记录中查看进度。
        </div>

        <v-alert v-if="convertError" type="error" variant="tonal" class="mb-3">{{ convertError }}</v-alert>

        <div v-if="convertResult" data-testid="batch-convert-result">
          <v-alert :type="convertResult.failedCount > 0 ? 'warning' : 'success'" variant="tonal" density="compact" class="mb-2">
            已受理 {{ convertResult.succeededCount }} / {{ convertResult.total }} 部
            <span v-if="convertResult.failedCount > 0">，跳过/失败 {{ convertResult.failedCount }} 部</span>
            <span v-if="convertRunCreated.length">（其中 {{ convertRunCreated.length }} 部已创建运行，可在下方查看）</span>
          </v-alert>

          <v-list v-if="convertResult.succeeded.length" density="compact" class="mb-2">
            <v-list-subheader>转换与复用结果</v-list-subheader>
            <v-list-item v-for="item in convertResult.succeeded" :key="item.assetId">
              <v-list-item-title class="text-body-2">{{ item.title }}</v-list-item-title>
              <template #append>
                <span v-if="item.status === 'READY'" class="text-caption">已复用 EPUB</span>
                <v-btn v-else-if="item.jobId && item.runId" size="x-small" variant="tonal" color="primary"
                       @click="openRun(item.jobId, item.runId)">查看运行</v-btn>
              </template>
            </v-list-item>
          </v-list>

          <!-- 已经建出运行的：不是"再做一次"，而是"去看那一次" -->
          <v-list v-if="convertRunCreated.length" density="compact" class="mb-2" data-testid="batch-convert-created">
            <v-list-subheader>已创建运行但未开始执行（请查看运行，无需再次转换）</v-list-subheader>
            <v-list-item v-for="item in convertRunCreated" :key="item.assetId">
              <v-list-item-title class="text-body-2">{{ item.title || item.assetId }}</v-list-item-title>
              <v-list-item-subtitle class="text-warning">{{ item.reason }}</v-list-item-subtitle>
              <template v-if="item.jobId && item.runId" #append>
                <v-btn size="x-small" variant="tonal" color="primary"
                       data-testid="batch-convert-view-created"
                       @click="openRun(item.jobId!, item.runId!)">查看运行</v-btn>
              </template>
            </v-list-item>
          </v-list>

          <v-list v-if="convertRetryable.length" density="compact" data-testid="batch-convert-failed">
            <v-list-subheader>未提交项</v-list-subheader>
            <v-list-item v-for="item in convertRetryable" :key="item.assetId">
              <v-list-item-title class="text-body-2">{{ item.title || item.assetId }}</v-list-item-title>
              <v-list-item-subtitle class="text-error">{{ item.reason }}</v-list-item-subtitle>
            </v-list-item>
          </v-list>
        </div>
      </v-card-text>
      <v-card-actions>
        <v-btn v-if="convertRetryable.length" variant="tonal" color="warning" :loading="convertBusy"
               data-testid="batch-convert-retry-failed" @click="retryFailedConvert">
          仅重试失败项（{{ convertRetryable.length }}）
        </v-btn>
        <v-spacer />
        <v-btn variant="text" :disabled="convertBusy" @click="emit('update:convertDialogOpen', false)">关闭</v-btn>
        <v-btn v-if="!convertResult" color="primary" variant="flat" :loading="convertBusy"
               :disabled="!selectedIds.length" data-testid="batch-convert-submit" @click="submitConvert()">
          开始批量转换
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>
