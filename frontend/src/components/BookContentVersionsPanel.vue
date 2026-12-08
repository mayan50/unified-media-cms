<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { getBookContentVersions, selectBookContentVersion, updateBookContentVersionMetadata, convertBookContentVersion,
  prepareBookFormatDownload, getBookFormatDownloadStatus, getBookFormatDownloadUrl, type FormatDownloadPreparation,
  getVersionCorrectionTargets, correctBookContentVersion, getAttachments, getAssetDetail, type VersionCorrectionTarget } from '@/api/endpoints'
import { useRouter, useRoute } from 'vue-router'
import { isAxiosError } from 'axios'
import type { AssetAttachmentDTO, BookContentVersion, CoverStyleOptions } from '@/api/types'
import api from '@/api'
import CoverStyleFields from './settings/CoverStyleFields.vue'
import { extractApiError } from '@/utils/apiError'
import { formatDate, formatFileSize } from '@/utils/format'
import { fileFormatIcon, fileDownloadUrl, fileSourceLabel, canReadFileOnline } from '@/utils/assetFiles'
import type { FileDetailDTO } from '@/api/types'
import { useToast } from '@/composables/useToast'

const props = defineProps<{ assetId: string; disabled?: boolean; covers?: AssetAttachmentDTO[]; versionFiles?: Record<string, FileDetailDTO[]>; versionReadFiles?: Record<string, FileDetailDTO> }>()
const emit = defineEmits<{ selected: []; editRequested:[versionId:string]; readFile:[file:FileDetailDTO]; downloadFile:[file:FileDetailDTO] }>()
const { t } = useI18n()
const { toast } = useToast()
const router = useRouter(), route = useRoute()
const converting = ref<string | null>(null)
let mounted = true
onBeforeUnmount(() => { mounted = false; closeDownload(); correctionAbort?.abort(); stopRefreshPolling() })
const versions = ref<BookContentVersion[]>([])
const coverEditing=ref<BookContentVersion|null>(null),coverSaving=ref(false),coverError=ref('')
const coverStyle=ref<CoverStyleOptions>({layout:'CLASSIC',palette:'INK'})
async function editCoverStyle(version:BookContentVersion){
  const assetId=props.assetId
  coverError.value='';coverSaving.value=true
  try {
    const {data}=await getBookContentVersions(assetId)
    if(!mounted||assetId!==props.assetId) return
    const fresh=data.find(v=>v.id===version.id&&v.generatedCover)
    if(!fresh) throw new Error('Unavailable')
    coverEditing.value=fresh
    coverStyle.value=fresh.generatedCover?.options?{...fresh.generatedCover.options}:{layout:fresh.generatedCover?.layout as CoverStyleOptions['layout'] || 'CLASSIC',palette:fresh.generatedCover?.palette as CoverStyleOptions['palette'] || 'INK'}
  }catch{error.value=t('assetDetail.coverStyleFailed')}
  finally{coverSaving.value=false}
}
async function submitCoverStyle(){
  const version=coverEditing.value;if(!version||coverSaving.value) return
  coverSaving.value=true;coverError.value=''
  try {
    const {data}=await api.post<{jobId:string;runId:string}>(`/assets/${props.assetId}/content-versions/${version.id}/generated-cover/style`,{
      expectedCoverId:version.coverAttachmentId,expectedRowVersion:version.rowVersion,options:coverStyle.value})
    coverEditing.value=null
    await router.push({path:`/workshop/pipeline/jobs/${data.jobId}`,query:{runId:data.runId,returnTo:route.fullPath}})
  }catch(failure){coverError.value=extractApiError(failure,t('assetDetail.coverStyleFailed')).message}
  finally{coverSaving.value=false}
}
let refreshTimer: ReturnType<typeof setTimeout> | undefined
let refreshAbort: AbortController | undefined
function stopRefreshPolling() {
  if (refreshTimer) clearTimeout(refreshTimer)
  refreshTimer = undefined; refreshAbort?.abort(); refreshAbort = undefined
}
function pollRefreshStatus() {
  stopRefreshPolling()
  if (!mounted || !versions.value.some(v => v.conversionRefresh?.status === 'PENDING'||['PENDING','PAUSED'].includes(v.generatedCover?.refresh?.status??''))) return
  refreshTimer = setTimeout(async () => {
    const id = props.assetId
    const abort = new AbortController(); refreshAbort = abort
    try {
      const { data } = await getBookContentVersions(id, abort.signal)
      if (!mounted || id !== props.assetId || abort.signal.aborted) return
      const statuses = new Map(data.map(v => [v.id, v.conversionRefresh]))
      // Do not silently replace the editor's revision/data during a background poll.
      versions.value = versions.value.map(v => ({ ...v, conversionRefresh: statuses.get(v.id) }))
      const coverCompleted=data.some(v=>versions.value.find(old=>old.id===v.id)?.generatedCover?.refresh?.status==='PENDING'&&v.generatedCover?.refresh?.status!=='PENDING')
      versions.value=versions.value.map(v=>({...v,generatedCover:data.find(item=>item.id===v.id)?.generatedCover}))
      if(coverCompleted&&!editing.value) emit('selected')
    } catch { /* Keep last known state. Explicit refresh still reports read errors. */ }
    finally { if (mounted && id === props.assetId && !abort.signal.aborted) pollRefreshStatus() }
  }, 3000)
}
watch(() => versions.value, pollRefreshStatus)
const loading = ref(false)
const selecting = ref<string | null>(null)
const error = ref('')
const correcting = ref<BookContentVersion | null>(null), correctionBusy = ref(false), correctionLoading = ref(false)
const correctionSearch = ref(''), correctionError = ref(''), correctionPage = ref(0), correctionMore = ref(false)
const correctionTargets = ref<VersionCorrectionTarget[]>([]), correctionTarget = ref<VersionCorrectionTarget | null>(null)
let correctionSequence = 0, correctionAbort: AbortController | undefined
function closeCorrection() {
  if (correctionBusy.value) return
  correctionSequence++; correctionAbort?.abort(); correcting.value = null; correctionTarget.value = null
  correctionTargets.value = []; correctionLoading.value = false
}
function openCorrection(version: BookContentVersion) {
  if (props.disabled || correctionBusy.value) return
  correcting.value = version; correctionSearch.value = version.title || ''; correctionError.value = ''
  correctionTarget.value = null; void searchCorrectionTargets(0)
}
async function searchCorrectionTargets(page = 0) {
  if (!correcting.value || correctionBusy.value) return
  correctionAbort?.abort(); correctionAbort = new AbortController()
  const sequence = ++correctionSequence, id = props.assetId
  correctionLoading.value = true; correctionError.value = ''; correctionTarget.value = null
  try {
    const { data } = await getVersionCorrectionTargets(id, correctionSearch.value, page, correctionAbort.signal)
    if (!mounted || sequence !== correctionSequence || id !== props.assetId) return
    correctionTargets.value = data.items; correctionPage.value = data.page; correctionMore.value = data.hasMore
  } catch (failure) {
    if (mounted && sequence === correctionSequence && id === props.assetId) {
      correctionTargets.value = []; correctionError.value = extractApiError(failure, t('assetDetail.correctionSearchFailed')).message
    }
  } finally { if (sequence === correctionSequence) correctionLoading.value = false }
}
async function submitCorrection() {
  if (!correcting.value || !correctionTarget.value || correctionBusy.value || props.disabled) return
  const id = props.assetId, version = correcting.value, target = correctionTarget.value
  correctionBusy.value = true; correctionError.value = ''
  try {
    const { data } = await correctBookContentVersion(id, version.id, target.id, version.rowVersion)
    if (!mounted || id !== props.assetId) return
    correcting.value = null
    // Replace the current work entry: the source may have just been removed.
    // Existing page-return tracking preserves the library/list entry context.
    await router.replace({ name: 'AssetDetail', params: { id: data.assetId } })
  } catch (failure) {
    if (!mounted || id !== props.assetId) return
    const message = extractApiError(failure, t('assetDetail.correctionFailed')).message
    // A lost response is not proof of rollback. Check persisted ownership, never
    // replay a write automatically or silently accept an updated revision.
    try {
      const { data: targetVersions } = await getBookContentVersions(target.id)
      if (mounted && id === props.assetId && targetVersions.some(item => item.id === version.id)) {
        correcting.value = null
        await router.replace({ name: 'AssetDetail', params: { id: target.id } })
        return
      }
    } catch { /* Ownership could not be verified. Keep a visible warning. */ }
    correcting.value = null; correctionTarget.value = null
    await refresh()
    error.value = message
    emit('selected')
  } finally { correctionBusy.value = false }
}
const downloadVersion = ref<BookContentVersion | null>(null)
const downloadBusy = ref(false), downloadMessage = ref(''), downloadError = ref('')
const downloadFormat = ref('EPUB')
const downloadFormats=ref<string[]>(['EPUB'])
const customizeCover = ref(false), coverDefaultsLoading = ref(false), coverDefaultsError = ref('')
const downloadCoverOptions = ref<CoverStyleOptions>({ layout: 'CLASSIC', palette: 'INK' })
async function loadCoverDefaults() {
  const sequence = downloadSequence
  coverDefaultsLoading.value = true; coverDefaultsError.value = ''
  try {
    const { data } = await api.get<{ common: CoverStyleOptions; epubOverride: CoverStyleOptions | null }>('/plugins/format-converter/configuration')
    if (sequence !== downloadSequence || !mounted) return
    downloadCoverOptions.value = { ...(data.epubOverride ?? data.common) }
  } catch (failure) {
    if (sequence === downloadSequence) coverDefaultsError.value = extractApiError(failure, t('coverStyle.loadFailed')).message
  } finally { if (sequence === downloadSequence) coverDefaultsLoading.value = false }
}
const downloadRun = ref<FormatDownloadPreparation | null>(null)
let downloadSequence = 0, downloadTimer: ReturnType<typeof setTimeout> | undefined
let downloadAbort: AbortController | undefined
function closeDownload() {
  downloadSequence++; if (downloadTimer) clearTimeout(downloadTimer)
  downloadAbort?.abort(); downloadAbort = undefined
  downloadVersion.value = null; downloadBusy.value = false
}
async function openDownload(version: BookContentVersion) {
  closeDownload(); downloadVersion.value=version; downloadError.value=''; downloadMessage.value=''; downloadRun.value=null
  customizeCover.value=false; coverDefaultsError.value=''; coverDefaultsLoading.value=false; downloadFormats.value=[]
  const sequence=downloadSequence, id=props.assetId
  try {
    const {data}=await api.get<string[]>(`/assets/${id}/content-versions/${version.id}/formats`)
    if(sequence!==downloadSequence||!mounted||id!==props.assetId)return
    downloadFormats.value=data
    if(!data.includes(downloadFormat.value))downloadFormat.value=data[0]||''
  } catch(failure) {
    if(sequence===downloadSequence&&mounted)downloadError.value=extractApiError(failure,t('assetDetail.formatDownloadFailed')).message
  }
}

