<template>
  <div class="asset-detail">
    <!-- 加载状态 -->
    <div v-if="loading" class="loading-state">
      <div class="spinner"></div>
      <p>加载中...</p>
    </div>

    <!-- 错误状态 -->
    <div v-else-if="error" class="error-state">
      <p>{{ error }}</p>
      <button @click="loadAsset" class="btn btn-primary">重试</button>
    </div>

    <!-- 主内容 -->
    <template v-else-if="assetDetail">
      <!-- 顶部导航 -->
      <div class="detail-nav">
        <router-link to="/library" class="back-link">← 返回资料库</router-link>
      </div>

      <!-- 头部信息区 -->
      <div class="detail-header">
        <div class="cover-section">
          <div class="cover-image-wrapper">
            <img v-if="coverUrl"
                 :src="coverUrl"
                 :alt="assetDetail.asset?.title"
                 class="cover-image"
                 referrerpolicy="no-referrer"
                 @error="onCoverError" />
            <div v-else class="cover-placeholder">
              <svg viewBox="0 0 24 24" width="48" height="48"><path fill="currentColor" d="M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z"/></svg>
            </div>
            <button class="cover-upload-btn" @click="triggerCoverUpload" title="上传封面">
              <svg viewBox="0 0 24 24" width="18" height="18"><path fill="currentColor" d="M9 16h6v-6h4l-7-7-7 7h4v6zm-4 2h14v2H5v-2z"/></svg>
            </button>
            <input ref="coverInput" type="file" accept="image/*" style="display:none" @change="onCoverFileSelected" />
          </div>
        </div>

        <div class="info-section">
          <h1 class="title">{{ assetDetail.asset?.title || '未命名' }}</h1>
          <div class="meta-row">
            <span v-if="assetDetail.asset?.mediaType" class="badge media-type">{{ assetDetail.asset.mediaType }}</span>
            <span v-if="assetDetail.asset?.status" class="badge status">{{ assetDetail.asset.status }}</span>
          </div>
          <div v-if="assetDetail.asset?.description" class="description">{{ assetDetail.asset.description }}</div>
          <div v-if="assetDetail.creators?.length" class="creators">
            <span class="label">作者:</span>
            {{ assetDetail.creators.map(c => c.name).join('、') }}
          </div>
          <div v-if="assetDetail.tags?.length" class="tags">
            <span v-for="tag in assetDetail.tags" :key="tag" class="tag">{{ tag }}</span>
          </div>
        </div>
      </div>

      <!-- Tab 切换 -->
      <div class="tab-bar">
        <button v-for="tab in tabs" :key="tab.key"
                :class="['tab-btn', { active: activeTab === tab.key }]"
                @click="activeTab = tab.key">
          {{ tab.label }}
          <span v-if="tab.count !== undefined" class="tab-count">{{ tab.count }}</span>
        </button>
      </div>

      <!-- Tab 内容 -->
      <div class="tab-content">

        <!-- ====== 文件 Tab ====== -->
        <div v-if="activeTab === 'files'" class="files-panel">
          <div v-if="assetDetail.files?.length" class="file-list">
            <div v-for="file in assetDetail.files" :key="file.id" class="file-card">
              <div class="file-icon">📄</div>
              <div class="file-info">
                <div class="file-name">{{ file.fileName || file.filePath }}</div>
                <div class="file-meta">
                  <span v-if="file.fileSize">{{ formatSize(file.fileSize) }}</span>
                  <span v-if="file.format">{{ file.format }}</span>
                </div>
              </div>
            </div>
          </div>
          <div v-else class="empty-state">暂无文件</div>
        </div>

        <!-- ====== 附件 Tab ====== -->
        <div v-if="activeTab === 'attachments'" class="attachments-panel">
          <!-- 上传区 -->
          <div class="upload-zone" @dragover.prevent @drop.prevent="onDrop" @click="triggerAttachmentUpload">
            <svg viewBox="0 0 24 24" width="32" height="32"><path fill="currentColor" d="M9 16h6v-6h4l-7-7-7 7h4v6zm-4 2h14v2H5v-2z"/></svg>
            <p>点击或拖拽上传附件</p>
            <select v-model="uploadRole" class="role-select" @click.stop>
              <option value="COVER">封面</option>
              <option value="BACKDROP">背景图</option>
              <option value="THUMBNAIL">缩略图</option>
              <option value="SUBTITLE">字幕</option>
              <option value="ATTACHMENT">其他</option>
            </select>
            <input ref="attachInput" type="file" style="display:none" @change="onAttachFileSelected" />
          </div>

          <!-- 按角色分组展示 -->
          <div v-for="group in attachmentGroups" :key="group.role" class="attachment-group">
            <h3 class="group-title">
              {{ roleLabel(group.role) }}
              <span class="group-count">{{ group.items.length }}</span>
            </h3>
            <div class="attachment-grid">
              <div v-for="att in group.items" :key="att.id" class="attachment-card"
                   :class="{ primary: att.isPrimary }">
                <!-- 图片预览 -->
                <div v-if="isImage(att)" class="att-preview" @click="previewAttachment(att)">
                  <img :src="att.proxyUrl || ''" :alt="att.fileName" referrerpolicy="no-referrer" />
                </div>
                <div v-else class="att-preview att-file-icon">
                  <span>{{ fileIcon(att) }}</span>
                </div>

                <div class="att-info">
                  <div class="att-name" :title="att.fileName">{{ att.fileName }}</div>
                  <div class="att-meta">
                    <span v-if="att.fileSize">{{ formatSize(att.fileSize) }}</span>
                    <span v-if="att.isPrimary" class="primary-badge">主</span>
                  </div>
                </div>

                <div class="att-actions">
                  <button v-if="!att.isPrimary" @click="handleSetPrimary(att)" class="btn-icon" title="设为主图">
                    ⭐
                  </button>
                  <button @click="handleDeleteAttachment(att)" class="btn-icon btn-danger" title="删除">
                    🗑️
                  </button>
                </div>
              </div>
            </div>
          </div>

          <div v-if="!attachmentGroups.length && !uploading" class="empty-state">暂无附件，上传第一个吧</div>
          <div v-if="uploading" class="uploading-state">上传中...</div>
        </div>

        <!-- ====== 详情 Tab ====== -->
        <div v-if="activeTab === 'details'" class="details-panel">
          <div class="detail-grid">
            <div v-if="assetDetail.asset?.language" class="detail-item">
              <span class="label">语言</span><span>{{ assetDetail.asset.language }}</span>
            </div>
            <div v-if="assetDetail.asset?.publishDate" class="detail-item">
              <span class="label">出版日期</span><span>{{ assetDetail.asset.publishDate }}</span>
            </div>
            <div v-if="assetDetail.asset?.wordCount" class="detail-item">
              <span class="label">字数</span><span>{{ assetDetail.asset.wordCount.toLocaleString() }}</span>
            </div>
            <div v-if="assetDetail.bookDetail?.publisher" class="detail-item">
              <span class="label">出版社</span><span>{{ assetDetail.bookDetail.publisher }}</span>
            </div>
            <div v-if="assetDetail.bookDetail?.isbn" class="detail-item">
              <span class="label">ISBN</span><span>{{ assetDetail.bookDetail.isbn }}</span>
            </div>
          </div>

          <!-- 外部 ID -->
          <div v-if="assetDetail.externalIds?.length" class="external-ids">
            <h3>外部标识</h3>
            <div v-for="eid in assetDetail.externalIds" :key="eid.platform" class="ext-id-item">
              <span class="platform">{{ eid.platform }}</span>
              <span class="ext-value">{{ eid.externalId }}</span>
            </div>
          </div>
        </div>

        <!-- ====== 评论 Tab ====== -->
        <div v-if="activeTab === 'reviews'" class="reviews-panel">
          <div v-if="assetDetail.mediaReviews?.length" class="review-list">
            <div v-for="review in assetDetail.mediaReviews" :key="review.id" class="review-card">
              <div class="review-score">{{ review.score }}/10</div>
              <div class="review-content">{{ review.content }}</div>
              <div class="review-meta">{{ review.source }} · {{ formatDate(review.createdAt) }}</div>
            </div>
          </div>
          <div v-else class="empty-state">暂无评论</div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { useRoute } from 'vue-router'
