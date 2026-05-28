<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getAssetDetail, getAssetRecommendations, updateAssetFull, deleteAsset, getLanguages, getCreators, getCategories, getTags, createTag, createCategory } from '../../api/modules'
import type { AssetDetailResponse, AssetRecommendation, MediaTrack, MediaReview, Category, Tag } from '../../api/types'
import { useToast } from '../../composables/useToast'

const route = useRoute()
const router = useRouter()
const { toast } = useToast()

const loading = ref(true)
const detail = ref<AssetDetailResponse | null>(null)
const recommendations = ref<AssetRecommendation[]>([])
const activeTab = ref('overview')

// Want-to-read / Already-read (localStorage)
const readingStatus = ref<'none' | 'want' | 'done'>('none')

onMounted(async () => {
  const id = route.params.id as string
  try {
    const { data } = await getAssetDetail(id)
    detail.value = data
    // Restore reading status from localStorage
    const stored = localStorage.getItem(`reading-status:${id}`)
    if (stored === 'want' || stored === 'done') readingStatus.value = stored
  } catch {
    toast.error('加载失败')
  } finally {
    loading.value = false
  }
  // Fetch recommendations
  try {
    const { data } = await getAssetRecommendations(id)
    recommendations.value = data
  } catch { /* ignore */ }
})

const asset = computed(() => detail.value?.asset)
const bookDetail = computed(() => detail.value?.bookDetail)
const creators = computed(() => detail.value?.creators || [])
const tags = computed(() => detail.value?.tags || [])
const categories = computed(() => detail.value?.categories || [])
const externalIds = computed(() => detail.value?.externalIds || [])
const files = computed(() => detail.value?.files || [])
const tracks = computed(() => detail.value?.mediaTracks || [])
const reviews = computed(() => detail.value?.mediaReviews || [])

const authors = computed(() => creators.value.filter(c => c.role === '作者' || c.role === 'AUTHOR').map(c => c.name))
const otherCreators = computed(() => creators.value.filter(c => c.role !== '作者' && c.role !== 'AUTHOR'))

function getCoverUrl() {
  if (asset.value?.coverUrl) return asset.value.coverUrl
  const colors = ['#7c5cfc', '#e94560', '#3dd68c', '#f0a840', '#5b8def', '#d946a8', '#14b8a6']
  const idx = asset.value?.title ? asset.value.title.charCodeAt(0) % colors.length : 0
  const c = colors[idx]
  const text = asset.value?.title?.substring(0, 2) || 'B'
  return `https://placehold.co/200x280/${c.replace('#', '')}/ffffff?text=${encodeURIComponent(text)}&font=inter`
}

function getRecCoverUrl(rec: AssetRecommendation) {
  if (rec.coverUrl) return rec.coverUrl
  const colors = ['#7c5cfc', '#e94560', '#3dd68c', '#f0a840', '#5b8def', '#d946a8', '#14b8a6']
  const idx = rec.title ? rec.title.charCodeAt(0) % colors.length : 0
  const c = colors[idx]
  const text = rec.title?.substring(0, 2) || 'B'
  return `https://placehold.co/160x224/${c.replace('#', '')}/ffffff?text=${encodeURIComponent(text)}&font=inter`
}

function formatDuration(ms: number | null) {
  if (!ms) return '-'
  const s = Math.floor(ms / 1000)
  const m = Math.floor(s / 60)
  const h = Math.floor(m / 60)
  if (h > 0) return `${h}h ${m % 60}m`
  return `${m}m`
}

function formatDate(d: string | null) {
  if (!d) return '-'
  return new Date(d).toLocaleDateString('zh-CN')
}

function formatFileSize(bytes: number | null) {
  if (!bytes) return '-'
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / 1024 / 1024).toFixed(1) + ' MB'
}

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

// Edit
const editDialog = ref(false)
const editSaving = ref(false)
const editForm = ref({
  title: '', originalTitle: '', tagline: '', summary: '', coverUrl: '',
  mediaType: 'BOOK', publishYear: null as number | null,
  subtitle: '', publisher: '', publishedDate: '', language: '',
  pages: null as number | null, wordCount: null as number | null, chapterCount: null as number | null,
  seriesName: '', seriesNumber: null as number | null, totalBooks: null as number | null,
  completionStatus: '', rating: null as number | null,
})
const editTags = ref<string[]>([])
const editCategories = ref<string[]>([])
const editAuthors = ref<string[]>([])
const editTranslators = ref<string[]>([])
const editExternalIds = ref<{ source: string; identifier: string }[]>([])
const authorSearch = ref('')
const translatorSearch = ref('')
const editLocked = ref<Set<string>>(new Set())

// Reference data
const allLanguages = ref<string[]>([])
const allCreators = ref<string[]>([])
const allCategories = ref<Category[]>([])
const allTags = ref<Tag[]>([])

const creatorNameItems = computed(() => allCreators.value.map((x: any) => x.name))
const externalIdSources = ['douban', 'isbn10', 'isbn13', 'asin']

function addExternalId() { editExternalIds.value.push({ source: 'douban', identifier: '' }) }
function removeExternalId(idx: number) { editExternalIds.value.splice(idx, 1) }

function addAuthorFromSearch() {
  const n = authorSearch.value.trim()
  if (n && !editAuthors.value.includes(n)) { editAuthors.value.push(n) }
  authorSearch.value = ''
}
function addTranslatorFromSearch() {
  const n = translatorSearch.value.trim()
  if (n && !editTranslators.value.includes(n)) { editTranslators.value.push(n) }
  translatorSearch.value = ''
}