async function startDownload() {
  if (!downloadVersion.value || !downloadFormats.value.includes(downloadFormat.value) || downloadBusy.value || props.disabled || (customizeCover.value && (coverDefaultsLoading.value || coverDefaultsError.value))) return
  const coverOverride = customizeCover.value ? { ...downloadCoverOptions.value } : undefined
  const id = props.assetId, version = downloadVersion.value, sequence = ++downloadSequence, format=downloadFormat.value
  downloadAbort = new AbortController(); const signal = downloadAbort.signal
  downloadBusy.value = true; downloadError.value = ''; downloadRun.value = null; downloadMessage.value = t('assetDetail.formatPreparing')
  const current = () => mounted && sequence === downloadSequence && id === props.assetId
  const fail = (failure: unknown) => {
    if (!current()) return
    if (isAxiosError(failure)) {
      const body: unknown = failure.response?.data
      if (body && typeof body === 'object') {
        const value = body as Record<string, unknown>
        const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/
        if (typeof value.jobId === 'string' && typeof value.runId === 'string' && uuid.test(value.jobId) && uuid.test(value.runId))
          downloadRun.value = { status: 'FAILED', jobId: value.jobId, runId: value.runId }
      }
    }
    downloadError.value = extractApiError(failure, t('assetDetail.formatDownloadFailed')).message
    downloadBusy.value = false; downloadMessage.value = ''
  }
  const handle = async (result: FormatDownloadPreparation) => {
    if (!current()) return
    downloadRun.value = result
    if (result.status === 'OUTDATED') {
      // Known data changed, not an identity choice: prepare the latest inputs automatically.
      downloadMessage.value = t('assetDetail.formatUpdating')
      const latest = await prepareBookFormatDownload(id, version.id, format, signal, coverOverride)
      await handle(latest.data)
      return
    }
    if (result.status === 'WAITING' && result.runId) {
      downloadMessage.value = t('assetDetail.formatWaiting')
      const runId = result.runId
      downloadTimer = setTimeout(() => {
        void getBookFormatDownloadStatus(id, version.id, format, runId, signal, coverOverride)
          .then(response => handle(response.data)).catch(fail)
      }, 2000)
      return
    }
    if (result.status !== 'READY') {
      downloadBusy.value = false; downloadMessage.value = ''
      downloadError.value = t(result.status === 'CANCELLED' ? 'assetDetail.formatCancelled' : 'assetDetail.formatDownloadFailed')
      return
    }
    downloadMessage.value = t('assetDetail.formatDownloading')
    // Let the browser stream the guarded response; do not buffer whole books in XHR/Blob memory.
    const anchor = document.createElement('a')
    anchor.href = getBookFormatDownloadUrl(id, version.id, format, coverOverride)
    anchor.download = (version.title || version.logicalName || 'book') + '.'+format.toLowerCase()
    anchor.target = '_blank'; anchor.rel = 'noopener'
    document.body.appendChild(anchor); anchor.click(); anchor.remove()
    downloadBusy.value = false; downloadMessage.value = t('assetDetail.downloadStarted')
    emit('selected') // Refresh work/file projection after a newly generated file.
  }
  try {
    const { data } = await prepareBookFormatDownload(id, version.id, format, signal, coverOverride)
    await handle(data)
  } catch (failure) { fail(failure) }
}
let requestSequence = 0
const editing = ref<BookContentVersion | null>(null)
const saving = ref(false)
const editError = ref('')
const titleOverride = ref('')
const summaryOverride = ref('')
const coverAttachmentId = ref<string | null>(null)
const editingCovers = ref<AssetAttachmentDTO[]>([]), coversLoading = ref(false)
let coverSequence = 0
const coverOptions = computed(() => [
  { title: t('assetDetail.versionNoCover'), value: null, previewUrl: null },
  ...editingCovers.value.filter(cover => cover.attachmentRole === 'COVER' && cover.assetId === props.assetId)
    .map((cover,index) => ({ title: editing.value?.generatedCover && cover.id===editing.value.coverAttachmentId?t('assetDetail.generatedCoverOption'):t('assetDetail.coverOption',{number:index+1}), value: cover.id, previewUrl: cover.proxyUrl })),
])
const canSave = computed(() => editing.value !== null && !props.disabled && !loading.value && !saving.value
  && !coversLoading.value && !editError.value && titleOverride.value.trim().length > 0 && titleOverride.value.length <= 8192)