import {
  getAssetDetail, getAttachments, uploadAttachment, setAttachmentPrimary, deleteAttachment
} from '@/api/modules'
import type { AssetDetailResponse, AssetAttachmentDTO } from '@/api/types'

const route = useRoute()
const loading = ref(false)
const error = ref<string | null>(null)
const assetDetail = ref<AssetDetailResponse | null>(null)

// 附件状态
const attachments = ref<AssetAttachmentDTO[]>([])
const uploading = ref(false)
const uploadRole = ref('COVER')
const activeTab = ref('attachments')
const coverInput = ref<HTMLInputElement | null>(null)
const attachInput = ref<HTMLInputElement | null>(null)
const coverFailed = ref(false)

const tabs = computed(() => [
  { key: 'attachments', label: '附件', count: attachments.value.length },
  { key: 'files', label: '文件', count: assetDetail.value?.files?.length },
  { key: 'details', label: '详情' },
  { key: 'reviews', label: '评论', count: assetDetail.value?.mediaReviews?.length },
])

// 封面 URL：优先用 proxyUrl，fallback 到 asset.coverUrl
const coverUrl = computed(() => {
  if (coverFailed.value) return null
  // 从 attachment 列表中找 primary COVER
  const primaryCover = attachments.value.find(a => a.attachmentRole === 'COVER' && a.isPrimary)
  if (primaryCover?.proxyUrl) return primaryCover.proxyUrl
  // 新接口字段
  if ((assetDetail.value as any)?.coverProxyUrl) return (assetDetail.value as any).coverProxyUrl
  // 旧数据 fallback
  const coverUrl = assetDetail.value?.asset?.coverUrl
  if (coverUrl) return coverUrl
  return null
})