function toggleLock(field: string) {
  if (editLocked.value.has(field)) editLocked.value.delete(field)
  else editLocked.value.add(field)
  editLocked.value = new Set(editLocked.value)
}

async function loadRefData() {
  try {
    const [langs, creators, cats, tags] = await Promise.all([
      getLanguages(), getCreators(), getCategories(), getTags()
    ])
    allLanguages.value = langs.data || []
    allCreators.value = creators.data || []
    allCategories.value = cats.data || []
    allTags.value = tags.data || []
  } catch { /* optional */ }
}

function openEditDialog() {
  const a = asset.value, bd = bookDetail.value
  editForm.value = {
    title: a?.title || '',
    originalTitle: a?.originalTitle || '',
    tagline: a?.tagline || '',
    summary: a?.summary || '',
    coverUrl: a?.coverUrl || '',
    mediaType: a?.mediaType || 'BOOK',
    publishYear: a?.publishYear ?? null,
    subtitle: bd?.subtitle || '',
    publisher: bd?.publisher || '',
    publishedDate: bd?.publishedDate ? bd.publishedDate.substring(0, 7) : '',
    language: bd?.language || '',
    pages: bd?.pages ?? null,
    wordCount: bd?.wordCount ?? null,
    chapterCount: bd?.chapterCount ?? null,
    seriesName: bd?.seriesName || '',
    seriesNumber: bd?.seriesNumber ?? null,
    totalBooks: bd?.totalBooks ?? null,
    completionStatus: bd?.completionStatus || '',
    rating: bd?.rating ?? null,
  }
  editTags.value = [...(tags.value || []).map((t: any) => t.name)]
  editCategories.value = [...(categories.value || []).map((c: any) => c.name)]
  editAuthors.value = creators.value.filter((c: any) => !c.role || c.role === '作者').map((c: any) => c.name)
  editTranslators.value = creators.value.filter((c: any) => c.role === '译者').map((c: any) => c.name)
  editExternalIds.value = (externalIds.value || []).map((x: any) => ({ source: x.source, identifier: x.identifier }))
  const aLocked: string[] = a?.lockedFields || []
  const bLocked: string[] = bd?.lockedFields || []
  editLocked.value = new Set([...aLocked, ...bLocked])
  editDialog.value = true
}

async function handleSave() {
  if (!asset.value) return
  editSaving.value = true
  try {
    // Resolve tag IDs
    const tagIds: string[] = []
    for (const name of editTags.value) {
      const n = name.trim(); if (!n) continue
      let t = allTags.value.find((x: any) => x.name === n)
      if (!t) t = (await getTags()).data.find((x: any) => x.name === n)
      if (!t) { t = (await createTag({ name: n })).data; allTags.value.push(t) }
      tagIds.push(t.id)
    }
    const catIds: string[] = []
    for (const name of editCategories.value) {
      const n = name.trim(); if (!n) continue
      let c = allCategories.value.find((x: any) => x.name === n)
      if (!c) c = (await getCategories()).data.find((x: any) => x.name === n)
      if (!c) { c = (await createCategory({ name: n })).data; allCategories.value.push(c) }
      catIds.push(c.id)
    }
    // Deduplicate creators by name+role
    const seen = new Set<string>()
    const creatorList: { name: string; role: string }[] = []
    for (const name of editAuthors.value) {
      const n = name.trim(); if (!n) continue
      if (!seen.has(n + '|作者')) { seen.add(n + '|作者'); creatorList.push({ name: n, role: '作者' }) }
    }
    for (const name of editTranslators.value) {
      const n = name.trim(); if (!n) continue
      if (!seen.has(n + '|译者')) { seen.add(n + '|译者'); creatorList.push({ name: n, role: '译者' }) }
    }
    const extIdList = editExternalIds.value.filter(x => x.source && x.identifier).map(x => ({ source: x.source, identifier: x.identifier }))
    const payload = {
      ...editForm.value,
      tagIds,
      categoryIds: catIds,
      creators: creatorList,
      externalIds: extIdList,
      lockedFields: JSON.stringify([...editLocked.value]),
    }
    await updateAssetFull(asset.value.id, payload)
    editDialog.value = false
    toast.success('已保存')
    const { data } = await getAssetDetail(asset.value.id)
    detail.value = data
  } catch {
    toast.error('保存失败')
  } finally {
    editSaving.value = false
  }
}

// Load ref data on mount
loadRefData()

// Delete
const deleteDialog = ref(false)
async function handleDelete() {
  if (!asset.value) return
  try {
    await deleteAsset(asset.value.id)
    deleteDialog.value = false
    toast.success('已删除')
    router.push('/library')
  } catch {
    toast.error('删除失败')
  }
}

function goToAsset(id: string) {
  router.push(`/asset/${id}`)
}
</script>

