<script setup lang="ts">
import {completionStatusLabel} from '@/utils/completionStatus'
import { ref, computed, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter,onBeforeRouteLeave } from 'vue-router'
import { queryLibrary, getLibraryFacets } from '../../api/endpoints'
import type { AssetSummaryDTO } from '../../api/types'
import { formatWordCount as formatWordCountUtil } from '../../utils/format'
import { usePageReturn, navigatePageReturn } from '../../composables/usePageReturn'
import { extractApiError } from '../../utils/apiError'
import {useLibraryNavigationStore} from '@/stores/libraryNavigation'
import {matchedText,searchKey,searchTerms,type LibrarySearchCriteria} from '@/utils/librarySearch'
import SearchFacetRow from '@/components/library/SearchFacetRow.vue'
import SearchText from '@/components/library/SearchText.vue'
import BookCoverArt from '@/components/library/BookCoverArt.vue'
import {readPageViewState,savePageViewState} from '@/utils/pageViewState'
import { librarySearchQuery as searchQuery, searchFocusRequest, searchHistory, rememberSearch, removeSearchHistory, clearSearchHistory, refreshSearchHistory } from '@/composables/useLibrarySearch'

const { t,locale } = useI18n()
const libraryNavigation=useLibraryNavigationStore()
const route = useRoute()
const router = useRouter()
const { returnToSource } = usePageReturn('/')
const committedQuery = computed(() => typeof route.query.q === 'string' ? route.query.q.trim() : '')
function routeTerms(value:unknown){return searchTerms(typeof value==='string'?[value]:value)}
const committedCriteria=computed<LibrarySearchCriteria>(()=>({query:committedQuery.value,categories:routeTerms(route.query.categories),tags:routeTerms(route.query.tags)}))
const isResults = computed(() => typeof route.query.q==='string'||!!committedCriteria.value.categories.length||!!committedCriteria.value.tags.length)
const draftCategories=ref<string[]>([]),draftTags=ref<string[]>([])
const hasDraft=computed(()=>!!searchQuery.value?.trim()||!!draftCategories.value.length||!!draftTags.value.length)
async function returnFromSearch() {
  if (isResults.value) await navigatePageReturn(router, '/search')
  else returnToSource()
}

const pageSearchField=ref<{$el:HTMLElement}|null>(null)
const historyList = ref<HTMLElement | null>(null)
function focusSearch() { pageSearchField.value?.$el.querySelector('input')?.focus() }
async function useHistory(query: string) {
  searchQuery.value = query;draftCategories.value=[];draftTags.value=[]
  await search()
  historyList.value?.scrollTo({ left: 0 })
  focusSearch()
}
async function removeHistory(query: string) {
  const index = searchHistory.value.indexOf(query)
  removeSearchHistory(query)
  await nextTick()
  const buttons = historyList.value?.querySelectorAll<HTMLButtonElement>('[data-history-query]')
  if (buttons?.length) buttons[Math.max(0,Math.min(index, buttons.length - 1))]?.focus()
  else focusSearch()
}
async function clearHistory() {
  clearSearchHistory()
  await nextTick()
  focusSearch()
}
watch(searchFocusRequest,async()=>{await nextTick();if(route.name==='Search')pageSearchField.value?.$el.querySelector('input')?.focus()})
const allAssets = ref<AssetSummaryDTO[]>([])
const loading = ref(false)
const loaded = ref(false)
const loadError = ref('')
const pendingSearchRoutes = new Set<{ path: string }>()
const failedCovers = ref<Set<string>>(new Set())
const scrollPanel=ref<HTMLElement|null>(null)
function savePosition(path=route.fullPath){if(scrollPanel.value)savePageViewState('search:'+path,{scroll:scrollPanel.value.scrollTop})}
async function restorePosition(){const path=route.fullPath;await nextTick();const value=readPageViewState('search:'+path).scroll;if(mounted&&route.name==='Search'&&route.fullPath===path&&scrollPanel.value)scrollPanel.value.scrollTop=typeof value==='number'&&Number.isFinite(value)?Math.max(0,value):0}
onBeforeRouteLeave((_to,from)=>savePosition(from.fullPath))
let mounted = true
onBeforeUnmount(() => { mounted = false; window.removeEventListener('storage', refreshSearchHistory) })

const total=ref(0)
const resultPage=computed(()=>Math.max(1,Number.parseInt(String(route.query.page||'1'),10)||1))
const facetCategories=ref<string[]>([]),facetTags=ref<string[]>([])
const filteredAssets=computed(()=>isResults.value?allAssets.value:[])
function changePage(page:number){savePosition();void router.replace({query:{...route.query,page:page>1?page:undefined}})}

