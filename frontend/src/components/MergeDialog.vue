<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  mergePreview, mergeAssets, autoMerge,
  type MergePreviewResponse, type MergePreviewField, type MergeFileEntry, type MergeCollectionField
} from '../api/merge'
import { useToast } from '../composables/useToast'

const { t } = useI18n()
const { toast } = useToast()

const props = defineProps<{
  modelValue: boolean
  targetId: string
  sourceIds: string[]
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'merged': []
}>()

const loading = ref(false)
const merging = ref(false)
const preview = ref<MergePreviewResponse | null>(null)

// 用户决策
const conflictResolutions = ref<Record<string, string>>({})
const filesToDelete = ref<Set<string>>(new Set())
// 集合字段最终值：key=fieldName, value=最终值列表（用户可增删）
const collectionResolutions = ref<Record<string, string[]>>({})
// 集合字段新增输入
const collectionNewValue = ref<Record<string, string>>({})

// 源资产颜色标识
const SOURCE_COLORS = [
  'rgb(33, 150, 243)',   // blue
  'rgb(255, 152, 0)',    // orange
  'rgb(76, 175, 80)',    // green
  'rgb(233, 30, 99)',    // pink
  'rgb(156, 39, 176)',   // purple
]
function sourceColor(index: number): string {
  return SOURCE_COLORS[index % SOURCE_COLORS.length]
}
function sourceIndex(assetId: string): number {
  const idx = props.sourceIds.indexOf(assetId)
  return idx >= 0 ? idx : 0
}

// 加载预览
watch(() => props.modelValue, async (open) => {
  if (!open) return
  loading.value = true
  preview.value = null
  conflictResolutions.value = {}
  filesToDelete.value = new Set()
  collectionResolutions.value = {}
  collectionNewValue.value = {}
  try {
    const { data } = await mergePreview({
      targetAssetId: props.targetId,
      sourceAssetIds: props.sourceIds
    })
    preview.value = data
    // 默认：冲突字段以 target 为准
    for (const field of data.conflictFields) {
      conflictResolutions.value[field.fieldName] = props.targetId
    }
    // 默认：集合字段取并集（mergedValues）
    for (const cf of data.collectionFields) {
      collectionResolutions.value[cf.fieldName] = [...cf.mergedValues]
    }
  } catch {
    toast.error(t('toast.loadFailed'))
  } finally {
    loading.value = false
  }
})

// 切换冲突字段的选择
function chooseSide(fieldName: string, assetId: string) {
  conflictResolutions.value[fieldName] = assetId
}

// 切换文件删除
function toggleFileDelete(fileId: string) {
  if (filesToDelete.value.has(fileId)) {
    filesToDelete.value.delete(fileId)
  } else {
    filesToDelete.value.add(fileId)
  }
}

// 集合字段：删除一个值
function removeCollectionItem(fieldName: string, value: string) {
  const list = collectionResolutions.value[fieldName]
  if (list) {
    collectionResolutions.value[fieldName] = list.filter(v => v !== value)
  }
}

// 集合字段：手动添加一个值
function addCollectionItem(fieldName: string) {
  const input = collectionNewValue.value[fieldName]?.trim()
  if (!input) return
  const list = collectionResolutions.value[fieldName]
  if (list && !list.includes(input)) {
    collectionResolutions.value[fieldName] = [...list, input]
  }
  collectionNewValue.value[fieldName] = ''
}

// 判断一个集合值在原始预览中的来源
function collectionItemOrigin(cf: MergeCollectionField, value: string): 'common' | 'targetOnly' | 'sourceOnly' | 'added' {
  if (cf.common.includes(value)) return 'common'
  if (cf.targetOnly.includes(value)) return 'targetOnly'
  if (cf.sourceOnly.includes(value)) return 'sourceOnly'
  return 'added' // 用户手动添加的
}