async function edit(version: BookContentVersion) {
  if (props.disabled || selecting.value || saving.value) return
  editing.value = version
  editError.value = ''
  titleOverride.value = version.titleOverride ?? version.title ?? ''
  summaryOverride.value = version.summaryOverride ?? ''
  coverAttachmentId.value = version.coverAttachmentId ?? null
  const owner = props.assetId, sequence = ++coverSequence
  editingCovers.value = []; coversLoading.value = true
  try {
    const { data } = await getAttachments(owner, version.id)
    if (!mounted || sequence !== coverSequence || owner !== props.assetId || editing.value?.id !== version.id) return
    editingCovers.value = data
  } catch (failure) {
    if (mounted && sequence === coverSequence && owner === props.assetId && editing.value?.id === version.id)
      editError.value = extractApiError(failure, t('assetDetail.versionEditFailed')).message
  } finally {
    if (sequence === coverSequence) coversLoading.value = false
  }
}

async function reloadEditor() {
  const versionId = editing.value?.id
  if (!versionId || saving.value) return
  if (await refresh()) {
    const latest = versions.value.find(version => version.id === versionId)
    if (latest) edit(latest)
    else editing.value = null
  }
}

async function saveVersion() {
  if (!canSave.value || !editing.value) return
  const id = props.assetId
  const version = editing.value
  const sequence = ++requestSequence
  saving.value = true
  try {
    const { data } = await updateBookContentVersionMetadata(id, version.id, {
      expectedRowVersion: version.rowVersion,
      titleOverride: titleOverride.value,
      summaryOverride: summaryOverride.value,
      coverAttachmentId: coverAttachmentId.value,
    })
    if (id !== props.assetId || sequence !== requestSequence) return
    versions.value = data
    editing.value = null
    emit('selected')
  } catch (failure) {
    if (id === props.assetId && sequence === requestSequence) {
      editError.value = extractApiError(failure, t('assetDetail.versionEditFailed')).message
      if (await refresh()) emit('selected')
    }
  } finally {
    if (id === props.assetId) saving.value = false
  }
}