<template>
  <div class="asset-detail-page">
    <v-progress-linear v-if="loading" indeterminate color="amber" class="top-loader" />

    <template v-if="asset && !loading">
      <!-- Plex 级沉浸式 Hero 头部 -->
      <div class="hero-section">
        <!-- 极致高斯模糊环境背景层 -->
        <div class="hero-bg-container">
          <img :src="getCoverUrl()" class="hero-blur-bg" />
          <div class="hero-gradient-overlay" />
        </div>

        <div class="hero-content">
          <!-- 返回库 -->
          <button class="hero-back-btn" @click="router.push('/library')" title="返回媒体库">
            <v-icon icon="mdi-chevron-left" size="24" />
          </button>

          <!-- 3D 悬浮封面带流媒体高分角标 -->
          <div class="hero-cover-wrapper">
            <div class="hero-cover">
              <img :src="getCoverUrl()" alt="cover" />
              <!-- 精美评分角标 -->
              <div v-if="bookDetail?.rating" class="hero-rating-badge">
                <span class="badge-title">评分</span>
                <span class="badge-value">{{ bookDetail.rating.toFixed(1) }}</span>
              </div>
            </div>
          </div>

          <!-- 精排信息与控制台 -->
          <div class="hero-info-panel">
            <div class="asset-category-tag">
              <span class="gold-text-spaced">✨ PlexBook 典藏资产</span>
            </div>

            <h1 class="hero-title">
              {{ asset.title }}
              <span v-if="bookDetail?.publishedDate" class="hero-year">
                ({{ bookDetail.publishedDate.substring(0, 4) }})
              </span>
            </h1>

            <div v-if="asset.tagline" class="hero-tagline">“ {{ asset.tagline }} ”</div>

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
                {{ bookDetail.pages }} 页
              </span>
              <span v-if="bookDetail?.wordCount" class="stat-badge">
                <v-icon icon="mdi-text-box-outline" size="14" class="text-amber" />
                {{ (bookDetail.wordCount / 10000).toFixed(1) }} 万字
              </span>
              <span v-if="bookDetail?.chapterCount" class="stat-badge">
                <v-icon icon="mdi-format-list-numbered" size="14" class="text-amber" />
                {{ bookDetail.chapterCount }} 章节
              </span>
              <span v-if="bookDetail?.completionStatus" class="stat-badge status-badge">
                <span class="pulse-dot"></span>
                {{ bookDetail.completionStatus }}
              </span>
            </div>

            <!-- 分类及标签 -->
            <div class="hero-tags-row">
              <span v-for="cat in categories" :key="cat.id" class="custom-chip category-chip">
                {{ cat.name }}
              </span>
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
                <span>{{ readingStatus === 'want' ? '想看 • 已标记' : '想看' }}</span>
              </button>

              <!-- 已读 -->
              <button
                  :class="['action-btn-custom', { 'active-done': readingStatus === 'done' }]"
                  @click="toggleReadingStatus('done')"
              >
                <v-icon :icon="readingStatus === 'done' ? 'mdi-check-circle' : 'mdi-check-circle-outline'" size="16" />
                <span>{{ readingStatus === 'done' ? '已阅 • 同步' : '标记已读' }}</span>
              </button>

              <!-- 编辑与删除 -->
              <button class="icon-btn-custom" @click="openEditDialog" title="编辑源数据">
                <v-icon icon="mdi-pencil-outline" size="16" />
              </button>
              <button class="icon-btn-custom delete" @click="deleteDialog = true" title="从库中删除">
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
                { key: 'overview', label: '作品概述' },
                { key: 'chapters', label: `精选章节 (${tracks.length || 0})` },
                { key: 'reviews', label: `精选书评 (${reviews.length || 0})` },
                { key: 'metadata', label: '资产元数据' },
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
                  <span class="card-indicator"></span>作品简介
                </h3>
                <p class="card-summary-text">{{ asset.summary }}</p>
              </div>

              <!-- 创作者面板 (Cast Section) -->
              <div v-if="otherCreators.length" class="overview-card">
                <h3 class="card-title">
                  <span class="card-indicator"></span>演职制作组
                </h3>
                <div class="creator-cards-grid">
                  <div v-for="c in otherCreators" :key="c.id" class="creator-mini-card">
                    <div class="creator-avatar">
                      {{ c.name.charAt(0) }}
                    </div>
                    <div class="creator-info">
                      <span class="creator-name">{{ c.name }}</span>
                      <span class="creator-role">{{ c.role || '贡献者' }}</span>
                    </div>
                  </div>
                </div>
              </div>

              <!-- 关联文件列表 -->
              <div v-if="files.length" class="overview-card">
                <h3 class="card-title">
                  <span class="card-indicator"></span>本地物理介质 <span class="title-badge">EPUB / PDF</span>
                </h3>
                <div class="file-item-list">
                  <div v-for="f in files" :key="f.id" class="file-premium-item">
                    <div class="file-icon-box">
                      <v-icon :icon="f.mediaFormat === 'EPUB' ? 'mdi-book-open-blank-variant' : 'mdi-file-document-outline'" size="20" class="text-amber" />
                    </div>
                    <div class="file-detail-info">
                      <span class="file-title-name">{{ f.fileName }}</span>
                      <span class="file-metadata-sub">
                        格式: <strong class="text-amber">{{ f.mediaFormat }}</strong> ·
                        大小: <strong>{{ formatFileSize(f.fileSize) }}</strong> ·
                        存储节点: {{ f.storageNode?.name || 'LocalNAS' }}
                      </span>
                    </div>
                    <v-icon icon="mdi-cloud-check-outline" size="18" class="text-emerald ml-auto" />
                  </div>
                </div>
              </div>
            </div>

            <!-- 右侧：高对比度设计指标与系列卡片 -->
            <div class="overview-right-column">
              <!-- 阅读价值 / 特色卡片 -->
              <div class="premium-gradient-card">
                <h3 class="gradient-card-title">
                  <v-icon icon="mdi-star-face" size="18" class="mr-1" />
                  PlexBook 推荐星级
                </h3>
                <ul class="gradient-feature-list">
                  <li>
                    <span class="feature-dot"></span>
                    <div><strong>思想深度：</strong>具有极高的人文关怀与哲学反思价值。</div>
                  </li>
                  <li>
                    <span class="feature-dot"></span>
                    <div><strong>馆藏规格：</strong>全本无删减、高斯高清字体排版纠偏。</div>
                  </li>
                  <li>
                    <span class="feature-dot"></span>
                    <div><strong>受众推荐：</strong>中国当代文学经典，必读史诗。</div>
                  </li>
                </ul>
              </div>

              <!-- 系列丛书卡片 -->
              <div v-if="bookDetail?.seriesName" class="overview-card series-card">
                <h3 class="card-title">
                  <v-icon icon="mdi-library-shelves" size="16" class="text-amber mr-1" />
                  系列丛书信息
                </h3>
                <div class="series-meta-list">
                  <div class="series-row">
                    <span class="series-label">所属系列</span>
                    <span class="series-val text-amber">{{ bookDetail.seriesName }}</span>
                  </div>
                  <div v-if="bookDetail.seriesNumber" class="series-row">
                    <span class="series-label">部号分册</span>
                    <span class="series-val">第 {{ bookDetail.seriesNumber }} 部</span>
                  </div>
                  <div v-if="bookDetail.totalBooks" class="series-row border-none">
                    <span class="series-label">系列总计</span>
                    <span class="series-val font-mono">{{ bookDetail.totalBooks }} 册</span>
                  </div>
                </div>
              </div>
            </div>

          </div>

          <!-- Chapters Tab -->
          <div v-if="activeTab === 'chapters'" class="tab-chapters">
            <div v-if="!tracks.length" class="empty-media-state">
              <v-icon icon="mdi-playlist-remove" size="48" color="grey-darken-2" />
              <p>暂无音轨或章节元数据</p>
            </div>
            <div v-else class="chapter-lux-grid">
              <div v-for="track in tracks" :key="track.id" class="chapter-lux-item">
                <div class="chapter-index-bubble">{{ String(track.trackIndex).padStart(2, '0') }}</div>
                <div class="chapter-title-main">{{ track.title }}</div>
                <div v-if="track.durationMs" class="chapter-duration-pill">
                  <v-icon icon="mdi-clock-outline" size="12" class="mr-1" />
                  {{ formatDuration(track.durationMs) }}
                </div>
              </div>
            </div>
          </div>

          <!-- Reviews Tab -->
          <div v-if="activeTab === 'reviews'" class="tab-reviews">
            <div v-if="!reviews.length" class="empty-media-state">
              <v-icon icon="mdi-comment-off-outline" size="48" color="grey-darken-2" />
              <p>暂无相关书评</p>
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
                  “ {{ r.content }} ”
                </div>
                <div class="review-lux-footer">
                  <span class="review-likes">
                    <v-icon icon="mdi-thumb-up" size="12" class="mr-1 text-amber" />
                    {{ r.likesCount }} 人觉得很有帮助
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
                物理出版规格
              </h3>
              <div class="technical-table-grid">
                <div class="tech-row"><span>图书核心标题</span><strong>{{ asset.title }}</strong></div>
                <div v-if="asset.originalTitle" class="tech-row"><span>原版标题</span><strong>{{ asset.originalTitle }}</strong></div>
                <div class="tech-row"><span>资产存储类型</span><span class="tech-tag">{{ asset.mediaType }}</span></div>
                <template v-if="bookDetail">
                  <div v-if="bookDetail.subtitle" class="tech-row"><span>副标题</span><strong>{{ bookDetail.subtitle }}</strong></div>
                  <div v-if="bookDetail.publisher" class="tech-row"><span>出版商</span><strong>{{ bookDetail.publisher }}</strong></div>
                  <div v-if="bookDetail.publishedDate" class="tech-row"><span>发布日期</span><strong>{{ bookDetail.publishedDate }}</strong></div>
                  <div v-if="bookDetail.pages" class="tech-row"><span>物理页数</span><strong>{{ bookDetail.pages }} 页</strong></div>
                  <div v-if="bookDetail.wordCount" class="tech-row"><span>原著字数</span><strong>{{ bookDetail.wordCount?.toLocaleString() }} 字</strong></div>
                  <div v-if="bookDetail.completionStatus" class="tech-row"><span>连载状态</span><strong>{{ bookDetail.completionStatus }}</strong></div>
                </template>
              </div>
            </div>

            <div v-if="externalIds.length" class="meta-block-card">
              <h3 class="meta-section-title">
                <v-icon icon="mdi-link-variant" size="18" class="text-amber mr-1" />
                外部索引与关联刮削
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
              </div>
            </div>

            <div class="meta-block-card">
              <h3 class="meta-section-title">
                <v-icon icon="mdi-xml" size="18" class="text-amber mr-1" />
                物理路径与系统校验
              </h3>
              <div class="technical-table-grid">
                <div class="tech-row"><span>唯一 UUID</span><span class="mono-code">{{ asset.id }}</span></div>
                <div class="tech-row"><span>入库校验时间</span><strong>{{ formatDate(asset.createdAt) }}</strong></div>
                <div class="tech-row"><span>最后更迭时间</span><strong>{{ formatDate(asset.updatedAt) }}</strong></div>
                <div v-if="bookDetail?.lockedFields" class="tech-row"><span>写锁字段</span><span class="mono-code text-red-light">{{ bookDetail.lockedFields }}</span></div>
              </div>
            </div>
          </div>

        </div>
      </div>

      <!-- 相关推荐 (电影海报瀑布流) -->
      <div v-if="recommendations.length" class="recommendation-section">
        <h3 class="recommendation-title">
          <v-icon icon="mdi-library-movie" size="20" class="text-amber mr-1" />
          读者也喜欢这些经典著作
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
              <span class="rec-card-sub">经典文献 · 资产推荐</span>
            </div>
          </div>
        </div>
      </div>
    </template>

    <!-- 编辑弹窗-Vuetify 优化 -->
    <v-dialog v-model="editDialog" max-width="540" transition="dialog-bottom-transition">
      <v-card class="premium-dialog-card">
        <v-card-title class="dialog-header-custom">
          <v-icon icon="mdi-pencil-box-outline" size="20" class="text-amber mr-2" />
          编辑资产元数据
        </v-card-title>
        <v-card-text class="dialog-body-custom pt-4">
          <v-text-field
              v-model="editForm.title"
              label="资产标题"
              variant="outlined"
              density="comfortable"
              color="amber"
          />
          <v-textarea
              v-model="editForm.summary"
              label="作品核心简介"
              variant="outlined"
              density="comfortable"
              rows="4"
              color="amber"
          />
          <v-text-field
              v-model="editForm.coverUrl"
              label="高精海报/封面图片 URL"
              variant="outlined"
              density="comfortable"
              color="amber"
          />
        </v-card-text>
        <v-card-actions class="dialog-footer-custom bg-black/40">
          <v-spacer />
          <button class="dialog-btn-secondary" @click="editDialog = false">取消</button>
          <button class="dialog-btn-primary" @click="handleSave">确认保存</button>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- 删除弹窗-Vuetify 优化 -->
    <v-dialog v-model="deleteDialog" max-width="400">
      <v-card class="premium-dialog-card delete-warning">
        <v-card-title class="dialog-header-custom text-error">
          <v-icon icon="mdi-alert-octagon-outline" size="22" class="mr-2" />
          高危：确认永久删除资产
        </v-card-title>
        <v-card-text class="dialog-body-custom">
          您正在执行物理及刮削数据删除。确定将<strong>「{{ asset?.title }}」</strong>从您的资产库中清空吗？此过程不可撤销。
        </v-card-text>
        <v-card-actions class="dialog-footer-custom bg-black/40">
          <v-spacer />
          <button class="dialog-btn-secondary" @click="deleteDialog = false">保留</button>
          <button class="dialog-btn-primary delete-btn" @click="handleDelete">彻底删除</button>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
