<script setup lang="ts">
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  getAttachments, uploadAttachment, setAttachmentPrimary,
  deleteAttachment, updateAttachment, getAttachmentRoles, getLanguages, previewAttachment
} from '@/api/endpoints'
import type { AssetAttachmentDTO, AttachmentRoleDTO } from '@/api/types'
import { useToast } from '@/composables/useToast'
import { AttachmentRole } from '@/constants/media'

const { t } = useI18n()

const { toast } = useToast()

const props = defineProps<{
  modelValue: boolean
  assetId: string
  mediaType?: string
  defaultTab?: string
  defaultRole?: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'refreshed'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

// ─── Data ───
const loading = ref(false)
const loadError=ref(false)
let loadGeneration=0
const attachments = ref<AssetAttachmentDTO[]>([])
const roles = ref<AttachmentRoleDTO[]>([])
const languages = ref<{ code: string; name: string; shortName?: string | null }[]>([])
const activeTab = ref('artwork')
const selectedArtworkRole = ref<string>(AttachmentRole.COVER)

// ─── Tab definitions (derived from backend roles) ───
const tabDefs = computed(() => {
  const tabs = [
    { key: 'artwork', label: computed(() => t('inspector.artwork')), icon: 'mdi-palette' },
    { key: 'subtitle_audio', label: computed(() => t('inspector.subtitleAudio')), icon: 'mdi-subtitles' },
    { key: 'docs_meta', label: computed(() => t('inspector.docsMeta')), icon: 'mdi-file-document' },
  ]
  return props.mediaType==='BOOK'?tabs.filter(tab=>tab.key!=='subtitle_audio'):tabs
})

// ─── Role groupings by tab ───
const artworkRoles = computed(() => roles.value.filter(r => r.tab === 'artwork'&&(props.mediaType!=='BOOK'||r.role==='COVER')))
const subtitleAudioRoles = computed(() => roles.value.filter(r => r.tab === 'subtitle_audio'))
const docsMetaRoles = computed(() => roles.value.filter(r => r.tab === 'docs_meta'))

// ─── Filtered attachments by tab/role ───
const artworkAttachments = computed(() =>
  attachments.value.filter(a => artworkRoles.value.some(r => r.role === a.attachmentRole))
)
const subtitleAudioAttachments = computed(() =>
  attachments.value.filter(a => subtitleAudioRoles.value.some(r => r.role === a.attachmentRole))
)
const docsMetaAttachments = computed(() =>
  attachments.value.filter(a => docsMetaRoles.value.some(r => r.role === a.attachmentRole))
)

const currentArtworkAttachments = computed(() =>
  artworkAttachments.value.filter(a => a.attachmentRole === selectedArtworkRole.value)
)

// ─── Fetch data ───
async function fetchData() {
  if (!props.assetId) return
  const owner=props.assetId,current=++loadGeneration
  loading.value = true
  loadError.value=false
  attachments.value=[];roles.value=[];languages.value=[]
  try {
    const [attachRes, rolesRes, langsRes] = await Promise.all([
      getAttachments(owner),
      getAttachmentRoles(),
      getLanguages()
    ])
    if(current!==loadGeneration||owner!==props.assetId||!visible.value)return
    if(!Array.isArray(attachRes.data)||!Array.isArray(rolesRes.data)||!Array.isArray(langsRes.data))throw new Error('Invalid attachment response')
    attachments.value = attachRes.data
    roles.value = rolesRes.data || []
    languages.value = (langsRes.data || []).map(l => ({
      code: l.code,
      name: l.name,
      shortName: l.shortName
    }))
  } catch {
    if(current===loadGeneration&&owner===props.assetId&&visible.value)loadError.value=true
  } finally {
    if(current===loadGeneration)loading.value = false
  }
}

// ─── Upload ───
const fileInput = ref<HTMLInputElement | null>(null)
const uploadingRole = ref<string | null>(null)
const uploadLanguage = ref<string | undefined>(undefined)

function triggerUpload(role: string) {
  uploadingRole.value = role
  fileInput.value?.click()
}

async function onFileSelected(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  if (!file || !uploadingRole.value) return
  ;(e.target as HTMLInputElement).value = ''

  try {
    const lang = (activeTab.value === 'subtitle_audio') ? uploadLanguage.value : undefined
    await uploadAttachment(props.assetId, file, uploadingRole.value, lang)
    toast.success(t('toast.uploadSuccess'))
    await fetchData()
    emit('refreshed')
  } catch (err: any) {
    toast.error(t('toast.uploadFailed') + ': ' + (err?.response?.data?.message || err.message))
  }
}

// ─── Set primary ───
async function handleSetPrimary(item: AssetAttachmentDTO) {
  try {
    await setAttachmentPrimary(item.id)
    toast.success(t('inspector.setAsPrimaryOk'))
    await fetchData()
    emit('refreshed')
  } catch (err: any) {
    toast.error(t('inspector.setPrimaryFailed') + ': ' + (err?.response?.data?.message || err.message))
  }
}

// ─── Delete ───
const deleteConfirm = ref(false)
const deleting=ref(false)
const deleteTarget = ref<AssetAttachmentDTO | null>(null)

function confirmDelete(item: AssetAttachmentDTO) {
  deleteTarget.value=item
  deleteConfirm.value=true
}

async function doDelete() {
  const target=deleteTarget.value,owner=props.assetId
  if(!target||deleting.value)return
  deleting.value=true
  try {
    await deleteAttachment(target.id)
    if(owner!==props.assetId||!visible.value)return
    deleteConfirm.value=false;deleteTarget.value=null
    toast.success(t('toast.deleted'))
    await fetchData()
    emit('refreshed')
  } catch {
    if(owner===props.assetId&&visible.value)toast.error(t('toast.deleteFailed'))
  } finally {deleting.value=false}
}

const previewOpen=ref(false),previewLoading=ref(false),previewError=ref(''),previewContent=ref('')
const previewTarget=ref<AssetAttachmentDTO|null>(null)
let previewGeneration=0
async function showPreview(item:AssetAttachmentDTO) {
  const current=++previewGeneration,owner=props.assetId
  previewTarget.value=item;previewOpen.value=true;previewLoading.value=true;previewContent.value='';previewError.value=''
  try {
    const response=await previewAttachment(item.id)
    if(current!==previewGeneration||owner!==props.assetId||!previewOpen.value||!visible.value)return
    previewContent.value=response.data.content
  } catch(error:unknown) {
    if(current===previewGeneration&&owner===props.assetId&&previewOpen.value&&visible.value){
      const message=(error as {response?:{data?:{message?:unknown}}}).response?.data?.message
      previewError.value=typeof message==='string'&&message.length<=200?message:t('inspector.previewFailed')
    }
  } finally {if(current===previewGeneration)previewLoading.value=false}
}
watch(previewOpen,open=>{if(!open)previewGeneration++})

// ─── Update language ───
async function handleLanguageChange(item: AssetAttachmentDTO, lang: string) {
  try {
    await updateAttachment(item.id, { language: lang })
    toast.success(t('inspector.languageUpdated'))
    await fetchData()
  } catch (err: any) {
    toast.error(t('toast.updateFailed') + ': ' + (err?.response?.data?.message || err.message))
  }
}

// ─── Helpers ───
function formatSize(bytes: number | null) {
  if (!bytes) return ''
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB'
}

function getRoleLabel(role: string) {
  return roles.value.find(r => r.role === role)?.label || role
}

function getRoleIcon(role: string) {
  return roles.value.find(r => r.role === role)?.icon || 'mdi-file'
}

function getFileExtension(fileName: string) {
  const dot = fileName.lastIndexOf('.')
  return dot >= 0 ? fileName.substring(dot + 1).toUpperCase() : ''
}

// ─── Init ───
watch(() => [props.modelValue,props.assetId] as const, ([v]) => {
  loadGeneration++;attachments.value=[];roles.value=[];languages.value=[];loadError.value=false;loading.value=false
  deleteConfirm.value=false;deleteTarget.value=null;uploadingRole.value=null
  previewGeneration++;previewOpen.value=false;previewTarget.value=null;previewContent.value='';previewError.value=''
  if (v) {
    fetchData()
    activeTab.value=props.defaultTab&&tabDefs.value.some(tab=>tab.key===props.defaultTab)?props.defaultTab:'artwork'
    selectedArtworkRole.value=props.mediaType==='BOOK'?'COVER':props.defaultRole??'COVER'
  }
})
onBeforeUnmount(()=>{loadGeneration++;previewGeneration++})
</script>

<template>
  <v-dialog v-model="visible" width="calc(100vw - 32px)" max-width="1080px" scrollable>
    <v-card class="inspector-card">
      <!-- Header -->
      <v-card-title class="inspector-header">
        <v-icon icon="mdi-package-variant-closed" size="22" class="mr-2 text-primary" />
        <span class="inspector-title">{{ t('assetDetail.materialManage') }}</span>
<v-chip v-if="!loading&&!loadError" size="small" variant="tonal" color="primary" class="ml-3">
          {{ attachments.length }} {{ t('inspector.materials') }}
        </v-chip>
        <v-spacer />
        <v-btn icon="mdi-close" variant="text" density="compact" :aria-label="t('common.close')" @click="visible = false" />
      </v-card-title>

      <v-divider />

      <v-alert v-if="loadError" type="error" variant="tonal" class="ma-4" role="alert">{{t('inspector.loadFailed')}}<v-btn variant="text" @click="fetchData">{{t('common.retry')}}</v-btn></v-alert>

      <!-- Body: Left tabs + Right content -->
      <div v-show="!loadError" class="inspector-body" :inert="loading">
        <v-progress-linear v-if="loading" indeterminate color="primary" class="inspector-loader" />

        <v-tabs v-model="activeTab" direction="vertical" color="primary" class="inspector-tabs">
          <v-tab v-for="tab in tabDefs" :key="tab.key" :value="tab.key" class="inspector-tab">
            <v-icon :icon="tab.icon" size="18" class="mr-2" />
            <span>{{ tab.label }}</span>
            <v-chip v-if="tab.key === 'artwork' && artworkAttachments.length" size="x-small" variant="tonal" color="primary" class="ml-2">
              {{ artworkAttachments.length }}
            </v-chip>
            <v-chip v-if="tab.key === 'subtitle_audio' && subtitleAudioAttachments.length" size="x-small" variant="tonal" color="primary" class="ml-2">
              {{ subtitleAudioAttachments.length }}
            </v-chip>
            <v-chip v-if="tab.key === 'docs_meta' && docsMetaAttachments.length" size="x-small" variant="tonal" color="primary" class="ml-2">
              {{ docsMetaAttachments.length }}
            </v-chip>
          </v-tab>
        </v-tabs>

        <v-window v-model="activeTab" class="inspector-window">

          <!-- ═══════ Tab 1: Artwork ═══════ -->
          <v-window-item value="artwork">
            <div class="tab-content-area">
              <!-- Sub-role selector -->
              <div class="sub-role-bar">
                <v-btn-toggle v-model="selectedArtworkRole" mandatory variant="outlined" density="compact" color="primary" divided>
                  <v-btn v-for="r in artworkRoles" :key="r.role" :value="r.role" size="small">
                    <v-icon :icon="r.icon" size="16" class="mr-1" />
                    {{ r.label }}
                    <span class="role-count">({{ attachments.filter(a => a.attachmentRole === r.role).length }})</span>
                  </v-btn>
                </v-btn-toggle>
                <v-btn variant="tonal" color="primary" prepend-icon="mdi-upload" @click="triggerUpload(selectedArtworkRole)">{{t('inspector.upload')}}{{getRoleLabel(selectedArtworkRole)}}</v-btn>
              </div>

              <!-- Gallery grid -->
              <div class="gallery-grid">
                <!-- Existing items -->
                <div v-for="item in currentArtworkAttachments" :key="item.id" class="gallery-item">
                  <div class="gallery-preview">
                    <img v-if="item.proxyUrl" :src="item.proxyUrl" :alt="item.fileName" referrerpolicy="no-referrer"
                         @error="($event.target as HTMLImageElement).removeAttribute('src')" />
                    <div v-if="item.isPrimary" class="primary-badge">{{ t('inspector.primary') }}</div>
                  </div>
                    <div class="gallery-item-actions">
                      <v-btn v-if="!item.isPrimary" size="small" variant="tonal" color="primary"
                             @click="handleSetPrimary(item)">{{ t('assetDetail.setAsPrimary') }}</v-btn>
                      <v-btn size="small" variant="tonal" color="error"
                             @click="confirmDelete(item)">{{ t('common.delete') }}</v-btn>
                    </div>
                  <div class="gallery-item-footer">
                    <span class="gallery-item-name">{{ item.fileName }}</span>
                    <span class="gallery-item-size">{{ formatSize(item.fileSize) }}</span>
                  </div>
                </div>
              </div>

              <div v-if="!currentArtworkAttachments.length && !loading" class="empty-hint">
                {{ t('inspector.noItemsForRole', { role: getRoleLabel(selectedArtworkRole) }) }}
              </div>
            </div>
          </v-window-item>

          <!-- ═══════ Tab 2: Subtitles & Audio ═══════ -->
          <v-window-item value="subtitle_audio">
            <div class="tab-content-area">
              <!-- Upload bar -->
              <div class="upload-bar">
                <v-select v-model="uploadLanguage" :items="languages" item-title="name" item-value="code"
                          :label="t('inspector.selectLanguageOptional')" density="compact" hide-details clearable
                          style="max-width: 200px" />
                <v-btn color="primary" variant="tonal" prepend-icon="mdi-upload"
                       @click="triggerUpload(AttachmentRole.SUBTITLE)">
                  {{ t('inspector.uploadSubtitleAudio') }}
                </v-btn>
              </div>

              <!-- List by role group -->
              <div v-for="r in subtitleAudioRoles" :key="r.role" class="role-group">
                <div class="role-group-header">
                  <v-icon :icon="r.icon" size="18" class="mr-2 text-amber" />
                  <span>{{ r.label }}</span>
                  <v-chip size="x-small" variant="tonal" class="ml-2">
                    {{ attachments.filter(a => a.attachmentRole === r.role).length }}
                  </v-chip>
                </div>

                <div v-for="item in attachments.filter(a => a.attachmentRole === r.role)" :key="item.id"
                     class="sub-audio-item">
                  <div class="sub-audio-left">
                    <v-chip size="small" variant="outlined" color="primary" class="ext-badge">
                      {{ getFileExtension(item.fileName) }}
                    </v-chip>
                    <span class="sub-audio-name">{{ item.fileName }}</span>
                    <span class="sub-audio-size">{{ formatSize(item.fileSize) }}</span>
                  </div>
                  <div class="sub-audio-right">
                    <v-select :model-value="item.language || ''"
                              :items="[{ code: '', name: t('inspector.notSet') }, ...languages]"
                              item-title="name" item-value="code"
                              density="compact" hide-details
:placeholder="t('assetDetail.language')"
                              style="max-width: 140px"
                              @update:model-value="(v: string) => handleLanguageChange(item, v)" />
                    <v-btn v-if="!item.isPrimary" size="small" variant="tonal" color="primary"
                           @click="handleSetPrimary(item)">{{ t('inspector.setAsDefault') }}</v-btn>
                    <v-chip v-else size="small" color="primary" variant="flat">{{ t('inspector.isDefault') }}</v-chip>
                    <v-btn size="small" variant="tonal" color="error" icon="mdi-delete" :aria-label="t('inspector.deleteNamed',{name:item.fileName})"
                           @click="confirmDelete(item)" />
                  </div>
                </div>

                <div v-if="!attachments.filter(a => a.attachmentRole === r.role).length" class="empty-hint-sm">
                  {{ t('inspector.noItemsForRole', { role: r.label }) }}
                </div>
              </div>
            </div>
          </v-window-item>

          <!-- ═══════ Tab 3: Docs & Meta ═══════ -->
          <v-window-item value="docs_meta">
            <div class="tab-content-area">
              <!-- Upload bar -->
              <div class="upload-bar">
                <v-btn color="primary" variant="tonal" prepend-icon="mdi-upload"
                       @click="triggerUpload('NFO_META')">
                  {{ t('inspector.uploadDoc') }}
                </v-btn>
              </div>

              <div v-for="r in docsMetaRoles" :key="r.role" class="role-group">
                <div class="role-group-header">
                  <v-icon :icon="r.icon" size="18" class="mr-2 text-amber" />
                  <span>{{ r.label }}</span>
                </div>

                <div v-for="item in attachments.filter(a => a.attachmentRole === r.role)" :key="item.id"
                     class="doc-item">
                  <div class="doc-left">
                    <v-icon :icon="r.icon" size="20" class="text-amber mr-2" />
                    <span class="doc-name">{{ item.fileName }}</span>
                    <span class="doc-size">{{ formatSize(item.fileSize) }}</span>
                  </div>
                  <div class="doc-right">
                    <v-btn v-if="item.attachmentRole==='NFO_META'"
                           size="small" variant="tonal" prepend-icon="mdi-eye"
                           @click="showPreview(item)">
                      {{ t('inspector.preview') }}
                    </v-btn>
                    <v-btn v-if="item.proxyUrl" size="small" variant="tonal" prepend-icon="mdi-download"
                           :href="item.proxyUrl" :download="item.fileName">
                      {{ t('common.download') }}
                    </v-btn>
                    <v-btn size="small" variant="tonal" color="error" icon="mdi-delete" :aria-label="t('inspector.deleteNamed',{name:item.fileName})"
                           @click="confirmDelete(item)" />
                  </div>
                </div>

                <div v-if="!attachments.filter(a => a.attachmentRole === r.role).length" class="empty-hint-sm">
                  {{ t('inspector.noItemsForRole', { role: r.label }) }}
                </div>
              </div>
            </div>
          </v-window-item>

        </v-window>
      </div>

      <!-- Hidden file input -->
      <input ref="fileInput" type="file" style="display:none" @change="onFileSelected" />

      <v-dialog v-model="previewOpen" max-width="900" scrollable>
        <v-card>
          <v-card-title class="d-flex align-center"><span class="text-truncate">{{ previewTarget?.fileName }}</span><v-spacer/><v-btn icon="mdi-close" variant="text" :aria-label="t('common.close')" @click="previewOpen=false"/></v-card-title>
          <v-progress-linear v-if="previewLoading" indeterminate color="primary"/>
          <v-card-text>
            <v-alert v-if="previewError" type="error" variant="tonal">{{previewError}}<v-btn v-if="previewTarget" variant="text" @click="showPreview(previewTarget)">{{t('common.retry')}}</v-btn></v-alert>
            <pre v-else class="attachment-text-preview">{{previewContent}}</pre>
          </v-card-text>
          <v-card-actions><v-spacer/><v-btn v-if="previewTarget?.proxyUrl" :href="previewTarget.proxyUrl" :download="previewTarget.fileName" prepend-icon="mdi-download">{{t('common.download')}}</v-btn><v-btn @click="previewOpen=false">{{t('common.close')}}</v-btn></v-card-actions>
        </v-card>
      </v-dialog>

      <!-- Delete confirm dialog -->
      <v-dialog v-model="deleteConfirm" :persistent="deleting" max-width="420">
        <v-card class="delete-warn-card">
          <v-card-title class="text-error">
            {{ t('inspector.deleteAttachment') }}
          </v-card-title>
          <v-card-text>
            {{ t('inspector.deleteQuestion',{name:deleteTarget?.fileName||''}) }}
          </v-card-text>
          <v-card-actions>
            <v-spacer />
            <v-btn variant="text" :disabled="deleting" @click="deleteConfirm = false">{{ t('common.cancel') }}</v-btn>
            <v-btn color="error" :loading="deleting" @click="doDelete()">{{ t('dialog.confirmDelete') }}</v-btn>
          </v-card-actions>
        </v-card>
      </v-dialog>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.attachment-text-preview{white-space:pre-wrap;overflow-wrap:anywhere;font-family:monospace;font-size:13px;line-height:1.65;min-height:180px;max-height:65vh;overflow:auto}
.inspector-card {
  border-radius: 20px !important;
  overflow: hidden;
  min-height: 80vh;
  display: flex;
  flex-direction: column;
}

.inspector-header {
  display: flex;
  align-items: center;
  padding: 18px 24px !important;
  background: rgb(var(--v-theme-surface-variant));
  border-bottom: 1px solid rgb(var(--v-theme-border-color));
}

.inspector-title {
  font-size: 18px;
  font-weight: 800;
  color: rgb(var(--v-theme-on-background));
}

.inspector-body {
  display: flex;
  flex: 1;
  overflow: hidden;
  position: relative;
}

.inspector-loader {
  position: absolute;
  top: 0; left: 0; right: 0;
  z-index: 10;
}

/* ─── Left Tabs ─── */
.inspector-tabs {
  flex-shrink: 0;
  width: 200px;
  border-right: 1px solid rgb(var(--v-theme-border-color));
  background: rgb(var(--v-theme-surface-variant));
}

.inspector-tab {
  justify-content: flex-start !important;
  padding: 12px 16px !important;
  font-size: 13px;
  font-weight: 600;
}

/* ─── Right Window ─── */
.inspector-window {
  flex: 1;
  overflow-y: auto;
  min-width: 0;
}

.tab-content-area {
  padding: 24px;
  min-height: 100%;
}

/* ─── Artwork Tab ─── */
.sub-role-bar {
  display:flex;
  align-items:center;
  justify-content:space-between;
  flex-wrap:wrap;
  gap:12px;
  margin-bottom: 20px;
}

.role-count {
  font-size: 11px;
  color: rgb(var(--v-theme-on-surface-variant));
  margin-left: 4px;
}

.gallery-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
  gap: 16px;
}