// 获取字段的显示值
function getDisplayValue(field: MergePreviewField): string | null {
  if (!field.conflict) {
    if (field.targetValue) return field.targetValue
    for (const sv of field.sourceValues) {
      if (sv.value) return sv.value
    }
    return null
  }
  const chosenId = conflictResolutions.value[field.fieldName]
  if (chosenId === props.targetId) return field.targetValue
  const sv = field.sourceValues.find(s => s.assetId === chosenId)
  return sv?.value ?? field.targetValue
}

function isChosen(field: MergePreviewField, assetId: string): boolean {
  if (!field.conflict) return true
  return conflictResolutions.value[field.fieldName] === assetId
}

// 执行合并
async function doMerge() {
  if (!preview.value) return
  merging.value = true
  try {
    if (preview.value.canAutoMerge && Object.keys(collectionResolutions.value).every(
        k => !preview.value?.collectionFields.find(cf => cf.fieldName === k) ||
             collectionResolutions.value[k].length === preview.value?.collectionFields.find(cf => cf.fieldName === k)?.mergedValues.length
    )) {
      await autoMerge({
        targetAssetId: props.targetId,
        sourceAssetIds: props.sourceIds
      })
    } else {
      await mergeAssets({
        targetAssetId: props.targetId,
        sourceAssetIds: props.sourceIds,
        conflictResolutions: conflictResolutions.value,
        filesToDelete: Array.from(filesToDelete.value),
        collectionResolutions: collectionResolutions.value
      })
    }
    toast.success(t('library.mergeSuccess', { count: props.sourceIds.length }))
    emit('update:modelValue', false)
    emit('merged')
  } catch {
    toast.error(t('toast.saveFailed'))
  } finally {
    merging.value = false
  }
}

const keptFiles = computed(() => preview.value?.files.filter(f => !filesToDelete.value.has(f.fileId)) ?? [])
const deletedFiles = computed(() => preview.value?.files.filter(f => filesToDelete.value.has(f.fileId)) ?? [])

function sourceOnlyCount(cf: MergeCollectionField): number {
  return cf.sourceOnly.length
}

function formatFileSize(bytes: number | null): string {
  if (!bytes) return '—'
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB'
}

function shortId(id: string): string {
  return id.substring(0, 8)
}
</script>

