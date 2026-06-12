<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { getCategories, getTags, createCategory, updateCategory, deleteCategory, createTag, updateTag, deleteTag } from '../../api/endpoints'
import { MediaType, mediaTypeOptions } from '@/constants/media'
import { useToast } from '../../composables/useToast'
import { computed } from 'vue'
import type { Category, Tag } from '../../api/types'

const { t } = useI18n()
const { toast } = useToast()

const categories = ref<Category[]>([])
const tags = ref<Tag[]>([])
const loading = ref(true)

// Category form
const catDialog = ref(false)
const catEditId = ref<string | null>(null)
const catForm = ref({ name: '', mediaType: MediaType.BOOK })
const mediaTypeItems = computed(() => mediaTypeOptions())

// Tag form
const tagDialog = ref(false)
const tagEditId = ref<string | null>(null)
const tagForm = ref({ name: '' })

// Confirm delete dialog
const confirmVisible = ref(false)
const confirmTargetId = ref('')
const confirmTargetType = ref<'category' | 'tag'>('category')

async function load() {
  try {
    const [c, tg] = await Promise.all([getCategories(), getTags()])
    categories.value = c.data || []
    tags.value = tg.data || []
  } finally { loading.value = false }
}
onMounted(load)

// Category CRUD
function openCatCreate() { catEditId.value = null; catForm.value = { name: '', mediaType: MediaType.BOOK }; catDialog.value = true }
function openCatEdit(c: Category) { catEditId.value = c.id; catForm.value = { name: c.name, mediaType: c.mediaType || MediaType.BOOK }; catDialog.value = true }
async function saveCat() {
  try {
    if (catEditId.value) { await updateCategory(catEditId.value, catForm.value); toast.success(t('toast.updated')) }
    else { await createCategory(catForm.value); toast.success(t('toast.created')) }
    catDialog.value = false; load()
  } catch { toast.error(t('toast.saveFailed')) }
}
function askDeleteCat(id: string) {
  confirmTargetId.value = id
  confirmTargetType.value = 'category'
  confirmVisible.value = true
}

// Tag CRUD
function openTagCreate() { tagEditId.value = null; tagForm.value = { name: '' }; tagDialog.value = true }
function openTagEdit(tg: Tag) { tagEditId.value = tg.id; tagForm.value = { name: tg.name }; tagDialog.value = true }
async function saveTag() {
  try {
    if (tagEditId.value) { await updateTag(tagEditId.value, tagForm.value); toast.success(t('toast.updated')) }
    else { await createTag(tagForm.value); toast.success(t('toast.created')) }
    tagDialog.value = false; load()
  } catch { toast.error(t('toast.saveFailed')) }
}
function askDeleteTag(id: string) {
  confirmTargetId.value = id
  confirmTargetType.value = 'tag'
  confirmVisible.value = true
}

async function doDelete() {
  try {
    if (confirmTargetType.value === 'category') {
      await deleteCategory(confirmTargetId.value)
    } else {
      await deleteTag(confirmTargetId.value)
    }
    toast.success(t('toast.deleted'))
    load()
  } catch {
    toast.error(t('toast.deleteFailed'))
  }
  confirmVisible.value = false
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar"><h3>{{ t('settings.categoriesAndTags') }}</h3></div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <div v-if="!loading" class="page-body">
      <v-row>
      <!-- Categories -->
      <v-col cols="6">
        <div class="page-card">
          <div class="page-card-top">
            <span class="page-card-name">{{ t('assetDetail.category') }}</span>
            <v-btn size="small" prepend-icon="mdi-plus" variant="tonal" color="primary" @click="openCatCreate">{{ t('common.create') }}</v-btn>
          </div>
          <v-table density="compact">
            <thead><tr><th>{{ t('common.name') }}</th><th>{{ t('assetDetail.mediaType') }}</th><th class="text-right">{{ t('common.action') }}</th></tr></thead>
            <tbody>
              <tr v-for="c in categories" :key="c.id">
                <td>{{ c.name }}</td>
                <td><span class="sct-badge">{{ c.mediaType || '-' }}</span></td>
                <td class="text-right">
                  <v-btn icon="mdi-pencil" size="x-small" variant="plain" @click="openCatEdit(c)" />
                  <v-btn icon="mdi-delete" size="x-small" variant="plain" color="error" @click="askDeleteCat(c.id)" />
                </td>
              </tr>
              <tr v-if="!categories.length"><td colspan="3" class="text-center text-disabled">{{ t('settings.noCategories') }}</td></tr>
            </tbody>
          </v-table>
        </div>
      </v-col>

      <!-- Tags -->
      <v-col cols="6">
        <div class="page-card">
          <div class="page-card-top">
            <span class="page-card-name">{{ t('assetDetail.tags') }}</span>
            <v-btn size="small" prepend-icon="mdi-plus" variant="tonal" color="primary" @click="openTagCreate">{{ t('common.create') }}</v-btn>
          </div>
          <v-table density="compact">
            <thead><tr><th>{{ t('common.name') }}</th><th class="text-right">{{ t('common.action') }}</th></tr></thead>
            <tbody>
              <tr v-for="t in tags" :key="t.id">
                <td>{{ t.name }}</td>
                <td class="text-right">
                  <v-btn icon="mdi-pencil" size="x-small" variant="plain" @click="openTagEdit(t)" />
                  <v-btn icon="mdi-delete" size="x-small" variant="plain" color="error" @click="askDeleteTag(t.id)" />
                </td>
              </tr>
              <tr v-if="!tags.length"><td colspan="2" class="text-center text-disabled">{{ t('settings.noTags') }}</td></tr>
            </tbody>
          </v-table>
        </div>
      </v-col>
    </v-row>
    </div>

    <!-- Category Dialog -->
    <v-dialog v-model="catDialog" max-width="360">
      <v-card>
        <v-card-title>{{ catEditId ? t('settings.editCategory') : t('settings.createCategory') }}</v-card-title>
        <v-card-text>
          <v-text-field v-model="catForm.name" :label="t('common.name')" density="compact" hide-details class="mb-3" />
          <v-select v-model="catForm.mediaType" :items="mediaTypeItems" :label="t('assetDetail.mediaType')" density="compact" hide-details />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="catDialog=false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="saveCat">{{ t('common.save') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Tag Dialog -->
    <v-dialog v-model="tagDialog" max-width="360">
      <v-card>
        <v-card-title>{{ tagEditId ? t('settings.editTag') : t('settings.createTag') }}</v-card-title>
        <v-card-text>
          <v-text-field v-model="tagForm.name" :label="t('common.name')" density="compact" hide-details />
        </v-card-text>
        <v-card-actions><v-spacer /><v-btn variant="text" @click="tagDialog=false">{{ t('common.cancel') }}</v-btn><v-btn color="primary" @click="saveTag">{{ t('common.save') }}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm Delete -->
    <v-dialog v-model="confirmVisible" max-width="400" persistent>
      <v-card>
        <v-card-title>{{ t('dialog.confirmDelete') }}</v-card-title>
        <v-card-text>
          {{ confirmTargetType === 'category' ? t('settings.deleteCategoryConfirm') : t('settings.deleteTagConfirm') }}
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" @click="doDelete">{{ t('common.delete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.sct-badge { font-size: 10px; font-weight: 600; padding: 1px 6px; border-radius: 3px; background: rgba(124,92,252,.12); color: rgb(var(--v-theme-primary)); }
</style>
