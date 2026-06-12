<script setup lang="ts">
/**
 * 资产编辑对话框 — 直接使用 useAssetEdit composable。
 * 与 TaskDetailView / AssetDetailView 共享同一份响应式状态。
 *
 * 注意：直接使用 useAssetEdit() 的 editDialog ref 控制 v-dialog 的开关，
 * 而不是用 defineModel / v-model，避免 Vue 组件实例上下文冲突导致
 * "Cannot read properties of null (reading 'emitsOptions')" 崩溃。
 */
import { useAssetEdit } from '@/composables/useAssetEdit'
import { useI18n } from 'vue-i18n'
import { mediaTypeOptions } from '@/constants/media'
import { computed } from 'vue'

const { t } = useI18n()

const mediaTypeItems = computed(() => mediaTypeOptions())

const {
  editDialog, editForm, editSaving,
  editTags, editCategories, editAuthors, editTranslators, editExternalIds,
  authorSearch, translatorSearch, editLocked, externalIdSources,
  allLanguages, allTags, allCategories, creatorNameItems,
  addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
} = useAssetEdit()

const emit = defineEmits<{ save: [] }>()

/** 是否显示扩展字段（originalTitle、tagline、publishYear），AssetDetailView 需要这些 */
const props = defineProps<{ showExtendedFields?: boolean }>()
</script>

