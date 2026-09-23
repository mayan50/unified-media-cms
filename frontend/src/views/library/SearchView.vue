<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { getAssetSummaries } from '../../api/endpoints'
import type { AssetSummary } from '../../api/types'
import { formatWordCount as formatWordCountUtil, getPlaceholderCoverUrl } from '../../utils/format'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()

const searchQuery = ref('')
const allAssets = ref<AssetSummary[]>([])
const loading = ref(false)
const searched = ref(false)

const filteredAssets = computed(() => {
  if (!searchQuery.value.trim()) return []
  const q = searchQuery.value.toLowerCase()
  return allAssets.value.filter(a =>
    a.title?.toLowerCase().includes(q) ||
    a.authors?.toLowerCase().includes(q) ||
    a.categoryNames?.some(c => c.toLowerCase().includes(q))
  )
})

async function fetchData() {
  loading.value = true
  try {
    const { data } = await getAssetSummaries()
    allAssets.value = data
  } catch { /* */ }
  loading.value = false
}

function search() {
  searched.value = true
}

function goToAsset(id: string) {
  router.push(`/asset/${id}`)
}

function getCoverUrl(asset: AssetSummary) {
  if (asset.coverUrl) return asset.coverUrl
  return getPlaceholderCoverUrl(asset.title || 'B', 160, 224)
}

function formatWordCount(count: number | null) { return formatWordCountUtil(count) }

onMounted(async () => {
  await fetchData()
  if (route.query.q) {
    searchQuery.value = route.query.q as string
    search()
  }
})

watch(() => route.query.q, (q) => {
  if (q !== undefined) {
    searchQuery.value = (q as string) || ''
    search()
  }
})
</script>

<template>
  <div class="search-page">
    <!-- 面包屑 -->
    <div class="page-breadcrumb">
      <button class="breadcrumb-back-btn" @click="router.back()">
        <v-icon icon="mdi-chevron-left" size="20" />
      </button>
      <span class="breadcrumb-item" @click="router.push('/')">{{ t('nav.library') }}</span>
      <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
      <span class="breadcrumb-current">{{ t('search.title') }}</span>
    </div>

    <!-- 搜索区 -->
    <div class="search-hero">
      <v-text-field
        v-model="searchQuery"
        :placeholder="t('search.placeholder')"
        prepend-inner-icon="mdi-magnify"
        hide-details
        density="comfortable"
        variant="outlined"
        class="search-input"
        clearable
        @keyup.enter="search"
      />
    </div>

    <!-- 结果 -->
    <div v-if="searched" class="search-results">
      <div class="results-header">
        <span class="results-count">{{ t('search.resultCount', { count: filteredAssets.length }) }}</span>
      </div>

      <div v-if="!filteredAssets.length && !loading" class="empty-state">
        <v-icon icon="mdi-magnify-close" size="48" color="grey-darken-2" />
        <p>{{ t('search.noResults') }}</p>
      </div>

      <div v-else class="results-grid">
        <div
          v-for="asset in filteredAssets"
          :key="asset.id"
          class="result-card"
          @click="goToAsset(asset.id)"
        >
          <img :src="getCoverUrl(asset)" :alt="asset.title" class="result-cover" referrerpolicy="no-referrer" />
          <div class="result-info">
            <div class="result-title">{{ asset.title }}</div>
            <div v-if="asset.authors" class="result-authors">{{ asset.authors }}</div>
            <div class="result-meta">
              <span v-if="asset.wordCount" class="result-meta-item">{{ formatWordCount(asset.wordCount) }}</span>
              <span v-if="asset.publishYear" class="result-meta-item">{{ asset.publishYear }}</span>
              <span v-if="asset.completionStatus" class="result-meta-item">{{ asset.completionStatus }}</span>
            </div>
            <div v-if="asset.categoryNames?.length" class="result-tags">
              <span v-for="cat in asset.categoryNames.slice(0, 3)" :key="cat" class="result-tag">{{ cat }}</span>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.search-page {
  padding: 16px 32px 32px;
  max-width: 960px;
  margin: 0 auto;
}

/* 复用面包屑样式 */
.page-breadcrumb {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 12px 0 16px;
  font-size: 13px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.breadcrumb-back-btn {
  width: 32px; height: 32px; border-radius: 8px;
  background: rgb(var(--v-theme-surface-variant));
  border: 1px solid rgb(var(--v-theme-border-color));
  display: flex; align-items: center; justify-content: center;
  color: rgb(var(--v-theme-on-surface));
  transition: all 0.2s; margin-right: 4px; cursor: pointer;
}
.breadcrumb-back-btn:hover {
  background: rgb(var(--v-theme-surface));
  color: rgb(var(--v-theme-on-background));
}
.breadcrumb-item { cursor: pointer; transition: color 0.2s; }
.breadcrumb-item:hover { color: rgb(var(--v-theme-on-background)); }
.breadcrumb-sep { opacity: 0.35; }
.breadcrumb-current {
  color: rgb(var(--v-theme-on-background));
  font-weight: 500;
  max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}

.search-hero {
  max-width: 560px;
  margin: 0 auto 24px;
}
.search-input { font-size: 16px; }

.search-results {}
.results-header {
  margin-bottom: 16px;
  font-size: 13px;
  color: rgb(var(--v-theme-secondary));
}
.results-count { font-weight: 600; }

.empty-state {
  text-align: center;
  padding: 60px 0;
  color: rgb(var(--v-theme-secondary));
}

.results-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.result-card {
  display: flex;
  gap: 16px;
  padding: 16px;
  background: rgb(var(--v-theme-surface-variant));
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: 16px;
  cursor: pointer;
  transition: all 0.2s;
}
.result-card:hover {
  border-color: rgba(var(--v-theme-primary), 0.3);
  background: rgba(var(--v-theme-primary), 0.04);
}

.result-cover {
  width: 80px; height: 112px;
  object-fit: cover; border-radius: 10px;
  flex-shrink: 0;
  box-shadow: 0 2px 8px rgba(0,0,0,0.2);
}

.result-info { flex: 1; min-width: 0; }
.result-title {
  font-size: 16px; font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
  margin-bottom: 4px;
}
.result-authors {
  font-size: 13px; color: rgb(var(--v-theme-secondary));
  margin-bottom: 6px;
}
.result-meta {
  display: flex; gap: 12px;
  font-size: 12px; color: rgb(var(--v-theme-secondary));
  margin-bottom: 8px;
}
.result-meta-item::before { content: ''; }
.result-tags { display: flex; gap: 6px; flex-wrap: wrap; }
.result-tag {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 6px;
  background: rgba(var(--v-theme-primary), 0.1);
  color: rgb(var(--v-theme-primary));
}
</style>