function onCoverError() {
  coverFailed.value = true
}

// 按角色分组
const attachmentGroups = computed(() => {
  const map = new Map<string, AssetAttachmentDTO[]>()
  for (const att of attachments.value) {
    const list = map.get(att.attachmentRole) || []
    list.push(att)
    map.set(att.attachmentRole, list)
  }
  const result: { role: string; items: AssetAttachmentDTO[] }[] = []
  // 固定顺序
  const order = ['COVER', 'BACKDROP', 'THUMBNAIL', 'SUBTITLE', 'ATTACHMENT']
  for (const role of order) {
    if (map.has(role)) result.push({ role, items: map.get(role)! })
  }
  for (const [role, items] of map) {
    if (!order.includes(role)) result.push({ role, items })
  }
  return result
})

function roleLabel(role: string) {
  const labels: Record<string, string> = {
    COVER: '封面', BACKDROP: '背景图', THUMBNAIL: '缩略图',
    SUBTITLE: '字幕', ATTACHMENT: '其他附件'
  }
  return labels[role] || role
}

function isImage(att: AssetAttachmentDTO) {
  return att.mimeType?.startsWith('image/') || /\.(jpg|jpeg|png|gif|webp|bmp|svg)$/i.test(att.fileName)
}

function fileIcon(att: AssetAttachmentDTO) {
  if (att.mimeType?.startsWith('video/')) return '🎬'
  if (att.mimeType?.startsWith('audio/')) return '🎵'
  if (att.mimeType?.includes('pdf')) return '📕'
  if (att.mimeType?.includes('srt') || att.fileName?.endsWith('.srt')) return '💬'
  return '📎'
}

function formatSize(bytes: number | null) {
  if (!bytes) return ''
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB'
}

function formatDate(dateStr: string | null) {
  if (!dateStr) return ''
  return new Date(dateStr).toLocaleDateString('zh-CN')
}

// ─── 数据加载 ───
async function loadAsset() {
  const id = route.params.id as string
  if (!id) return
  loading.value = true
  error.value = null
  coverFailed.value = false
  try {
    const [detailRes, attRes] = await Promise.all([
      getAssetDetail(id),
      getAttachments(id).catch(() => ({ data: [] }))
    ])
    assetDetail.value = detailRes.data
    attachments.value = attRes.data || []
  } catch (e: any) {
    error.value = e?.response?.data?.message || e.message || '加载失败'
  } finally {
    loading.value = false
  }
}

// ─── 上传 ───
function triggerCoverUpload() {
  uploadRole.value = 'COVER'
  coverInput.value?.click()
}

function triggerAttachmentUpload() {
  attachInput.value?.click()
}

async function onCoverFileSelected(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  if (!file) return
  await doUpload(file, 'COVER')
  ;(e.target as HTMLInputElement).value = ''
}