function visibleTags(asset:AssetSummaryDTO){return [...new Set([...(asset.categoryNames||[]),...(asset.tagNames||[])])].sort((a,b)=>Number(matchedText(b,committedQuery.value).some(part=>part.match))-Number(matchedText(a,committedQuery.value).some(part=>part.match))).slice(0,4)}

const categoryOptions=computed(()=>facetCategories.value)
const tagOptions=computed(()=>facetTags.value)
const recommendations=computed(()=>isResults.value?[]:allAssets.value)
let requestGeneration=0

async function fetchData() {
  const generation=++requestGeneration
  loading.value=true;loaded.value=false;loadError.value=''
  try {
    const [response,facets]=await Promise.all([queryLibrary({q:committedQuery.value,categories:committedCriteria.value.categories,tags:committedCriteria.value.tags,page:resultPage.value-1,size:isResults.value?30:6,sort:isResults.value?undefined:'recent'}),getLibraryFacets()])
    if(!Array.isArray(response.data.items)||!Array.isArray(facets.data.categories))throw new Error('INVALID_SUMMARY_RESPONSE')
    if(mounted&&generation===requestGeneration&&isResults.value&&response.data.total>0&&resultPage.value>Math.ceil(response.data.total/30)){await router.replace({query:{...route.query,page:Math.ceil(response.data.total/30)>1?Math.ceil(response.data.total/30):undefined}});return}
    if(mounted&&generation===requestGeneration){allAssets.value=response.data.items;total.value=response.data.total;facetCategories.value=facets.data.categories;facetTags.value=facets.data.tags;loaded.value=true;libraryNavigation.updateTypes(facets.data.mediaTypes||[]);void restorePosition()}
  }catch(failure){if(mounted&&generation===requestGeneration)loadError.value=extractApiError(failure,t('search.loadFailed')).message}
  finally{if(mounted&&generation===requestGeneration)loading.value=false}
}

async function search() {
  const q = (searchQuery.value || '').trim()
  if (!hasDraft.value&&!isResults.value) return
  const criteria:LibrarySearchCriteria={query:q,categories:searchTerms(draftCategories.value),tags:searchTerms(draftTags.value)}
  searchQuery.value = q
  const destination = { query: { ...route.query,page:undefined,q:q||(criteria.categories.length||criteria.tags.length?undefined:''),categories:criteria.categories.length?criteria.categories:undefined,tags:criteria.tags.length?criteria.tags:undefined }, hash: route.hash }
  if (router.resolve(destination).fullPath !== route.fullPath) {
    const replace = isResults.value
    const submission = { path: router.resolve(destination).fullPath }
    pendingSearchRoutes.add(submission)
    savePosition()
    try { if (replace) await router.replace(destination); else await router.push(destination) }
    finally { pendingSearchRoutes.delete(submission) }
  }
  rememberSearch(q)
}

async function goToAsset(event:MouseEvent,id: string) {
  if(event.button!==0||event.ctrlKey||event.metaKey||event.shiftKey||event.altKey)return
  event.preventDefault()
  savePosition()
  await router.push(`/asset/${id}`)
}

function coverFailed(asset: AssetSummaryDTO) { failedCovers.value.add(asset.coverProxyUrl || asset.coverUrl || '') }

function formatWordCount(count: number | null) { return formatWordCountUtil(count, locale.value) }

onMounted(() => { refreshSearchHistory(); window.addEventListener('storage', refreshSearchHistory) })

watch(() => route.fullPath, () => {
  if(route.name!=='Search')return
  // Old bookmarks become visible keywords, never invisible restrictions on a new search.
  const oldFields=['type','author','category','tag']
  const legacy=[...new Set(['author','category','tag'].flatMap(key=>typeof route.query[key]==='string'?[route.query[key] as string]:[]).map(value=>value.trim()).filter(Boolean))]
  const q=typeof route.query.q==='string'?route.query.q:legacy.join(' ')
  // A completed submission must not overwrite text typed while navigation was pending.
  if (![...pendingSearchRoutes].some(submission => submission.path === route.fullPath)) {
    searchQuery.value = q;draftCategories.value=routeTerms(route.query.categories);draftTags.value=routeTerms(route.query.tags)
  }
  if(oldFields.some(key=>key in route.query)){
    void router.replace({query:{...route.query,page:undefined,q:q||undefined,type:undefined,author:undefined,category:undefined,tag:undefined},hash:route.hash})
  }
  void fetchData()
}, {immediate:true})
</script>