<template>
  <v-dialog :model-value="modelValue" max-width="960" @update:model-value="emit('update:modelValue', $event)">
    <v-card v-if="loading" class="pa-8 text-center">
      <v-progress-circular indeterminate color="primary" size="48" />
      <div class="mt-3 text-body-2 text-medium-emphasis">{{ t('common.loading') }}</div>
    </v-card>

    <v-card v-else-if="preview" class="merge-dialog">
      <!-- 标题栏 -->
      <v-card-title class="merge-header pa-4">
        <div class="d-flex align-center gap-2">
          <v-icon icon="mdi-merge" color="primary" size="22" />
          <span class="text-h6">{{ t('library.mergeAssets') }}</span>
        </div>
        <div class="merge-asset-badges">
          <span class="asset-badge target">
            <v-icon icon="mdi-bullseye" size="14" />
            {{ t('library.targetAsset') }} {{ shortId(targetId) }}
          </span>
          <span
            v-for="(sid, idx) in sourceIds" :key="sid"
            class="asset-badge source"
            :style="{ '--badge-color': sourceColor(idx) }"
          >
            <v-icon icon="mdi-source-branch" size="14" />
            {{ t('library.sourceAsset') }} {{ idx + 1 }} ({{ shortId(sid) }})
          </span>
        </div>
      </v-card-title>

      <v-divider />

      <div class="merge-body">
        <!-- 自动合并字段 -->
        <div v-if="preview.autoMergedFields.length" class="merge-section">
          <div class="merge-section-title">
            <v-icon icon="mdi-check-circle" color="success" size="18" class="mr-1" />
            {{ t('library.autoMerged') }}
            <span class="merge-count">{{ preview.autoMergedFields.length }}</span>
          </div>
          <div class="merge-field-grid">
            <div v-for="field in preview.autoMergedFields" :key="field.fieldName" class="merge-field-card auto">
              <span class="merge-field-label">{{ field.fieldLabel }}</span>
              <span class="merge-field-value">{{ getDisplayValue(field) || '—' }}</span>
              <v-icon icon="mdi-check-circle" size="14" color="success" class="ml-auto" />
            </div>
          </div>
        </div>

        <!-- 冲突字段 — 清晰对比布局 -->
        <div v-if="preview.conflictFields.length" class="merge-section">
          <div class="merge-section-title">
            <v-icon icon="mdi-alert-circle" color="warning" size="18" class="mr-1" />
            {{ t('library.conflictFields') }}
            <span class="merge-count warn">{{ preview.conflictFields.length }}</span>
          </div>

          <div v-for="field in preview.conflictFields" :key="field.fieldName" class="conflict-card">
            <div class="conflict-field-label">{{ field.fieldLabel }}</div>
            <div class="conflict-options">
              <!-- 目标资产选项 -->
              <div
                class="conflict-option target"
                :class="{ chosen: isChosen(field, targetId) }"
                @click="chooseSide(field.fieldName, targetId)"
              >
                <span class="option-badge target">{{ t('library.targetAsset') }}</span>
                <span class="option-value">{{ field.targetValue || '—' }}</span>
                <v-icon v-if="isChosen(field, targetId)" icon="mdi-check-circle" size="16" color="primary" />
              </div>
              <!-- 各源资产选项 -->
              <div
                v-for="sv in field.sourceValues" :key="sv.assetId"
                class="conflict-option source"
                :class="{ chosen: isChosen(field, sv.assetId) }"
                :style="{ '--source-color': sourceColor(sourceIndex(sv.assetId)) }"
                @click="chooseSide(field.fieldName, sv.assetId)"
              >
                <span class="option-badge source">
                  {{ t('library.sourceAsset') }} {{ sourceIndex(sv.assetId) + 1 }}
                </span>
                <span class="option-value">{{ sv.value || '—' }}</span>
                <v-icon v-if="isChosen(field, sv.assetId)" icon="mdi-check-circle" size="16" color="primary" />
              </div>
            </div>
            <!-- 合并结果预览 -->
            <div class="conflict-result">
              <v-icon icon="mdi-arrow-right" size="14" color="primary" class="mr-1" />
              <span class="result-label">{{ t('library.mergeResult') }}:</span>
              <span class="result-value">{{ getDisplayValue(field) || '—' }}</span>
            </div>
          </div>
        </div>

        <!-- 集合字段（分类、标签、创作者、外部ID） — 可增删 -->
        <div v-if="preview.collectionFields && preview.collectionFields.length" class="merge-section">
          <div class="merge-section-title">
            <v-icon icon="mdi-set-merge" size="18" class="mr-1" color="primary" />
            {{ t('library.collectionFields') }}
            <span class="text-caption text-medium-emphasis ml-2">{{ t('library.collectionMergeTip') }}</span>
          </div>

          <div v-for="cf in preview.collectionFields" :key="cf.fieldName" class="collection-card">
            <div class="collection-header">
              <span class="collection-label">{{ cf.fieldLabel }}</span>
              <span v-if="sourceOnlyCount(cf) > 0" class="collection-add-count">
                +{{ sourceOnlyCount(cf) }} {{ t('library.willAdd') }}
              </span>
              <span class="collection-total-count">
                {{ collectionResolutions[cf.fieldName]?.length ?? 0 }}
              </span>
            </div>
            <div class="collection-body">
              <!-- 渲染用户决策后的最终列表，每个值可删除 -->
              <span
                v-for="v in collectionResolutions[cf.fieldName]" :key="v"
                class="coll-chip" :class="collectionItemOrigin(cf, v)"
              >
                <v-icon v-if="collectionItemOrigin(cf, v) === 'common'" icon="mdi-check" size="10" class="mr-1" />
                <v-icon v-else-if="collectionItemOrigin(cf, v) === 'targetOnly'" icon="mdi-bullseye" size="10" class="mr-1" />
                <v-icon v-else-if="collectionItemOrigin(cf, v) === 'sourceOnly'" icon="mdi-plus-circle" size="10" class="mr-1" />
                <v-icon v-else icon="mdi-plus-box" size="10" class="mr-1" />
                {{ v }}
                <v-icon icon="mdi-close" size="12" class="coll-remove" @click.stop="removeCollectionItem(cf.fieldName, v)" />
              </span>
            </div>
            <!-- 手动添加输入框 -->
            <div class="collection-add-row">
              <v-text-field
                v-model="collectionNewValue[cf.fieldName]"
                density="compact" variant="outlined" hide-details
                :placeholder="t('library.addCollectionItem', { label: cf.fieldLabel })"
                @keyup.enter="addCollectionItem(cf.fieldName)"
                class="collection-input"
              />
              <v-btn icon="mdi-plus" size="small" variant="tonal" color="primary"
                @click="addCollectionItem(cf.fieldName)" :disabled="!collectionNewValue[cf.fieldName]?.trim()" />
            </div>
          </div>
        </div>

        <!-- 文件（多版本） -->
        <div v-if="preview.files.length" class="merge-section">
          <div class="merge-section-title">
            <v-icon icon="mdi-file-multiple" size="18" class="mr-1" />
            {{ t('library.files') }}
            <span class="merge-count">{{ preview.files.length }}</span>
            <span class="text-caption text-medium-emphasis ml-2">{{ t('library.mergeFilesTip') }}</span>
          </div>

          <div class="file-list">
            <div v-for="file in keptFiles" :key="file.fileId" class="file-row">
              <v-icon :icon="file.attachmentRole ? 'mdi-paperclip' : 'mdi-file-document'" size="16" class="mr-2" />
              <span class="file-name">{{ file.fileName }}</span>
              <span class="file-meta">
                {{ file.mediaFormat || file.attachmentRole || '' }}
                · {{ formatFileSize(file.fileSize) }}
              </span>
              <span class="file-origin-badge" :class="file.assetId === targetId ? 'target' : 'source'"
                    :style="file.assetId !== targetId ? { '--source-color': sourceColor(sourceIndex(file.assetId)) } : {}">
                {{ file.assetId === targetId ? t('library.targetAsset') : `S${sourceIndex(file.assetId) + 1}` }}
              </span>
              <v-btn icon="mdi-close-circle" size="x-small" variant="plain" color="error"
                @click="toggleFileDelete(file.fileId)" :title="t('library.markDelete')" />
            </div>

            <div v-if="deletedFiles.length" class="file-deleted-section">
              <div v-for="file in deletedFiles" :key="file.fileId" class="file-row deleted">
                <v-icon icon="mdi-file-remove" size="16" class="mr-2" color="error" />
                <span class="file-name strikethrough">{{ file.fileName }}</span>
                <v-btn icon="mdi-undo" size="x-small" variant="plain" color="primary"
                  @click="toggleFileDelete(file.fileId)" :title="t('library.undoDelete')" />
              </div>
            </div>
          </div>
        </div>
      </div>

      <v-divider />

      <v-card-actions class="pa-4">
        <div v-if="preview.conflictFields.length" class="conflict-summary">
          <v-icon icon="mdi-alert" size="16" color="warning" class="mr-1" />
          {{ preview.conflictFields.length }} {{ t('library.conflictCount') }}
        </div>
        <v-spacer />
        <v-btn variant="text" @click="emit('update:modelValue', false)">{{ t('common.cancel') }}</v-btn>
        <v-btn color="primary" variant="flat" :loading="merging" @click="doMerge">
          <v-icon icon="mdi-merge" size="18" class="mr-1" />
          {{ t('library.confirmMerge') }}
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.merge-dialog { max-height: 85vh; display: flex; flex-direction: column; }
.merge-body { overflow-y: auto; padding: 16px 24px; flex: 1; }