/* ========== 全局沉浸与字体变量 ========== */
.asset-detail-page {
  height: 100%;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  background-color: #090b0e;
  color: #f1f5f9;
  font-family: system-ui, -apple-system, sans-serif;
  scrollbar-width: thin;
  scrollbar-color: rgba(255, 255, 255, 0.1) transparent;
}

.top-loader {
  position: sticky;
  top: 0;
  z-index: 99;
}

/* ========== Plex 级高斯模糊背景与头部 ========== */
.hero-section {
  position: relative;
  min-height: 480px;
  padding: 40px 48px;
  display: flex;
  align-items: flex-end;
  overflow: hidden;
}

.hero-bg-container {
  position: absolute;
  inset: -60px;
  z-index: 0;
  overflow: hidden;
  pointer-events: none;
}

.hero-blur-bg {
  width: 100%;
  height: 100%;
  object-fit: cover;
  filter: blur(75px) saturate(1.5) brightness(0.4);
  transform: scale(1.15);
}

.hero-gradient-overlay {
  position: absolute;
  inset: 0;
  background:
      linear-gradient(to right, #090b0e 10%, rgba(9, 11, 14, 0.75) 50%, #090b0e 95%),
      linear-gradient(to bottom, rgba(9, 11, 14, 0.1) 0%, #090b0e 100%);
}

.hero-content {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 1280px;
  margin: 0 auto;
  display: flex;
  gap: 40px;
  align-items: flex-start;
}

/* 返回按钮 */
.hero-back-btn {
  position: absolute;
  top: -10px;
  left: -10px;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.05);
  border: 1px solid rgba(255, 255, 255, 0.08);
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.hero-back-btn:hover {
  background: rgba(255, 255, 255, 0.15);
  transform: scale(1.08);
  border-color: rgba(255, 255, 255, 0.25);
}

/* 3D 悬浮封面 */
.hero-cover-wrapper {
  flex-shrink: 0;
  width: 250px;
  margin-top: 35px;
}

.hero-cover {
  position: relative;
  width: 100%;
  aspect-ratio: 2/3;
  border-radius: 16px;
  overflow: hidden;
  box-shadow:
      0 25px 50px -12px rgba(0, 0, 0, 0.8),
      0 0 40px rgba(245, 158, 11, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.15);
  transition: all 0.4s cubic-bezier(0.16, 1, 0.3, 1);
}

.hero-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.hero-cover:hover {
  transform: translateY(-6px) scale(1.02);
  border-color: rgba(245, 158, 11, 0.4);
  box-shadow:
      0 35px 60px -15px rgba(0, 0, 0, 0.95),
      0 0 50px rgba(245, 158, 11, 0.15);
}

/* 流媒体评分角标 */
.hero-rating-badge {
  position: absolute;
  top: 14px;
  right: 14px;
  background: rgba(9, 11, 14, 0.85);
  backdrop-filter: blur(12px);
  border: 1px solid rgba(245, 158, 11, 0.3);
  border-radius: 10px;
  padding: 6px 12px;
  display: flex;
  flex-direction: column;
  align-items: center;
  box-shadow: 0 4px 12px rgba(0,0,0,0.5);
}

.badge-title {
  font-size: 8px;
  color: #fbbf24;
  font-weight: 800;
  letter-spacing: 0.15em;
  text-transform: uppercase;
}

.badge-value {
  font-size: 16px;
  font-weight: 900;
  color: #fff;
  font-family: 'JetBrains Mono', monospace;
  line-height: 1.1;
  margin-top: 2px;
}

/* 控制台信息排版 */
.hero-info-panel {
  flex: 1;
  min-width: 0;
  padding-top: 30px;
}

.gold-text-spaced {
  color: #f59e0b;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.3em;
  text-transform: uppercase;
}

.hero-title {
  font-size: 42px;
  font-weight: 900;
  color: #ffffff;
  margin: 10px 0;
  line-height: 1.15;
  letter-spacing: -0.02em;
}

.hero-year {
  font-weight: 300;
  color: #94a3b8;
  font-size: 28px;
  margin-left: 10px;
  font-family: 'JetBrains Mono', monospace;
}

.hero-tagline {
  font-size: 16px;
  color: rgba(255, 255, 255, 0.7);
  font-style: italic;
  margin-bottom: 20px;
  font-weight: 300;
}

.hero-meta-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 14px;
  color: #cbd5e1;
  margin-bottom: 20px;
}

.author-highlight {
  color: #fbbf24;
  font-weight: 600;
}

.meta-divider {
  color: rgba(255, 255, 255, 0.15);
}

.lang-tag {
  background: rgba(255, 255, 255, 0.08);
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 700;
}

/* 数据快照指标 */
.hero-stats-row {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 20px;
}

.stat-badge {
  background: rgba(255, 255, 255, 0.04);
  border: 1px solid rgba(255, 255, 255, 0.08);
  padding: 6px 14px;
  border-radius: 12px;
  font-size: 13px;
  color: #e2e8f0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.status-badge {
  border-color: rgba(16, 185, 129, 0.2);
  background: rgba(16, 185, 129, 0.04);
  color: #34d399;
}

.pulse-dot {
  width: 6px;
  height: 6px;
  background-color: #10b981;
  border-radius: 50%;
  display: inline-block;
  box-shadow: 0 0 10px #10b981;
}

/* 标签列表 */
.hero-tags-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 28px;
}