<template>
  <div ref="scrollPanel" class="search-page" :aria-busy="loading" @scroll.passive="savePosition()">
    <!-- 面包屑 -->
    <div class="page-breadcrumb">
      <button class="breadcrumb-back-btn" :aria-label="t('common.back')" data-testid="page-return" @click="returnFromSearch">
        <v-icon icon="mdi-chevron-left" size="20" />
      </button>
      <router-link class="breadcrumb-item" to="/">{{ t('nav.library') }}</router-link>
      <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep" />
      <span class="breadcrumb-current">{{ t('search.title') }}</span>
    </div>

    <!-- 搜索区 -->
    <div class="search-hero">
      <v-text-field
        ref="pageSearchField"
        v-model="searchQuery"
        :aria-label="t('search.placeholder')"
        :placeholder="t('search.placeholder')"
        prepend-inner-icon="mdi-magnify"
        hide-details
        density="comfortable"
        variant="outlined"
        class="search-input"
        clearable
        @keyup.enter="search"
      ><template #append-inner><v-btn color="primary" variant="flat" class="search-submit" :disabled="!hasDraft&&!isResults" :aria-label="t('search.title')" @click="search">{{t('search.title')}}</v-btn></template></v-text-field>
      <div v-if="isResults" class="search-facets">
        <SearchFacetRow v-if="categoryOptions.length||draftCategories.length" v-model="draftCategories" :label="t('search.categoryLabel')" :options="categoryOptions" />
        <SearchFacetRow v-if="tagOptions.length||draftTags.length" v-model="draftTags" :label="t('search.tagLabel')" :options="tagOptions" />
        <div v-if="draftCategories.length||draftTags.length" class="facet-actions"><span>{{t('search.selectedCount',{count:draftCategories.length+draftTags.length})}}</span><button type="button" @click="draftCategories=[];draftTags=[]">{{t('search.clearSelection')}}</button></div>
      </div>
      <section v-if="!isResults && searchHistory.length" class="search-history" :aria-label="t('search.history')">
        <div class="history-heading">
          <span>{{ t('search.history') }}</span>
          <button class="history-clear" type="button" @click="clearHistory">{{ t('search.clearHistory') }}</button>
        </div>
        <ul ref="historyList" class="history-list">
          <li v-for="query in searchHistory" :key="query" class="history-chip">
            <button type="button" class="history-query" data-history-query :title="query" :aria-label="t('search.repeatHistory', { query })" @click="useHistory(query)">{{ query }}</button>
            <button type="button" class="history-remove" :aria-label="t('search.removeHistory', { query })" @click="removeHistory(query)"><v-icon icon="mdi-close" size="14" aria-hidden="true" /></button>
          </li>
        </ul>
      </section>
    </div>
    <v-progress-linear v-if="loading" indeterminate color="primary" :aria-label="t('common.loading')" class="mb-4" />
    <v-alert v-if="loadError" type="error" variant="tonal" density="compact" class="search-error mb-4">
      {{ loadError }}
      <template #append><v-btn variant="text" size="small" :disabled="loading" @click="fetchData">{{ t('common.retry') }}</v-btn></template>
    </v-alert>

    <section v-if="!isResults && loaded && !loadError && recommendations.length" class="search-discover" :aria-label="t('search.recommendedWorks')">
      <div class="discovery-heading"><h2>{{t('search.recommendedWorks')}}</h2><router-link class="discovery-all" :to="{path:'/search',query:{q:''}}">{{t('search.browseAll')}}</router-link></div>
      <div class="discovery-books">
        <a v-for="asset in recommendations" :key="asset.id" class="discovery-card" :aria-label="asset.title" :href="router.resolve(`/asset/${asset.id}`).href" @click="goToAsset($event,asset.id)">
          <div class="discovery-cover">
            <BookCoverArt
              :src="(asset.coverProxyUrl || asset.coverUrl) && !failedCovers.has(asset.coverProxyUrl || asset.coverUrl || '') ? (asset.coverProxyUrl || asset.coverUrl) : null"
              :title="asset.title"
              :author="asset.authors"
              fit="contain"
              @error="coverFailed(asset)"
            />
          </div>
          <span class="discovery-title" :title="asset.title">{{asset.title}}</span><span v-if="asset.authors" class="discovery-author">{{asset.authors}}</span>
        </a>
      </div>
    </section>

    <!-- 结果 -->
    <div v-if="isResults && loaded && !loadError" class="search-results">
      <div class="results-header">
        <span class="results-query" :title="committedQuery">{{ committedQuery ? `「${committedQuery}」` : t('search.allWorks') }}</span>
        <span class="results-sep" aria-hidden="true">·</span>
        <span class="results-count" aria-live="polite">{{ t('search.resultCount', { count: total }) }}</span>
        <span v-if="committedCriteria.categories.length" class="applied-facet">{{t('search.categoryValues',{values:committedCriteria.categories.join('、')})}}</span>
        <span v-if="committedCriteria.tags.length" class="applied-facet">{{t('search.tagValues',{values:committedCriteria.tags.join('、')})}}</span>
      </div>

      <div v-if="!filteredAssets.length && !loading" class="empty-state">
        <v-icon icon="mdi-magnify-close" size="48" />
        <p>{{ t('search.noResults') }}</p>
      </div>

      <div v-else class="results-grid">
        <a
          v-for="asset in filteredAssets"
          :key="asset.id"
          class="result-card"
          :href="router.resolve(`/asset/${asset.id}`).href"
          :aria-label="asset.title"
          @click="goToAsset($event,asset.id)"
        >
          <div class="result-cover">
            <BookCoverArt
              :src="(asset.coverProxyUrl || asset.coverUrl) && !failedCovers.has(asset.coverProxyUrl || asset.coverUrl || '') ? (asset.coverProxyUrl || asset.coverUrl) : null"
              :title="asset.title"
              :author="asset.authors"
              fit="contain"
              @error="coverFailed(asset)"
            />
          </div>
          <div class="result-info">
            <div class="result-title"><SearchText :text="asset.title" :query="committedQuery"/></div>
            <div v-if="asset.authors" class="result-authors"><SearchText :text="asset.authors" :query="committedQuery"/></div>
            <div class="result-meta">
              <span v-if="asset.wordCount" class="result-meta-item">{{ formatWordCount(asset.wordCount) }}</span>
              <span v-if="asset.publishYear" class="result-meta-item">{{ asset.publishYear }}</span>
              <span v-if="completionStatusLabel(asset.completionStatus,key=>t(key))" class="result-meta-item">{{ completionStatusLabel(asset.completionStatus,key=>t(key)) }}</span>
            </div>
            <div v-if="visibleTags(asset).length" class="result-tags">
              <span v-for="tag in visibleTags(asset)" :key="tag" class="result-tag" :title="tag"><SearchText :text="tag" :query="committedQuery"/></span>
            </div>
          </div>
        </a>
      </div>
      <v-pagination v-if="total>30" :model-value="resultPage" :length="Math.ceil(total/30)" :total-visible="5" @update:model-value="changePage"/>
    </div>
  </div>
