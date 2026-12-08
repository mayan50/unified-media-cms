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
import { computed,ref,watch } from 'vue'
import {isSerialPlatform} from '@/utils/bookSourcePresentation'

const { t,locale } = useI18n()

const mediaTypeItems = computed(() => mediaTypeOptions())
const lockFieldNames: Record<string,string> = {
 title:'assetDetail.title',subtitle:'taskDetail.subtitle',aliases:'assetDetail.aliases',originalTitle:'assetDetail.originalTitle',tagline:'assetEdit.tagline',
 authors:'assetDetail.creators',translators:'assetEdit.translators',publishedDate:'assetEdit.publishDateMonth',language:'assetDetail.language',
 mediaType:'assetDetail.mediaType',pages:'assetDetail.pageCount',wordCount:'taskDetail.wordCount',chapterCount:'taskDetail.chapterCount',
 completionStatus:'assetDetail.completionStatus',rating:'assetDetail.rating',summary:'assetDetail.description',tags:'assetDetail.tags',categories:'assetDetail.category',
 publisher:'assetDetail.publisher',seriesName:'taskDetail.series',seriesNumber:'assetEdit.volumeNumber',totalBooks:'taskDetail.totalBooks',
}
function lockLabel(field:string) {
 return t(editLocked.value.has(field)?'assetEdit.unlockField':'assetEdit.lockField',{field:t(lockFieldNames[field]||field)})
}

const {
  editDialog, editForm, editSaving,
  editError, editNeedsReload, editMediaTypeImmutable, editDisplayNote, editContentVersionId,
  editTags, editCategories, editAuthors, editTranslators, editExternalIds,
  authorSearch, translatorSearch, editLocked, externalIdSources,
  allLanguages, allTags, allCategories, creatorNameItems,
  addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
  editAutomationLocked,
  loadExternalSources, externalSourcesLoading, externalSourcesFailed,
} = useAssetEdit()

// RF-4：对话框标题明确编辑对象（作品资料／选用版本资料），让用户知道编辑的是哪份资料
const editScopeLabel = computed(() => editContentVersionId.value
  ? t('assetEdit.editingScopeVersion') : t('assetEdit.editingScopeWork'))

const emit = defineEmits<{ save: []; reload: [] }>()

/** 是否显示扩展字段（originalTitle、tagline、publishYear），AssetDetailView 需要这些 */
const props = defineProps<{ showExtendedFields?: boolean }>()
const showProtection=ref(false)
watch(editDialog,()=>{showProtection.value=false})
const serialPlatform=computed(()=>editForm.value.mediaType==='BOOK'&&isSerialPlatform(editForm.value.publisher,editExternalIds.value))
const publisherLabel=computed(()=>t(serialPlatform.value?'assetDetail.serialPlatform':'assetDetail.publisher'))
const languageItems=computed(()=>{
 const names=new Map(allLanguages.value.map(item=>[item.code,item.name]))
 if(editForm.value.language&&!names.has(editForm.value.language)){try{names.set(editForm.value.language,new Intl.DisplayNames([locale.value],{type:'language'}).of(editForm.value.language)||editForm.value.language)}catch{names.set(editForm.value.language,editForm.value.language)}}
 return [...names].map(([code,name])=>({code,name}))
})
</script>