.custom-chip {
  background: rgba(255, 255, 255, 0.04);
  border: 1px solid rgba(255, 255, 255, 0.06);
  padding: 5px 12px;
  border-radius: 20px;
  font-size: 12px;
  color: #94a3b8;
  cursor: pointer;
  transition: all 0.2s;
}

.custom-chip:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
  border-color: rgba(255, 255, 255, 0.15);
}

.category-chip {
  background: rgba(245, 158, 11, 0.08);
  border-color: rgba(245, 158, 11, 0.15);
  color: #f59e0b;
}

.category-chip:hover {
  background: rgba(245, 158, 11, 0.15);
  color: #fbbf24;
}

/* 控制台交互按钮 */
.hero-actions-row {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
}

.action-btn-custom {
  height: 48px;
  padding: 0 24px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.05);
  border: 1px solid rgba(255, 255, 255, 0.08);
  font-size: 14px;
  font-weight: 600;
  color: #cbd5e1;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
  cursor: pointer;
}

.action-btn-custom:hover {
  background: rgba(255, 255, 255, 0.1);
  color: #fff;
  transform: translateY(-2px);
}

.action-btn-custom.active-want {
  background: rgba(239, 68, 68, 0.15);
  border-color: rgba(239, 68, 68, 0.4);
  color: #f87171;
  box-shadow: 0 4px 15px rgba(239, 68, 68, 0.1);
}

