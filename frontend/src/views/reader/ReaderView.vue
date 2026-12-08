<script setup lang="ts">
import { computed, getCurrentInstance, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getAssetDetail, getBookFormatDownloadStatus, prepareBookFormatDownload } from '../../api/endpoints'
import { getCollectionGroup } from '../../api/resourceLibraries'
import type { AssetDetailResponse, FileDetailDTO } from '../../api/types'
import ReaderShell from '../../reader/shell/ReaderShell.vue'
import { EpubAdapter } from '../../reader/adapters/epub/EpubAdapter'
import { PdfAdapter } from '../../reader/adapters/pdf/PdfAdapter'
import { getRecentReading, ServerProgressStore } from '../../reader/progress/ServerProgressStore'
import type { ReaderAdapter } from '../../reader/adapters/adapter'
import type { ReaderSource } from '../../reader/model/types'
import { fingerprintMatches } from '../../reader/model/locator'
import CbzReader from '../../components/reader/CbzReader.vue'
import { navigatePageReturn, validReturnPath } from '../../composables/usePageReturn'
import { isOnlineReadingFormat, preferredReadingFile } from '../../reader/model/readingFiles'
import { canReadFileOnline } from '../../utils/assetFiles'
import { extractApiError } from '../../utils/apiError'
import { isAxiosError } from 'axios'

const route = useRoute()
const router = useRouter()
const context = getCurrentInstance()!.appContext
const store = new ServerProgressStore()
const detail = shallowRef<AssetDetailResponse | null>(null)
const source = shallowRef<ReaderSource | null>(null)
const adapter = shallowRef<ReaderAdapter | null>(null)
const loading = ref(true)
const preparingEpub = ref(false)
const conversionRun = ref<{ jobId: string; runId: string } | null>(null)
const error = ref('')
const notFound = ref(false)
const session = ref(0)
const meta = computed(() => ({ title: detail.value?.effectiveTitle || detail.value?.asset.title || '在线阅读',
  authorsText: (detail.value?.displayCreators ?? detail.value?.creators ?? []).filter(c => c.role === 'AUTHOR').map(c => c.name).join('、') }))
const comicHref = computed(() => {
  const input = source.value
  const location = input?.initialLocation
  return input && location?.position.kind === 'cbz-section' && fingerprintMatches(location, input.renditionFingerprint)
    ? location.position.href : null
})
let generation = 0
let progressRequest: AbortController | undefined

async function prepareEpub(assetId: string, versionId: string, signal: AbortSignal): Promise<string> {
  let result = (await prepareBookFormatDownload(assetId, versionId, 'EPUB', signal)).data
  for (;;) {
    signal.throwIfAborted()
    if (result.jobId && result.runId) conversionRun.value = { jobId: result.jobId, runId: result.runId }
    if (result.status === 'READY' && result.fileId) return result.fileId
    if (result.status === 'OUTDATED') {
      result = (await prepareBookFormatDownload(assetId, versionId, 'EPUB', signal)).data
      continue
    }
    if (result.status !== 'WAITING' || !result.runId) throw new Error('EPUB 生成未完成，请查看处理记录后重试')
    preparingEpub.value = true
    await new Promise(resolve => setTimeout(resolve, 1500))
    signal.throwIfAborted()
    result = (await getBookFormatDownloadStatus(assetId, versionId, 'EPUB', result.runId, signal)).data
  }
}