async function onAttachFileSelected(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  if (!file) return
  await doUpload(file, uploadRole.value)
  ;(e.target as HTMLInputElement).value = ''
}

async function onDrop(e: DragEvent) {
  const file = e.dataTransfer?.files[0]
  if (!file) return
  await doUpload(file, uploadRole.value)
}

async function doUpload(file: File, role: string) {
  const id = route.params.id as string
  uploading.value = true
  try {
    const res = await uploadAttachment(id, file, role)
    attachments.value.push(res.data)
    // 如果是 COVER 且是第一个，自动刷新封面
    if (role === 'COVER') coverFailed.value = false
  } catch (e: any) {
    alert('上传失败: ' + (e?.response?.data?.message || e.message))
  } finally {
    uploading.value = false
  }
}

function previewAttachment(att: AssetAttachmentDTO) {
  if (att.proxyUrl) window.open(att.proxyUrl, '_blank')
}

async function handleSetPrimary(att: AssetAttachmentDTO) {
  try {
    await setAttachmentPrimary(att.id)
    // 更新本地状态
    attachments.value.forEach(a => {
      if (a.attachmentRole === att.attachmentRole) a.isPrimary = a.id === att.id
    })
  } catch (e: any) {
    alert('设置失败: ' + (e?.response?.data?.message || e.message))
  }
}

async function handleDeleteAttachment(att: AssetAttachmentDTO) {
  if (!confirm(`确定删除附件 "${att.fileName}" 吗？`)) return
  try {
    await deleteAttachment(att.id)
    attachments.value = attachments.value.filter(a => a.id !== att.id)
  } catch (e: any) {
    alert('删除失败: ' + (e?.response?.data?.message || e.message))
  }
}

onMounted(loadAsset)
watch(() => route.params.id, loadAsset)
</script>