.action-btn-custom.active-done {
  background: rgba(16, 185, 129, 0.15);
  border-color: rgba(16, 185, 129, 0.4);
  color: #34d399;
  box-shadow: 0 4px 15px rgba(16, 185, 129, 0.1);
}

.icon-btn-custom {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.05);
  border: 1px solid rgba(255, 255, 255, 0.08);
  color: #cbd5e1;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.icon-btn-custom:hover {
  background: rgba(255, 255, 255, 0.1);
  color: #fff;
  transform: translateY(-2px);
}

.icon-btn-custom.delete:hover {
  background: rgba(239, 68, 68, 0.15);
  border-color: rgba(239, 68, 68, 0.3);
  color: #f87171;
}

/* ========== Tabs 选项卡 ========== */
.tab-section {
  width: 100%;
  max-width: 1280px;
  margin: 0 auto;
  padding: 0 48px;
}

.tab-bar-container {
  border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  margin-bottom: 30px;
}

.tab-bar {
  display: flex;
  gap: 24px;
}

.tab-btn {
  position: relative;
  padding: 16px 8px;
  font-size: 15px;
  font-weight: 600;
  color: #94a3b8;
  background: none;
  border: none;
  cursor: pointer;
  transition: all 0.25s;
}

.tab-btn:hover {
  color: #ffffff;
}

.tab-btn.active {
  color: #fbbf24;
}

.tab-btn.active::after {
  content: '';
  position: absolute;
  bottom: -1px;
  left: 0;
  right: 0;
  height: 3px;
  background: linear-gradient(90deg, #f59e0b, #fbbf24);
  border-radius: 2px;
}

/* ========== 选项卡内容区 ========== */
.tab-content {
  min-height: 320px;
  padding-bottom: 40px;
}

.tab-overview-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 30px;
}

@media (min-width: 960px) {
  .tab-overview-grid {
    grid-template-columns: 8fr 4fr;
  }
}

