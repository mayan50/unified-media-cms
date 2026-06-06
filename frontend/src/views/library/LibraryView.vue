<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRouter } from 'vue-router'
import { getAssetSummaries } from '@/api/modules'

interface AssetSummary {
  id: string
  title: string
  coverUrl: string | null
  coverProxyUrl?: string | null
  mediaType: string | null
  publishYear: number | null
  authors: string | null
  wordCount: number | null
  completionStatus: string | null
  categoryNames: string[] | null
  tagNames: string[] | null
}

const router = useRouter()
const assets = ref<AssetSummary[]>([])
const search = ref('')

const filtered = computed(() => {
  if (!search.value) return assets.value
  const q = search.value.toLowerCase()
  return assets.value.filter(a =>
    a.title?.toLowerCase().includes(q) ||
    a.authors?.toLowerCase().includes(q)
  )
})

function formatWordCount(n: number | null): string {
  if (n == null) return ''
  if (n >= 1_000_000) return (n / 1_000_000).toFixed(1).replace(/\.0$/, '') + 'M 字'
  if (n >= 10_000) return (n / 10_000).toFixed(1).replace(/\.0$/, '') + '万 字'
  if (n >= 1000) return (n / 1000).toFixed(1).replace(/\.0$/, '') + 'K 字'
  return n + ' 字'
}

const completionLabels: Record<string, string> = {
  completed: '已完结',
  ongoing: '连载中',
}

function goToDetail(id: string) {
  router.push(`/asset/${id}`)
}

onMounted(async () => {
  try {
    const { data } = await getAssetSummaries()
    assets.value = data || []
  } catch (e) {
    console.error('Failed to load asset summaries', e)
  }
})
</script>

<template>
  <div class="lib-page">
    <!-- Header -->
    <div class="lib-header">
      <h1 class="lib-title">📚 媒体库</h1>
      <v-text-field
        v-model="search"
        placeholder="搜索标题或作者…"
        prepend-inner-icon="mdi-magnify"
        density="compact"
        variant="outlined"
        hide-details
        class="lib-search"
        clearable
      />
    </div>

    <!-- Grid -->
    <div class="lib-grid">
      <div
        v-for="a in filtered"
        :key="a.id"
        class="lib-card"
        @click="goToDetail(a.id)"
      >
        <!-- 封面 -->
        <div class="lib-card-cover">
          <img
            v-if="a.coverProxyUrl || a.coverUrl"
            :src="a.coverProxyUrl || a.coverUrl"
            :alt="a.title"
            referrerpolicy="no-referrer"
          />
          <div v-else class="lib-card-placeholder">
            <v-icon icon="mdi-book-open-page-variant-outline" size="36" color="white" />
          </div>
          <!-- 底部渐变遮罩 -->
          <div class="lib-card-gradient" />
          <!-- 连载状态角标 -->
          <span v-if="a.completionStatus" class="lib-card-badge">
            {{ completionLabels[a.completionStatus] || a.completionStatus }}
          </span>
        </div>

        <!-- 信息区 -->
        <div class="lib-card-body">
          <div class="lib-card-title" :title="a.title || ''">{{ a.title || '未命名' }}</div>
          <div class="lib-card-author">
            <v-icon icon="mdi-account-edit" size="13" color="secondary" />
            <span>{{ a.authors || '佚名' }}</span>
          </div>
          <div class="lib-card-words">
            <v-icon icon="mdi-text-box-outline" size="13" color="secondary" />
            {{ a.wordCount ? formatWordCount(a.wordCount) : '未统计字数' }}
          </div>
          <div class="lib-card-tags">
            <template v-if="a.categoryNames?.length">
              <span
                v-for="cat in a.categoryNames.slice(0, 3)"
                :key="cat"
                class="lib-card-tag"
              >{{ cat }}</span>
            </template>
            <span v-else class="lib-card-tag lib-card-tag-empty">未分类</span>
          </div>
        </div>
      </div>

      <!-- 空状态 -->
      <div v-if="filtered.length === 0 && assets.length > 0" class="lib-empty">
        <v-icon icon="mdi-magnify-close" size="48" color="secondary" />
        <p>未找到匹配的作品</p>
      </div>
      <div v-if="assets.length === 0" class="lib-empty">
        <v-icon icon="mdi-bookshelf" size="48" color="secondary" />
        <p>媒体库还是空的，去添加一些作品吧</p>
      </div>
    </div>
  </div>
</template>

<style scoped>
.lib-page {
  max-width: 100%;
  margin: 0;
  padding: 24px;
}

.lib-header {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 24px;
}

.lib-title {
  font-size: 24px;
  font-weight: 700;
  white-space: nowrap;
}

.lib-search {
  max-width: 320px;
}

/* ── Grid ── */
.lib-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 20px;
}

/* ── Card ── */
.lib-card {
  border-radius: 12px;
  overflow: hidden;
  background: rgb(var(--v-theme-surface));
  box-shadow: 0 2px 8px rgba(0,0,0,.08);
  cursor: pointer;
  transition: transform .2s, box-shadow .2s;
}
.lib-card:hover {
  transform: translateY(-4px);
  box-shadow: 0 8px 24px rgba(0,0,0,.15);
}

/* ── Cover ── */
.lib-card-cover {
  position: relative;
  aspect-ratio: 3 / 4;
  overflow: hidden;
  background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
}

.lib-card-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.lib-card-placeholder {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
}

.lib-card-gradient {
  position: absolute;
  bottom: 0;
  left: 0;
  right: 0;
  height: 50%;
  background: linear-gradient(to top, rgba(0,0,0,.55), transparent);
  pointer-events: none;
}

.lib-card-badge {
  position: absolute;
  top: 8px;
  right: 8px;
  font-size: 10px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
  background: rgba(0,0,0,.5);
  color: #fff;
  backdrop-filter: blur(4px);
}

/* ── Body ── */
.lib-card-body {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.lib-card-title {
  font-size: 14px;
  font-weight: 600;
  line-height: 1.3;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.lib-card-author {
  font-size: 12px;
  color: rgb(var(--v-theme-secondary));
  display: flex;
  align-items: center;
  gap: 4px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.lib-card-words {
  font-size: 11px;
  color: rgb(var(--v-theme-secondary));
  display: flex;
  align-items: center;
  gap: 3px;
  white-space: nowrap;
}

.lib-card-tags {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
}

.lib-card-tag {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 3px;
  background: rgba(124,92,252,.12);
  color: rgb(var(--v-theme-primary));
  border: 1px solid rgba(124,92,252,.25);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 72px;
}
.lib-card-tag-empty {
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-secondary));
  border-color: rgb(var(--v-border-color));
  opacity: .65;
}

/* ── Empty ── */
.lib-empty {
  grid-column: 1 / -1;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 60px 0;
  color: rgb(var(--v-theme-secondary));
  font-size: 14px;
}
</style>
