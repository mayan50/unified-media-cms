<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { getCategories, getTags, createCategory, updateCategory, deleteCategory, createTag, updateTag, deleteTag } from '../../api/endpoints'
import { MediaType } from '@/constants/media'
import { useToast } from '../../composables/useToast'
import type { Category, Tag } from '../../api/types'
import { useDictStore } from '@/stores/dict'
import { extractApiError } from '@/utils/apiError'

const { t } = useI18n()
const { toast } = useToast()
const dictStore = useDictStore()

const categories = ref<Category[]>([])
const tags = ref<Tag[]>([])
const loading = ref(false)
const loaded = ref(false)
const loadError = ref('')
const mutating = ref(false)
const formError = ref('')
const deleteError = ref('')
const canChange = computed(() => loaded.value && !loading.value && !loadError.value && !mutating.value)
let mounted = true
onBeforeUnmount(() => { mounted = false })
const activeTab = ref<'categories' | 'tags'>('categories')

// Category form
const catDialog = ref(false)
const catEditId = ref<string | null>(null)
const catForm = ref<{ name: string; mediaType: string }>({ name: '', mediaType: MediaType.BOOK })
const mediaTypeItems = computed(() =>
  dictStore.getOptions('MediaCategory').map(i => ({ title: i.label, value: i.value })),
)
function mediaTypeLabel(value: string | null | undefined) {
  return value ? dictStore.getLabel('MediaCategory', value) : '-'
}

// Tag form
const tagDialog = ref(false)
const tagEditId = ref<string | null>(null)
const tagForm = ref({ name: '' })

// Confirm delete dialog
const confirmVisible = ref(false)
const confirmTargetId = ref('')
const confirmTargetType = ref<'category' | 'tag'>('category')

async function load() {
  if (loading.value) return
  loading.value = true; loadError.value = ''
  try {
    const [c, tg] = await Promise.all([getCategories(), getTags()])
    if (!Array.isArray(c.data) || !Array.isArray(tg.data)) throw new Error('INVALID_LIST_RESPONSE')
    if (mounted) { categories.value = c.data; tags.value = tg.data; loaded.value = true }
  } catch (failure) {
    if (mounted) loadError.value = extractApiError(failure, t('settings.categoriesTagsLoadFailed')).message
  } finally { if (mounted) loading.value = false }
}
onMounted(() => { dictStore.fetchAll(); load() })

// Category CRUD
function openCatCreate() { if (!canChange.value) return; formError.value = ''; catEditId.value = null; catForm.value = { name: '', mediaType: MediaType.BOOK }; catDialog.value = true }
function openCatEdit(c: Category) { if (!canChange.value) return; formError.value = ''; catEditId.value = c.id; catForm.value = { name: c.name, mediaType: c.mediaType || MediaType.BOOK }; catDialog.value = true }
async function save(kind: 'category' | 'tag') {
  if (!canChange.value) return
  const id = kind === 'category' ? catEditId.value : tagEditId.value
  mutating.value = true; formError.value = ''
  try {
    if (kind === 'category') {
      const draft = { ...catForm.value }
      if (id) await updateCategory(id, draft); else await createCategory(draft)
    } else {
      const draft = { ...tagForm.value }
      if (id) await updateTag(id, draft); else await createTag(draft)
    }
    if (!mounted) return
    toast.success(t(id ? 'toast.updated' : 'toast.created'))
    if (kind === 'category') catDialog.value = false; else tagDialog.value = false
    await load()
  } catch (failure) { if (mounted) formError.value = extractApiError(failure, t('toast.saveFailed')).message }
  finally { if (mounted) mutating.value = false }
}
function askDeleteCat(id: string) {
  if (!canChange.value) return
  deleteError.value = ''
  confirmTargetId.value = id
  confirmTargetType.value = 'category'
  confirmVisible.value = true
}

