<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getAssetDetail, getAssetRecommendations, deleteAsset } from '../../api/endpoints'
import type { AssetDetailResponse, AssetRecommendation } from '../../api/types'
import { useToast } from '../../composables/useToast'
import AssetInspectorModal from '../../components/AssetInspectorModal.vue'
import AssetEditDialog from '../../components/AssetEditDialog.vue'
import AssetDeleteDialog from '../../components/AssetDeleteDialog.vue'
import ScrapeSearchPanel from '../../components/ScrapeSearchPanel.vue'
import MergeDialog from '../../components/MergeDialog.vue'
import { findDuplicates, type DuplicateInfo } from '../../api/merge'
import { formatDate as formatDateUtil, formatDuration as formatDurationUtil, formatFileSize as formatFileSizeUtil, getPlaceholderCoverUrl } from '../../utils/format'
import { CreatorRole } from '@/constants/creator-role'
import { AttachmentRole } from '@/constants/media'
import { useDictStore } from '@/stores/dict'
import { useAssetEdit } from '@/composables/useAssetEdit'

const { t } = useI18n()

const route = useRoute()
const router = useRouter()
const dictStore = useDictStore()
const { toast } = useToast()

// === Asset edit composable (singleton, shared with AssetEditDialog) ===
const {
  editDialog, editSaving, editForm,
  editTags, editCategories, editAuthors, editTranslators, editExternalIds,
  authorSearch, translatorSearch, editLocked, externalIdSources,
  allLanguages, allCreators, allTags, allCategories, creatorNameItems,
  loadRefData, openEditDialog, saveEdit,
  addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
} = useAssetEdit()

// === Data ===
const loading = ref(true)
const detail = ref<AssetDetailResponse | null>(null)
const recommendations = ref<AssetRecommendation[]>([])
const activeTab = ref('overview')

// ── Duplicates / Merge ──
const duplicates = ref<DuplicateInfo[]>([])
const mergeDialogVisible = ref(false)
const mergeSourceIds = ref<string[]>([])

async function fetchDuplicates(id: string) {
  try {
    const { data } = await findDuplicates(id)
    duplicates.value = data
  } catch { /* silent */ }
}