<style scoped>
.asset-detail { max-width: 960px; margin: 0 auto; padding: 24px; }
.loading-state, .error-state, .empty-state { text-align: center; padding: 60px 20px; color: #888; }
.spinner { width: 32px; height: 32px; border: 3px solid #e0e0e0; border-top-color: #6366f1; border-radius: 50%; animation: spin 0.8s linear infinite; margin: 0 auto 12px; }
@keyframes spin { to { transform: rotate(360deg); } }

.detail-nav { margin-bottom: 16px; }
.back-link { color: #6366f1; text-decoration: none; font-size: 14px; }
.back-link:hover { text-decoration: underline; }

.detail-header { display: flex; gap: 24px; margin-bottom: 24px; }
.cover-section { flex-shrink: 0; }
.cover-image-wrapper { position: relative; width: 180px; height: 240px; border-radius: 8px; overflow: hidden; background: #f0f0f0; }
.cover-image { width: 100%; height: 100%; object-fit: cover; }
.cover-placeholder { width: 100%; height: 100%; display: flex; align-items: center; justify-content: center; color: #ccc; }
.cover-upload-btn { position: absolute; bottom: 8px; right: 8px; background: rgba(0,0,0,0.6); color: #fff; border: none; border-radius: 50%; width: 32px; height: 32px; cursor: pointer; display: flex; align-items: center; justify-content: center; opacity: 0; transition: opacity 0.2s; }
.cover-image-wrapper:hover .cover-upload-btn { opacity: 1; }

.info-section { flex: 1; min-width: 0; }
.title { font-size: 24px; font-weight: 700; margin: 0 0 12px; line-height: 1.3; }
.meta-row { display: flex; gap: 8px; margin-bottom: 8px; }
.badge { padding: 2px 10px; border-radius: 12px; font-size: 12px; font-weight: 500; }
.badge.media-type { background: #e0e7ff; color: #4338ca; }
.badge.status { background: #dcfce7; color: #166534; }
.description { color: #555; font-size: 14px; line-height: 1.6; margin-bottom: 8px; }
.creators { font-size: 14px; color: #666; margin-bottom: 8px; }
.creators .label { color: #999; margin-right: 4px; }
.tags { display: flex; flex-wrap: wrap; gap: 6px; }
.tag { padding: 2px 8px; background: #f3f4f6; border-radius: 4px; font-size: 12px; color: #555; }

/* Tab */
.tab-bar { display: flex; gap: 0; border-bottom: 2px solid #e5e7eb; margin-bottom: 20px; }
.tab-btn { padding: 10px 20px; border: none; background: none; font-size: 14px; color: #888; cursor: pointer; position: relative; transition: color 0.2s; }
.tab-btn.active { color: #6366f1; font-weight: 600; }
.tab-btn.active::after { content: ''; position: absolute; bottom: -2px; left: 0; right: 0; height: 2px; background: #6366f1; }
.tab-count { margin-left: 4px; font-size: 11px; background: #f0f0f0; padding: 1px 6px; border-radius: 8px; }
.tab-btn.active .tab-count { background: #e0e7ff; }

/* Files */
.file-list { display: flex; flex-direction: column; gap: 8px; }
.file-card { display: flex; align-items: center; gap: 12px; padding: 12px; border: 1px solid #e5e7eb; border-radius: 8px; }
.file-icon { font-size: 24px; }
.file-name { font-weight: 500; }
.file-meta { font-size: 12px; color: #999; display: flex; gap: 8px; }

/* Attachments */
.upload-zone { border: 2px dashed #d1d5db; border-radius: 8px; padding: 32px; text-align: center; cursor: pointer; margin-bottom: 24px; transition: border-color 0.2s; }
.upload-zone:hover { border-color: #6366f1; }
.upload-zone p { margin: 8px 0 0; color: #888; font-size: 14px; }
.role-select { margin-top: 8px; padding: 4px 8px; border: 1px solid #d1d5db; border-radius: 4px; font-size: 13px; }

.attachment-group { margin-bottom: 24px; }
.group-title { font-size: 16px; font-weight: 600; margin-bottom: 12px; display: flex; align-items: center; gap: 8px; }
.group-count { font-size: 12px; background: #f3f4f6; padding: 1px 8px; border-radius: 8px; color: #666; font-weight: 400; }

.attachment-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(160px, 1fr)); gap: 12px; }
.attachment-card { border: 1px solid #e5e7eb; border-radius: 8px; overflow: hidden; transition: box-shadow 0.2s; position: relative; }
.attachment-card:hover { box-shadow: 0 2px 8px rgba(0,0,0,0.1); }
.attachment-card.primary { border-color: #6366f1; }

.att-preview { width: 100%; height: 120px; background: #f9fafb; display: flex; align-items: center; justify-content: center; overflow: hidden; cursor: pointer; }
.att-preview img { width: 100%; height: 100%; object-fit: cover; }
.att-file-icon { font-size: 32px; }

.att-info { padding: 8px; }
.att-name { font-size: 12px; font-weight: 500; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.att-meta { font-size: 11px; color: #999; display: flex; align-items: center; gap: 4px; margin-top: 2px; }
.primary-badge { background: #6366f1; color: #fff; padding: 0 4px; border-radius: 3px; font-size: 10px; }

.att-actions { position: absolute; top: 4px; right: 4px; display: flex; gap: 2px; opacity: 0; transition: opacity 0.2s; }
.attachment-card:hover .att-actions { opacity: 1; }
.btn-icon { background: rgba(255,255,255,0.9); border: none; border-radius: 4px; width: 28px; height: 28px; cursor: pointer; font-size: 14px; display: flex; align-items: center; justify-content: center; }
.btn-icon.btn-danger:hover { background: #fecaca; }
.uploading-state { text-align: center; padding: 20px; color: #6366f1; font-weight: 500; }

/* Details */
.detail-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 16px; }
.detail-item { display: flex; flex-direction: column; gap: 4px; }
.detail-item .label { font-size: 12px; color: #999; }
.external-ids { margin-top: 24px; }
.external-ids h3 { font-size: 16px; margin-bottom: 12px; }
.ext-id-item { display: flex; justify-content: space-between; padding: 8px 0; border-bottom: 1px solid #f3f4f6; }
.platform { font-weight: 500; }

/* Reviews */
.review-list { display: flex; flex-direction: column; gap: 16px; }
.review-card { padding: 16px; border: 1px solid #e5e7eb; border-radius: 8px; }
.review-score { font-size: 20px; font-weight: 700; color: #6366f1; margin-bottom: 8px; }
.review-content { font-size: 14px; line-height: 1.6; margin-bottom: 8px; }
.review-meta { font-size: 12px; color: #999; }

.btn { padding: 8px 16px; border-radius: 6px; border: none; cursor: pointer; font-size: 14px; }
.btn-primary { background: #6366f1; color: #fff; }
</style>
