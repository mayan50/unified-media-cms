<script setup lang="ts">
import AudiobookPlayer from '../../components/library/AudiobookPlayer.vue'
import { bookFileName } from '@/utils/bookFileName'
import {useRecentBrowsingStore} from '@/stores/recentBrowsing'
import {readPageViewState,savePageViewState} from '@/utils/pageViewState'
import {completionStatusLabel} from '@/utils/completionStatus'
import { ref, computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { isAxiosError } from 'axios'
import { getAssetDetail, getAssetRecommendations, deleteAsset, reprocessFile, updateReadingStatus } from '../../api/endpoints'
import { listGroupsByAsset, type GroupSummary } from '../../api/resourceLibraries'
import { organizationModeLabel } from '../../utils/rlLabels'
import type { AssetDetailResponse, AssetRecommendation, FileDetailDTO } from '../../api/types'
import { useToast } from '../../composables/useToast'
import AssetInspectorModal from '../../components/AssetInspectorModal.vue'
import AssetEditDialog from '../../components/AssetEditDialog.vue'
import AssetDeleteDialog from '../../components/AssetDeleteDialog.vue'
import AssetArchiveDeleteDialog from '../../components/library/AssetArchiveDeleteDialog.vue'
import ScrapeSearchPanel from '../../components/ScrapeSearchPanel.vue'
import MergeDialog from '../../components/MergeDialog.vue'
import { findDuplicates, type DuplicateInfo } from '../../api/merge'
import { formatDate as formatDateUtil, formatDuration as formatDurationUtil, formatFileSize as formatFileSizeUtil, formatWordCount, getPlaceholderCoverUrl } from '../../utils/format'
import { CreatorRole } from '@/constants/creator-role'
import { AttachmentRole } from '@/constants/media'
import { useDictStore } from '@/stores/dict'
import { useAssetEdit } from '@/composables/useAssetEdit'
import { usePageReturn } from '@/composables/usePageReturn'
import { extractApiError } from '@/utils/apiError'
import BookContentVersionsPanel from '@/components/BookContentVersionsPanel.vue'
import BookWorkCoverControl from '@/components/BookWorkCoverControl.vue'
import WorkSeriesPanel from '@/components/library/WorkSeriesPanel.vue'
import BookCoverArt from '@/components/library/BookCoverArt.vue'
import BookWorkGroupPanel from '@/components/BookWorkGroupPanel.vue'
import BookTaxonomySources from '@/components/BookTaxonomySources.vue'
import {sourceLabel,sourceUrl,isSerialPlatform} from '@/utils/bookSourcePresentation'
import {plainTextParagraphs} from '@/utils/textDisplay'
import {preferredReadingFile} from '@/reader/model/readingFiles'
import {fileFormatIcon as fileFormatIconUtil,fileDownloadUrl as fileDownloadUrlUtil,fileSourceLabel,canReadFileOnline} from '@/utils/assetFiles'

const { t, locale } = useI18n()

const route = useRoute()
const router = useRouter()
const { returnToSource } = usePageReturn('/', path => !path.split('?')[0]?.startsWith('/asset/'))
const dictStore = useDictStore()
const { toast } = useToast()

// === Asset edit composable (singleton, shared with AssetEditDialog) ===
const {
  editDialog, editSaving, editForm,
  editError, editContentVersionId, editAssetId, editSession,
  editTags, editCategories, editAuthors, editTranslators, editExternalIds,
  authorSearch, translatorSearch, editLocked, externalIdSources,
  allLanguages, allCreators, allTags, allCategories, creatorNameItems,
  loadRefData, openEditDialog, saveEdit,
  addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
} = useAssetEdit()

// === Data ===
const loading = ref(true)
const loadError=ref(false)
const loadNotFound=ref(false)
const loadErrorMessage=ref('')
const detail = ref<AssetDetailResponse | null>(null)
const recentBrowsing=useRecentBrowsingStore()
const recommendations = ref<AssetRecommendation[]>([])
const activeTab = ref('overview')
const versionsPanel = ref<InstanceType<typeof BookContentVersionsPanel> | null>(null)
const workGroupPanel = ref<InstanceType<typeof BookWorkGroupPanel> | null>(null)
const versionRefreshing = ref(false)
const versionReloadError = ref(false)

async function onVersionSelected() {
  const id = route.params.id as string
  versionRefreshing.value = true
  versionReloadError.value = false
  try {
    const { data } = await getAssetDetail(id)
    if (id === route.params.id) {detail.value = data;restoreBookView(id,data)}
  } catch {
    if (id === route.params.id) versionReloadError.value = true
    toast.error(t('toast.loadFailed'))
  }
  finally { versionRefreshing.value = false }
}

// ── Duplicates / Merge ──
const duplicates = ref<DuplicateInfo[]>([])
const mergeDialogVisible = ref(false)
const mergeSourceIds = ref<string[]>([])

// ── 收藏版本组入口（多存储资源库）：同作品不同库/多版本各自独立，保留归属，不做同名合并 ──
const collectionGroups = ref<GroupSummary[]>([])
const primaryBreadcrumbLibrary = computed(() => {
  const libQuery = typeof route.query.lib === 'string' ? route.query.lib : null
  const matched = libQuery ? collectionGroups.value.find(g => g.libraryId === libQuery) : collectionGroups.value[0]
  return matched ? { id: matched.libraryId, name: matched.libraryName } : null
})
const breadcrumbMediaLabel = computed(() => {
  const mt = asset.value?.mediaType
  if (mt === 'BOOK') return t('mediaType.book', '图书')
  if (mt === 'COMIC') return t('mediaType.comic', '漫画')
  if (mt === 'AUDIO' || mt === 'AUDIOBOOK') return t('audiobook.mediaType')
  if (mt === 'VIDEO') return t('mediaType.video', '视频')
  return ''
})
const isAudiobook = computed(() => ['AUDIO', 'AUDIOBOOK'].includes(asset.value?.mediaType ?? ''))
function openAudiobookPlayer() {
  const player = document.getElementById('asset-audiobook-player')
  player?.focus({ preventScroll: true })
  player?.scrollIntoView({ block: 'start' })
}
async function fetchCollectionGroups(id: string) {
  try {
    const { data } = await listGroupsByAsset(id)
    if (id === route.params.id) collectionGroups.value = data
  } catch { /* 入口加载失败不阻塞主详情 */ }
}
function groupMeta(g: GroupSummary) {
  return [organizationModeLabel(t, g.organizationMode), g.libraryName,
          t('assetDetail.entriesCount', { count: g.entryCount })].filter(Boolean).join(' · ')
}

async function fetchDuplicates(id: string) {
  try {
    const { data } = await findDuplicates(id)
    if (id === route.params.id) duplicates.value = data
  } catch { /* silent */ }
}

function openMergeFromDuplicate(otherId: string) {
  if(detail.value?.asset.mediaType==='BOOK'){void workGroupPanel.value?.openAssociation(otherId);return}
  const currentId = route.params.id as string
  mergeSourceIds.value = [otherId]
  mergeDialogVisible.value = true
}

function onMerged() {
  mergeDialogVisible.value = false
  duplicates.value = []
  // Reload the detail
  const id = route.params.id as string
  getAssetDetail(id).then(({ data }) => { detail.value = data }).catch(() => {})
}

// ── Chapter pagination ──
const CHAPTER_PAGE_SIZE = 50       // 每组 50 章
const TAG_WINDOW_SIZE = 10         // 每页显示 10 个标签（最多 500 章）
const chapterActiveGroup = ref(0)  // 当前选中的标签索引
const chapterTagPage = ref(0)      // 当前标签窗口页码
function restoreBookView(id:string,data:AssetDetailResponse){
  const saved=readPageViewState(`asset:${id}:${data.contentVersionId||''}`)
  activeTab.value=typeof saved.tab==='string'&&['overview','files','chapters','reviews','metadata'].includes(saved.tab)?saved.tab:'overview'
  chapterActiveGroup.value=typeof saved.group==='number'&&Number.isInteger(saved.group)?Math.max(0,Math.min(saved.group,Math.ceil((data.mediaTracks?.length||0)/CHAPTER_PAGE_SIZE)-1)):0
  chapterTagPage.value=Math.floor(chapterActiveGroup.value/TAG_WINDOW_SIZE)
}

const chapterTotal = computed(() => tracks.value.length)
const chapterGroupCount = computed(() => Math.ceil(chapterTotal.value / CHAPTER_PAGE_SIZE))
const chapterTagPageCount = computed(() => Math.ceil(chapterGroupCount.value / TAG_WINDOW_SIZE))

/** 当前标签窗口内的标签列表 */
const chapterGroupTags = computed(() => {
  const start = chapterTagPage.value * TAG_WINDOW_SIZE
  const end = Math.min(start + TAG_WINDOW_SIZE, chapterGroupCount.value)
  const tags: { index: number; label: string; from: number; to: number }[] = []
  for (let i = start; i < end; i++) {
    const from = i * CHAPTER_PAGE_SIZE + 1
    const to = Math.min((i + 1) * CHAPTER_PAGE_SIZE, chapterTotal.value)
    tags.push({ index: i, label: `${from}-${to}`, from, to })
  }
  return tags
})

/** 当前组内展示的章节 */
const visibleTracks = computed(() => {
  const start = chapterActiveGroup.value * CHAPTER_PAGE_SIZE
  const end = Math.min(start + CHAPTER_PAGE_SIZE, chapterTotal.value)
  return tracks.value.slice(start, end)
})

function selectChapterGroup(index: number) {
  chapterActiveGroup.value = index
}

function chapterTagPrev() {
  if (chapterTagPage.value > 0) chapterTagPage.value--
}
function chapterTagNext() {
  if (chapterTagPage.value < chapterTagPageCount.value - 1) chapterTagPage.value++
}

watch([activeTab,chapterActiveGroup,chapterTagPage],()=>{
  if(!loading.value&&detail.value)savePageViewState(`asset:${route.params.id}:${detail.value.contentVersionId||''}`,{tab:activeTab.value,group:chapterActiveGroup.value,tagPage:chapterTagPage.value})
})

// Want-to-read / Already-read (localStorage)
const readingStatus = ref<'none' | 'want' | 'reading' | 'done'>('none')
const readingSaving=ref(false)

// Delete dialog
const deleteDialog = ref(false)
const archiveDeleteDialog = ref(false)
const deleting = ref(false)

// Asset Inspector Modal
const inspectorOpen = ref(false)
const inspectorDefaultTab = ref('artwork')
const inspectorDefaultRole = ref<string>(AttachmentRole.COVER)

// === Scrape Search ===
const showScrapePanel = ref(false)

// === Computed ===
// RF-2：effective* 是后端给出的最终展示值（含组明确清除→null/空、未提供→拥有者链回退）。
// 前端不再做 effective ?? 旧值 的二次回退——组明确清除后旧简介/旧年份不得在页面复活。
const asset = computed(() => detail.value?.asset ? {
  ...detail.value.asset,
  title: detail.value.effectiveTitle ?? '',
  summary: detail.value.effectiveSummary ?? '',
} : undefined)
/** 简介含 HTML 时以安全纯文本段落显示，原始 effectiveSummary 保持不变、不写回。 */
const summaryParagraphs = computed(() => plainTextParagraphs(asset.value?.summary))
const bookDetail = computed(() => detail.value?.bookDetail)
const languageLabel=computed(()=>{
  const value=bookDetail.value?.language
  if(!value)return ''
  try{return new Intl.DisplayNames([locale.value],{type:'language'}).of(value)||value}
  catch{return value}
})
const completionLabel = computed(() => {
  return completionStatusLabel(bookDetail.value?.completionStatus,key=>t(key))
})
// ER-2：展示区读 display* 投影（组采用资料补接结果）；可编辑资料（detail.creators 等）
// 始终是拥有者原值，仅供编辑器加载。展示与编辑来源不同时各取其位，互不冒充。
const creators = computed(() => detail.value ? (detail.value.displayCreators ?? detail.value.creators ?? []) : [])
const tags = computed(() => detail.value ? (detail.value.displayTags ?? detail.value.tags ?? []) : [])
const categories = computed(() => detail.value ? (detail.value.displayCategories ?? detail.value.categories ?? []) : [])
const tagsExpanded = ref(false)
// RF-2/RF-4：展示来源状态（后端 displaySources：字段→决定落位的收藏组 id）。键存在＝组已
// 表态（有效值或明确清除），展示即最终值；页面据此提示"展示值来自资料库整理补充"，并提供
// 进入该组整理资料的入口；明确清除的字段不会再回退拥有者旧值。
const GROUP_FIELD_LABEL_KEYS: Record<string, string> = {
  title: 'assetDetail.title',
  summary: 'assetDetail.description',
  author: 'assetDetail.creators',
  tags: 'assetDetail.tags',
  categories: 'assetDetail.category',
  publishYear: 'assetEdit.publishYear',
  cover: 'assetDetail.coverLabel',
}
const groupSourcedFields = computed(() => Object.entries(detail.value?.displaySources ?? {})
  .filter(([field]) => Boolean(GROUP_FIELD_LABEL_KEYS[field]))
  .map(([field, gid]) => ({ field, gid, label: t(GROUP_FIELD_LABEL_KEYS[field]) })))
const displayTags = computed(() => {
  const seen = new Set(categories.value.map(c => c.name.trim()))
  return tags.value.filter(tag => {
    const name = tag.name.trim()
    if (!name || seen.has(name)) return false
    seen.add(name)
    return true
  })
})
const externalIds = computed(() => detail.value?.externalIds || [])
const serialPlatform=computed(()=>asset.value?.mediaType==='BOOK'&&isSerialPlatform(bookDetail.value?.publisher,externalIds.value,bookDetail.value?.extraData?.isbn))
const publisherLabel=computed(()=>t(serialPlatform.value?'assetDetail.serialPlatform':'assetDetail.publisher'))
// Managed text is an internal storage representation, not an original-format file.
const files = computed(() => (detail.value?.files || []).filter(file=>file.publicationPurpose!=='BOOK_DOCUMENT'))
// 按内容版本归组实际文件，供「文件与版本」逐版本展示；归属缺失的另行单列。
const versionFiles = computed(() => {
  const map: Record<string, FileDetailDTO[]> = {}
  for (const f of files.value) {
    if (!f.contentVersionId) continue
    ;(map[f.contentVersionId] ??= []).push(f)
  }
  return map
})
// 每个版本可在线阅读的首选文件（含受管正文，只在同版本文件中选取，不跨版本借用）。
// 版本行据此提供逐版本「阅读」入口；无可读文件的版本如实不显示。
const versionReadFiles = computed(() => {
  const readable: Record<string, FileDetailDTO[]> = {}
  for (const f of detail.value?.files ?? []) {
    if (!f.contentVersionId || !canReadOnline(f)) continue
    ;(readable[f.contentVersionId] ??= []).push(f)
  }
  const map: Record<string, FileDetailDTO> = {}
  for (const [versionId, list] of Object.entries(readable)) {
    const preferred = preferredReadingFile(list)
    if (preferred) map[versionId] = preferred
  }
  return map
})
const unversionedFiles = computed(() => files.value.filter(f => !f.contentVersionId))
const tracks = computed(() => detail.value?.mediaTracks || [])
const reviews = computed(() => detail.value?.mediaReviews || [])

const authors = computed(() => creators.value.filter(c => c.role === CreatorRole.AUTHOR).map(c => c.name))
const otherCreators = computed(() => creators.value.filter(c => c.role !== CreatorRole.AUTHOR))

// === Helpers ===
function getCoverUrl() {
  if (detail.value?.coverProxyUrl) return detail.value.coverProxyUrl
  if (asset.value?.coverUrl) return asset.value.coverUrl
  const title = asset.value?.title || 'B'
  return getPlaceholderCoverUrl(title, 200, 280)
}

// 文件展示与下载逻辑与版本面板共用一套（src/utils/assetFiles.ts）。
const formatIcon=fileFormatIconUtil
const getFileDownloadUrl=fileDownloadUrlUtil
const canReadOnline=canReadFileOnline
const getSourceInfo=fileSourceLabel
// 优先读取当前版本原书；无原书时沿用已有受管正文，不跨版本选用文件。
const primaryReadableFile = computed<FileDetailDTO | null>(() => {
  const all = detail.value?.files ?? []
  const current = all.filter(f => canReadOnline(f) && (!f.contentVersionId || f.contentVersionId === detail.value?.contentVersionId))
  return preferredReadingFile(current) ?? null
})
function openPrimaryReader() {
  if (primaryReadableFile.value) void router.push({ name: 'AssetReader', params: { id: asset.value?.id ?? route.params.id } })
}
function openReader(f: FileDetailDTO) {
  router.push({ name: 'AssetReader', params: { id: asset.value?.id ?? route.params.id }, query: { fileId: f.id, versionId: f.contentVersionId ?? undefined } })
}

/** 下载文件 */
function downloadFile(f: FileDetailDTO) {
  const url = getFileDownloadUrl(f)
  if (!url) {
    toast.error(t('toast.operationFailed'))
    return
  }
  // 用隐藏 <a> 触发浏览器下载
  const a = document.createElement('a')
  a.href = url
  a.download = bookFileName(asset.value?.title, f.fileName, f.publicationPurpose)
  a.target = '_blank'
  a.rel = 'noopener'
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  toast.success(t('assetDetail.downloadStarted'))
}

const failedRelatedCovers=ref(new Set<string>())
function getRecCoverUrl(rec: AssetRecommendation) {
  const source=rec.coverProxyUrl||rec.coverUrl
  if (source&&!failedRelatedCovers.value.has(source)) return source
  return getPlaceholderCoverUrl(rec.title || 'B', 160, 224)
}
function relatedReasons(rec:AssetRecommendation){
  const keys={AUTHOR:'relatedAuthor',SERIES:'relatedSeries',TAG:'relatedTag',CATEGORY:'relatedCategory'}
  return (rec.reasons||[]).filter(reason=>keys[reason.kind]&&reason.value?.trim()).slice(0,2).map(reason=>t('assetDetail.'+keys[reason.kind],{value:reason.value}))
}

/** 重产出相关 */
const reprocessingFileId = ref<string | null>(null)

function canReprocess(f: FileDetailDTO): boolean {
  const md = f.mediaDetails as Record<string, unknown> | null
  if (!md) return false
  // 只展示实际支持、已绑定正文版本的转换操作，不用 producerNode 猜执行链。
  const role = md.assetRole as string
  // 正式正文是整理底座，不是可通过旧文件重产出接口再生成的转换产物。
  return role === 'CONVERTED_DOCUMENT'
    && f.publicationPurpose === 'CONVERSION' && !!f.contentVersionId
}

async function handleReprocess(f: FileDetailDTO) {
  const id = route.params.id as string
  if (!id || reprocessingFileId.value) return
  reprocessingFileId.value = f.id
  try {
    const res = await reprocessFile(id, f.id)
    if (res.data.success) {
      toast.success(t('assetDetail.reprocessSubmitted'))
      await router.push({ path: `/workshop/pipeline/jobs/${res.data.jobId}`, query: { runId: res.data.runId, returnTo: route.fullPath } })
    } else {
      toast.error(t('toast.operationFailed'))
    }
  } catch (e: unknown) {
    toast.error(extractApiError(e,t('toast.operationFailed')).message)
  } finally {
    reprocessingFileId.value = null
  }
}

function formatDuration(ms: number | null) { return formatDurationUtil(ms) }
function formatDate(d: string | null) { return formatDateUtil(d, 'datetime') }
function formatFileSize(bytes: number | null) { return formatFileSizeUtil(bytes) }

async function toggleReadingStatus(status: 'want' | 'reading' | 'done') {
  if(readingSaving.value)return
  const id = route.params.id as string
  readingSaving.value=true
  try {const {data}=await updateReadingStatus(id,readingStatus.value===status?'none':status,readingStatus.value)
    if(id===route.params.id)readingStatus.value=data.status
  }catch{if(id===route.params.id)toast.error(t('readingStatus.saveFailed'))}
  finally{readingSaving.value=false}
}

// === Edit helpers (bridge between useAssetEdit and this view) ===
/**
 * RF-4/RF-4a：编辑对话框的保存效果说明按 displaySources 键判定——只要该字段的页面展示
 * 由资料库整理资料决定（组已表态：有效值或明确清除），无论打开时展示值与拥有者值是否
 * 相同，都列出该字段，说明“此处编辑拥有者资料、页面展示仍优先整理资料”，避免用户把
 * 保存后展示未变化误判为保存失效。显式版本编辑（displaySources 为空）保持隔离，
 * 不出现本提示；不比较当前值差异，因此编辑过程中把值改成不同也无需重新判断。
 */
function groupDisplayNoteFields(data: AssetDetailResponse): string[] {
  const sources = data.displaySources ?? {}
  const out: string[] = []
  for (const field of ['title', 'summary', 'publishYear', 'author', 'tags', 'categories']) {
    if (!sources[field]) continue
    const key = GROUP_FIELD_LABEL_KEYS[field]
    if (key && !out.includes(t(key))) out.push(t(key))
  }
  return out
}
function handleOpenEditDialog() {
  if(detail.value) openOwnedEditor(detail.value)
}
async function handleEditVersion(versionId:string) {
  const owner=asset.value?.id
  if(!owner || versionRefreshing.value) return
  versionRefreshing.value=true
  try {
    const {data}=await getAssetDetail(owner,versionId)
    if(asset.value?.id!==owner || String(route.params.id)!==owner) return
    if(data.contentVersionId!==versionId) throw new Error('Edition unavailable')
    openOwnedEditor(data)
  } catch(failure) {toast.error(extractApiError(failure,t('assetDetail.versionEditFailed')).message)}
  finally {if(asset.value?.id===owner) versionRefreshing.value=false}
}
function openOwnedEditor(data: AssetDetailResponse) {
  openEditDialog({
    contentVersionId: data.contentVersionId,
    contentVersionRevision: data.contentVersionRevision,
    asset: data.asset,
    bookDetail: data.bookDetail,
    creators: data.creators,
    externalIds: data.externalIds,
    currentTags: data.tags.map(tag => tag.name),
    currentCategories: data.categories.map(category => category.name),
    displayNote: groupDisplayNoteFields(data),
  })
}
async function reloadOwnedEditor() {
  const id = editAssetId.value, version = editContentVersionId.value, session = editSession.value
  if(!id || id !== asset.value?.id || editSaving.value) return
  editSaving.value = true
  try {
    const { data } = await getAssetDetail(id,version ?? undefined)
    if(!editDialog.value || id !== asset.value?.id || session !== editSession.value) return
    openOwnedEditor(data)
  } catch (failure) {
    if(session === editSession.value) editError.value = extractApiError(failure,t('assetDetail.saveFailed')).message
  } finally { if(session === editSession.value) editSaving.value = false }
}

async function handleSaveEdit() {
  if (!asset.value) return
  const success = await saveEdit(asset.value.id, t)
  if (success) {
    try {
      const { data } = await getAssetDetail(asset.value.id)
      detail.value = data
      await versionsPanel.value?.refresh()
    } catch { /* reload failed, data is saved though */ }
  }
}

// === Scrape Applied ===
/**
 * 资料采用成功后重读作品详情。
 *
 * 采用本身已经保存成功（搜索面板已提示「搜索结果已应用」）；重读详情只是把新资料显示出来。
 * 重读失败不能把已保存说成失败，也不能要求用户重新搜索或再次采用——
 * 这里保留「已保存」的结论，另给一个只重读详情的入口。
 */
const adoptReloadError = ref('')
const adoptReloading = ref(false)

async function reloadAfterAdopt(assetId: string) {
  const generation = assetLoadGeneration
  adoptReloading.value = true
  try {
    const { data } = await getAssetDetail(assetId)
    if (generation !== assetLoadGeneration || assetId !== route.params.id) return
    detail.value = data
    await versionsPanel.value?.refresh()
    if (generation === assetLoadGeneration && assetId === route.params.id) adoptReloadError.value = ''
  } catch (error) {
    if (generation === assetLoadGeneration && assetId === route.params.id) {
      adoptReloadError.value = extractApiError(error, t('assetDetail.adoptReloadFailed')).message
    }
  } finally {
    if (generation === assetLoadGeneration) adoptReloading.value = false
  }
}

async function onScrapeApplied(result?: { assetId: string; versionId: string }) {
  if (!asset.value) return
  if (result && result.assetId !== asset.value.id) {
    await router.replace({ path: `/asset/${result.assetId}`, query: route.query })
    return
  }
  adoptReloadError.value = ''
  await reloadAfterAdopt(asset.value.id)
}

/** 只重读资料：不重新搜索、不再次采用，已采用的资料保持不动。 */
async function reloadAdoptedDetail() {
  if (!asset.value || adoptReloading.value) return
  await reloadAfterAdopt(asset.value.id)
}

// === Inspector ===
function openInspector(tab?: string, role?: string) {
  inspectorDefaultTab.value = tab || 'artwork'
  inspectorDefaultRole.value = role || AttachmentRole.COVER
  inspectorOpen.value = true
}

function onInspectorRefreshed() {
  if (asset.value) {
    getAssetDetail(asset.value.id).then(({ data }) => {
      detail.value = data
    }).catch(() => {})
  }
}

// === Delete ===
/**
 * 移除被拒绝时：后端会给出具体原因（例如作品文件仍被其他收藏组引用），
 * 该原因要留在当前对话框里，用户能看清为什么移除不了、下一步做什么。
 * 只有移除成功才关闭对话框，失败时保持打开，避免用户重开一次才知道原因。
 */
const deleteError = ref('')
const deleteErrorHint = ref('')

/** 共享引用类拒绝带出可执行的下一步；原因本身始终原样展示后端的说法。 */
async function handleDelete() {
  if (!asset.value || deleting.value) return
  const id = asset.value.id
  const generation = assetLoadGeneration
  deleting.value = true
  deleteError.value = ''
  deleteErrorHint.value = ''
  try {
    await deleteAsset(id)
    if (generation !== assetLoadGeneration || id !== route.params.id) return
    deleteDialog.value = false
    toast.success(t('library.deleteSuccess'))
    returnToSource()
  } catch (error) {
    if (generation !== assetLoadGeneration || id !== route.params.id) return
    const reason = extractApiError(error, t('toast.deleteFailed')).message
    deleteError.value = reason
    if (reason.includes('其他收藏组引用')) deleteErrorHint.value = t('assetDelete.hintCollectionShared')
  } finally {
    if (generation === assetLoadGeneration) deleting.value = false
  }
}

/** 关闭对话框时清掉上一次的拒绝原因，避免下次打开看到过期提示。 */
watch(deleteDialog, (open) => {
  if (!open) {
    deleteError.value = ''
    deleteErrorHint.value = ''
  }
})

// === Lifecycle ===
// 确保编辑对话框状态干净（单例 composable 在页面切换时可能残留旧状态）
editDialog.value = false

// Refresh after saved/adopted bibliography changes too; stale requests cannot restore old cards.
watch(detail,async(current,_previous,onCleanup)=>{
  let valid=true;onCleanup(()=>{valid=false})
  recommendations.value=[]
  const id=current?.asset.id
  if(!id||id!==route.params.id)return
  try{const {data}=await getAssetRecommendations(id);if(valid&&id===route.params.id)recommendations.value=data}
  catch{/* Optional associations never block the work itself. */}
})

let assetLoadGeneration=0
async function loadAsset(id:string) {
  const current=++assetLoadGeneration
  adoptReloadError.value = ''
  adoptReloading.value = false
  deleteDialog.value = false
  archiveDeleteDialog.value = false
  deleting.value = false
  loadError.value=false
  loadNotFound.value=false
  loadErrorMessage.value=''
  loading.value = true; detail.value = null; recommendations.value = []; duplicates.value = []; collectionGroups.value = []
  editDialog.value = false
  readingStatus.value = 'none'; versionReloadError.value = false; showScrapePanel.value = false
  activeTab.value = 'overview'; chapterActiveGroup.value = 0; chapterTagPage.value = 0
  try {
    const { data } = await getAssetDetail(id)
    if (current!==assetLoadGeneration||id !== route.params.id) return
    detail.value = data
    void fetchCollectionGroups(id)
    recentBrowsing.record(data.asset.id)
    restoreBookView(id,data)
    readingStatus.value = data.asset.readingStatus??'none'
  } catch (failure) {
    if (current===assetLoadGeneration&&id === route.params.id) {
      loadError.value=true
      const apiErr = extractApiError(failure, t('assetDetail.loadFailed'))
      loadNotFound.value = (isAxiosError(failure) && failure.response?.status === 404)
        || /asset not found/i.test(apiErr.message)
      loadErrorMessage.value = loadNotFound.value
        ? '当前链接对应的作品已不存在，可能已被删除或重新整理入库。'
        : apiErr.message
    }
  } finally {
    if (current===assetLoadGeneration&&id === route.params.id) loading.value = false
  }
  // Check for duplicates
  if (current===assetLoadGeneration&&id === route.params.id&&detail.value) void fetchDuplicates(id)
}
watch(() => route.params.id,value=>void loadAsset(String(value)), { immediate: true })

loadRefData()
</script>

<template>
  <div class="asset-detail-page">
    <v-progress-linear v-if="loading" indeterminate color="primary" class="top-loader" />
    <div v-if="loading && !asset && !loadError" class="detail-loading-placeholder" role="status" :aria-label="t('common.loading')">
      <v-progress-circular indeterminate color="primary" size="28" width="3" />
      <span>{{ t('common.loading') }}</span>
    </div>
    <div v-if="loadError" class="detail-error-wrap" role="alert">
      <div class="detail-error-card">
        <div class="detail-error-icon" :class="loadNotFound ? 'is-muted' : 'is-error'">
          <v-icon :icon="loadNotFound ? 'mdi-book-off-outline' : 'mdi-alert-circle-outline'" size="28" />
        </div>
        <h2 class="detail-error-title">{{ loadNotFound ? '作品不存在或已删除' : t('assetDetail.loadFailed') }}</h2>
        <p class="detail-error-desc">{{ loadErrorMessage || t('assetDetail.loadFailed') }}</p>
        <div class="detail-error-actions">
          <v-btn v-if="loadNotFound" color="primary" variant="flat" prepend-icon="mdi-home-outline" @click="router.push('/')">
            返回资料库首页
          </v-btn>
          <v-btn v-else color="primary" variant="flat" :disabled="loading" prepend-icon="mdi-refresh" @click="loadAsset(String(route.params.id))">
            {{ t('common.retry') }}
          </v-btn>
          <v-btn variant="tonal" @click="returnToSource">{{ t('common.back') }}</v-btn>
        </div>
      </div>
    </div>
    <v-alert v-if="versionReloadError" type="warning" variant="tonal" class="ma-6 detail-inline-alert">
      {{ t('assetDetail.versionDetailsStale') }}
      <v-btn variant="text" :loading="versionRefreshing" @click="onVersionSelected">{{ t('assetDetail.versionRefresh') }}</v-btn>
    </v-alert>

    <template v-if="asset && !loading && !versionReloadError">
      <!-- 极致高斯模糊环境背景层（全屏铺满，不受 padding 限制） -->
      <div class="hero-bg-container">
        <img :src="getCoverUrl()" class="hero-blur-bg" referrerpolicy="no-referrer" />
        <div class="hero-gradient-overlay" />
      </div>

      <!-- 统一内容容器，左右间距只改这里一处 -->
      <div class="detail-body">
        <!-- 资料已采用、但详情重读失败：先确认「已保存」，再给只重读详情的入口 -->
        <v-alert
          v-if="adoptReloadError"
          type="success"
          variant="tonal"
          class="adopt-saved-alert"
          role="status"
          data-testid="adopt-saved-notice"
        >
          <p class="adopt-saved-title">{{ t('assetDetail.adoptSaved') }}</p>
          <p class="adopt-saved-detail adopt-saved-stale" data-testid="adopt-reload-error">
            <v-icon icon="mdi-alert-circle-outline" size="14" class="mr-1" aria-hidden="true" />
            {{ t('assetDetail.adoptReloadFailedHint', { reason: adoptReloadError }) }}
          </p>
          <v-btn
            size="small"
            variant="tonal"
            color="primary"
            class="mt-2"
            :loading="adoptReloading"
            data-testid="adopt-reload-detail"
            @click="reloadAdoptedDetail"
          >{{ t('assetDetail.adoptReload') }}</v-btn>
        </v-alert>
        <!-- 面包屑导航：返回 + 真实归属路径（首页 / 所属资源库 / 媒体类型 / 作品名） -->
        <nav class="page-breadcrumb" aria-label="页面导航">
          <button class="breadcrumb-back-btn" @click="returnToSource" :title="t('common.back')" :aria-label="t('common.back')" data-testid="page-return">
            <v-icon icon="mdi-arrow-left" size="16" />
            <span>{{ t('common.back') }}</span>
          </button>
          <span class="breadcrumb-divider" aria-hidden="true" />
          <span class="breadcrumb-item" @click="router.push('/')">{{ t('nav.home', '首页') }}</span>
          <template v-if="primaryBreadcrumbLibrary">
            <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
            <span class="breadcrumb-item" @click="router.push({ path: '/', query: { lib: primaryBreadcrumbLibrary.id } })">{{ primaryBreadcrumbLibrary.name }}</span>
          </template>
          <template v-if="breadcrumbMediaLabel && asset?.mediaType">
            <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
            <span class="breadcrumb-item" @click="router.push({ path: '/', query: { ...(primaryBreadcrumbLibrary ? { lib: primaryBreadcrumbLibrary.id } : {}), type: asset.mediaType } })">{{ breadcrumbMediaLabel }}</span>
          </template>
          <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
          <span class="breadcrumb-current">{{ asset?.title || t('assetDetail.assetDetailTitle') }}</span>
        </nav>
        <!-- 疑似重复提示 -->
        <div v-if="duplicates.length" class="duplicate-banner">
          <v-icon icon="mdi-content-copy" size="16" color="warning" class="mr-1" />
          <span>{{ t('library.foundDuplicates', { count: duplicates.length }) }}</span>
          <span v-for="dup in duplicates" :key="dup.assetId" class="dup-chip" @click="openMergeFromDuplicate(dup.assetId)">
            {{ dup.title || dup.assetId.substring(0, 8) }}
            <span class="dup-signal">{{ dup.signal === 'contentHash' ? 'MD5' : dup.signal }}</span>
            <v-icon icon="mdi-merge" size="12" class="ml-1" />
          </span>
        </div>
        <!-- Hero 头部 -->
        <div class="hero-section">
          <div class="hero-content">
          <!-- 3D 悬浮封面带流媒体高分角标 -->
          <div class="hero-cover-wrapper">
            <button type="button" class="hero-cover" :aria-label="t('assetDetail.materialManage')" @click="openInspector('artwork', AttachmentRole.COVER)">
              <BookCoverArt
                :src="detail?.coverProxyUrl || asset?.coverUrl || null"
                :title="asset.title"
                :author="authors.join(' / ') || null"
                fit="cover"
              />
              <!-- 封面 hover 编辑遮罩 -->
              <span class="hero-cover-overlay">
                <v-icon icon="mdi-image-edit" size="26" color="white" />
                <span>{{ t('assetDetail.materialManage') }}</span>
              </span>
              <!-- 精美评分角标 -->
              <span v-if="bookDetail?.rating" class="hero-rating-badge">
                <span class="badge-title">{{ t('assetDetail.rating') }}</span>
                <span class="badge-value">{{ bookDetail.rating.toFixed(1) }}</span>
              </span>
            </button>
          </div>

          <!-- 精排信息与控制台 -->
          <div class="hero-info-panel">
            <div class="asset-category-tag">
            </div>

            <h1 class="hero-title">
              {{ asset.title }}
              <span v-if="detail?.effectivePublishYear != null" class="hero-year">
                ({{ detail?.effectivePublishYear }})
              </span>
            </h1>

            <div v-if="asset.tagline" class="hero-tagline">" {{ asset.tagline }} "</div>

            <!-- 元数据标签 -->
            <div class="hero-meta-row">
              <span v-if="authors.length" class="author-highlight">
                <v-icon icon="mdi-account-edit" size="14" class="mr-1" />
                <template v-for="(author,index) in authors" :key="author">
                  <span v-if="index" class="author-separator"> / </span>
                  <router-link class="author-name-link" :to="{name:'AuthorDetail',params:{name:author}}">{{author}}</router-link>
                </template>
              </span>
              <span v-if="bookDetail?.publisher&&authors.length" class="meta-divider">·</span>
              <span v-if="bookDetail?.publisher">{{ bookDetail.publisher }}</span>
              <span v-if="bookDetail?.language&&(authors.length||bookDetail?.publisher)" class="meta-divider">·</span>
              <span v-if="bookDetail?.language" class="lang-tag">{{ languageLabel }}</span>
            </div>

            <!-- 数据快照指标 -->
            <div class="hero-stats-row">
              <span v-if="bookDetail?.pages" class="stat-badge">
                <v-icon icon="mdi-book-open-page-variant-outline" size="14" class="text-amber" />
                {{ bookDetail.pages }} {{ t('assetDetail.pages') }}
              </span>
              <span v-if="bookDetail?.wordCount" class="stat-badge">
                <v-icon icon="mdi-text-box-outline" size="14" class="text-amber" />
                {{ formatWordCount(bookDetail.wordCount, locale) }}
              </span>
              <span v-if="bookDetail?.chapterCount" class="stat-badge">
                <v-icon icon="mdi-format-list-numbered" size="14" class="text-amber" />
                {{ bookDetail.chapterCount }} {{ t('assetDetail.chapters') }}
              </span>
              <span v-if="completionLabel" class="stat-badge status-badge">
                <span class="pulse-dot"></span>
                {{ completionLabel }}
              </span>
            </div>

            <!-- 流媒体控制台交互 -->
            <div class="hero-actions-row">
             <button v-if="isAudiobook" class="action-btn-custom action-reader" data-testid="open-audiobook"
                     type="button" @click="openAudiobookPlayer">
               <v-icon icon="mdi-headphones" size="18" />
               <span>{{ t('audiobook.listen') }}</span>
             </button>
             <button
                 v-if="primaryReadableFile"
                 class="action-btn-custom action-reader"
                 data-testid="open-reader"
                 :title="t('assetDetail.readOnline')"
                 @click="openPrimaryReader()"
             >
               <v-icon icon="mdi-book-open-page-variant-outline" size="18" />
               <span>{{ t('assetDetail.readOnline') }}</span>
             </button>
             <div class="reading-actions" role="group" :aria-label="t('readingStatus.label')">
              <!-- 想读 -->
              <button
                  :class="['action-btn-custom', { 'active-want': readingStatus === 'want' }]"
                  @click="toggleReadingStatus('want')"
                  :title="t('readingStatus.want')" :disabled="readingSaving" :aria-pressed="readingStatus==='want'"
              >
                <v-icon :icon="readingStatus === 'want' ? 'mdi-heart' : 'mdi-heart-outline'" size="16" />
                <span>{{ readingStatus === 'want' ? t('assetDetail.wantToReadMarked') : t('assetDetail.wantToRead') }}</span>
              </button>

              <button :class="['action-btn-custom',{'active-reading':readingStatus==='reading'}]" :title="t('readingStatus.reading')" :disabled="readingSaving" :aria-pressed="readingStatus==='reading'" @click="toggleReadingStatus('reading')">
                <v-icon icon="mdi-book-open-page-variant-outline" size="16"/><span>{{t('readingStatus.reading')}}</span>
              </button>
              <!-- 已读 -->
              <button
                  :class="['action-btn-custom', { 'active-done': readingStatus === 'done' }]"
                  @click="toggleReadingStatus('done')"
                  :title="t('readingStatus.done')" :disabled="readingSaving" :aria-pressed="readingStatus==='done'"
              >
                <v-icon :icon="readingStatus === 'done' ? 'mdi-check-circle' : 'mdi-check-circle-outline'" size="16" />
                <span>{{ readingStatus === 'done' ? t('assetDetail.readSynced') : t('assetDetail.markRead') }}</span>
              </button>

             </div>
             <div class="asset-management-toolbar" role="group" :aria-label="t('assetDetail.manageBook')">
              <v-btn icon="mdi-pencil-outline" variant="text" size="small" :title="t('assetDetail.editAsset')" :aria-label="t('assetDetail.editAsset')" :disabled="versionRefreshing" @click="handleOpenEditDialog"/>
              <v-btn icon="mdi-magnify" variant="text" size="small" :title="t('scrape.searchMetadata')" :aria-label="t('scrape.searchMetadata')" @click="showScrapePanel=true"/>
              <v-btn icon="mdi-download" variant="text" size="small" :title="t('common.download')" :aria-label="t('common.download')" :disabled="!versionsPanel?.canDownloadSelected" @click="versionsPanel?.downloadSelected()"/>
              <v-menu><template #activator="{props:menu}"><v-btn v-bind="menu" icon="mdi-dots-horizontal" variant="text" size="small" :title="t('assetDetail.moreActions')" :aria-label="t('assetDetail.moreActions')"/></template>
                <!-- C06 去重：搜索元数据与文件与版本已分别是可见图标和页签，菜单不再重复列同一操作。 -->
                <v-list density="compact" role="menu">
                  <v-list-item role="menuitem" prepend-icon="mdi-image-multiple-outline" :title="t('assetDetail.materialManage')" @click="openInspector()" />
                  <v-list-item role="menuitem" prepend-icon="mdi-playlist-remove" :title="t('assetDetail.deleteFromLibrary')" @click="deleteDialog = true" />
                  <v-list-item role="menuitem" prepend-icon="mdi-delete-outline" class="text-error" :title="t('archiveDelete.title')" @click="archiveDeleteDialog = true" />
                </v-list>
              </v-menu>
             </div>
            </div>
            <div v-if="categories.length" class="hero-tags-row">
              <router-link v-for="cat in categories" :key="cat.id" class="custom-chip category-chip" :to="{path:'/search',query:{q:cat.name}}">{{ cat.name }}</router-link>
            </div>
            <div v-if="displayTags.length" class="hero-tags-row">
              <router-link v-for="tag in (tagsExpanded ? displayTags : displayTags.slice(0,6))" :key="tag.id" class="custom-chip" :to="{path:'/search',query:{q:tag.name}}"># {{ tag.name }}</router-link>
              <button v-if="displayTags.length>6" type="button" class="custom-chip" :aria-expanded="tagsExpanded" @click="tagsExpanded=!tagsExpanded">{{ tagsExpanded ? t('taskDetail.collapse') : t('taskDetail.expandAll') }}</button>
            </div>
          </div>
        </div>
      </div>

      <!-- Plex 风格选项卡导航 -->
      <div class="tab-section">
        <div class="tab-bar-container">
          <div class="tab-bar">
            <button
                v-for="tab in [
                { key: 'overview', label: t('assetDetail.overview') },
                { key: 'files', label: asset.mediaType==='BOOK' ? t('assetDetail.filesVersions') : t('assetDetail.localMedia') },
                { key: 'chapters', label: `${t('assetDetail.chapters')} (${tracks.length || 0})` },
                { key: 'reviews', label: `${t('assetDetail.reviews')} (${reviews.length || 0})` },
                { key: 'metadata', label: t('assetDetail.metadata') },
              ]"
                :key="tab.key"
                :class="['tab-btn', { active: activeTab === tab.key }]"
                @click="activeTab = tab.key"
            >
              {{ tab.label }}
            </button>
          </div>
        </div>

        <!-- 选项卡内容区 (左右两栏高度配合) -->
        <div class="tab-content">
          <AudiobookPlayer v-if="isAudiobook" id="asset-audiobook-player" :key="asset.id" :asset-id="asset.id" />

          <!-- Overview Tab：双栏典籍排版（左：简介与系列；右：书目速览与外部索引，一屏看全核心资料） -->
          <div v-if="activeTab === 'overview'" class="tab-overview-grid overview-dossier">
            <!-- 左侧主栏：内容简介 + 系列 + 其他创作者 -->
            <div class="overview-left-column">
              <div v-if="asset.summary" class="overview-card info-card">
                <h3 class="card-title">
                  <span class="card-indicator"></span>{{ t('assetDetail.workSummary') }}
                </h3>
                <p class="card-summary-text" data-testid="asset-summary-text">{{ summaryParagraphs }}</p>
              </div>
              <div v-else class="overview-card info-card">
                <h3 class="card-title"><span class="card-indicator"></span>{{ t('assetDetail.workSummary') }}</h3>
                <p class="text-body-2 text-medium-emphasis mb-0">暂无作品简介，可在顶部编辑或搜索书目补充。</p>
              </div>

              <!-- 系列 -->
              <WorkSeriesPanel v-if="asset.mediaType==='BOOK'" :asset-id="asset.id"
                :library-id="typeof route.query.lib==='string'?route.query.lib:undefined"
                :revision="detail?.contentVersionRevision ?? undefined" />

              <!-- 创作者面板 (Cast Section) -->
              <div v-if="otherCreators.length" class="overview-card">
                <h3 class="card-title">
                  <span class="card-indicator"></span>{{ t('assetDetail.productionTeam') }}
                </h3>
                <div class="creator-cards-grid">
                  <div v-for="c in otherCreators" :key="c.id" class="creator-mini-card">
                    <div class="creator-avatar">
                      {{ c.name.charAt(0) }}
                    </div>
                    <div class="creator-info">
                      <span class="creator-name">{{ c.name }}</span>
                      <span class="creator-role">{{ dictStore.getLabel('CreatorRole', c.role) || t('assetDetail.contributor') }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <!-- 右侧书目速览侧栏 -->
            <aside class="overview-right-column">
              <div class="overview-card dossier-specs-card">
                <h3 class="card-title"><span class="card-indicator"></span>书目速览</h3>
                <dl class="dossier-specs-list">
                  <div v-if="primaryReadableFile?.mediaFormat" class="dossier-spec-row">
                    <dt>首选格式</dt>
                    <dd><span class="dossier-format-chip">{{ primaryReadableFile.mediaFormat }}</span></dd>
                  </div>
                  <div v-if="bookDetail?.wordCount" class="dossier-spec-row">
                    <dt>总字数</dt>
                    <dd>{{ formatWordCount(bookDetail.wordCount, locale) }}</dd>
                  </div>
                  <div v-if="bookDetail?.chapterCount || tracks.length" class="dossier-spec-row">
                    <dt>章节数</dt>
                    <dd>{{ bookDetail?.chapterCount || tracks.length }} 章</dd>
                  </div>
                  <div v-if="bookDetail?.pages" class="dossier-spec-row">
                    <dt>页数</dt>
                    <dd>{{ bookDetail.pages }} 页</dd>
                  </div>
                  <div v-if="bookDetail?.publisher" class="dossier-spec-row">
                    <dt>{{ publisherLabel }}</dt>
                    <dd>{{ bookDetail.publisher }}</dd>
                  </div>
                  <div v-if="bookDetail?.publishedDate || detail?.effectivePublishYear != null" class="dossier-spec-row">
                    <dt>出版时间</dt>
                    <dd>{{ bookDetail?.publishedDate || detail?.effectivePublishYear }}</dd>
                  </div>
                  <div v-if="completionLabel" class="dossier-spec-row">
                    <dt>连载状态</dt>
                    <dd>{{ completionLabel }}</dd>
                  </div>
                  <div v-if="bookDetail?.language" class="dossier-spec-row">
                    <dt>语言</dt>
                    <dd>{{ languageLabel }}</dd>
                  </div>
                  <div class="dossier-spec-row">
                    <dt>已收录文件</dt>
                    <dd>{{ files.length }} 个</dd>
                  </div>
                </dl>
                <div v-if="externalIds.length" class="dossier-links">
                  <div class="dossier-links-title">外部书目来源</div>
                  <div class="dossier-link-chips">
                    <template v-for="e in externalIds" :key="e.id">
                      <a v-if="sourceUrl(e)" :href="sourceUrl(e)!" target="_blank" rel="noopener noreferrer" class="dossier-ext-chip">
                        <span>{{ sourceLabel(e.source) }}</span>
                        <v-icon icon="mdi-open-in-new" size="12" />
                      </a>
                      <span v-else class="dossier-ext-chip is-plain">{{ sourceLabel(e.source) }} · {{ e.identifier }}</span>
                    </template>
                  </div>
                </div>
              </div>
            </aside>
          </div>

          <!-- 文件与版本 Tab（G01/C03）：实际文件、内容版本、同名作品与收藏版本组的单一入口。
               v-show 保持版本面板挂载，顶部下载按钮与编辑后刷新始终可用。 -->
          <div v-show="activeTab === 'files'" class="tab-files" data-testid="asset-files-tab">
            <template v-if="asset.mediaType==='BOOK'">
              <BookContentVersionsPanel ref="versionsPanel" :asset-id="asset.id" :covers="detail?.attachments||[]"
                :version-files="versionFiles" :version-read-files="versionReadFiles" :disabled="versionRefreshing"
                @selected="onVersionSelected" @edit-requested="handleEditVersion"
                @read-file="openReader" @download-file="downloadFile"/>
              <BookWorkCoverControl v-if="!detail?.contentVersionId" :key="detail?.contentVersionRevision??0" :asset-id="asset.id" :disabled="versionRefreshing" @changed="onVersionSelected"/>
            </template>

            <div v-if="unversionedFiles.length" class="overview-card">
              <!-- 非图书媒体没有内容版本概念，列表仍提供，标题按媒体实际含义显示。 -->
              <h3 class="card-title"><span class="card-indicator"></span>{{ asset.mediaType==='BOOK' ? t('assetDetail.unversionedFiles') : t('assetDetail.localMedia') }}</h3>
              <div class="file-item-list">
                <div v-for="f in unversionedFiles" :key="f.id" class="file-premium-item">
                  <div class="file-icon-box"><v-icon :icon="formatIcon(f.mediaFormat)" size="20" class="text-amber" /></div>
                  <div class="file-detail-info">
                    <span class="file-title-name">{{ bookFileName(asset?.title, f.fileName, f.publicationPurpose) }}</span>
                    <span class="file-metadata-sub">
                      {{ t('assetDetail.format') }}: <strong class="text-amber">{{ dictStore.getLabel('MediaFormat', f.mediaFormat || '') || f.mediaFormat || '—' }}</strong>
                      <template v-if="f.fileSize"> · {{ t('assetDetail.size') }}: <strong>{{ formatFileSize(f.fileSize) }}</strong></template>
                      · {{ t('assetDetail.storageNode') }}: {{ f.storageNode?.name || '—' }}
                      <template v-if="getSourceInfo(f)"> · {{ t('assetDetail.sourceFrom') }}: <strong>{{ getSourceInfo(f) }}</strong></template>
                    </span>
                  </div>
                  <div class="file-actions">
                    <button v-if="canReadOnline(f)" class="file-download-btn" :title="t('assetDetail.readOnline')" data-testid="read-online" @click="openReader(f)">
                      <v-icon icon="mdi-book-open-page-variant-outline" size="16" />
                    </button>
                    <button v-if="getFileDownloadUrl(f)" class="file-download-btn" :title="t('assetDetail.downloadFile')" @click="downloadFile(f)">
                      <v-icon icon="mdi-download" size="16" />
                    </button>
                    <v-icon v-else icon="mdi-download-off-outline" size="18" class="text-medium-emphasis" :title="t('assetDetail.fileNotDirectlyReadable')" />
                  </div>
                </div>
              </div>
            </div>

            <div v-if="asset.mediaType!=='BOOK'&&!files.length" class="overview-card">
              <h3 class="card-title"><span class="card-indicator"></span>{{ t('assetDetail.localMedia') }}</h3>
              <p class="text-medium-emphasis mb-0">{{ t('assetDetail.filesEmpty') }}</p>
            </div>
            <div v-else-if="asset.mediaType==='BOOK'&&!files.length&&!versionRefreshing" class="overview-card">
              <p class="text-medium-emphasis mb-0">{{ t('assetDetail.filesEmpty') }}</p>
            </div>

            <details v-if="asset.mediaType==='BOOK' || collectionGroups.length" class="advanced-versions-drawer">
              <summary class="advanced-versions-summary">
                <v-icon icon="mdi-layers-triple-outline" size="16" />
                <span>高级管理：版本关联与资源库收藏组<template v-if="collectionGroups.length">（{{ collectionGroups.length }}）</template></span>
              </summary>
              <div class="advanced-versions-body">
                <div v-if="asset.mediaType==='BOOK'" class="overview-card">
                  <h3 class="card-title"><span class="card-indicator"></span>{{ t('assetDetail.workEditionSection') }}</h3>
                  <BookWorkGroupPanel ref="workGroupPanel" :asset-id="asset.id" :metadata-key="JSON.stringify([asset.title,authors])" :disabled="versionRefreshing" @changed="fetchDuplicates(asset.id)"/>
                </div>

                <div v-if="collectionGroups.length" class="overview-card">
                  <h3 class="card-title"><span class="card-indicator"></span>{{ t('assetDetail.versionGroups') }}</h3>
                  <div class="file-item-list">
                    <div v-for="g in collectionGroups" :key="g.id" class="file-premium-item" data-testid="asset-version-group">
                      <div class="file-icon-box"><v-icon icon="mdi-layers-outline" size="20" class="text-amber" /></div>
                      <div class="file-detail-info">
                        <span class="file-title-name">{{ g.title }}</span>
                        <span class="file-metadata-sub">{{ groupMeta(g) }}</span>
                      </div>
                      <div class="file-actions">
                        <v-btn size="small" variant="tonal" prepend-icon="mdi-open-in-new"
                               :to="`/resource-libraries/collections/${g.id}`" data-testid="asset-group-link">
                          {{ t('assetDetail.manageVersionGroup') }}
                        </v-btn>
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </details>
          </div>

          <!-- Chapters Tab -->
          <div v-if="activeTab === 'chapters'" class="tab-chapters">
            <div v-if="!tracks.length" class="empty-media-state">
              <v-icon icon="mdi-playlist-remove" size="48" color="grey-darken-2" />
              <p>{{ t('assetDetail.noTracksOrChapters') }}</p>
            </div>
            <template v-else>
              <!-- 章节导航条 -->
              <div class="chapter-nav">
                <!-- 总数 -->
                <div class="chapter-nav-total">
                  <v-icon icon="mdi-book-open-page-variant-outline" size="16" class="text-amber" />
                  <span>{{ t('assetDetail.totalChapters', { count: chapterTotal }) }}</span>
                </div>
                <!-- 标签分页条 -->
                <div class="chapter-tag-bar">
                  <button
                    v-if="chapterTagPageCount > 1"
                    class="chapter-tag-arrow"
                    :disabled="chapterTagPage <= 0"
                    @click="chapterTagPrev"
                  >
                    <v-icon icon="mdi-chevron-left" size="18" />
                  </button>
                  <div class="chapter-tag-scroll">
                    <button
                      v-for="tag in chapterGroupTags"
                      :key="tag.index"
                      :class="['chapter-tag-chip', { active: chapterActiveGroup === tag.index }]"
                      @click="selectChapterGroup(tag.index)"
                    >
                      {{ tag.label }}
                    </button>
                  </div>
                  <button
                    v-if="chapterTagPageCount > 1"
                    class="chapter-tag-arrow"
                    :disabled="chapterTagPage >= chapterTagPageCount - 1"
                    @click="chapterTagNext"
                  >
                    <v-icon icon="mdi-chevron-right" size="18" />
                  </button>
                </div>
              </div>
              <!-- 章节列表 -->
              <div class="chapter-lux-grid">
                <div v-for="track in visibleTracks" :key="track.id" class="chapter-lux-item">
                  <div class="chapter-index-bubble">{{ String(track.trackIndex).padStart(2, '0') }}</div>
                  <div class="chapter-title-main">{{ track.title }}</div>
                  <div v-if="track.durationMs" class="chapter-duration-pill">
                    <v-icon icon="mdi-clock-outline" size="12" class="mr-1" />
                    {{ formatDuration(track.durationMs) }}
                  </div>
                </div>
              </div>
            </template>
          </div>

          <!-- Reviews Tab -->
          <div v-if="activeTab === 'reviews'" class="tab-reviews">
            <div v-if="!reviews.length" class="empty-media-state">
              <v-icon icon="mdi-comment-off-outline" size="48" color="grey-darken-2" />
              <p>{{ t('assetDetail.noReviews') }}</p>
            </div>
            <div v-else class="reviews-masonry">
              <div v-for="r in reviews" :key="r.id" class="review-lux-card">
                <div class="review-lux-header">
                  <div class="review-lux-avatar">{{ r.author?.charAt(0) || '?' }}</div>
                  <div class="review-lux-user-meta">
                    <span class="review-lux-author">{{ r.author }}</span>
                    <span v-if="r.sourcePlatform" class="review-lux-source">{{ r.sourcePlatform }}</span>
                  </div>
                  <div v-if="r.rating" class="review-lux-rating">
                    <v-icon v-for="i in Math.min(5, Math.round(r.rating))" :key="i" icon="mdi-star" size="12" color="amber" />
                  </div>
                </div>
                <div class="review-lux-body">
                  " {{ r.content }} "
                </div>
                <div class="review-lux-footer">
                  <span class="review-likes">
                    <v-icon icon="mdi-thumb-up" size="12" class="mr-1 text-amber" />
                    {{ r.likesCount }} {{ t('assetDetail.peopleFoundHelpful') }}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <!-- Metadata Tab -->
          <div v-if="activeTab === 'metadata'" class="tab-metadata">
            <div class="meta-block-card">
              <h3 class="meta-section-title">
                <v-icon icon="mdi-database-outline" size="18" class="text-amber mr-1" />
                {{ t(serialPlatform?'assetDetail.serialInfo':'assetDetail.publishSpecs') }}
              </h3>
              <div class="technical-table-grid">
                <div class="tech-row"><span>{{ t('assetDetail.coreTitle') }}</span><strong>{{ asset.title }}</strong></div>
                <div v-if="asset.aliases?.length" class="tech-row"><span>{{ t('assetDetail.aliases') }}</span><strong>{{ asset.aliases.join(' / ') }}</strong></div>
                <div v-if="asset.originalTitle" class="tech-row"><span>{{ t('assetDetail.originalTitle') }}</span><strong>{{ asset.originalTitle }}</strong></div>
                <div v-if="asset.mediaType!=='BOOK'" class="tech-row"><span>{{ t('assetDetail.assetStorageType') }}</span><span class="tech-tag">{{ asset.mediaType }}</span></div>
                <template v-if="bookDetail">
                  <div v-if="bookDetail.subtitle" class="tech-row"><span>{{ t('taskDetail.subtitle') }}</span><strong>{{ bookDetail.subtitle }}</strong></div>
                  <div v-if="bookDetail.publisher" class="tech-row"><span>{{ publisherLabel }}</span><strong>{{ bookDetail.publisher }}</strong></div>
                  <div v-if="bookDetail.publishedDate" class="tech-row"><span>{{ t(serialPlatform?'assetEdit.firstPublishedMonth':'assetDetail.publishDate') }}</span><strong>{{ bookDetail.publishedDate }}</strong></div>
                  <div v-if="!serialPlatform && bookDetail.pages" class="tech-row"><span>{{ t('assetDetail.physicalPages') }}</span><strong>{{ bookDetail.pages }} {{ t('assetDetail.pages') }}</strong></div>
                  <div v-if="bookDetail.wordCount" class="tech-row"><span>{{ t('assetDetail.originalWordCount') }}</span><strong>{{ bookDetail.wordCount?.toLocaleString() }} {{ t('assetDetail.words') }}</strong></div>
                  <div v-if="serialPlatform && bookDetail.completionStatus" class="tech-row"><span>{{ t('assetDetail.completionStatus') }}</span><strong>{{ completionLabel }}</strong></div>
                </template>
              </div>
            </div>

            <BookTaxonomySources :value="bookDetail?.extraData?.taxonomySources" />

            <div v-if="externalIds.length" class="source-section">
              <h3 class="meta-section-title">
                <v-icon icon="mdi-link-variant" size="18" class="text-amber mr-1" />
                {{ t('assetDetail.externalIndexAndScrape') }}
              </h3>
              <div class="source-list">
                <div v-for="e in externalIds" :key="e.id" class="source-item">
                  <a v-if="sourceUrl(e)" :href="sourceUrl(e)!" target="_blank" rel="noopener noreferrer" class="external-anchor">
                    <span class="source-name">{{ sourceLabel(e.source) }}</span>
                    <span class="source-identifier">{{ e.identifier }}</span>
                    <v-icon icon="mdi-open-in-new" size="12" class="ml-1" />
                  </a>
                  <span v-else class="source-reference">
                    <span class="source-name">{{ sourceLabel(e.source) }}</span>
                    <span class="source-identifier">{{ e.identifier }}</span>
                  </span>
                </div>
              </div>
            </div>

            <!-- RF-4：资料库整理补充来源说明（收于「作品资料」页签，避免干扰顶部阅读视区） -->
            <div v-if="groupSourcedFields.length" class="group-display-note mt-4" data-testid="asset-group-display-note">
              <v-icon icon="mdi-information-outline" size="15" class="mr-1" />
              <span>{{ t('assetDetail.groupDisplayNote') }}</span>
              <template v-for="(source, index) in groupSourcedFields" :key="source.field">
                <span v-if="index" class="note-separator">{{ locale === 'en' ? ', ' : '、' }}</span>
                <router-link class="group-note-link" :to="`/resource-libraries/collections/${source.gid}`">{{ source.label }}</router-link>
              </template>
            </div>
          </div>

        </div>
      </div>

      <!-- 相关推荐 (电影海报瀑布流) -->
      <div v-if="recommendations.length" class="recommendation-section">
        <h3 class="recommendation-title">
          {{ t('assetDetail.readersAlsoLike') }}
        </h3>
        <div class="recommendation-grid-row">
          <router-link
              v-for="rec in recommendations"
              :key="rec.id"
              class="recommendation-card"
              :to="'/asset/'+rec.id"
              :aria-label="rec.title"
          >
            <div class="rec-poster-frame">
              <img :src="getRecCoverUrl(rec)" alt="" loading="lazy" referrerpolicy="no-referrer" @error="failedRelatedCovers.add(rec.coverProxyUrl||rec.coverUrl||'')"/>
            </div>
            <div class="rec-meta-info">
              <span class="rec-card-name">{{ rec.title }}</span>
              <span v-if="rec.authors" class="rec-card-sub">{{rec.authors}}</span>
              <span v-for="reason in relatedReasons(rec)" :key="reason" class="rec-card-reason" :title="reason">{{reason}}</span>
            </div>
          </router-link>
        </div>
        </div>
      </div>
      <!-- /detail-body -->
    </template>

    <!-- Edit Dialog (shared composable) -->
    <AssetEditDialog
      show-extended-fields
      @save="handleSaveEdit"
      @reload="reloadOwnedEditor"
    />

    <!-- Delete Dialog -->
    <AssetDeleteDialog
      v-model="deleteDialog"
      :asset-title="asset?.title"
      :loading="deleting"
      :error-message="deleteError"
      :error-hint="deleteErrorHint"
      @confirm="handleDelete"
    />
    <AssetArchiveDeleteDialog
      v-model="archiveDeleteDialog"
      :asset-id="asset?.id ?? ''"
      :asset-title="asset?.title"
      @finished="returnToSource"
    />

    <!-- 物料总管弹窗 -->
    <AssetInspectorModal
      v-model="inspectorOpen"
      :asset-id="asset?.id || ''"
      :media-type="asset?.mediaType??undefined"
      :default-tab="inspectorDefaultTab"
      :default-role="inspectorDefaultRole"
      @refreshed="onInspectorRefreshed"
    />

    <!-- 搜索元数据面板 -->
    <ScrapeSearchPanel
      v-model:show="showScrapePanel"
      :task-id="undefined"
      :asset-id="asset?.id"
      :asset-title="asset?.title"
      :author-str="authors.join(', ')"
      @applied="onScrapeApplied"
    />

    <!-- Merge Dialog -->
    <MergeDialog
      v-model="mergeDialogVisible"
      :target-id="route.params.id as string"
      :source-ids="mergeSourceIds"
      @merged="onMerged"
    />

  </div>
</template>

<style scoped src="./asset-detail-styles.css"></style>