.gallery-upload-slot {
  border: 2px dashed rgb(var(--v-theme-border-color));
  border-radius: 14px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 220px;
  cursor: pointer;
  transition: all 0.2s;
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 13px;
}

.gallery-upload-slot:hover {
  border-color: rgb(var(--v-theme-primary));
  background: rgba(var(--v-theme-primary), 0.04);
}

.upload-hint {
  font-size: 11px;
  color: rgb(var(--v-theme-on-surface-variant));
}

.gallery-item {
  border: 2px solid rgb(var(--v-theme-border-color));
  border-radius: 14px;
  overflow: hidden;
  transition: border-color 0.2s;
}

.gallery-item:hover {
  border-color: rgb(var(--v-theme-primary));
}

.gallery-preview {
  width: 100%;
  aspect-ratio: 2/3;
  position: relative;
  overflow: hidden;
  background: rgb(var(--v-theme-surface-variant));
}

.gallery-preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.primary-badge {
  position: absolute;
  top: 8px;
  left: 8px;
  background: rgb(var(--v-theme-primary));
  color: var(--text-primary);
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
}

.gallery-hover-overlay {
  position: absolute;
  inset: 0;
  background: rgba(0, 0, 0, 0.55);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  opacity: 0;
  transition: opacity 0.2s;
  flex-wrap: wrap;
  padding: 8px;
}