.overview-left-column {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.overview-right-column {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

/* 卡片样式 */
.overview-card {
  background: rgba(255, 255, 255, 0.03);
  border: 1px solid rgba(255, 255, 255, 0.05);
  border-radius: 20px;
  padding: 24px;
  box-shadow: 0 10px 30px -15px rgba(0,0,0,0.3);
}

.card-title {
  font-size: 16px;
  font-weight: 700;
  color: #ffffff;
  margin-bottom: 16px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.card-indicator {
  width: 3px;
  height: 16px;
  background: #f59e0b;
  border-radius: 2px;
  display: inline-block;
}

.card-summary-text {
  font-size: 14px;
  color: #cbd5e1;
  line-height: 1.8;
  margin: 0;
  text-align: justify;
}

.title-badge {
  font-size: 11px;
  background: rgba(255, 255, 255, 0.06);
  color: #94a3b8;
  padding: 2px 8px;
  border-radius: 6px;
  margin-left: auto;
}

/* 演职卡片 Grid */
.creator-cards-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
  gap: 12px;
}

.creator-mini-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px;
  background: rgba(255, 255, 255, 0.02);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 12px;
  transition: all 0.25s;
}

.creator-mini-card:hover {
  background: rgba(255, 255, 255, 0.05);
  border-color: rgba(245, 158, 11, 0.2);
}

.creator-avatar {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: rgba(245, 158, 11, 0.1);
  color: #fbbf24;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 14px;
  font-weight: 700;
}

.creator-info {
  display: flex;
  flex-direction: column;
}

.creator-name {
  font-size: 13px;
  font-weight: 600;
  color: #fff;
}

.creator-role {
  font-size: 10px;
  color: #64748b;
}

/* 关联文件列表 */
.file-item-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.file-premium-item {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 18px;
  background: rgba(255, 255, 255, 0.02);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 14px;
  transition: all 0.25s;
}

.file-premium-item:hover {
  background: rgba(255, 255, 255, 0.05);
  border-color: rgba(255, 255, 255, 0.1);
}

.file-icon-box {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.04);
  display: flex;
  align-items: center;
  justify-content: center;
}

.file-detail-info {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.file-title-name {
  font-size: 13px;
  font-weight: 600;
  color: #f1f5f9;
  text-overflow: ellipsis;
  overflow: hidden;
  white-space: nowrap;
}

.file-metadata-sub {
  font-size: 11px;
  color: #64748b;
  margin-top: 2px;
}

/* 右侧特制推荐卡片 */
.premium-gradient-card {
  background: linear-gradient(145deg, rgba(245, 158, 11, 0.15) 0%, rgba(244, 63, 94, 0.03) 100%);
  border: 1px solid rgba(245, 158, 11, 0.2);
  border-radius: 20px;
  padding: 24px;
  position: relative;
  overflow: hidden;
}

.gradient-card-title {
  font-size: 15px;
  font-weight: 800;
  color: #f59e0b;
  margin-bottom: 16px;
  display: flex;
  align-items: center;
}

.gradient-feature-list {
  list-style: none;
  padding: 0;
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.gradient-feature-list li {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  color: #cbd5e1;
  line-height: 1.5;
}

.feature-dot {
  width: 6px;
  height: 6px;
  background: #f59e0b;
  border-radius: 50%;
  margin-top: 6px;
  flex-shrink: 0;
}

/* 系列卡片 */
.series-card {
  border-left: 2px solid #f59e0b;
}

.series-meta-list {
  display: flex;
  flex-direction: column;
}

.series-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px 0;
  border-bottom: 1px solid rgba(255,255,255,0.04);
  font-size: 13px;
}

.series-label {
  color: #64748b;
}

.series-val {
  font-weight: 600;
  color: #fff;
  margin-left: auto;
}

/* ========== Chapters Tab (音轨/章节) ========== */
.chapter-lux-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 8px;
}

@media (min-width: 768px) {
  .chapter-lux-grid {
    grid-template-columns: repeat(2, 1fr);
  }
}

.chapter-lux-item {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px 20px;
  background: rgba(255, 255, 255, 0.02);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 16px;
  transition: all 0.2s;
  cursor: pointer;
}

.chapter-lux-item:hover {
  background: rgba(255, 255, 255, 0.05);
  border-color: rgba(245, 158, 11, 0.2);
}

.chapter-index-bubble {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.04);
  color: #f59e0b;
  font-family: 'JetBrains Mono', monospace;
  font-weight: 700;
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.chapter-title-main {
  font-size: 14px;
  font-weight: 600;
  color: #f1f5f9;
  text-overflow: ellipsis;
  overflow: hidden;
  white-space: nowrap;
  flex: 1;
}

.chapter-duration-pill {
  font-size: 11px;
  color: #64748b;
  background: rgba(255, 255, 255, 0.03);
  padding: 3px 8px;
  border-radius: 6px;
  font-family: 'JetBrains Mono', monospace;
}

/* ========== Reviews Tab (评论瀑布流) ========== */
.reviews-masonry {
  display: grid;
  grid-template-columns: 1fr;
  gap: 16px;
}

@media (min-width: 768px) {
  .reviews-masonry {
    grid-template-columns: repeat(2, 1fr);
  }
}

.review-lux-card {
  background: rgba(255, 255, 255, 0.02);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 20px;
  padding: 20px;
  display: flex;
  flex-direction: column;
}

.review-lux-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}