function openMergeFromDuplicate(otherId: string) {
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

// 切换到章节 tab 时重置分页
watch(activeTab, (tab) => {
  if (tab === 'chapters') {
    chapterActiveGroup.value = 0
    chapterTagPage.value = 0
  }
})

// Want-to-read / Already-read (localStorage)
const readingStatus = ref<'none' | 'want' | 'done'>('none')

// Delete dialog
const deleteDialog = ref(false)
const deleting = ref(false)

// Asset Inspector Modal
const inspectorOpen = ref(false)
const inspectorDefaultTab = ref('artwork')
const inspectorDefaultRole = ref(AttachmentRole.COVER)

// === Scrape Search ===
const showScrapePanel = ref(false)

// === Computed ===
const asset = computed(() => detail.value?.asset)
const bookDetail = computed(() => detail.value?.bookDetail)
const completionLabel = computed(() => {
  const s = bookDetail.value?.completionStatus
  if (s === 'completed') return t('library.completionCompleted')
  if (s === 'ongoing') return t('library.completionOngoing')
  return s || ''
})
const creators = computed(() => detail.value?.creators || [])
const tags = computed(() => detail.value?.tags || [])
const categories = computed(() => detail.value?.categories || [])
const externalIds = computed(() => detail.value?.externalIds || [])
const files = computed(() => detail.value?.files || [])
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

/** 根据文件格式返回图标 */
function formatIcon(fmt: string | null): string {
  if (!fmt) return 'mdi-file-question'
  const m: Record<string, string> = {
    EPUB: 'mdi-book-open-blank-variant',
    PDF: 'mdi-file-document-outline',
    TXT: 'mdi-text-box-outline',
    MOBI: 'mdi-book-open-variant',
    AZW3: 'mdi-book-open-variant',
    CBZ: 'mdi-image-multiple',
    CBR: 'mdi-image-multiple',
    MP4: 'mdi-filmstrip',
    MKV: 'mdi-filmstrip',
    MP3: 'mdi-music-note',
    FLAC: 'mdi-music-note',
    JPG: 'mdi-image',
    PNG: 'mdi-image',
  }
  return m[fmt] || 'mdi-file-document-outline'
}

/** 从 mediaDetails 提取来源信息 — 返回来源节点名称，若来源=当前存储节点则返回空 */
function getSourceInfo(f: FileDetailDTO): string {
  const details = f.mediaDetails as Record<string, unknown> | undefined
  if (!details) return ''
  // 优先使用后端提取的 sourceNodeName（精确到节点名）
  const sourceNodeName = details.sourceNodeName as string | undefined
  if (sourceNodeName) {
    // 如果来源节点名 = 当前存储节点名，说明文件就在来源处，不需要重复显示
    if (f.storageNode?.name && sourceNodeName === f.storageNode.name) return ''
    return sourceNodeName
  }
  // 降级：从 source URI 提取协议前缀
  const src = details.source as string | undefined
  if (!src) return ''
  const m = src.match(/^(\w+):\/\//)
  if (!m) return ''
  const providerMap: Record<string, string> = { webdav: 'WebDAV', local: 'Local', minio: 'MinIO', s3: 'S3' }
  const provider = providerMap[m[1].toLowerCase()] || m[1].toUpperCase()
  // 同理：如果 provider 和 storageNode 的 providerType 一致，不重复显示
  if (f.storageNode?.providerType && provider.toUpperCase() === f.storageNode.providerType.toUpperCase()) return ''
  return provider
}

/** 构造文件下载 URL — 通过 VFS proxy，根据存储节点 providerType 构造正确的 URI scheme */
function getFileDownloadUrl(f: FileDetailDTO): string {
  const node = f.storageNode
  if (!node || !f.remotePath) return ''
  // providerType → VFS URI scheme 映射
  const schemeMap: Record<string, string> = {
    local: 'local',
    minio: 'minio',
    s3: 's3',
    webdav: 'webdav',
  }
  const scheme = schemeMap[node.providerType.toLowerCase()] || node.providerType.toLowerCase()
  return `/api/vfs/proxy?uri=${encodeURIComponent(`${scheme}://${node.id}/${f.remotePath}`)}`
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
  a.download = f.fileName
  a.target = '_blank'
  a.rel = 'noopener'
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  toast.success(t('assetDetail.downloadStarted'))
}

function getRecCoverUrl(rec: AssetRecommendation) {
  if (rec.coverUrl) return rec.coverUrl
  return getPlaceholderCoverUrl(rec.title || 'B', 160, 224)
}

function formatDuration(ms: number | null) { return formatDurationUtil(ms) }
function formatDate(d: string | null) { return formatDateUtil(d, 'datetime') }
function formatFileSize(bytes: number | null) { return formatFileSizeUtil(bytes) }

function toggleReadingStatus(status: 'want' | 'done') {
  const id = route.params.id as string
  if (readingStatus.value === status) {
    readingStatus.value = 'none'
    localStorage.removeItem(`reading-status:${id}`)
  } else {
    readingStatus.value = status
    localStorage.setItem(`reading-status:${id}`, status)
  }
}

function goToAsset(id: string) {
  router.push(`/asset/${id}`)
}

// === Edit helpers (bridge between useAssetEdit and this view) ===
function handleOpenEditDialog() {
  openEditDialog({
    asset: asset.value,
    bookDetail: bookDetail.value,
    creators: creators.value,
    externalIds: externalIds.value,
    currentTags: (tags.value || []).map(t => t.name),
    currentCategories: (categories.value || []).map(c => c.name),
  })
}

async function handleSaveEdit() {
  if (!asset.value) return
  const success = await saveEdit(asset.value.id, t)
  if (success) {
    try {
      const { data } = await getAssetDetail(asset.value.id)
      detail.value = data
    } catch { /* reload failed, data is saved though */ }
  }
}

// === Scrape Applied ===
async function onScrapeApplied() {
  if (!asset.value) return
  try {
    const { data } = await getAssetDetail(asset.value.id)
    detail.value = data
  } catch { /* reload failed */ }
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
async function handleDelete() {
  if (!asset.value) return
  deleting.value = true
  try {
    await deleteAsset(asset.value.id)
    deleteDialog.value = false
    toast.success(t('toast.deleted'))
    router.push('/')
  } catch {
    toast.error(t('toast.deleteFailed'))
  } finally {
    deleting.value = false
  }
}

// === Lifecycle ===
// 确保编辑对话框状态干净（单例 composable 在页面切换时可能残留旧状态）
editDialog.value = false

onMounted(async () => {
  const id = route.params.id as string
  try {
    const { data } = await getAssetDetail(id)
    detail.value = data
    const stored = localStorage.getItem(`reading-status:${id}`)
    if (stored === 'want' || stored === 'done') readingStatus.value = stored
  } catch {
    toast.error(t('toast.loadFailed'))
  } finally {
    loading.value = false
  }
  try {
    const { data } = await getAssetRecommendations(id)
    recommendations.value = data
  } catch { /* silent */ }
  // Check for duplicates
  fetchDuplicates(id)
})

loadRefData()
</script>

<template>
  <div class="asset-detail-page">
    <v-progress-linear v-if="loading" indeterminate color="amber" class="top-loader" />

    <template v-if="asset && !loading">
      <!-- 极致高斯模糊环境背景层（全屏铺满，不受 padding 限制） -->
      <div class="hero-bg-container">
        <img :src="getCoverUrl()" class="hero-blur-bg" referrerpolicy="no-referrer" />
        <div class="hero-gradient-overlay" />
      </div>

      <!-- 统一内容容器，左右间距只改这里一处 -->
      <div class="detail-body">
        <!-- 面包屑导航 -->
        <div class="page-breadcrumb">
          <button class="breadcrumb-back-btn" @click="router.push('/')" :title="t('assetDetail.back')">
            <v-icon icon="mdi-chevron-left" size="20" />
          </button>
          <span class="breadcrumb-item" @click="router.push('/')">{{ t('nav.library') }}</span>
          <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
          <span class="breadcrumb-current">{{ asset?.title || t('assetDetail.assetDetailTitle') }}</span>
        </div>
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
            <div class="hero-cover" @click="openInspector('artwork', AttachmentRole.COVER)">
              <img :src="getCoverUrl()" alt="cover" referrerpolicy="no-referrer" />
              <!-- 封面 hover 编辑遮罩 -->
              <div class="hero-cover-overlay">
                <v-icon icon="mdi-image-edit" size="28" color="white" />
                <span>{{ t('assetDetail.materialManage') }}</span>
              </div>
              <!-- 精美评分角标 -->
              <div v-if="bookDetail?.rating" class="hero-rating-badge">
                <span class="badge-title">{{ t('assetDetail.rating') }}</span>
                <span class="badge-value">{{ bookDetail.rating.toFixed(1) }}</span>
              </div>
            </div>
          </div>

          <!-- 精排信息与控制台 -->
          <div class="hero-info-panel">
            <div class="asset-category-tag">
            </div>

            <h1 class="hero-title">
              {{ asset.title }}
              <span v-if="bookDetail?.publishedDate" class="hero-year">
                ({{ bookDetail.publishedDate.substring(0, 4) }})
              </span>
            </h1>

            <div v-if="asset.tagline" class="hero-tagline">" {{ asset.tagline }} "</div>

            <!-- 元数据标签 -->
            <div class="hero-meta-row">
              <span v-if="authors.length" class="author-highlight">
                <v-icon icon="mdi-account-edit" size="14" class="mr-1" />
                {{ authors.join(' / ') }}
              </span>
              <span v-if="bookDetail?.publisher" class="meta-divider">•</span>
              <span v-if="bookDetail?.publisher">{{ bookDetail.publisher }}</span>
              <span v-if="bookDetail?.language" class="meta-divider">•</span>
              <span v-if="bookDetail?.language" class="lang-tag">{{ bookDetail.language }}</span>
            </div>

            <!-- 数据快照指标 -->
            <div class="hero-stats-row">
              <span v-if="bookDetail?.pages" class="stat-badge">
                <v-icon icon="mdi-book-open-page-variant-outline" size="14" class="text-amber" />
                {{ bookDetail.pages }} {{ t('assetDetail.pages') }}
              </span>
              <span v-if="bookDetail?.wordCount" class="stat-badge">
                <v-icon icon="mdi-text-box-outline" size="14" class="text-amber" />
                {{ (bookDetail.wordCount / 10000).toFixed(1) }} {{ t('assetDetail.tenThousandWords') }}
              </span>
              <span v-if="bookDetail?.chapterCount" class="stat-badge">
                <v-icon icon="mdi-format-list-numbered" size="14" class="text-amber" />
                {{ bookDetail.chapterCount }} {{ t('assetDetail.chapters') }}
              </span>
              <span v-if="bookDetail?.completionStatus" class="stat-badge status-badge">
                <span class="pulse-dot"></span>
                {{ completionLabel }}
              </span>
            </div>

            <!-- 分类 -->
            <div v-if="categories.length" class="hero-tags-row">
              <span v-for="cat in categories" :key="cat.id" class="custom-chip category-chip">
                {{ cat.name }}
              </span>
            </div>
            <!-- 标签 -->
            <div v-if="tags.length" class="hero-tags-row">
              <span v-for="tag in tags" :key="tag.id" class="custom-chip">
                # {{ tag.name }}
              </span>
            </div>

            <!-- 流媒体控制台交互 -->
            <div class="hero-actions-row">
              <!-- 想读 -->
              <button
                  :class="['action-btn-custom', { 'active-want': readingStatus === 'want' }]"
                  @click="toggleReadingStatus('want')"
              >
                <v-icon :icon="readingStatus === 'want' ? 'mdi-heart' : 'mdi-heart-outline'" size="16" />
                <span>{{ readingStatus === 'want' ? t('assetDetail.wantToReadMarked') : t('assetDetail.wantToRead') }}</span>
              </button>

              <!-- 已读 -->
              <button
                  :class="['action-btn-custom', { 'active-done': readingStatus === 'done' }]"
                  @click="toggleReadingStatus('done')"
              >
                <v-icon :icon="readingStatus === 'done' ? 'mdi-check-circle' : 'mdi-check-circle-outline'" size="16" />
                <span>{{ readingStatus === 'done' ? t('assetDetail.readSynced') : t('assetDetail.markRead') }}</span>
              </button>

              <!-- 物料管理 -->
              <button class="action-btn-custom" @click="openInspector()" :title="t('assetDetail.materialManage')">
                <v-icon icon="mdi-package-variant-closed" size="16" />
                <span>{{ t('assetDetail.materialManage') }}</span>
              </button>

              <!-- 搜索元数据 -->
              <button class="action-btn-custom" @click="showScrapePanel = true" :title="t('scrape.searchMetadata')">
                <v-icon icon="mdi-magnify" size="16" />
                <span>{{ t('scrape.searchMetadata') }}</span>
              </button>

              <!-- 编辑与删除 -->
              <button class="icon-btn-custom" @click="handleOpenEditDialog" :title="t('assetDetail.editAsset')">
                <v-icon icon="mdi-pencil-outline" size="16" />
              </button>
              <button class="icon-btn-custom delete" @click="deleteDialog = true" :title="t('assetDetail.deleteFromLibrary')">
                <v-icon icon="mdi-delete-outline" size="16" />
              </button>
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

          <!-- Overview Tab -->
          <div v-if="activeTab === 'overview'" class="tab-overview-grid">

            <!-- 左侧：内容简介卡片 -->
            <div class="overview-left-column">
              <div v-if="asset.summary" class="overview-card info-card">
                <h3 class="card-title">
                  <span class="card-indicator"></span>{{ t('assetDetail.workSummary') }}
                </h3>
                <p class="card-summary-text">{{ asset.summary }}</p>
              </div>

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

              <!-- 关联文件列表 -->
              <div v-if="files.length" class="overview-card">
                <h3 class="card-title">
                  <span class="card-indicator"></span>{{ t('assetDetail.localMedia') }}
                </h3>
                <div class="file-item-list">
                  <div v-for="f in files" :key="f.id" class="file-premium-item">
                    <div class="file-icon-box">
                      <v-icon :icon="formatIcon(f.mediaFormat)" size="20" class="text-amber" />
                    </div>
                    <div class="file-detail-info">
                      <span class="file-title-name">{{ f.fileName }}</span>
                      <span class="file-metadata-sub">
                        {{ t('assetDetail.format') }}: <strong class="text-amber">{{ dictStore.getLabel('MediaFormat', f.mediaFormat) || f.mediaFormat }}</strong> ·
                        {{ t('assetDetail.size') }}: <strong>{{ f.fileSize ? formatFileSize(f.fileSize) : '—' }}</strong> ·
                        {{ t('assetDetail.storageNode') }}: {{ f.storageNode?.name || '—' }}
                        <template v-if="getSourceInfo(f)">
                          · {{ t('assetDetail.sourceFrom') }}: <strong>{{ getSourceInfo(f) }}</strong>
                        </template>
                        <template v-if="f.contentHash">
                          · MD5: <code class="hash-tag">{{ f.contentHash }}</code>
                        </template>
                      </span>
                    </div>
                    <div class="file-actions">
                      <button
                        v-if="getFileDownloadUrl(f)"
                        class="file-download-btn"
                        :title="t('assetDetail.downloadFile')"
                        @click="downloadFile(f)"
                      >
                        <v-icon icon="mdi-download" size="16" />
                      </button>
                      <v-icon v-else icon="mdi-cloud-check-outline" size="18" class="text-emerald" />
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <!-- 右侧：高对比度设计指标与系列卡片 -->
            <div class="overview-right-column">
              <!-- 系列丛书卡片 -->
              <div v-if="bookDetail?.seriesName" class="overview-card series-card">
                <h3 class="card-title">
                  <v-icon icon="mdi-library-shelves" size="16" class="text-amber mr-1" />
                  {{ t('assetDetail.seriesInfo') }}
                </h3>
                <div class="series-meta-list">
                  <div class="series-row">
                    <span class="series-label">{{ t('assetDetail.belongsToSeries') }}</span>
                    <span class="series-val text-amber">{{ bookDetail.seriesName }}</span>
                  </div>
                  <div v-if="bookDetail.seriesNumber" class="series-row">
                    <span class="series-label">{{ t('assetDetail.volumeNumber') }}</span>
                    <span class="series-val">{{ t('assetDetail.volumeN', { n: bookDetail.seriesNumber }) }}</span>
                  </div>
                  <div v-if="bookDetail.totalBooks" class="series-row border-none">
                    <span class="series-label">{{ t('assetDetail.totalInSeries') }}</span>
                    <span class="series-val font-mono">{{ bookDetail.totalBooks }} {{ t('assetDetail.volumes') }}</span>
                  </div>
                </div>
              </div>
            </div>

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
                {{ t('assetDetail.publishSpecs') }}
              </h3>
              <div class="technical-table-grid">
                <div class="tech-row"><span>{{ t('assetDetail.coreTitle') }}</span><strong>{{ asset.title }}</strong></div>
                <div v-if="asset.originalTitle" class="tech-row"><span>{{ t('assetDetail.originalTitle') }}</span><strong>{{ asset.originalTitle }}</strong></div>
                <div class="tech-row"><span>{{ t('assetDetail.assetStorageType') }}</span><span class="tech-tag">{{ asset.mediaType }}</span></div>
                <template v-if="bookDetail">
                  <div v-if="bookDetail.subtitle" class="tech-row"><span>{{ t('taskDetail.subtitle') }}</span><strong>{{ bookDetail.subtitle }}</strong></div>
                  <div v-if="bookDetail.publisher" class="tech-row"><span>{{ t('assetDetail.publisher') }}</span><strong>{{ bookDetail.publisher }}</strong></div>
                  <div v-if="bookDetail.publishedDate" class="tech-row"><span>{{ t('assetDetail.publishDate') }}</span><strong>{{ bookDetail.publishedDate }}</strong></div>
                  <div v-if="bookDetail.pages" class="tech-row"><span>{{ t('assetDetail.physicalPages') }}</span><strong>{{ bookDetail.pages }} {{ t('assetDetail.pages') }}</strong></div>
                  <div v-if="bookDetail.wordCount" class="tech-row"><span>{{ t('assetDetail.originalWordCount') }}</span><strong>{{ bookDetail.wordCount?.toLocaleString() }} {{ t('assetDetail.words') }}</strong></div>
                  <div v-if="bookDetail.completionStatus" class="tech-row"><span>{{ t('assetDetail.completionStatus') }}</span><strong>{{ completionLabel }}</strong></div>
                </template>
              </div>
            </div>

            <div v-if="externalIds.length" class="meta-block-card">
              <h3 class="meta-section-title">
                <v-icon icon="mdi-link-variant" size="18" class="text-amber mr-1" />
                {{ t('assetDetail.externalIndexAndScrape') }}
              </h3>
              <div class="technical-table-grid">
                <div v-for="e in externalIds" :key="e.id" class="tech-row">
                  <span>{{ e.source }}</span>
                  <a v-if="e.url" :href="e.url" target="_blank" rel="noopener" class="external-anchor">
                    {{ e.identifier }}
                    <v-icon icon="mdi-open-in-new" size="12" class="ml-1" />
                  </a>
                  <span v-else class="mono-code">{{ e.identifier }}</span>
                </div>
                <div v-for="e in externalIds.filter(x => x.url)" :key="'url-'+e.id" class="tech-row">
                  <span>{{ t('assetDetail.link') }}</span>
                  <a :href="e.url" target="_blank" rel="noopener" class="external-anchor">
                    {{ e.url }}
                    <v-icon icon="mdi-open-in-new" size="12" class="ml-1" />
                  </a>
                </div>
              </div>
            </div>

            <div class="meta-block-card">
              <h3 class="meta-section-title">
                <v-icon icon="mdi-xml" size="18" class="text-amber mr-1" />
                {{ t('assetDetail.physicalPathAndCheck') }}
              </h3>
              <div class="technical-table-grid">
                <div class="tech-row"><span>{{ t('assetDetail.uniqueUuid') }}</span><span class="mono-code">{{ asset.id }}</span></div>
                <div class="tech-row"><span>{{ t('assetDetail.entryCheckTime') }}</span><strong>{{ formatDate(asset.createdAt) }}</strong></div>
                <div class="tech-row"><span>{{ t('assetDetail.lastUpdateTime') }}</span><strong>{{ formatDate(asset.updatedAt) }}</strong></div>
                <div v-if="bookDetail?.lockedFields" class="tech-row"><span>{{ t('assetDetail.lockedFields') }}</span><span class="mono-code text-red-light">{{ bookDetail.lockedFields }}</span></div>
              </div>
            </div>
          </div>

        </div>
      </div>

      <!-- 相关推荐 (电影海报瀑布流) -->
      <div v-if="recommendations.length" class="recommendation-section">
        <h3 class="recommendation-title">
          <v-icon icon="mdi-library-movie" size="20" class="text-amber mr-1" />
          {{ t('assetDetail.readersAlsoLike') }}
        </h3>
        <div class="recommendation-grid-row">
          <div
              v-for="rec in recommendations"
              :key="rec.id"
              class="recommendation-card"
              @click="goToAsset(rec.id)"
          >
            <div class="rec-poster-frame">
              <img :src="getRecCoverUrl(rec)" :alt="rec.title" loading="lazy" />
              <div class="rec-poster-hover-overlay">
                <v-icon icon="mdi-play-circle-outline" size="36" class="play-icon-glow" />
              </div>
            </div>
            <div class="rec-meta-info">
              <span class="rec-card-name">{{ rec.title }}</span>
              <span class="rec-card-sub">{{ t('assetDetail.classicRecommendation') }}</span>
            </div>
          </div>
        </div>
        </div>
      </div>
      <!-- /detail-body -->
    </template>

    <!-- Edit Dialog (shared composable) -->
    <AssetEditDialog
      show-extended-fields
      @save="handleSaveEdit"
    />

    <!-- Delete Dialog -->
    <AssetDeleteDialog
      v-model="deleteDialog"
      :asset-title="asset?.title"
      :loading="deleting"
      @confirm="handleDelete"
    />

    <!-- 物料总管弹窗 -->
    <AssetInspectorModal
      v-model="inspectorOpen"
      :asset-id="asset?.id || ''"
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