.gallery-item:hover .gallery-hover-overlay {
  opacity: 1;
}

.gallery-item-footer {
  padding: 8px 10px;
  background: rgb(var(--v-theme-surface));
}
.gallery-item-actions{display:flex;gap:6px;align-items:center;flex-wrap:wrap;padding:10px 10px 0;background:rgb(var(--v-theme-surface))}
.gallery-preview img{object-fit:contain}

.gallery-item-name {
  display: block;
  font-size: 11px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.gallery-item-size {
  font-size: 10px;
  color: rgb(var(--v-theme-on-surface-variant));
}

/* ─── Subtitle & Audio Tab ─── */
.upload-bar {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 24px;
  flex-wrap: wrap;
}

.role-group {
  margin-bottom: 24px;
}

.role-group-header {
  display: flex;
  align-items: center;
  font-size: 15px;
  font-weight: 700;
  color: rgb(var(--v-theme-on-background));
  margin-bottom: 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid rgb(var(--v-theme-border-color));
}

.sub-audio-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  background: rgb(var(--v-theme-surface-variant));
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: 12px;
  margin-bottom: 8px;
  gap: 12px;
  flex-wrap: wrap;
}

.sub-audio-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.ext-badge {
  font-family: 'JetBrains Mono', monospace;
  font-size: 10px !important;
}

.sub-audio-name {
  font-size: 13px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 200px;
}

.sub-audio-size {
  font-size: 11px;
  color: rgb(var(--v-theme-on-surface-variant));
}

.sub-audio-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

/* ─── Docs & Meta Tab ─── */
.doc-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  background: rgb(var(--v-theme-surface-variant));
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: 12px;
  margin-bottom: 8px;
  gap: 12px;
}

.doc-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.doc-name {
  font-size: 13px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
}

.doc-size {
  font-size: 11px;
  color: rgb(var(--v-theme-on-surface-variant));
}

.doc-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

/* ─── Empty states ─── */
.empty-hint {
  text-align: center;
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 13px;
  padding: 40px 0;
}

.empty-hint-sm {
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 12px;
  padding: 12px 0;
}

/* ─── Delete warn dialog ─── */
.delete-warn-card {
  border-radius: 16px !important;
}
@media(max-width:650px){.inspector-body{flex-direction:column}.inspector-tabs{width:100%;min-width:0}.tab-content-area{padding:16px}.doc-name{overflow-wrap:anywhere}.upload-bar{flex-wrap:wrap}}
</style>