.review-lux-avatar {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: rgba(245, 158, 11, 0.15);
  color: #fbbf24;
  font-weight: 700;
  font-size: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.review-lux-user-meta {
  display: flex;
  flex-direction: column;
}

.review-lux-author {
  font-size: 13px;
  font-weight: 600;
  color: #fff;
}

.review-lux-source {
  font-size: 10px;
  color: #64748b;
}

.review-lux-rating {
  margin-left: auto;
  display: flex;
  gap: 2px;
}

.review-lux-body {
  font-size: 13.5px;
  color: #cbd5e1;
  line-height: 1.7;
  font-style: italic;
  margin-bottom: 14px;
  text-align: justify;
}

.review-lux-footer {
  margin-top: auto;
  border-top: 1px solid rgba(255, 255, 255, 0.04);
  padding-top: 10px;
}

.review-likes {
  font-size: 11px;
  color: #64748b;
  display: flex;
  align-items: center;
}

/* ========== Metadata Tab (技术参数) ========== */
.tab-metadata {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.meta-block-card {
  background: rgba(255, 255, 255, 0.02);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 20px;
  padding: 24px;
}

.meta-section-title {
  font-size: 15px;
  font-weight: 700;
  color: #fff;
  margin-bottom: 16px;
  display: flex;
  align-items: center;
}

.technical-table-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 8px;
}

@media (min-width: 640px) {
  .technical-table-grid {
    grid-template-columns: repeat(2, 1fr);
  }
}

.tech-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 14px;
  background: rgba(255, 255, 255, 0.01);
  border-radius: 8px;
  font-size: 13px;
}

.tech-row span {
  color: #64748b;
}

.tech-row strong {
  color: #cbd5e1;
  font-weight: 500;
}

.tech-tag {
  background: rgba(255, 255, 255, 0.06);
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 10px;
  font-weight: 700;
}

.mono-code {
  font-family: 'JetBrains Mono', monospace;
  font-size: 11px;
  color: #fbbf24;
}

.external-anchor {
  color: #f59e0b;
  text-decoration: none;
  font-size: 12px;
  font-family: 'JetBrains Mono', monospace;
  display: inline-flex;
  align-items: center;
}

.external-anchor:hover {
  text-decoration: underline;
}

/* ========== 相关推荐 ========== */
.recommendation-section {
  width: 100%;
  max-width: 1280px;
  margin: 0 auto;
  padding: 40px 48px;
  border-top: 1px solid rgba(255, 255, 255, 0.05);
}

.recommendation-title {
  font-size: 18px;
  font-weight: 800;
  color: #fff;
  margin-bottom: 20px;
}

.recommendation-grid-row {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(140px, 1fr));
  gap: 16px;
}

.recommendation-card {
  cursor: pointer;
}

.rec-poster-frame {
  position: relative;
  width: 100%;
  aspect-ratio: 2/3;
  border-radius: 12px;
  overflow: hidden;
  background: rgba(255,255,255,0.02);
  border: 1px solid rgba(255, 255, 255, 0.08);
  box-shadow: 0 10px 25px rgba(0, 0, 0, 0.4);
  transition: all 0.35s cubic-bezier(0.16, 1, 0.3, 1);
}

.rec-poster-frame img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.rec-poster-hover-overlay {
  position: absolute;
  inset: 0;
  background: rgba(9, 11, 14, 0.6);
  display: flex;
  align-items: center;
  justify-content: center;
  opacity: 0;
  transition: opacity 0.25s;
}

.play-icon-glow {
  color: #fbbf24;
  filter: drop-shadow(0 0 8px rgba(245,158,11,0.6));
  transform: scale(0.8);
  transition: transform 0.25s;
}

.recommendation-card:hover .rec-poster-frame {
  transform: translateY(-5px) scale(1.03);
  border-color: rgba(245, 158, 11, 0.3);
  box-shadow:
      0 15px 30px rgba(0, 0, 0, 0.6),
      0 0 25px rgba(245, 158, 11, 0.1);
}

.recommendation-card:hover .rec-poster-hover-overlay {
  opacity: 1;
}

.recommendation-card:hover .play-icon-glow {
  transform: scale(1.05);
}

.rec-meta-info {
  margin-top: 10px;
  padding: 0 4px;
}

.rec-card-name {
  display: block;
  font-size: 13px;
  font-weight: 700;
  color: #e2e8f0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.rec-card-sub {
  font-size: 10.5px;
  color: #64748b;
  margin-top: 1px;
  display: block;
}

/* ========== 空状态面板 ========== */
.empty-media-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 60px 0;
  gap: 12px;
}

.empty-media-state p {
  color: #64748b;
  font-size: 14px;
}

/* ========== 弹窗（Vuetify 样式重写覆盖） ========== */
.premium-dialog-card {
  background-color: #0c0e12 !important;
  border: 1px solid rgba(255, 255, 255, 0.1) !important;
  border-radius: 20px !important;
  color: #f1f5f9 !important;
  overflow: hidden;
}

.dialog-header-custom {
  background: rgba(255, 255, 255, 0.02);
  border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  font-size: 16px !important;
  font-weight: 700 !important;
  padding: 18px 24px !important;
}

.dialog-body-custom {
  padding: 24px !important;
  background-color: #0c0e12 !important;
}

.dialog-footer-custom {
  padding: 14px 24px !important;
  border-top: 1px solid rgba(255, 255, 255, 0.05);
  display: flex;
  gap: 12px;
}

.dialog-btn-secondary {
  height: 38px;
  padding: 0 16px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.04);
  border: 1px solid rgba(255, 255, 255, 0.06);
  color: #94a3b8;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s;
}

.dialog-btn-secondary:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}

.dialog-btn-primary {
  height: 38px;
  padding: 0 20px;
  border-radius: 8px;
  background: linear-gradient(90deg, #f59e0b, #fbbf24);
  color: #000;
  font-size: 13px;
  font-weight: 700;
  cursor: pointer;
  transition: all 0.2s;
  border: none;
}

.dialog-btn-primary:hover {
  filter: brightness(1.1);
  transform: translateY(-1px);
}

.delete-btn {
  background: #ef4444 !important;
  color: #fff !important;
}

.delete-warning {
  border-color: rgba(239, 68, 68, 0.2) !important;
}
</style>