async function refresh() {
  const sequence = ++requestSequence
  const id = props.assetId
  loading.value = true
  error.value = ''
  try {
    const { data } = await getBookContentVersions(id)
    if (sequence === requestSequence && id === props.assetId) {
      versions.value = data
      return true
    }
  } catch (failure) {
    if (sequence === requestSequence && id === props.assetId)
      error.value = extractApiError(failure, t('assetDetail.versionLoadFailed')).message
  } finally {
    if (sequence === requestSequence) loading.value = false
  }
  return false
}

async function select(version: BookContentVersion) {
  if (props.disabled || selecting.value || version.selected) return
  const id = props.assetId
  const sequence = ++requestSequence
  selecting.value = version.id
  error.value = ''
  try {
    const { data } = await selectBookContentVersion(id, version.id)
    if (sequence !== requestSequence || id !== props.assetId) return
    versions.value = data
    emit('selected')
  } catch (failure) {
    if (sequence === requestSequence && id === props.assetId) {
      const message = extractApiError(failure, t('assetDetail.versionSelectFailed')).message
      // The request may have committed before a network failure. Reload, never guess rollback.
      const refreshed = await refresh()
      if (id === props.assetId) {
        error.value = message
        if (refreshed) emit('selected')
      }
    }
  } finally {
    if (id === props.assetId) selecting.value = null
  }
}

async function convert(version: BookContentVersion) {
  if (props.disabled || converting.value || selecting.value || loading.value || saving.value) return
  const id = props.assetId, returnTo = route.fullPath
  converting.value = version.id
  error.value = ''
  try {
    const { data } = await convertBookContentVersion(id, version.id, 'EPUB')
    if (!mounted || id !== props.assetId) return
    if (!data.success) throw new Error('conversion-not-submitted')
    if (data.status === 'READY') {
      toast.success(t('assetDetail.epubReused'))
      emit('selected')
      return
    }
    if (data.jobId && data.runId)
      await router.push({ path: `/workshop/pipeline/jobs/${data.jobId}`, query: { runId: data.runId, returnTo } })
  } catch (failure) {
    if (mounted && id === props.assetId) error.value = extractApiError(failure, t('assetDetail.versionConversionFailed')).message
  } finally {
    if (id === props.assetId) converting.value = null
  }
}