/* 标题栏 */
.merge-header {
  display: flex; flex-direction: column; gap: 8px;
  background: rgba(var(--v-theme-primary), 0.04);
}
.merge-asset-badges {
  display: flex; flex-wrap: wrap; gap: 6px; padding-left: 4px;
}
.asset-badge {
  display: inline-flex; align-items: center; gap: 4px;
  font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 12px;
}
.asset-badge.target {
  background: rgba(var(--v-theme-primary), 0.12);
  color: rgb(var(--v-theme-primary));
}
.asset-badge.source {
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: var(--badge-color, rgb(var(--v-theme-on-surface)));
  border: 1px solid var(--badge-color, transparent);
}

/* Section */
.merge-section { margin-bottom: 24px; }
.merge-section-title {
  display: flex; align-items: center; gap: 6px;
  font-size: 14px; font-weight: 600; color: rgb(var(--v-theme-on-surface));
  margin-bottom: 10px;
}
.merge-count {
  font-size: 11px; font-weight: 700; padding: 1px 6px; border-radius: 8px;
  background: rgba(var(--v-theme-success), 0.12); color: rgb(var(--v-theme-success));
}
.merge-count.warn {
  background: rgba(var(--v-theme-warning), 0.12); color: rgb(var(--v-theme-warning));
}