</template>

<style scoped>
.search-page {
  width:100%;flex:0 0 auto;min-height:0;overflow-y:auto;
  height:calc(100vh - var(--v-layout-top,56px) - var(--v-layout-bottom,0px));
  height:calc(100dvh - var(--v-layout-top,56px) - var(--v-layout-bottom,0px));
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
.breadcrumb-item { cursor: pointer; transition: color 0.2s; color:inherit; text-decoration:none; }
.breadcrumb-item:hover { color: rgb(var(--v-theme-on-background)); }
.breadcrumb-sep { opacity: 0.35; }
.breadcrumb-current {
  color: rgb(var(--v-theme-on-background));
  font-weight: 500;
  max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}

.search-hero {
  margin: 8px 0 24px;
}
.search-input :deep(.v-field){border-radius:12px}
.search-input :deep(.v-field__input){font-size:18px;min-height:64px}
.search-submit{border-radius:8px;min-width:64px}
.search-history {margin-top:12px;min-width:0;}
.history-heading {display:flex;align-items:center;justify-content:space-between;margin-bottom:6px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));}
.history-clear {font:inherit;padding:4px 0 4px 12px;cursor:pointer;}
.history-list {display:flex;flex-wrap:wrap;gap:8px;list-style:none;padding:2px;}
.history-chip {display:flex;align-items:center;flex:0 0 auto;max-width:min(240px,100%);border:1px solid rgb(var(--v-theme-border-color));border-radius:18px;background:rgb(var(--v-theme-surface-variant));}
.history-query,.history-remove {height:32px;border:0;color:rgb(var(--v-theme-on-surface));cursor:pointer;}
.history-query {min-width:0;padding:0 4px 0 12px;font:inherit;font-size:13px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;border-radius:18px 0 0 18px;}
.history-remove {flex:0 0 28px;border-radius:0 18px 18px 0;opacity:.65;}
.history-query:hover,.history-remove:hover,.history-clear:hover {color:rgb(var(--v-theme-primary));}
.history-remove:hover {opacity:1;}
.history-query:focus-visible,.history-remove:focus-visible,.history-clear:focus-visible {outline:2px solid rgb(var(--v-theme-primary));outline-offset:1px;}
.search-error :deep(.v-alert__content) {color:rgb(var(--v-theme-on-surface));}
.search-facets{display:grid;gap:8px;margin-top:14px;}
.facet-actions{display:flex;justify-content:flex-end;align-items:center;gap:12px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));}
.facet-actions button{color:rgb(var(--v-theme-primary));cursor:pointer;padding:4px;}
.facet-actions button:focus-visible{outline:2px solid rgb(var(--v-theme-primary));}
.discovery-heading{display:flex;align-items:center;justify-content:space-between;margin-bottom:14px;}
.search-discover h2{font-size:14px;font-weight:600;color:rgb(var(--v-theme-on-surface-variant));}
.discovery-all{font-size:12px;color:rgb(var(--v-theme-primary));text-decoration:none;}
.discovery-all:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px;}
.discovery-books{display:flex;gap:18px;overflow-x:auto;padding:2px 2px 12px;scrollbar-width:thin;}
.discovery-card{display:flex;flex:0 0 124px;min-width:0;flex-direction:column;text-decoration:none;color:rgb(var(--v-theme-on-surface));transition:transform .2s ease;}
.discovery-card:hover{transform:translateY(-2px);}
.discovery-cover{width:124px;height:174px;border-radius:8px;overflow:hidden;box-shadow:0 6px 18px rgba(0,0,0,.18);}
.discovery-title{font-family:var(--font-serif,serif);font-size:13.5px;font-weight:600;margin-top:10px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
.discovery-author{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:3px;}
.discovery-card:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px;border-radius:8px;}
.applied-facet{font-size:12px;overflow-wrap:anywhere;color:rgb(var(--v-theme-on-surface-variant));}