watch(() => props.assetId, () => {
  stopRefreshPolling()
  correctionBusy.value = false; closeCorrection()
  closeDownload()
  versions.value = []
  selecting.value = null
  editing.value = null
  saving.value = false
  converting.value = null
  void refresh()
}, { immediate: true })
const canDownloadSelected=computed(()=>!props.disabled&&!loading.value&&!saving.value&&versions.value.some(v=>v.selected))
function downloadSelected(){const version=versions.value.find(v=>v.selected);if(version&&canDownloadSelected.value)openDownload(version)}
defineExpose({ refresh,canDownloadSelected,downloadSelected })
</script>

<template>
  <section v-if="loading || error || versions.length" class="content-versions" :class="{'single-version':versions.length===1}" data-test="content-versions-panel">
    <div v-if="versions.length>1 || error" class="versions-heading">
      <div>
        <h3><v-icon icon="mdi-bookshelf" size="18" /> {{ t('assetDetail.contentVersions') }}</h3>
        <p>{{ t('assetDetail.contentVersionsHint') }}</p>
      </div>
      <v-btn v-if="error" variant="text" size="small" :loading="loading" @click="refresh">{{ t('assetDetail.versionRefresh') }}</v-btn>
    </div>
    <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-3" />
    <v-alert v-if="error" type="warning" variant="tonal" density="compact" class="mb-3"><span>{{ error }}</span>
      <v-btn size="small" variant="text" to="/workshop/pipeline/jobs">{{ t('organizer.records') }}</v-btn>
    </v-alert>
    <div class="version-list">
      <article v-for="version in versions" :key="version.id" class="version-item" :class="{ selected: version.selected }">
        <div class="version-info">
          <!-- 版本身份常显（含单版本）：让「更多操作／按格式下载」有明确主体，也满足“能看出当前是哪一个版本”。 -->
          <strong>{{ version.title || version.logicalName }}</strong>
          <router-link v-if="version.bodyState&&['MISSING','CORRUPT','UNAVAILABLE'].includes(version.bodyState)" class="text-warning d-block" :to="{path:'/workshop/resources',query:{q:version.title??'',returnTo:route.fullPath}}">{{t(`resourceHealth.${version.bodyState}`)}} · {{t('resourceHealth.title')}}</router-link>
          <div v-if="version.generatedCover?.refresh" class="version-meta mt-1" role="status">
            <span :class="version.generatedCover.refresh.status==='FAILED'||version.generatedCover.refresh.status==='PAUSED'?'text-warning':version.generatedCover.refresh.status==='PENDING'?'text-info':'text-success'">{{ t(`assetDetail.coverRefresh_${version.generatedCover.refresh.status}`) }}</span>
            <router-link v-if="version.generatedCover.refresh.jobId&&version.generatedCover.refresh.runId" :to="{path:`/workshop/pipeline/jobs/${version.generatedCover.refresh.jobId}`,query:{runId:version.generatedCover.refresh.runId,returnTo:route.fullPath}}">{{ t('organizer.records') }}</router-link>
          </div>
          <div class="version-meta">
            <span v-if="version.title">{{ version.logicalName }}</span>
            <span v-if="version.publisher">{{ version.publisher }}</span>
            <span v-if="version.language">{{ version.language }}</span>
            <span v-if="version.translator">{{ version.translator }}</span>
            <span>{{ t('assetDetail.versionStatistics', { characters: version.characterCount.toLocaleString(), chapters: version.chapterCount }) }}</span>
            <time>{{ formatDate(version.createdAt, 'datetime') }}</time>
          </div>
          <div v-if="version.conversionRefresh" class="version-meta mt-1" role="status">
            <span :class="version.conversionRefresh.status === 'FAILED' ? 'text-warning' : version.conversionRefresh.status === 'PENDING' ? 'text-info' : 'text-success'">
              {{ t(`assetDetail.conversionRefresh${version.conversionRefresh.status}`) }}
            </span>
            <v-btn v-if="version.conversionRefresh.jobId && version.conversionRefresh.runId" size="x-small" variant="text"
              :to="{ path: `/workshop/pipeline/jobs/${version.conversionRefresh.jobId}`, query: { runId: version.conversionRefresh.runId, returnTo: route.fullPath } }">
              {{ t('organizer.records') }}
            </v-btn>
            <span v-else-if="version.conversionRefresh.status === 'FAILED'">{{ t('assetDetail.conversionRefreshResourceHint') }}</span>
          </div>
        </div>
        <ul v-if="versionFiles?.[version.id]?.length" class="version-file-list">
          <li v-for="f in versionFiles[version.id]" :key="f.id" class="version-file-row">
            <v-icon :icon="fileFormatIcon(f.mediaFormat)" size="18" color="primary" />
            <div class="version-file-info">
              <span class="version-file-name" :title="f.fileName">{{ f.fileName }}</span>
              <span class="version-file-meta">
                {{ t('assetDetail.format') }}: <strong class="text-primary">{{ f.mediaFormat || '—' }}</strong>
                <template v-if="f.fileSize"> · {{ t('assetDetail.size') }}: {{ formatFileSize(f.fileSize) }}</template>
                · {{ t('assetDetail.storageNode') }}: {{ f.storageNode?.name || '—' }}
                <template v-if="fileSourceLabel(f)"> · {{ t('assetDetail.sourceFrom') }}: {{ fileSourceLabel(f) }}</template>
              </span>
            </div>
            <div class="version-file-actions">
              <v-btn v-if="canReadFileOnline(f)" icon="mdi-book-open-page-variant-outline" variant="text" size="small"
                :title="t('assetDetail.readOnline')" :aria-label="t('assetDetail.readOnline')" @click="emit('readFile', f)" />
              <v-btn v-if="fileDownloadUrl(f)" icon="mdi-download" variant="text" size="small"
                :title="t('assetDetail.downloadFile')" :aria-label="t('assetDetail.downloadFile')" @click="emit('downloadFile', f)" />
              <v-icon v-else icon="mdi-download-off-outline" size="18" class="text-medium-emphasis" :title="t('assetDetail.fileNotDirectlyReadable')" />
            </div>
          </li>
        </ul>
        <v-chip v-if="version.selected && versions.length>1" color="primary" size="small" variant="tonal">{{ t('assetDetail.versionSelected') }}</v-chip>
        <v-btn v-if="!version.selected && versions.length>1" variant="tonal" color="primary" size="small" :disabled="disabled || selecting !== null || loading"
          :loading="selecting === version.id" :aria-label="t('assetDetail.versionSelectNamed', { name: version.logicalName })" @click="select(version)">
          {{ t('assetDetail.versionSelect') }}
        </v-btn>
        <!-- 逐版本阅读：打开该版本首选可读文件（含受管正文）；无可读文件的版本如实不显示。 -->
        <v-btn v-if="versionReadFiles?.[version.id]" icon="mdi-book-open-page-variant-outline" variant="text" size="small"
          :title="t('assetDetail.readOnline')" :aria-label="t('assetDetail.versionReadNamed', { name: version.logicalName })"
          @click="emit('readFile', versionReadFiles![version.id])" />
        <v-menu><template #activator="{props:menuProps}"><v-btn v-bind="menuProps" variant="text" size="small" prepend-icon="mdi-dots-horizontal">{{t('assetDetail.moreActions')}}</v-btn></template>
        <v-card class="version-more-menu pa-2">
        <v-btn v-if="versions.length>1" variant="text" size="small" :disabled="disabled || selecting !== null || loading || saving"
          :aria-label="t('assetDetail.versionEditNamed', { name: version.logicalName })" @click="emit('editRequested',version.id)">
          {{ t('assetDetail.editAsset') }}
        </v-btn>
        <v-btn variant="text" size="small" :disabled="disabled || loading || saving"
          :aria-label="t('assetDetail.chooseCoverNamed',{name:version.logicalName})" @click="edit(version)">{{ t('assetDetail.chooseCover') }}</v-btn>
        <v-btn v-if="version.generatedCover" variant="text" size="small" :disabled="disabled||loading||saving||coverSaving" @click="editCoverStyle(version)">{{ t('assetDetail.coverStyleEdit') }}</v-btn>
        <v-btn variant="text" size="small" prepend-icon="mdi-book-arrow-right-outline"
          :disabled="disabled || loading || saving || selecting !== null || converting !== null || correctionBusy"
          :aria-label="t('assetDetail.versionCorrectNamed', { name: version.logicalName })" @click="openCorrection(version)">
          {{ t('assetDetail.versionCorrect') }}</v-btn>
        <v-btn v-if="version.sourceFormat!=='PDF'" variant="text" size="small" prepend-icon="mdi-book-outline"
          :disabled="disabled || selecting !== null || loading || saving || converting !== null"
          :loading="converting === version.id" :aria-label="t('assetDetail.versionConvertNamed', { name: version.logicalName })"
          @click="convert(version)">{{ t('assetDetail.versionConvert') }}</v-btn>
        </v-card></v-menu>
        <v-btn variant="text" size="small" prepend-icon="mdi-download" :disabled="disabled || loading || saving"
          :aria-label="t('assetDetail.versionDownloadNamed', { name: version.logicalName })" @click="openDownload(version)">
          {{ t('assetDetail.formatDownload') }}</v-btn>
      </article>
    </div>
  </section>
  <v-dialog :model-value="correcting !== null" max-width="680" :persistent="correctionBusy"
    @update:model-value="value => { if (!value) closeCorrection() }">
    <v-card v-if="correcting" :title="t('assetDetail.versionCorrectNamed', { name: correcting.logicalName })">
      <v-card-text>
        <p class="text-body-2 mb-4">{{ t('assetDetail.correctionHint') }}</p>
        <v-text-field v-model="correctionSearch" :label="t('assetDetail.correctionSearch')" :disabled="correctionBusy"
          append-inner-icon="mdi-magnify" @click:append-inner="searchCorrectionTargets(0)" @keydown.enter.prevent="searchCorrectionTargets(0)" />
        <v-btn variant="tonal" :disabled="correctionBusy" :loading="correctionLoading" @click="searchCorrectionTargets(0)">{{ t('common.search') }}</v-btn>
        <v-alert v-if="correctionError" type="warning" variant="tonal" class="my-3">{{ correctionError }}</v-alert>
        <p v-if="!correctionLoading && !correctionError && !correctionTargets.length" class="text-medium-emphasis my-3">{{ t('assetDetail.correctionNoTargets') }}</p>
        <v-radio-group v-model="correctionTarget" :disabled="correctionBusy || correctionLoading" class="mt-3">
          <v-radio v-for="target in correctionTargets" :key="target.id" :value="target"
            :label="`${target.title} · ${target.authors || t('assetDetail.correctionUnknownAuthor')} · ${t('assetDetail.correctionVersions', { count: target.versionCount })}`" />
        </v-radio-group>
        <div v-if="correctionPage > 0 || correctionMore" class="d-flex align-center ga-3">
          <v-btn variant="text" :disabled="correctionBusy || correctionLoading || correctionPage === 0" @click="searchCorrectionTargets(correctionPage - 1)">{{ t('assetDetail.correctionPrev') }}</v-btn>
          <span>{{ correctionPage + 1 }}</span>
          <v-btn variant="text" :disabled="correctionBusy || correctionLoading || !correctionMore" @click="searchCorrectionTargets(correctionPage + 1)">{{ t('assetDetail.correctionNext') }}</v-btn>
        </div>
        <v-alert v-if="correctionTarget" type="info" variant="tonal" class="mt-3">{{ t('assetDetail.correctionConfirm', { title: correctionTarget.title }) }}</v-alert>
      </v-card-text>
      <v-card-actions><v-btn variant="text" :disabled="correctionBusy" @click="closeCorrection">{{ t('common.cancel') }}</v-btn><v-spacer />
        <v-btn color="primary" :loading="correctionBusy" :disabled="!correctionTarget || correctionLoading || disabled" @click="submitCorrection">{{ t('assetDetail.correctionSubmit') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
  <v-dialog :model-value="downloadVersion !== null" max-width="520" @update:model-value="value => { if (!value) closeDownload() }">
    <v-card v-if="downloadVersion" :title="t('assetDetail.formatDownload')">
      <v-card-text>
        <p class="mb-3">{{ downloadVersion.title || downloadVersion.logicalName }}</p>
        <v-select v-model="downloadFormat" :items="downloadFormats" :label="t('assetDetail.formatChoice')" :disabled="downloadBusy" @update:model-value="customizeCover=false" />
        <v-checkbox v-if="downloadFormat!=='TXT' && !(downloadVersion.sourceFormat==='PDF' && downloadFormat==='PDF')" v-model="customizeCover" :label="t('coverStyle.forThisConversion')" :disabled="downloadBusy" hide-details
          @update:model-value="value => { if (value) loadCoverDefaults() }" />
        <div v-if="customizeCover" class="mt-4 mb-4">
          <p class="text-caption text-medium-emphasis mb-3">{{ t('coverStyle.overrideHint') }}</p>
          <v-progress-linear v-if="coverDefaultsLoading" indeterminate />
          <v-alert v-else-if="coverDefaultsError" type="error" variant="tonal">{{ coverDefaultsError }}
            <v-btn variant="text" @click="loadCoverDefaults">{{ t('coverStyle.reload') }}</v-btn>
          </v-alert>
          <CoverStyleFields v-else v-model="downloadCoverOptions" :disabled="downloadBusy" />
        </div>
        <p v-if="downloadVersion.sourceFormat==='PDF'" class="text-body-2 mb-3">{{ t(downloadFormat==='PDF' || downloadFormat==='TXT' ? 'assetDetail.nativePdfFormatsHint' : 'assetDetail.pdfReflowHint') }}</p>
        <p v-else-if="downloadFormat==='TXT'" class="text-body-2 mb-3">{{ t('assetDetail.textFormatHint') }}</p>
        <p v-if="downloadBusy" class="text-caption mb-3">{{ t('assetDetail.formatDownloadHint') }}</p>
        <v-progress-linear v-if="downloadBusy" indeterminate class="mb-3" />
        <p v-if="downloadMessage" role="status">{{ downloadMessage }}</p>
        <v-alert v-if="downloadError" type="warning" variant="tonal" class="mt-3">{{ downloadError }}</v-alert>
        <v-btn v-if="downloadRun?.jobId && downloadRun.runId" variant="text" class="mt-3"
          :to="{ path: `/workshop/pipeline/jobs/${downloadRun.jobId}`, query: { runId: downloadRun.runId, returnTo: route.fullPath } }">
          {{ t('organizer.records') }}</v-btn>
        <v-btn v-else-if="downloadError" variant="text" class="mt-3" to="/workshop/pipeline/jobs">{{ t('organizer.records') }}</v-btn>
      </v-card-text>
      <v-card-actions><v-btn variant="text" @click="closeDownload">{{ t('common.close') }}</v-btn><v-spacer />
        <v-btn color="primary" :disabled="downloadBusy || !downloadFormats.includes(downloadFormat) || (customizeCover && (coverDefaultsLoading || !!coverDefaultsError))" @click="startDownload">{{ t('assetDetail.formatDownloadAction') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
  <v-dialog :model-value="coverEditing!==null" max-width="600" :persistent="coverSaving" @update:model-value="value=>{if(!value&&!coverSaving) coverEditing=null}">
    <v-card><v-card-title>{{ t('assetDetail.coverStyleEdit') }}</v-card-title><v-card-text>
      <p class="mb-4 text-body-2">{{ t('assetDetail.coverStyleHint') }}</p>
      <v-alert v-if="!coverEditing?.generatedCover?.layout" type="warning" variant="tonal" class="mb-4">{{ t('assetDetail.coverStyleUnknown') }}</v-alert>
      <v-alert v-if="coverError" type="warning" variant="tonal" class="mb-4">{{ coverError }}</v-alert>
      <CoverStyleFields v-model="coverStyle" :disabled="coverSaving"/>
    </v-card-text><v-card-actions><v-btn :disabled="coverSaving" @click="coverEditing=null">{{ t('common.cancel') }}</v-btn><v-spacer/>
      <v-btn color="primary" :loading="coverSaving" @click="submitCoverStyle">{{ t('assetDetail.coverStyleApply') }}</v-btn>
    </v-card-actions></v-card>
  </v-dialog>
  <v-dialog :model-value="editing !== null" max-width="680" :persistent="saving"
    @update:model-value="value => { if (!value && !saving) editing = null }">
    <v-card v-if="editing">
      <v-card-title class="edit-version-title">{{ t('assetDetail.chooseCover') }}</v-card-title>
      <v-card-text>
        <v-alert v-if="editError" type="warning" variant="tonal" density="compact" class="mb-3">{{ editError }}</v-alert>
        <v-select v-model="coverAttachmentId" :items="coverOptions" :label="t('assetDetail.versionCover')" :disabled="saving || coversLoading" :loading="coversLoading" class="mt-3">
          <template #item="{ props: itemProps, item }">
            <v-list-item v-bind="itemProps">
              <template v-if="item.raw.previewUrl" #prepend>
                <v-avatar rounded size="48" class="mr-3"><v-img :src="item.raw.previewUrl" cover /></v-avatar>
              </template>
            </v-list-item>
          </template>
        </v-select>
      </v-card-text>
      <v-card-actions>
        <v-btn v-if="editError" variant="text" :disabled="saving || loading" @click="reloadEditor">{{ t('assetDetail.versionReloadEdit') }}</v-btn>
        <v-spacer />
        <v-btn variant="text" :disabled="saving" @click="editing = null">{{ t('common.cancel') }}</v-btn>
        <v-btn color="primary" variant="tonal" :disabled="!canSave" :loading="saving" @click="saveVersion">{{ t('common.save') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.content-versions { padding: 22px; border: 1px solid rgba(var(--v-theme-on-surface), .1); border-radius: 14px; background: rgba(var(--v-theme-surface), .65); }
.versions-heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.versions-heading h3 { display: flex; align-items: center; gap: 8px; font-size: 1rem; margin: 0 0 6px; }
.versions-heading p { font-size: .8rem; line-height: 1.6; opacity: .65; margin: 0; }
.version-list { display: grid; gap: 10px; }
.single-version {padding:8px 0;border:0;background:transparent;}
.single-version .version-item,.single-version .version-item.selected {padding:0;border:0;background:transparent;}
.version-more-menu {display:grid;gap:4px;}
.edit-version-title {padding:20px 24px;white-space:normal;}
.version-item { display: flex; align-items: center; gap: 14px; padding: 14px; border-radius: 10px; border: 1px solid rgba(var(--v-theme-on-surface), .08); }
.version-item.selected { border-color: rgba(var(--v-theme-amber, 255, 193, 7), .35); background: rgba(255, 193, 7, .04); }
.version-info { flex: 1; min-width: 0; }
.version-info strong { display: block; overflow-wrap: anywhere; font-size: .9rem; margin-bottom: 6px; }
.version-meta { display: flex; flex-wrap: wrap; gap: 5px 12px; font-size: .75rem; opacity: .65; }
.version-meta span, .version-meta time { overflow-wrap: anywhere; }
.version-item { flex-wrap: wrap; }
.version-file-list { list-style: none; flex-basis: 100%; margin: 0; padding: 0; display: grid; gap: 4px; }
.version-file-row { display: flex; align-items: center; gap: 10px; padding: 6px 10px; border-radius: 8px; background: rgba(var(--v-theme-on-surface), .03); }
.version-file-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.version-file-name { font-size: .82rem; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.version-file-meta { font-size: .72rem; opacity: .7; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.version-file-actions { display: flex; align-items: center; gap: 2px; flex-shrink: 0; }
@media (max-width: 600px) { .content-versions { padding: 16px; } .version-item { align-items: flex-start; flex-wrap: wrap; } .version-info { flex-basis: 100%; } .version-file-meta { white-space: normal; } }
</style>