async function open(): Promise<void> {
  const gen = ++generation
  progressRequest?.abort()
  const request = new AbortController()
  progressRequest = request
  loading.value = true; error.value = ''; notFound.value = false; source.value = null; adapter.value = null
  preparingEpub.value = false
  conversionRun.value = null
  const assetId = String(route.params.id)
  const requestedVersion = typeof route.query.versionId === 'string' ? route.query.versionId : undefined
  const explicitFile = typeof route.query.fileId === 'string' ? route.query.fileId : null
  const groupId = typeof route.query.groupId === 'string' ? route.query.groupId : null
  const library = typeof route.query.lib === 'string' ? route.query.lib : undefined
  try {
    const [response, recent] = await Promise.all([
      getAssetDetail(assetId, requestedVersion),
      explicitFile || groupId ? [] : getRecentReading({ assetId, versionId: requestedVersion, library }, request.signal).catch(() => []),
    ])
    if (gen !== generation) return
    let { data } = response
    if (requestedVersion && data.contentVersionId !== requestedVersion) throw new Error('所选阅读版本已不可用')
    let wanted = explicitFile
    if (!wanted && groupId) {
      const { data: group } = await getCollectionGroup(groupId)
      if (gen !== generation) return
      if (group.assetId !== assetId) throw new Error('版本组不属于当前作品')
      const preferred = group.versionTraits.preferredReadingFileId
      if (typeof preferred === 'string') wanted = preferred
    }
    const last = recent[0]
    const lastFile = last && data.files.find(f => f.id === last.fileId && canReadFileOnline(f)
      && (f.contentVersionId ?? null) === last.versionId)
    let file: FileDetailDTO | undefined = wanted
      ? data.files.find(f => f.id === wanted && isOnlineReadingFormat(f.mediaFormat)
          && (!requestedVersion || f.contentVersionId === requestedVersion))
      : lastFile ?? preferredReadingFile(data.files.filter(f => canReadFileOnline(f)
          && (requestedVersion ? f.contentVersionId === requestedVersion
            : !data.contentVersionId || !f.contentVersionId || f.contentVersionId === data.contentVersionId)))
    if (!file) throw new Error('该版本没有可阅读的文件，请返回详情检查资源或选择其他版本')
    if (file.contentVersionId && file.contentVersionId !== data.contentVersionId && !requestedVersion) {
      const versionDetail = await getAssetDetail(assetId, file.contentVersionId)
      if (gen !== generation) return
      data = versionDetail.data
    }
    detail.value = data
    let textSource: FileDetailDTO | undefined
    if (file.mediaFormat === 'TXT') {
      const text = file
      textSource = text
      const version = text.contentVersionId ?? data.contentVersionId
      if (!version) throw new Error('该 TXT 尚无可转换的正文版本，请先整理原件')
      const originalEpub = data.files.find(item => item.contentVersionId === version
        && item.mediaFormat === 'EPUB' && item.publicationPurpose !== 'CONVERSION' && canReadFileOnline(item))
      if (originalEpub) file = originalEpub
      else {
        const id = await prepareEpub(assetId, version, request.signal)
        file = data.files.find(item => item.id === id)
        if (!file || conversionRun.value) {
          const refreshed = await getAssetDetail(assetId, version)
          if (gen !== generation) return
          data = refreshed.data
          detail.value = data
          file = data.files.find(item => item.id === id)
        }
        if (!file) throw new Error('EPUB 已生成，暂时无法读取文件详情，请重试')
      }
    }
    const versionId = file.contentVersionId ?? `file-${file.id}`
    const initialLocation = await store.load({ assetId, versionId, fileId: file.id }, request.signal)
    let initialChapterTitle: string | undefined
    if (textSource && !initialLocation) {
      const text = textSource
      const previous = await store.load({
        assetId, versionId: text.contentVersionId ?? `file-${text.id}`, fileId: text.id,
      }, request.signal)
      if (previous?.position.kind === 'txt-offset'
          && fingerprintMatches(previous, text.contentHash ?? `${text.id}:${text.fileSize}`))
        initialChapterTitle = previous.chapterTitle
    }
    if (gen !== generation) return
    const name = file.fileName || `document.${file.mediaFormat?.toLowerCase()}`
    source.value = { assetId, contentVersionId: versionId, fileId: file.id, fileName: name,
      format: file.mediaFormat as ReaderSource['format'],
      url: `/api/assets/${assetId}/reader-source/${file.id}/${encodeURIComponent(name)}`,
      renditionFingerprint: file.contentHash ?? `${file.id}:${file.fileSize}`, initialLocation, initialChapterTitle }
    adapter.value = file.mediaFormat === 'EPUB' ? new EpubAdapter(context)
      : file.mediaFormat === 'PDF' ? new PdfAdapter(context) : null
    session.value++
  } catch (failure) {
    if (gen === generation) {
      const problem = extractApiError(failure, '阅读文件加载失败')
      const missingAsset = (isAxiosError(failure) && failure.response?.status === 404)
        || /asset not found/i.test(problem.message)
      notFound.value = missingAsset
      error.value = missingAsset
        ? '该作品不存在或已被删除，可能已被重新整理入库。'
        : (failure instanceof Error && !isAxiosError(failure) ? failure.message : problem.message)
      if (problem.jobId && problem.runId) conversionRun.value = { jobId: problem.jobId, runId: problem.runId }
    }
  } finally { if (gen === generation) loading.value = false }
}
function back(): void {
  const taskSource = validReturnPath(router, route.query.returnTo)
  if (taskSource && ['PipelineTaskDetail', 'Library'].includes(String(router.resolve(taskSource).name))) {
    navigatePageReturn(router, taskSource)
    return
  }
  if (notFound.value) {
    void router.push('/')
    return
  }
  void router.push({ path: `/asset/${route.params.id}`, query: typeof route.query.lib === 'string' ? { lib: route.query.lib } : {} })
}
watch(() => [route.params.id, route.query.fileId, route.query.versionId, route.query.groupId, route.query.lib], () => { void open() }, { immediate: true })
onBeforeUnmount(() => { generation++; progressRequest?.abort() })
</script>