/* 自动合并字段 — 网格卡片 */
.merge-field-grid {
  display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: 6px;
}
.merge-field-card {
  display: flex; align-items: center; gap: 8px;
  padding: 8px 12px; border-radius: 8px;
  font-size: 13px; background: rgb(var(--v-theme-surface-variant));
  transition: background 0.15s;
}
.merge-field-card.auto:hover { background: rgba(var(--v-theme-success), 0.06); }
.merge-field-label { color: rgb(var(--v-theme-secondary)); min-width: 50px; font-weight: 500; }
.merge-field-value { color: rgb(var(--v-theme-on-surface)); flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ml-auto { margin-left: auto; }

/* 冲突字段 — 卡片式对比 */
.conflict-card {
  border: 1px solid rgba(var(--v-theme-warning), 0.25);
  border-radius: 10px; padding: 12px; margin-bottom: 10px;
  background: rgba(var(--v-theme-warning), 0.03);
}
.conflict-field-label {
  font-size: 13px; font-weight: 600; color: rgb(var(--v-theme-on-surface));
  margin-bottom: 8px;
}
.conflict-options {
  display: flex; flex-direction: column; gap: 6px; margin-bottom: 8px;
}
.conflict-option {
  display: flex; align-items: center; gap: 8px;
  padding: 8px 12px; border-radius: 8px; cursor: pointer;
  border: 1px solid transparent; transition: all 0.15s;
  background: rgba(var(--v-theme-on-surface), 0.02);
}
.conflict-option:hover { background: rgba(var(--v-theme-on-surface), 0.05); }
.conflict-option.chosen {
  border-color: rgb(var(--v-theme-primary));
  background: rgba(var(--v-theme-primary), 0.06);
}
.conflict-option.source.chosen {
  border-color: var(--source-color, rgb(var(--v-theme-primary)));
  background: color-mix(in srgb, var(--source-color, rgb(var(--v-theme-primary))) 8%, transparent);
}
.option-badge {
  font-size: 10px; font-weight: 700; padding: 1px 6px; border-radius: 6px;
  white-space: nowrap;
}
.option-badge.target {
  background: rgba(var(--v-theme-primary), 0.12);
  color: rgb(var(--v-theme-primary));
}
.option-badge.source {
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: var(--source-color, rgb(var(--v-theme-on-surface)));
}
.option-value {
  flex: 1; font-size: 13px; color: rgb(var(--v-theme-on-surface));
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.conflict-result {
  display: flex; align-items: center; gap: 4px;
  padding: 6px 10px; border-radius: 6px;
  background: rgba(var(--v-theme-primary), 0.06);
  font-size: 12px;
}
.result-label { color: rgb(var(--v-theme-secondary)); font-weight: 500; }
.result-value { color: rgb(var(--v-theme-primary)); font-weight: 600; }

/* 集合字段 */
.collection-card {
  border: 1px solid rgba(var(--v-theme-primary), 0.12);
  border-radius: 10px; padding: 10px 12px; margin-bottom: 8px;
  background: rgba(var(--v-theme-surface-variant), 0.5);
}
.collection-header {
  display: flex; align-items: center; gap: 8px; margin-bottom: 8px;
}
.collection-label {
  font-size: 13px; font-weight: 600; color: rgb(var(--v-theme-on-surface));
}
.collection-add-count {
  font-size: 11px; font-weight: 600; padding: 1px 6px; border-radius: 8px;
  background: rgba(var(--v-theme-success), 0.12); color: rgb(var(--v-theme-success));
}
.collection-body {
  display: flex; flex-wrap: wrap; gap: 6px;
}
.coll-chip {
  display: inline-flex; align-items: center; gap: 2px;
  font-size: 12px; padding: 3px 8px; border-radius: 6px;
  font-weight: 500; transition: all 0.15s;
}
.coll-chip.common {
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: rgb(var(--v-theme-on-surface));
}
.coll-chip.target-only {
  background: rgba(var(--v-theme-primary), 0.08);
  color: rgb(var(--v-theme-primary));
  border: 1px solid rgba(var(--v-theme-primary), 0.2);
}
.coll-chip.source-only {
  background: rgba(var(--v-theme-success), 0.08);
  color: rgb(var(--v-theme-success));
  border: 1px dashed rgba(var(--v-theme-success), 0.4);
}
.coll-chip.added {
  background: rgba(var(--v-theme-info), 0.08);
  color: rgb(var(--v-theme-info));
  border: 1px dotted rgba(var(--v-theme-info), 0.4);
}
.coll-remove {
  margin-left: 2px; cursor: pointer; opacity: 0.4; transition: opacity 0.15s;
}
.coll-remove:hover { opacity: 1; color: rgb(var(--v-theme-error)); }
.collection-add-row {
  display: flex; align-items: center; gap: 6px; margin-top: 8px;
}
.collection-input { flex: 1; }
.collection-total-count {
  font-size: 11px; font-weight: 600; padding: 1px 6px; border-radius: 8px;
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: rgb(var(--v-theme-on-surface));
}

/* 文件列表 */
.file-list { display: flex; flex-direction: column; gap: 2px; }
.file-row {
  display: flex; align-items: center; gap: 4px;
  padding: 6px 10px; font-size: 12px; border-radius: 6px;
  transition: background 0.15s;
}
.file-row:hover { background: rgba(var(--v-theme-on-surface), 0.04); }
.file-row.deleted { opacity: 0.45; }
.file-name { flex: 1; color: rgb(var(--v-theme-on-surface)); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-name.strikethrough { text-decoration: line-through; }
.file-meta { font-size: 11px; color: rgb(var(--v-theme-secondary)); white-space: nowrap; }
.file-origin-badge {
  font-size: 10px; font-weight: 700; padding: 1px 5px; border-radius: 5px;
  white-space: nowrap;
}
.file-origin-badge.target {
  background: rgba(var(--v-theme-primary), 0.1); color: rgb(var(--v-theme-primary));
}
.file-origin-badge.source {
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: var(--source-color, rgb(var(--v-theme-on-surface)));
}
.file-deleted-section {
  border-top: 1px dashed rgba(var(--v-theme-error), 0.3);
  margin-top: 6px; padding-top: 6px;
}

/* 底部冲突摘要 */
.conflict-summary {
  display: flex; align-items: center; font-size: 12px;
  color: rgb(var(--v-theme-warning));
}
</style>