.search-results {}
.results-header {
  display:flex;align-items:baseline;gap:12px;flex-wrap:wrap;
  margin-bottom: 16px;
  font-size: 13px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.results-count { font-weight: 600; }
.results-sep { opacity: .45; }
.results-query {font-family:var(--font-serif,serif);max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:rgb(var(--v-theme-on-surface));font-size:18px;font-weight:600;}

.empty-state {
  text-align: center;
  padding: 60px 0;
  color: rgb(var(--v-theme-on-surface-variant));
}

.results-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.result-card {
  text-decoration:none;color:inherit;
  display: flex;
  gap: 16px;
  padding: 16px;
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
  border-radius: 12px;
  cursor: pointer;
  transition: transform 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease;
}
.result-card:focus-visible {outline:2px solid rgb(var(--v-theme-primary));outline-offset:3px;}
.result-card:hover {
  border-color: rgba(var(--v-theme-primary), 0.45);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.14);
  transform: translateY(-1px);
}

.result-cover {
  width: 82px; height: 116px;
  border-radius: 6px;
  overflow: hidden;
  flex-shrink: 0;
  box-shadow: 0 6px 16px rgba(0, 0, 0, 0.22);
}

.result-info { flex: 1; min-width: 0; }
.result-title {
  font-family: var(--font-serif, serif);
  font-size: 17px; font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
  margin-bottom: 4px;
  overflow-wrap:anywhere;
}
.result-authors {
  overflow-wrap:anywhere;
  font-size: 13px; color: rgb(var(--v-theme-on-surface-variant));
  margin-bottom: 6px;
}
.result-meta {
  display: flex; flex-wrap:wrap; gap: 6px 12px;
  font-size: 12px; color: rgb(var(--v-theme-on-surface-variant));
  margin-bottom: 8px;
}
@media(max-width:600px) { .search-page {padding:12px 16px 24px;} .search-input :deep(.v-field__input){font-size:16px;min-height:56px} .result-card {gap:12px;padding:12px;} .result-cover {width:64px;height:90px;} }
.result-meta-item::before { content: ''; }
.result-tags { display: flex; gap: 6px; flex-wrap: wrap; }
.result-tag {
  max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 6px;
  background: rgba(var(--v-theme-primary), 0.1);
  color: rgb(var(--v-theme-primary));
}
</style>