<template>
  <div class="reader-page">
    <div v-if="loading || error" class="reader-state" :role="error ? 'alert' : 'status'">
      <div class="reader-state-card">
        <v-progress-circular v-if="loading" indeterminate color="primary" size="34" />
        <div v-else class="reader-state-icon" :class="notFound ? 'is-muted' : 'is-error'">
          <v-icon :icon="notFound ? 'mdi-book-off-outline' : 'mdi-alert-circle-outline'" size="28" />
        </div>
        <h2 v-if="error" class="reader-state-title">{{ notFound ? '作品不存在或已删除' : '无法打开阅读文件' }}</h2>
        <p class="reader-state-desc">{{ loading ? (preparingEpub ? '正在生成 EPUB，完成后会自动打开…' : '正在打开阅读文件…') : error }}</p>
        <v-btn v-if="conversionRun" variant="text" size="small"
          :to="{ name: 'PipelineJobDetail', params: { id: conversionRun.jobId }, query: { runId: conversionRun.runId, returnTo: route.fullPath } }">
          查看转换记录
        </v-btn>
        <div v-if="error" class="reader-state-actions">
          <v-btn v-if="notFound" color="primary" variant="flat" prepend-icon="mdi-home-outline" @click="router.push('/')">返回资料库首页</v-btn>
          <v-btn v-else color="primary" variant="flat" prepend-icon="mdi-refresh" @click="open">重试</v-btn>
          <v-btn v-if="notFound" variant="tonal" @click="open">重试</v-btn>
          <v-btn v-else variant="tonal" @click="back">返回详情</v-btn>
        </div>
      </div>
    </div>
    <ReaderShell v-else-if="source && adapter" :key="session" :source="source" :adapter="adapter" :meta="meta" :store="store" @back="back" />
    <div v-else-if="source?.format === 'CBZ'" class="reader-comic">
      <v-btn class="reader-comic-back" @click="back">返回详情</v-btn>
      <CbzReader :key="session" :url="source.url" :initial-href="comicHref"
        @section="(section, href) => store.save({ assetId: source!.assetId, versionId: source!.contentVersionId, fileId: source!.fileId }, { position: { kind: 'cbz-section', section, href }, renditionFingerprint: source!.renditionFingerprint, updatedAt: new Date().toISOString() })"
        @error="message => error = message" />
    </div>
  </div>
</template>

<style scoped>
.reader-page { position: fixed; inset: 0; z-index: 1100; height: 100dvh; background: rgb(var(--v-theme-background, 16, 18, 20)); }
.reader-state { min-height: 100%; display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 24px; text-align: center; }
.reader-state-card { width: 100%; max-width: 440px; padding: 32px 28px; border-radius: 16px; border: 1px solid rgb(var(--v-theme-border-color, 44, 48, 56)); background: rgb(var(--v-theme-surface, 23, 26, 30)); display: flex; flex-direction: column; align-items: center; gap: 12px; color: rgb(var(--v-theme-on-surface, 230, 228, 222)); }
.reader-state-icon { width: 56px; height: 56px; border-radius: 16px; display: grid; place-items: center; margin-bottom: 4px; }
.reader-state-icon.is-muted { background: rgb(var(--v-theme-surface-variant, 34, 38, 45)); color: rgb(var(--v-theme-on-surface-variant, 154, 160, 172)); }
.reader-state-icon.is-error { background: rgba(var(--v-theme-error, 239, 68, 68), 0.14); color: rgb(var(--v-theme-error, 239, 68, 68)); }
.reader-state-title { margin: 0; font-family: var(--font-serif, serif); font-size: 19px; font-weight: 600; }
.reader-state-desc { margin: 0; font-size: 13.5px; line-height: 1.65; color: rgb(var(--v-theme-on-surface-variant, 154, 160, 172)); }
.reader-state-actions { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 10px; margin-top: 8px; }
.reader-comic { height: 100%; }
.reader-comic-back { position: absolute; top: 12px; left: 12px; z-index: 2; }
</style>