// Tag CRUD
function openTagCreate() { if (!canChange.value) return; formError.value = ''; tagEditId.value = null; tagForm.value = { name: '' }; tagDialog.value = true }
function openTagEdit(tg: Tag) { if (!canChange.value) return; formError.value = ''; tagEditId.value = tg.id; tagForm.value = { name: tg.name }; tagDialog.value = true }
function askDeleteTag(id: string) {
  if (!canChange.value) return
  deleteError.value = ''
  confirmTargetId.value = id
  confirmTargetType.value = 'tag'
  confirmVisible.value = true
}

async function doDelete() {
  if (!canChange.value) return
  const kind = confirmTargetType.value, id = confirmTargetId.value
  mutating.value = true; deleteError.value = ''
  try {
    if (kind === 'category') {
      await deleteCategory(id)
    } else {
      await deleteTag(id)
    }
    if (!mounted) return
    toast.success(t('toast.deleted'))
    confirmVisible.value = false
    await load()
  } catch (failure) { if (mounted) deleteError.value = extractApiError(failure, t('toast.deleteFailed')).message }
  finally { if (mounted) mutating.value = false }
}
</script>

<template>
  <div class="page-view categories-tags-page" :aria-busy="loading || mutating">
    <div class="page-toolbar"><h3>{{ t('settings.categoriesAndTags') }}</h3><v-btn variant="text" size="small" prepend-icon="mdi-refresh" :disabled="loading || mutating" @click="load">{{ t('common.refresh') }}</v-btn></div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <div class="page-body">
      <v-alert v-if="loadError" data-test="classification-load-error" type="error" variant="tonal" density="compact" class="sct-error mb-4">
        {{ loadError }}
        <template #append><v-btn variant="text" size="small" :disabled="loading || mutating" @click="load">{{ t('common.retry') }}</v-btn></template>
      </v-alert>
      <template v-if="loaded">
      <v-tabs v-model="activeTab" color="primary" class="mb-4" :aria-label="t('settings.categoriesAndTags')">
        <v-tab value="categories">{{ t('assetDetail.category') }} ({{ categories.length }})</v-tab>
        <v-tab value="tags">{{ t('assetDetail.tags') }} ({{ tags.length }})</v-tab>
      </v-tabs>

      <v-window v-model="activeTab">
      <v-window-item value="categories">
        <div class="page-card">
          <div class="page-card-top">
            <span class="page-card-name">{{ t('assetDetail.category') }}</span>
            <v-btn size="small" prepend-icon="mdi-plus" variant="tonal" color="primary" :disabled="!canChange" @click="openCatCreate">{{ t('settings.createCategory') }}</v-btn>
          </div>
          <v-table density="compact" class="sct-table">
            <thead><tr><th>{{ t('common.name') }}</th><th class="sct-type">{{ t('assetDetail.mediaType') }}</th><th class="sct-actions">{{ t('common.action') }}</th></tr></thead>
            <tbody>
              <tr v-for="c in categories" :key="c.id">
                <td>{{ c.name }}</td>
                <td><span class="sct-badge">{{ mediaTypeLabel(c.mediaType) }}</span></td>
                <td class="sct-actions">
                  <v-btn icon="mdi-pencil" size="x-small" variant="text" :aria-label="`${t('common.edit')} ${c.name}`" :disabled="!canChange" @click="openCatEdit(c)" />
                  <v-btn icon="mdi-delete" size="x-small" variant="text" color="error" :aria-label="`${t('common.delete')} ${c.name}`" :disabled="!canChange" @click="askDeleteCat(c.id)" />
                </td>
              </tr>
              <tr v-if="!categories.length && !loadError && !loading"><td colspan="3" class="text-center sct-muted">{{ t('settings.noCategories') }}</td></tr>
            </tbody>
          </v-table>
        </div>
      </v-window-item>

      <v-window-item value="tags">
        <div class="page-card">
          <div class="page-card-top">
            <span class="page-card-name">{{ t('assetDetail.tags') }}</span>
            <v-btn size="small" prepend-icon="mdi-plus" variant="tonal" color="primary" :disabled="!canChange" @click="openTagCreate">{{ t('settings.createTag') }}</v-btn>
          </div>
          <v-table density="compact" class="sct-table">
            <thead><tr><th>{{ t('common.name') }}</th><th class="sct-actions">{{ t('common.action') }}</th></tr></thead>
            <tbody>
              <tr v-for="tag in tags" :key="tag.id">
                <td>{{ tag.name }}</td>
                <td class="sct-actions">
                  <v-btn icon="mdi-pencil" size="x-small" variant="text" :aria-label="`${t('common.edit')} ${tag.name}`" :disabled="!canChange" @click="openTagEdit(tag)" />
                  <v-btn icon="mdi-delete" size="x-small" variant="text" color="error" :aria-label="`${t('common.delete')} ${tag.name}`" :disabled="!canChange" @click="askDeleteTag(tag.id)" />
                </td>
              </tr>
              <tr v-if="!tags.length && !loadError && !loading"><td colspan="2" class="text-center sct-muted">{{ t('settings.noTags') }}</td></tr>
            </tbody>
          </v-table>
        </div>
      </v-window-item>
      </v-window>
      </template>
    </div>

    <!-- Category Dialog -->
    <v-dialog v-model="catDialog" max-width="360" :persistent="mutating">
      <v-card>
        <v-card-title>{{ catEditId ? t('settings.editCategory') : t('settings.createCategory') }}</v-card-title>
        <v-card-text>
          <v-alert v-if="formError" type="error" variant="tonal" density="compact" class="sct-error mb-3">{{ formError }}</v-alert>
          <v-text-field v-model="catForm.name" :label="t('common.name')" :disabled="mutating" density="compact" hide-details class="mb-3" />
          <v-select v-model="catForm.mediaType" :items="mediaTypeItems" :disabled="mutating" item-title="title" item-value="value" :label="t('assetDetail.mediaType')" density="compact" hide-details />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" :disabled="mutating" @click="catDialog=false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" :disabled="!canChange" :loading="mutating" @click="save('category')">{{ t('common.save') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Tag Dialog -->
    <v-dialog v-model="tagDialog" max-width="360" :persistent="mutating">
      <v-card>
        <v-card-title>{{ tagEditId ? t('settings.editTag') : t('settings.createTag') }}</v-card-title>
        <v-card-text>
          <v-alert v-if="formError" type="error" variant="tonal" density="compact" class="sct-error mb-3">{{ formError }}</v-alert>
          <v-text-field v-model="tagForm.name" :label="t('common.name')" :disabled="mutating" density="compact" hide-details />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" :disabled="mutating" @click="tagDialog=false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" :disabled="!canChange" :loading="mutating" @click="save('tag')">{{ t('common.save') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm Delete -->
    <v-dialog v-model="confirmVisible" max-width="400" persistent>
      <v-card>
        <v-card-title>{{ t('dialog.confirmDelete') }}</v-card-title>
        <v-card-text>
          {{ confirmTargetType === 'category' ? t('settings.deleteCategoryConfirm') : t('settings.deleteTagConfirm') }}
          <v-alert v-if="deleteError" type="error" variant="tonal" density="compact" class="sct-error mt-3">{{ deleteError }}</v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" :disabled="mutating" @click="confirmVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" :disabled="!canChange" :loading="mutating" @click="doDelete">{{ t('common.delete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.sct-badge { font-size: 12px; padding: 2px 6px; border-radius: 4px; background: rgba(var(--v-theme-primary),.12); color: rgb(var(--v-theme-on-surface-variant)); }
.sct-muted {color:rgb(var(--v-theme-on-surface-variant));}
.sct-error :deep(.v-alert__content) {color:rgb(var(--v-theme-on-surface));}
.sct-table :deep(table) {table-layout:fixed;width:100%;}
.sct-table :deep(.v-table__wrapper th),.sct-table :deep(.v-table__wrapper td) {padding:8px;overflow-wrap:anywhere;}
.sct-type {width:72px;}
.sct-actions {width:80px;text-align:right;white-space:nowrap;}
@media(max-width:650px){.categories-tags-page .page-body{padding:16px;}.categories-tags-page .page-card{padding:12px;}}
</style>