<template>
  <v-dialog v-model="editDialog" max-width="800" scrollable>
    <v-card>
      <v-card-title>{{ t('assetDetail.editAsset') }}</v-card-title>
      <v-card-text class="edit-body">
        <!-- Row 1: title + subtitle -->
        <v-row dense class="mt-2"><v-col cols="8"><v-text-field v-model="editForm.title" :label="t('assetDetail.title')" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('title')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('title')" /></template></v-text-field></v-col><v-col cols="4"><v-text-field v-model="editForm.subtitle" :label="t('taskDetail.subtitle') " density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('subtitle')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('subtitle')" /></template></v-text-field></v-col></v-row>
        <!-- Row 1b: originalTitle + tagline + publishYear (extended fields, only for AssetDetailView) -->
        <v-row dense class="mt-4" v-if="props.showExtendedFields"><v-col cols="6"><v-text-field v-model="editForm.originalTitle" :label="t('assetDetail.originalTitle')" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('originalTitle')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('originalTitle')" /></template></v-text-field></v-col><v-col cols="4"><v-text-field v-model="editForm.tagline" :label="t('assetEdit.tagline') " density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('tagline')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('tagline')" /></template></v-text-field></v-col><v-col cols="2"><v-text-field v-model.number="editForm.publishYear" :label="t('assetEdit.publishYear') " type="number" density="compact" hide-details /></v-col></v-row>
        <!-- Row 2: authors + translators -->
        <v-row dense class="mt-4"><v-col cols="6"><v-combobox v-model="editAuthors" v-model:search="authorSearch" :items="creatorNameItems" :label="t('assetDetail.creators') " chips multiple closable-chips density="compact" hide-details @keydown.enter.prevent="addAuthorFromSearch"><template #append-inner><v-icon :icon="editLocked.has('authors')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('authors')" /></template></v-combobox></v-col><v-col cols="6"><v-combobox v-model="editTranslators" v-model:search="translatorSearch" :items="creatorNameItems" :label="t('assetEdit.translators') " chips multiple closable-chips density="compact" hide-details @keydown.enter.prevent="addTranslatorFromSearch"><template #append-inner><v-icon :icon="editLocked.has('translators')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('translators')" /></template></v-combobox></v-col></v-row>
        <!-- Row 3: publishedDate + language + publisher -->
        <v-row dense class="mt-4"><v-col cols="4"><v-text-field v-model="editForm.publishedDate" :label="t('assetEdit.publishDateMonth') " type="month" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('publishedDate')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('publishedDate')" /></template></v-text-field></v-col><v-col cols="4"><v-select v-model="editForm.language" :items="allLanguages" item-title="name" item-value="code" :label="t('assetDetail.language')" density="compact" hide-details clearable><template #append-inner><v-icon :icon="editLocked.has('language')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('language')" /></template></v-select></v-col><v-col cols="4"><v-text-field v-model="editForm.publisher" :label="t('assetDetail.publisher')" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('publisher')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('publisher')" /></template></v-text-field></v-col></v-row>
        <!-- Row 3b: mediaType -->
        <v-row dense class="mt-4"><v-col cols="6"><v-select v-model="editForm.mediaType" :items="mediaTypeItems" :label="t('assetDetail.mediaType')" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('mediaType')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('mediaType')" /></template></v-select></v-col></v-row>
        <!-- Row 4: pages + wordCount + chapterCount -->
        <v-row dense class="mt-4"><v-col cols="4"><v-text-field v-model.number="editForm.pages" :label="t('assetDetail.pageCount')" type="number" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('pages')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('pages')" /></template></v-text-field></v-col><v-col cols="4"><v-text-field v-model.number="editForm.wordCount" :label="t('taskDetail.wordCount') " type="number" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('wordCount')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('wordCount')" /></template></v-text-field></v-col><v-col cols="4"><v-text-field v-model.number="editForm.chapterCount" :label="t('taskDetail.chapterCount') " type="number" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('chapterCount')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('chapterCount')" /></template></v-text-field></v-col></v-row>
        <!-- Row 5: completionStatus + rating -->
        <v-row dense class="mt-4"><v-col cols="6"><v-select v-model="editForm.completionStatus" :items="[{title:t('assetDetail.ongoing'),value:'ongoing'},{title:t('assetDetail.completed'),value:'completed'}]" :label="t('assetDetail.completionStatus')" density="compact" hide-details clearable><template #append-inner><v-icon :icon="editLocked.has('completionStatus')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('completionStatus')" /></template></v-select></v-col><v-col cols="6"><v-text-field v-model.number="editForm.rating" :label="t('assetDetail.rating')" type="number" min="0" max="10" step="0.1" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('rating')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('rating')" /></template></v-text-field></v-col></v-row>
        <!-- Row 6: External IDs -->
        <div class="mt-4">
          <div class="text-caption text-disabled mb-1">{{ t('assetEdit.externalIds') }}</div>
          <div v-for="(ext, i) in editExternalIds" :key="i" class="d-flex gap-2 mb-2">
            <v-select v-model="ext.source" :items="externalIdSources" :label="t('assetDetail.source')" density="compact" hide-details style="max-width:120px" />
            <v-text-field v-model="ext.identifier" label="ID" density="compact" hide-details />
            <v-btn icon="mdi-close" size="x-small" variant="text" color="error" @click="removeExternalId(i)" />
          </div>
          <v-btn size="x-small" variant="tonal" prepend-icon="mdi-plus" @click="addExternalId">{{ t('assetEdit.add') }}</v-btn>
        </div>
        <!-- Row 8: seriesName + seriesNumber + totalBooks -->
        <v-row dense class="mt-4"><v-col cols="5"><v-text-field v-model="editForm.seriesName" :label="t('taskDetail.series') " density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('seriesName')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('seriesName')" /></template></v-text-field></v-col><v-col cols="3"><v-text-field v-model.number="editForm.seriesNumber" :label="t('assetEdit.volumeNumber') " type="number" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('seriesNumber')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('seriesNumber')" /></template></v-text-field></v-col><v-col cols="4"><v-text-field v-model.number="editForm.totalBooks" :label="t('taskDetail.totalBooks') " type="number" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('totalBooks')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('totalBooks')" /></template></v-text-field></v-col></v-row>
        <!-- Row 9: coverUrl + summary -->
        <v-row dense class="mt-4"><v-col cols="12"><v-text-field v-model="editForm.coverUrl" :label="t('assetEdit.coverUrl') " density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('coverUrl')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('coverUrl')" /></template></v-text-field></v-col></v-row>
        <v-row dense class="mt-4"><v-col cols="12"><v-textarea v-model="editForm.summary" :label="t('assetDetail.description')" rows="3" density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('summary')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('summary')" /></template></v-textarea></v-col></v-row>
        <!-- Tags -->
        <div class="mt-4"><v-combobox v-model="editTags" :items="allTags.map((x:any)=>x.name)" :label="t('assetDetail.tags')" chips multiple closable-chips density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('tags')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('tags')" /></template></v-combobox></div>
        <!-- Categories -->
        <div class="mt-4"><v-combobox v-model="editCategories" :items="allCategories.map((x:any)=>x.name)" :label="t('assetDetail.category')" chips multiple closable-chips density="compact" hide-details><template #append-inner><v-icon :icon="editLocked.has('categories')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" @click.stop="toggleLock('categories')" /></template></v-combobox></div>
      </v-card-text>
      <v-card-actions class="mt-2">
        <v-spacer />
        <v-btn variant="text" @click="editDialog = false">{{ t('common.cancel') }}</v-btn>
        <v-btn color="primary" @click="emit('save')" :loading="editSaving">{{ t('common.save') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.edit-body { max-height: 60vh; overflow-y: auto; }
.lock-icon { cursor: pointer; opacity: .4; transition: opacity .15s; }
.lock-icon:hover { opacity: 1; }
</style>