<template>
  <v-dialog v-model="editDialog" max-width="960" scrollable>
    <v-card class="asset-edit-card">
      <v-card-title>{{ editScopeLabel }}</v-card-title>
      <v-card-text class="edit-body" :class="{'show-protection':showProtection}">
        <!-- RF-4：页面展示值来自资料库整理补充时，明确告知编辑的是拥有者资料、展示仍以整理资料优先 -->
        <v-alert v-if="editDisplayNote.length" type="info" variant="tonal" density="compact" class="mb-4" data-testid="asset-edit-display-note">
          {{ t('assetEdit.groupDisplayAlert', { fields: editDisplayNote.join('、') }) }}
        </v-alert>
        <v-alert v-if="editError" type="warning" variant="tonal" class="mb-4">
          {{ editError }}
          <div v-if="editNeedsReload" class="mt-2"><v-btn size="small" variant="text" :disabled="editSaving" @click="emit('reload')">{{ t('assetEdit.reload') }}</v-btn></div>
        </v-alert>
        <!-- Row 1: title + subtitle -->
        <h3 class="edit-section-title">{{ t('assetDetail.basicInfo') }}</h3>
        <v-row dense class="mt-2"><v-col cols="12" sm="6"><v-text-field v-model="editForm.title" :label="t('assetDetail.title')" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('title')" :title="lockLabel('title')" :aria-pressed="editLocked.has('title')" @click.stop="toggleLock('title')"><v-icon :icon="editLocked.has('title')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="6"><v-text-field v-model="editForm.subtitle" :label="t('taskDetail.subtitle') " density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('subtitle')" :title="lockLabel('subtitle')" :aria-pressed="editLocked.has('subtitle')" @click.stop="toggleLock('subtitle')"><v-icon :icon="editLocked.has('subtitle')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col></v-row>
        <v-combobox v-if="props.showExtendedFields" v-model="editForm.aliases" :label="t('assetDetail.aliases')" multiple chips closable-chips density="compact" hide-details class="mt-3">
          <template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('aliases')" :aria-pressed="editLocked.has('aliases')" @click.stop="toggleLock('aliases')"><v-icon :icon="editLocked.has('aliases')?'mdi-lock':'mdi-lock-open-variant'" size="16" /></button></template>
        </v-combobox>
        <!-- Row 1b: originalTitle + tagline + publishYear (extended fields, only for AssetDetailView) -->
        <v-row dense class="mt-4" v-if="props.showExtendedFields"><v-col cols="12" sm="6"><v-text-field v-model="editForm.originalTitle" :label="t('assetDetail.originalTitle')" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('originalTitle')" :title="lockLabel('originalTitle')" :aria-pressed="editLocked.has('originalTitle')" @click.stop="toggleLock('originalTitle')"><v-icon :icon="editLocked.has('originalTitle')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="6"><v-text-field v-model="editForm.tagline" :label="t('assetEdit.tagline') " density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('tagline')" :title="lockLabel('tagline')" :aria-pressed="editLocked.has('tagline')" @click.stop="toggleLock('tagline')"><v-icon :icon="editLocked.has('tagline')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col></v-row>
        <!-- Row 2: authors + translators -->
        <v-row dense class="mt-4"><v-col cols="12" sm="6"><v-combobox v-model="editAuthors" v-model:search="authorSearch" :items="creatorNameItems" :label="t('assetDetail.creators') " chips multiple closable-chips density="comfortable" hide-details @keydown.enter.prevent="addAuthorFromSearch"><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('authors')" :title="lockLabel('authors')" :aria-pressed="editLocked.has('authors')" @click.stop="toggleLock('authors')"><v-icon :icon="editLocked.has('authors')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-combobox></v-col><v-col cols="12" sm="6"><v-combobox v-model="editTranslators" v-model:search="translatorSearch" :items="creatorNameItems" :label="t('assetEdit.translators') " chips multiple closable-chips density="comfortable" hide-details @keydown.enter.prevent="addTranslatorFromSearch"><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('translators')" :title="lockLabel('translators')" :aria-pressed="editLocked.has('translators')" @click.stop="toggleLock('translators')"><v-icon :icon="editLocked.has('translators')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-combobox></v-col></v-row>
        <v-row dense class="mt-4"><v-col cols="12"><v-textarea v-model="editForm.summary" :label="t('assetDetail.description')" rows="3" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('summary')" :title="lockLabel('summary')" :aria-pressed="editLocked.has('summary')" @click.stop="toggleLock('summary')"><v-icon :icon="editLocked.has('summary')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-textarea></v-col></v-row>
        <!-- Tags -->
        <div class="mt-4"><v-combobox v-model="editTags" :items="allTags.map((x:any)=>x.name)" :label="t('assetDetail.tags')" chips multiple closable-chips density="compact" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('tags')" :title="lockLabel('tags')" :aria-pressed="editLocked.has('tags')" @click.stop="toggleLock('tags')"><v-icon :icon="editLocked.has('tags')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-combobox></div>
        <!-- Categories -->
        <div class="mt-4"><v-combobox v-model="editCategories" :items="allCategories.map((x:any)=>x.name)" :label="t('assetDetail.category')" chips multiple closable-chips density="compact" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('categories')" :title="lockLabel('categories')" :aria-pressed="editLocked.has('categories')" @click.stop="toggleLock('categories')"><v-icon :icon="editLocked.has('categories')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-combobox></div>
        <!-- Row 3: publishedDate + language + publisher -->
        <h3 class="edit-section-title edit-section-divider">{{ t(serialPlatform?'assetDetail.serialInfo':'assetDetail.publishSpecs') }}</h3>
        <v-row dense class="mt-4"><v-col cols="12" sm="6"><v-text-field v-model="editForm.publishedDate" :label="t(serialPlatform?'assetEdit.firstPublishedMonth':'assetEdit.publishDateMonth')" type="month" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('publishedDate')" :title="lockLabel('publishedDate')" :aria-pressed="editLocked.has('publishedDate')" @click.stop="toggleLock('publishedDate')"><v-icon :icon="editLocked.has('publishedDate')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="6"><v-select v-model="editForm.language" :items="languageItems" item-title="name" item-value="code" :label="t('assetDetail.language')" density="comfortable" hide-details clearable><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('language')" :title="lockLabel('language')" :aria-pressed="editLocked.has('language')" @click.stop="toggleLock('language')"><v-icon :icon="editLocked.has('language')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-select></v-col><v-col cols="12" sm="6"><v-text-field v-model="editForm.publisher" :label="publisherLabel" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('publisher')" :title="lockLabel('publisher')" :aria-pressed="editLocked.has('publisher')" @click.stop="toggleLock('publisher')"><v-icon :icon="editLocked.has('publisher')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="6" v-if="props.showExtendedFields"><v-text-field v-model.number="editForm.publishYear" :label="t(serialPlatform?'assetEdit.firstPublishedYear':'assetEdit.publishYear')" type="number" density="comfortable" hide-details /></v-col></v-row>
        <!-- Row 3b: mediaType -->
        <v-row v-if="!editMediaTypeImmutable&&editForm.mediaType!=='BOOK'" dense class="mt-4"><v-col cols="12" sm="6"><v-select v-model="editForm.mediaType" :items="mediaTypeItems" :label="t('assetDetail.mediaType')" :disabled="editMediaTypeImmutable" density="compact" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('mediaType')" :title="lockLabel('mediaType')" :aria-pressed="editLocked.has('mediaType')" @click.stop="toggleLock('mediaType')"><v-icon :icon="editLocked.has('mediaType')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-select></v-col></v-row>
        <!-- Row 4: pages + wordCount + chapterCount -->
        <v-row dense class="mt-4"><v-col v-if="!serialPlatform" cols="12" sm="4"><v-text-field v-model.number="editForm.pages" :label="t('assetDetail.pageCount')" type="number" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('pages')" :title="lockLabel('pages')" :aria-pressed="editLocked.has('pages')" @click.stop="toggleLock('pages')"><v-icon :icon="editLocked.has('pages')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="4"><v-text-field v-model.number="editForm.wordCount" :label="t('taskDetail.wordCount') " type="number" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('wordCount')" :title="lockLabel('wordCount')" :aria-pressed="editLocked.has('wordCount')" @click.stop="toggleLock('wordCount')"><v-icon :icon="editLocked.has('wordCount')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="4"><v-text-field v-model.number="editForm.chapterCount" :label="t('taskDetail.chapterCount') " type="number" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('chapterCount')" :title="lockLabel('chapterCount')" :aria-pressed="editLocked.has('chapterCount')" @click.stop="toggleLock('chapterCount')"><v-icon :icon="editLocked.has('chapterCount')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col></v-row>
        <!-- Row 5: completionStatus + rating -->
        <v-row dense class="mt-4"><v-col v-if="serialPlatform" cols="12" sm="6"><v-select v-model="editForm.completionStatus" :items="[{title:t('assetDetail.ongoing'),value:'ongoing'},{title:t('assetDetail.completed'),value:'completed'}]" :label="t('assetDetail.completionStatus')" density="comfortable" hide-details clearable><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('completionStatus')" :title="lockLabel('completionStatus')" :aria-pressed="editLocked.has('completionStatus')" @click.stop="toggleLock('completionStatus')"><v-icon :icon="editLocked.has('completionStatus')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-select></v-col><v-col cols="12" sm="6"><v-text-field v-model.number="editForm.rating" :label="t('assetDetail.rating')" type="number" min="0" max="10" step="0.1" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('rating')" :title="lockLabel('rating')" :aria-pressed="editLocked.has('rating')" @click.stop="toggleLock('rating')"><v-icon :icon="editLocked.has('rating')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col></v-row>
        <!-- Row 6: External IDs -->
        <div class="edit-section-divider">
          <h3 class="edit-section-title">{{ t('assetEdit.externalIds') }}</h3>
          <v-alert v-if="externalSourcesFailed" type="warning" variant="tonal" class="mb-4" density="compact">
            {{ t('assetEdit.sourcesLoadFailed') }}
            <v-btn variant="text" size="small" @click="loadExternalSources">{{ t('common.retry') }}</v-btn>
          </v-alert>
          <div v-for="(ext, i) in editExternalIds" :key="i" class="external-id-row">
            <v-select v-model="ext.source" :items="externalIdSources" :loading="externalSourcesLoading" item-title="title" item-value="value" :label="t('assetDetail.source')" density="comfortable" hide-details class="external-id-source" />
            <v-text-field v-model="ext.identifier" label="ID" density="comfortable" hide-details />
            <v-btn icon="mdi-close" size="x-small" variant="text" color="error" :aria-label="t('common.delete')+' '+t('assetEdit.externalIds')+' '+(ext.identifier||i+1)" @click="removeExternalId(i)" />
          </div>
          <v-btn size="x-small" variant="tonal" prepend-icon="mdi-plus" @click="addExternalId">{{ t('assetEdit.add') }}</v-btn>
        </div>
        <!-- Row 8: seriesName + seriesNumber + totalBooks -->
        <h3 class="edit-section-title edit-section-divider">{{ t('assetDetail.seriesInfo') }}</h3>
        <v-row dense class="mt-4"><v-col cols="12" sm="5"><v-text-field v-model="editForm.seriesName" :label="t('taskDetail.series') " density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('seriesName')" :title="lockLabel('seriesName')" :aria-pressed="editLocked.has('seriesName')" @click.stop="toggleLock('seriesName')"><v-icon :icon="editLocked.has('seriesName')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="3"><v-text-field v-model.number="editForm.seriesNumber" :label="t('assetEdit.volumeNumber') " type="number" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('seriesNumber')" :title="lockLabel('seriesNumber')" :aria-pressed="editLocked.has('seriesNumber')" @click.stop="toggleLock('seriesNumber')"><v-icon :icon="editLocked.has('seriesNumber')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col><v-col cols="12" sm="4"><v-text-field v-model.number="editForm.totalBooks" :label="t('taskDetail.totalBooks') " type="number" density="comfortable" hide-details><template #append-inner><button type="button" class="field-lock-button" :aria-label="lockLabel('totalBooks')" :title="lockLabel('totalBooks')" :aria-pressed="editLocked.has('totalBooks')" @click.stop="toggleLock('totalBooks')"><v-icon :icon="editLocked.has('totalBooks')?'mdi-lock':'mdi-lock-open-variant'" size="16" class="lock-icon" /></button></template></v-text-field></v-col></v-row>
      <details class="edit-section-divider" :open="showProtection" @toggle="showProtection=($event.target as HTMLDetailsElement).open">
        <summary>{{t('assetEdit.automaticUpdates')}}</summary>
        <p class="text-caption text-medium-emphasis mt-3">{{t('assetEdit.automaticUpdatesHint')}}</p>
        <!-- Covers are managed images, not a second editable URL authority. -->
        <v-switch v-if="showProtection" :model-value="editLocked.has('coverUrl')" :label="t('assetEdit.protectCover')" color="primary" density="compact" hide-details class="mt-4"
          @update:model-value="value => { if (Boolean(value) !== editLocked.has('coverUrl')) toggleLock('coverUrl') }" />
      <div v-if="showProtection" class="protection-settings" data-test="automation-lock-row">
        <v-switch
          v-model="editAutomationLocked"
          :label="t('assetDetail.automationLockLabel')"
          color="primary"
          density="compact"
          hide-details
        />
        <p class="text-caption text-medium-emphasis">{{ t('assetDetail.automationLockHint') }}</p>
      </div>
      </details>
      </v-card-text>
      <v-card-actions class="mt-2">
        <v-spacer />
        <v-btn variant="text" @click="editDialog = false">{{ t('common.cancel') }}</v-btn>
        <v-btn color="primary" @click="emit('save')" :loading="editSaving" :disabled="editNeedsReload || !editForm.title?.trim()">{{ t('common.save') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.asset-edit-card{border-radius:16px!important}.asset-edit-card :deep(.v-card-title){font-size:21px;padding:24px 32px 16px}.edit-body { max-height: 68vh; overflow-y: auto;padding:0 32px 28px!important }
.edit-tools{display:flex;justify-content:flex-end;padding:0 0 8px}
.edit-section-title{font-size:14px;font-weight:600;line-height:24px;color:rgb(var(--v-theme-on-surface));margin:8px 0 12px}
.edit-section-divider{margin-top:24px;padding-top:20px;border-top:1px solid rgb(var(--v-theme-border-color))}
.edit-body :deep(.v-row > [class*="v-col"]){padding:14px 10px}.edit-body :deep(.v-row){margin:0 -10px!important}.edit-body :deep(.v-field){border-radius:8px}.edit-body :deep(.v-field__input){font-size:14px}
.edit-body:not(.show-protection) .field-lock-button{display:none}.protection-settings{margin-top:20px;padding:16px;background:rgb(var(--v-theme-surface-variant));border-radius:10px}
.external-id-row{display:flex;align-items:center;gap:16px;margin:20px 0}.external-id-row>.external-id-source{flex:0 0 220px;min-width:0}.external-id-row>.v-text-field:not(.external-id-source){flex:1;min-width:0}.asset-edit-card :deep(.v-card-actions){padding:16px 32px;border-top:1px solid rgb(var(--v-theme-border-color))}
@media(max-width:600px){.external-id-row{flex-wrap:wrap;row-gap:24px}.external-id-row>.external-id-source{flex:1 1 100%}.edit-body{padding:0 20px 24px!important}.asset-edit-card :deep(.v-card-title){padding:20px}}
.lock-icon { cursor: pointer; opacity: .65; transition: opacity .15s; }
.field-lock-button{display:inline-flex;align-items:center;justify-content:center;min-width:28px;min-height:28px;border:0;background:transparent;color:inherit;border-radius:4px}
.field-lock-button:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px}
.lock-icon:hover { opacity: 1; }
</style>
