<script setup lang="ts">
import {completionStatusLabel, completionStatusTone} from '@/utils/completionStatus'
import { ref, onMounted, onBeforeUnmount, computed, defineAsyncComponent, nextTick, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter, useRoute } from 'vue-router'
import { queryLibrary, getLibraryFacets, deleteAsset, batchDeleteAssets } from '@/api/endpoints'
import { listLibraries, type MediaLibrary } from '@/api/resourceLibraries'
import { useToast } from '@/composables/useToast'
import { formatWordCount as formatWordCountUtil } from '@/utils/format'
import MergeDialog from '@/components/MergeDialog.vue'
import LibraryHome from '@/components/library/LibraryHome.vue'
import BookCoverArt from '@/components/library/BookCoverArt.vue'
import BookWorkBatchAssociationDialog from '@/components/BookWorkBatchAssociationDialog.vue'
import LibraryBatchActionDialogs from '@/components/library/LibraryBatchActionDialogs.vue'
import {libraryPreferences,libraryPreferencesKey,libraryFields,librarySorts} from '@/utils/libraryPreferences'
import {useLibraryNavigationStore} from '@/stores/libraryNavigation'
import {rememberLibraryScroll,takeLibraryEntry} from '@/utils/libraryNavigation'
import {useDictStore} from '@/stores/dict'
import {useRecentBrowsingStore} from '@/stores/recentBrowsing'

const { t, locale } = useI18n()
const ScrapeSearchPanel = defineAsyncComponent(() => import('@/components/ScrapeSearchPanel.vue'))
const statusIcons = {completed:'mdi-check',ongoing:'mdi-clock-outline',neutral:'mdi-circle-outline'}

const { toast } = useToast()
const router = useRouter()
const route = useRoute()
const libraryNavigation=useLibraryNavigationStore(),dictStore=useDictStore()
const mediaType=computed(()=>typeof route.query.type==='string'?route.query.type:'')
const pageTitle=computed(()=>mediaType.value==='BOOK'?t('nav.books'):mediaType.value?dictStore.getLabel('MediaCategory',mediaType.value):t('nav.home'))

// ─── 库范围（入口纠偏 B）：原首页自然选择“全部库／具体库”，与类型/搜索/筛选共同作用于当前范围 ───
const libraries=ref<MediaLibrary[]>([])
const libraryScope=computed(()=>typeof route.query.lib==='string'?route.query.lib:'')
const scopedLibrary=computed(()=>libraries.value.find(l=>l.id===libraryScope.value)||null)
const scopeMenu=ref(false)
const scopeOptions=computed(()=>[
  {id:'',name:t('libraryUi.scopeAllLibraries')},
  ...libraries.value.map(l=>({id:l.id,name:l.name})),
])
function chooseScope(id:string){
  scopeMenu.value=false
  const query:Record<string,import('vue-router').LocationQueryValue|import('vue-router').LocationQueryValue[]|undefined>= {...route.query,page:undefined}
  if(id)query.lib=id;else delete query.lib
  void router.replace({query})
}
// 链接里的库已不存在时按“全部库”处理，不冒充范围结果（服务端对未知库本就返回空集）
watch(libraries,list=>{
  if(libraryScope.value&&!list.some(l=>l.id===libraryScope.value))chooseScope('')
})

interface AssetSummary {
  createdAt?: string|null
  readingStatus?: 'none'|'want'|'reading'|'done'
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
  readableFile?: { fileId: string; format: string } | null
}

const assets = ref<AssetSummary[]>([])
const browsingAssets=ref<AssetSummary[]>([])
const recentBrowsing=useRecentBrowsingStore()
const coverRatios = ref<Record<string, number>>({})
const failedCovers = ref<Set<string>>(new Set())
function coverSource(asset: AssetSummary) { return asset.coverProxyUrl || asset.coverUrl || '' }
function coverLoaded(event: Event, asset: AssetSummary) {
  const image = event.target as HTMLImageElement
  if (image.naturalWidth > 0 && image.naturalHeight > 0) coverRatios.value[coverSource(asset)] = image.naturalWidth / image.naturalHeight
}
function coverFailed(asset: AssetSummary) { failedCovers.value.add(coverSource(asset)) }
const search = ref('')
const filterMenu = ref(false)
const displayMenu=ref(false)
let storedDisplay:unknown
try{storedDisplay=JSON.parse(localStorage.getItem(libraryPreferencesKey)||'null')}catch{storedDisplay=null}
const display=ref(libraryPreferences(storedDisplay))
const displayStorageError=ref(false)
watch(display,value=>{try{localStorage.setItem(libraryPreferencesKey,JSON.stringify(value));displayStorageError.value=false}catch{displayStorageError.value=true}},{deep:true})
const posterWidth=computed(()=>({small:160,medium:190,large:230}[display.value.size]))
const filterSearchField = ref<{ $el:HTMLElement }|null>(null)
async function focusLibraryFilter(){await nextTick();filterSearchField.value?.$el.querySelector('input')?.focus()}
const loading = ref(false)
const loadError = ref(false)
const sort = ref('default')
const direction=ref<'asc'|'desc'>('desc')
const category = ref('')
const status = ref('')
const reading=ref('')
const format=ref('')
const metadataFields=['author','cover','summary'] as const
type MetadataField=typeof metadataFields[number]
const missing=ref<MetadataField[]>([])
const hasActiveFilters=computed(()=>!!(search.value||category.value||status.value||reading.value||format.value||missing.value.length))
function clearFilters(){search.value='';category.value='';status.value='';reading.value='';format.value='';missing.value=[]}
const facetData=ref<{categories:string[];completionStatuses:string[];formats?:string[]}>({categories:[],completionStatuses:[]})
const total=ref(0)
const page=computed(()=>Math.max(1,Number.parseInt(String(route.query.page||'1'),10)||1))
const categories=computed(()=>facetData.value.categories)
const formats=computed(()=>[...new Set([...(facetData.value.formats??[]),...(format.value?[format.value]:[])])])
const statuses=computed(()=>[...new Set(facetData.value.completionStatuses.map(value=>completionStatusLabel(value,key=>t(key))).filter(Boolean))])
const sortOptions = computed(() => librarySorts.map(value => ({value,title:t(`libraryUi.sort_${value}`)})))
type FilterKey = 'sort'|'category'|'status'
const toolbarMenus = computed(() => [
  ...(categories.value.length ? [{key:'category' as FilterKey,label:t('libraryUi.category'),title:category.value || t('libraryUi.allCategories'),selected:category.value,options:[{title:t('libraryUi.allCategories'),value:''},...categories.value.map(value=>({title:value,value}))]}] : []),
  ...(statuses.value.length ? [{key:'status' as FilterKey,label:t('libraryUi.status'),title:status.value || t('libraryUi.allStatuses'),selected:status.value,options:[{title:t('libraryUi.allStatuses'),value:''},...statuses.value.map(value=>({title:value,value}))]}] : []),
  {key:'sort' as FilterKey,label:t('libraryUi.sort'),title:sort.value==='words'?t('libraryUi.field_words'):t(`libraryUi.sort_${sort.value}`),selected:sort.value,options:sortOptions.value},
])
function chooseFilter(key:FilterKey,value:string) {
  if(key==='sort'){sort.value=value;direction.value=(value==='words'||value==='default')?'desc':'asc'}
  if(key==='category')category.value=value
  if(key==='status')status.value=value
}
function readQuery() {
  search.value = typeof route.query.q === 'string' ? route.query.q : ''
  sort.value = ['title','author','words'].includes(String(route.query.sort)) ? String(route.query.sort) : 'default'
  direction.value=route.query.dir==='desc'?'desc':route.query.dir==='asc'?'asc':(sort.value==='words'||sort.value==='default')?'desc':'asc'
  category.value = typeof route.query.category === 'string' ? route.query.category : ''
  status.value = typeof route.query.status === 'string' ? route.query.status : ''
  reading.value=['none','want','reading','done'].includes(String(route.query.reading))?String(route.query.reading):''
  format.value=typeof route.query.format==='string'?route.query.format:''
  const fields=Array.isArray(route.query.missing)?route.query.missing:[route.query.missing]
  missing.value=metadataFields.filter(field=>fields.includes(field))
}
readQuery()
watch(() => route.query,()=>{readQuery();void fetchData()})
watch([search,sort,direction,category,status,reading,format,missing], () => {
  const query:Record<string,import('vue-router').LocationQueryValue|import('vue-router').LocationQueryValue[]|undefined> = {...route.query}
  for (const [key,value] of Object.entries({q:search.value,sort:sort.value === 'default' ? '' : sort.value,dir:direction.value===((sort.value==='words'||sort.value==='default')?'desc':'asc')?'':direction.value,category:category.value,status:status.value,reading:reading.value,format:format.value})) {
    if(value) query[key] = value
    else delete query[key]
  }
  const fields=metadataFields.filter(field=>missing.value.includes(field))
  if(fields.length===1)query.missing=fields[0]
  else if(fields.length)query.missing=fields
  else delete query.missing
  if(JSON.stringify(query) !== JSON.stringify(route.query)) void router.replace({query:{...query,page:undefined}})
})

// ─── Selection ───
const selectedIds = ref<Set<string>>(new Set())
const selectMode = computed(() => selectedIds.value.size > 0)

function toggleSelect(id: string, e?: MouseEvent) {
  if (e) { e.stopPropagation(); e.preventDefault() }
  if (selectedIds.value.has(id)) selectedIds.value.delete(id)
  else selectedIds.value.add(id)
}

function isSelected(id: string) { return selectedIds.value.has(id) }

const isAllSelected = computed(() => filtered.value.length > 0 && filtered.value.every(a => selectedIds.value.has(a.id)))
const isPartialSelected = computed(() => !isAllSelected.value && filtered.value.some(a => selectedIds.value.has(a.id)))

function toggleSelectAll() {
  if (isAllSelected.value) {
    filtered.value.forEach(a => selectedIds.value.delete(a.id))
  } else {
    filtered.value.forEach(a => selectedIds.value.add(a.id))
  }
}

function clearSelection() { selectedIds.value.clear(); batchMenu.value = false }

// ─── Batch actions ───
const batchMenu = ref(false)
const batchDeleting = ref(false)
const confirmBatchDeleteVisible = ref(false)
const batchTagVisible = ref(false)
const batchConvertVisible = ref(false)

// ─── Merge ───
const mergeDialogVisible = ref(false)
const mergeTargetId = ref('')
const mergeSourceIds = ref<string[]>([])
const bookAssociationVisible = ref(false)
const bookAssociationIds = ref<string[]>([])
const selectedAllBooks = computed(()=>selectedIds.value.size>0 && assets.value.filter(a=>selectedIds.value.has(a.id)).every(a=>a.mediaType==='BOOK'))
/** 选中项可以跨页保留，范围提示必须如实区分当前页与其他页，不能把「当前页」当成全部选择。 */
const selectedOnPage = computed(()=>assets.value.filter(a=>selectedIds.value.has(a.id)).length)
const selectedElsewhere = computed(()=>Math.max(0,selectedIds.value.size-selectedOnPage.value))
const selectionScopeText = computed(()=>selectedElsewhere.value>0
  ? t('libraryUi.selectionScopeMixed',{page:selectedOnPage.value,other:selectedElsewhere.value})
  : t('libraryUi.selectionScopePage',{count:selectedOnPage.value}))
const activeFilterCount = computed(()=>[search.value,category.value,status.value,reading.value,format.value,...missing.value].filter(Boolean).length)
/** 屏幕阅读器读完整含义，可见文字保持简短；有生效条件时在稳定名称后补条数。 */
const filterAriaLabel = computed(()=>activeFilterCount.value
  ? t('libraryUi.filterWithCount',{count:activeFilterCount.value})
  : t('libraryUi.filterLibrary'))

function openMergeDialog() {
  const ids = Array.from(selectedIds.value)
  if (ids.length < 2) { toast.warning(t('library.selectAtLeast2')); return }
  if(selectedAllBooks.value){bookAssociationIds.value=ids;bookAssociationVisible.value=true;batchMenu.value=false;return}
  if(assets.value.some(a=>selectedIds.value.has(a.id)&&a.mediaType==='BOOK')){toast.warning(t('library.mixedBookAssociation'));batchMenu.value=false;return}
  mergeTargetId.value = ids[0]
  mergeSourceIds.value = ids.slice(1)
  mergeDialogVisible.value = true
  batchMenu.value = false
}

async function doBatchDelete() {
  if(batchDeleting.value)return
  batchDeleting.value = true
  try {
    const ids = Array.from(selectedIds.value)
    const {data}=await batchDeleteAssets(ids)
    if(data.deleted===ids.length){
      const removed=new Set(ids);assets.value=assets.value.filter(asset=>!removed.has(asset.id));selectedIds.value.clear()
    }
    // Each item is deleted in a separate backend transaction. HTTP 200 does not
    // mean every selected work was removed; refresh before dropping selection.
    const refreshed=await fetchData()
    if(refreshed){
      const remaining=new Set(assets.value.map(asset=>asset.id))
      selectedIds.value=new Set(ids.filter(id=>remaining.has(id)))
    }
    if(data.deleted===ids.length)toast.success(t('library.deleteNAssets',{count:data.deleted}))
    else toast.warning(t('libraryDeletion.partial',{count:data.deleted,total:ids.length}))
    confirmBatchDeleteVisible.value = false
  } catch (e: any) {
    toast.error(e?.response?.data?.message || t('toast.deleteFailed'))
  } finally { batchDeleting.value = false }
}

// ─── Context menu ───
const ctxMenuVisible = ref(false)
const ctxMenuX = ref(0)
const ctxMenuY = ref(0)
const ctxAsset = ref<AssetSummary | null>(null)
const scrapeTarget = ref<AssetSummary | null>(null)

function onContextMenu(e: MouseEvent, a: AssetSummary) {
  e.preventDefault()
  ctxAsset.value = a
  ctxMenuX.value = e.clientX
  ctxMenuY.value = e.clientY
  ctxMenuVisible.value = true
}

function onKeyboardMenu(e: KeyboardEvent, a: AssetSummary) {
  const box = (e.currentTarget as HTMLElement).getBoundingClientRect()
  ctxAsset.value = a
  ctxMenuX.value = box.left + 12
  ctxMenuY.value = box.top + 32
  ctxMenuVisible.value = true
}

function closeCtxMenu() { ctxMenuVisible.value = false; ctxAsset.value = null }

function openDirectRead(a: AssetSummary) {
  if (!a.readableFile?.fileId) return
  rememberLibraryScroll(route.fullPath, a.id)
  void router.push({
    path: `/asset/${a.id}/reader`,
    query: { fileId: a.readableFile.fileId, returnTo: route.fullPath },
  })
}

function ctxEdit() {
  if (!ctxAsset.value) return
  const id = ctxAsset.value.id
  closeCtxMenu()
  openDetail(id)
}

function ctxScrape() {
  if (ctxAsset.value?.mediaType !== 'BOOK') return
  scrapeTarget.value = ctxAsset.value
  closeCtxMenu()
}

function ctxDelete() {
  if (!ctxAsset.value) return
  const a = ctxAsset.value
  closeCtxMenu()
  deleteTarget.value = a
  confirmDeleteVisible.value = true
}

// ─── Single delete ───
const deleteTarget = ref<AssetSummary | null>(null)
const confirmDeleteVisible = ref(false)
const deleting = ref(false)

async function doDelete() {
  if (!deleteTarget.value||deleting.value) return
  deleting.value = true
  try {
    const delId = deleteTarget.value.id
    await deleteAsset(delId)
    toast.success(t('library.deleteSuccess'))
    assets.value = assets.value.filter(a => a.id !== delId)
    selectedIds.value.delete(delId)
    await fetchData()
  } catch (e: any) {
    toast.error(e?.response?.data?.message || t('common.deleteFailed'))
  } finally {
    deleting.value = false
    confirmDeleteVisible.value = false
    deleteTarget.value = null
  }
}

// ─── Data ───
const filtered=computed(()=>assets.value)

function formatWordCount(n: number | null): string { return formatWordCountUtil(n, locale.value) }

function goToDetail(id: string) {
  if (selectMode.value) {
    toggleSelect(id)
  } else {
    openDetail(id)
  }
}
function openDetail(id:string) {
  rememberLibraryScroll(route.fullPath,id)
  void router.push(`/asset/${id}`)
}

let fetchGeneration=0
async function fetchData():Promise<boolean> {
  const current=++fetchGeneration
  loading.value = true
  loadError.value = false
  try {
    const facets=await getLibraryFacets(mediaType.value||undefined,libraryScope.value||undefined)
    const response=await queryLibrary({q:search.value,type:mediaType.value||undefined,categories:category.value?[category.value]:undefined,
      completion:status.value?(facets.data.completionStatuses.find(value=>completionStatusLabel(value,key=>t(key))===status.value)||'__unmatched__'):undefined,reading:reading.value||undefined,
      format:format.value||undefined,missing:missing.value.length?missing.value:undefined,
      sort:sort.value==='default'?'recent':sort.value,direction:direction.value,page:page.value-1,size:30,library:libraryScope.value||undefined})
    if(!Array.isArray(response.data?.items)||!Number.isSafeInteger(response.data.total)||response.data.total<0)throw new Error('Invalid library response')
    if(current!==fetchGeneration)return false
    if(response.data.total>0&&page.value>Math.ceil(response.data.total/30)){await router.replace({query:{...route.query,page:Math.ceil(response.data.total/30)>1?Math.ceil(response.data.total/30):undefined}});return false}
    assets.value=response.data.items;total.value=response.data.total;facetData.value=facets.data
    browsingAssets.value=[]
    const browsingIds=recentBrowsing.visits.slice(0,12).map(visit=>visit.id).filter(id=>!response.data.items.some(item=>item.id===id))
    if(!mediaType.value&&!hasActiveFilters.value&&browsingIds.length){
      // EU-2：最近浏览补查与主列表同一库范围（服务端过滤）——指定库首页不再混入其他库历史；
      // “全部库”仍展示原有全局历史。历史项不在当前第一页也能按资产 ID 补齐。
      try{const history=await queryLibrary({ids:browsingIds,page:0,size:12,library:libraryScope.value||undefined});if(current!==fetchGeneration)return false;browsingAssets.value=history.data.items}catch{/* Recent shortcuts do not block the bookshelf. */}
    }
    if(current!==fetchGeneration)return false
    libraryNavigation.updateTypes(facets.data.mediaTypes||[])
    loading.value = false
    await nextTick()
    if (current !== fetchGeneration) return false
    const entry = takeLibraryEntry(route.fullPath)
    if (entry && document.activeElement === document.body) {
      window.scrollTo(0, entry.scroll)
      if (entry.focus) {
        document.querySelector<HTMLElement>(`[data-testid="lib-card"][data-asset-id="${CSS.escape(entry.focus)}"]`)
          ?.focus({ preventScroll: true })
      }
    }
    return true
  } catch (e) {
    if(current===fetchGeneration)loadError.value = true
    return false
  } finally { if(current===fetchGeneration)loading.value = false }
}


// Close context menu on click elsewhere
function onDocClick() { closeCtxMenu() }

onMounted(() => {
  listLibraries().then(({data})=>{libraries.value=data}).catch(()=>{ /* 库范围选择不可用时保持“全部库” */ })
  document.addEventListener('click', onDocClick)
  void fetchData()
})
onBeforeUnmount(() => {
  fetchGeneration++
  document.removeEventListener('click', onDocClick)
})
</script>

<template>
  <div class="lib-page" @click="onDocClick">
    <!-- Header -->
    <div class="lib-header">
      <div class="lib-heading"><h1 class="lib-title">{{pageTitle}}</h1></div>
    </div>
    <LibraryHome v-if="!mediaType&&!loading&&!loadError&&!hasActiveFilters&&assets.length" :items="assets" :browsing-items="browsingAssets" :media-types="libraryNavigation.types"/>
    <div class="lib-toolbar">
      <span v-if="mediaType && !loading && !loadError" class="lib-total">{{ t(mediaType==='BOOK'?'libraryUi.count':'library.totalAssets',{count:total}) }}</span>
      <v-chip v-if="search" size="small" closable class="lib-query-chip" :title="search" @click:close="search=''">{{search}}</v-chip>
      <v-chip v-if="category" size="small" closable class="lib-query-chip" data-testid="library-filter-chip-category" :title="category" @click:close="category=''">{{category}}</v-chip>
      <v-chip v-if="status" size="small" closable class="lib-query-chip" data-testid="library-filter-chip-status" :title="status" @click:close="status=''">{{status}}</v-chip>
      <v-chip v-if="reading" size="small" closable class="lib-query-chip" data-testid="library-filter-chip-reading" :title="t('readingStatus.'+reading)" @click:close="reading=''">{{t('readingStatus.'+reading)}}</v-chip>
      <v-chip v-if="format" size="small" closable data-testid="library-filter-chip-format" @click:close="format=''">{{format}}</v-chip>
      <v-chip v-for="field in missing" :key="field" size="small" closable :data-testid="`library-filter-chip-missing-${field}`" @click:close="missing=missing.filter(item=>item!==field)">{{t('libraryUi.missing_'+field)}}</v-chip>
      <div class="lib-filter-group">
        <!-- 库范围：全部库/具体库作为统一浏览范围，选择进入 URL（?lib=），刷新/返回/分享可恢复 -->
        <v-menu v-model="scopeMenu" :close-on-content-click="true">
          <template #activator="{props}">
            <button type="button" v-bind="props" class="lib-pill lib-scope-field" data-testid="library-scope-button"
                    :aria-label="t('libraryUi.libraryScope')" :title="scopedLibrary?scopedLibrary.name:t('libraryUi.scopeAllLibraries')">
              <v-icon icon="mdi-database-outline" size="18" aria-hidden="true"/>
              <span>{{ scopedLibrary?scopedLibrary.name:t('libraryUi.scopeAllLibraries') }}</span>
            </button>
          </template>
          <v-list density="compact" role="listbox" :aria-label="t('libraryUi.libraryScope')" class="lib-filter-menu" max-height="320">
            <v-list-item v-for="option in scopeOptions" :key="option.id||'all'" role="option"
                         :data-testid="`library-scope-option${option.id?'':'-all'}`"
                         :aria-selected="(option.id||'')===libraryScope" :active="(option.id||'')===libraryScope"
                         :title="option.name" @click="chooseScope(option.id)" />
          </v-list>
        </v-menu>
        <!-- 排序与筛选分开标注：排序是「按什么顺序」，筛选是「只看哪些」 -->
        <div class="lib-sort-control" role="group" :aria-label="t('libraryUi.sort')">
        <v-menu v-for="menu in toolbarMenus.filter(item=>item.key==='sort')" :key="menu.key" :close-on-content-click="true">
          <template #activator="{props}">
            <button type="button" v-bind="props" class="lib-sort-field" :aria-label="`${t('libraryUi.sort')}：${menu.title}`"
                    :title="`${t('libraryUi.sort')}：${menu.title}`" data-testid="library-sort-button">
              <v-icon icon="mdi-sort-variant" size="18" aria-hidden="true"/>
              <span class="lib-pill-key">{{ t('libraryUi.sort') }}</span><span class="lib-pill-value">{{menu.title}}</span>
            </button>
          </template>
          <v-list density="compact" role="listbox" :aria-label="menu.label" class="lib-filter-menu" max-height="320">
            <v-list-item v-for="option in menu.options" :key="option.value" role="option" :aria-selected="menu.selected === option.value" :active="menu.selected === option.value" :title="option.title" @click="chooseFilter(menu.key,option.value)" />
          </v-list>
        </v-menu>
        <button type="button" class="lib-sort-direction" :aria-label="t(direction==='asc'?'libraryUi.ascending':'libraryUi.descending')" :title="t(direction==='asc'?'libraryUi.ascending':'libraryUi.descending')" data-testid="library-sort-direction" @click="direction=direction==='asc'?'desc':'asc'"><v-icon :icon="direction==='asc'?'mdi-arrow-up':'mdi-arrow-down'" size="18" aria-hidden="true"/><span class="lib-direction-text">{{ t(direction==='asc'?'libraryUi.ascending':'libraryUi.descending') }}</span></button>
        </div>
        <button type="button" class="lib-pill lib-filter-entry" :class="{'lib-pill-active':hasActiveFilters}" :aria-expanded="filterMenu" aria-haspopup="dialog"
                :aria-label="filterAriaLabel"
                :title="t('libraryUi.filterHint')" data-testid="library-filter-button" @click="filterMenu=true">
          <v-icon icon="mdi-filter-variant" size="18" aria-hidden="true"/>
          <span>{{ t('libraryUi.filter') }}</span>
          <span v-if="activeFilterCount" class="lib-pill-count" aria-hidden="true">{{ activeFilterCount }}</span>
        </button>
        <button type="button" class="lib-pill lib-display-entry" :aria-expanded="displayMenu" aria-haspopup="dialog"
                :aria-label="t('libraryUi.displaySettings')" :title="t('libraryUi.displaySettings')"
                data-testid="library-display-button" @click="displayMenu=true">
          <v-icon icon="mdi-view-grid-outline" size="18" aria-hidden="true"/>
          <span>{{ t('libraryUi.displaySettings') }}</span>
        </button>
        <v-btn v-if="hasActiveFilters" size="small" variant="text" class="lib-filter-button" data-testid="library-clear-filters" @click="clearFilters">{{ t('libraryUi.clearFilters') }}</v-btn>
      </div>
      <v-dialog v-model="filterMenu" max-width="560" scrollable @after-enter="focusLibraryFilter">
        <v-card><v-card-title class="lib-dialog-title">{{t('libraryUi.filterLibrary')}}<v-btn icon="mdi-close" size="small" variant="text" :aria-label="t('common.close')" @click="filterMenu=false"/></v-card-title>
          <v-card-text class="lib-dialog-fields">
            <v-text-field ref="filterSearchField" v-model="search" :placeholder="t('libraryUi.search')" :aria-label="t('libraryUi.search')" prepend-inner-icon="mdi-magnify" density="compact" variant="outlined" hide-details class="lib-search" clearable @keydown.enter.prevent="filterMenu=false"/>
            <v-select v-model="category" :label="t('libraryUi.category')" :items="[{title:t('libraryUi.allCategories'),value:''},...categories.map(value=>({title:value,value}))]" hide-details/>
            <v-select v-model="status" :label="t('libraryUi.status')" :items="[{title:t('libraryUi.allStatuses'),value:''},...statuses.map(value=>({title:value,value}))]" hide-details/>
            <v-select v-model="reading" :label="t('readingStatus.label')" :items="[{title:t('readingStatus.all'),value:''},...['none','want','reading','done'].map(value=>({title:t('readingStatus.'+value),value}))]" hide-details/>
            <v-select v-model="format" :label="t('libraryUi.fileFormat')" :items="[{title:t('common.all'),value:''},...formats.map(value=>({title:value,value}))]" hide-details data-testid="library-format-filter"/>
            <v-select v-model="missing" multiple :label="t('libraryUi.missingMetadata')" :items="metadataFields.map(value=>({title:t('libraryUi.missing_'+value),value}))" hide-details data-testid="library-missing-filter"/>
          </v-card-text>
<v-card-actions><v-btn variant="text" data-testid="library-dialog-clear-filters" @click="clearFilters">{{t('libraryUi.clearFilters')}}</v-btn><v-spacer/><v-btn variant="text" @click="filterMenu=false">{{t('common.close')}}</v-btn></v-card-actions>
        </v-card>
      </v-dialog>
      <v-dialog v-model="displayMenu" max-width="560" scrollable>
        <v-card><v-card-title class="lib-dialog-title">{{t('libraryUi.displaySettings')}}<v-btn icon="mdi-close" size="small" variant="text" :aria-label="t('common.close')" @click="displayMenu=false"/></v-card-title>
          <v-card-text class="lib-dialog-fields">
            <v-select v-model="display.view" :label="t('libraryUi.view')" :items="['poster','list'].map(value=>({title:t('libraryUi.view_'+value),value}))" hide-details/>
            <p v-if="displayStorageError" role="status" class="text-caption">{{t('libraryUi.preferenceNotSaved')}}</p>
            <v-select v-if="display.view==='poster'" v-model="display.size" :label="t('libraryUi.posterSize')" :items="['small','medium','large'].map(value=>({title:t('libraryUi.size_'+value),value}))" hide-details/>
            <h3 class="text-subtitle-1">{{t('libraryUi.visibleFields')}}</h3>
            <v-switch v-for="field in libraryFields" :key="field" v-model="display.fields[field]" :label="t('libraryUi.field_'+field)" color="primary" hide-details density="compact"/>
          </v-card-text><v-card-actions><v-spacer/><v-btn variant="text" @click="displayMenu=false">{{t('common.close')}}</v-btn></v-card-actions>
        </v-card>
      </v-dialog>
      <!-- Batch actions area -->
      <div class="lib-batch-area">
        <v-checkbox
          :model-value="isAllSelected"
          :indeterminate="isPartialSelected"
          density="compact"
          hide-details
          color="primary"
          @click.stop="toggleSelectAll"
          :disabled="filtered.length === 0"
          :title="t('libraryUi.selectAll')"
          :aria-label="t('libraryUi.selectAll')"
          class="lib-select-all-cb"
        >
          <template #label>{{ t('libraryUi.selectAllShort') }}</template>
        </v-checkbox>
        <template v-if="selectMode">
          <span class="lib-sel-count" role="status" data-testid="library-selection-count">{{ t('library.selected', { count: selectedIds.size }) }}</span>
          <span class="lib-sel-scope" data-testid="library-selection-scope">{{ selectionScopeText }}</span>
          <v-menu v-model="batchMenu" :close-on-content-click="true">
            <template v-slot:activator="{ props }">
              <button type="button" v-bind="props" class="lib-pill lib-pill-active lib-batch-entry" data-testid="library-batch-button"
                      :aria-label="t('libraryUi.batchWithCount',{count:selectedIds.size})" :title="t('libraryUi.batchHint')">
                <v-icon icon="mdi-selection-multiple" size="18" aria-hidden="true"/>
                <span>{{ t('libraryUi.batch') }}</span>
                <v-icon icon="mdi-chevron-down" size="16" aria-hidden="true"/>
              </button>
            </template>
            <v-list density="compact" min-width="220" class="lib-action-menu">
              <v-list-item-subtitle class="lib-action-scope">{{ selectionScopeText }}</v-list-item-subtitle>
              <v-list-item @click="openMergeDialog" :disabled="selectedIds.size < 2" :aria-disabled="selectedIds.size < 2">
                <template v-slot:prepend><v-icon icon="mdi-merge" color="primary" /></template>
                <v-list-item-title>{{ t(selectedAllBooks ? 'library.bookAssociate' : 'library.merge') }}</v-list-item-title>
              </v-list-item>
              <v-list-item @click="batchTagVisible = true; batchMenu = false" data-testid="library-batch-tag">
                <template v-slot:prepend><v-icon icon="mdi-tag-multiple-outline" color="primary" /></template>
                <v-list-item-title>批量打标签</v-list-item-title>
              </v-list-item>
              <v-list-item @click="batchConvertVisible = true; batchMenu = false" data-testid="library-batch-convert">
                <template v-slot:prepend><v-icon icon="mdi-book-sync-outline" color="primary" /></template>
                <v-list-item-title>批量转 EPUB</v-list-item-title>
              </v-list-item>
              <v-list-item @click="confirmBatchDeleteVisible = true; batchMenu = false" class="text-error">
                <template v-slot:prepend><v-icon icon="mdi-delete" color="error" /></template>
                <v-list-item-title>{{ t('library.batchDelete') }}</v-list-item-title>
              </v-list-item>
            </v-list>
          </v-menu>
          <v-btn icon="mdi-close" variant="text" size="small" class="lib-batch-button" @click="clearSelection" :title="t('library.cancelSelection')" :aria-label="t('library.cancelSelection')" />
        </template>
      </div>
    </div>
    <v-progress-linear v-if="loading" indeterminate color="primary" class="mb-4" />
    <v-alert v-if="loadError" type="error" variant="tonal" class="mb-4">{{ t('libraryUi.loadFailed') }}<v-btn variant="text" @click="fetchData">{{ t('common.retry') }}</v-btn></v-alert>

    <!-- Grid -->
    <div class="lib-grid" :class="{'lib-list':display.view==='list'}" :style="{'--poster-width':posterWidth+'px'}">
      <div
        v-for="a in filtered"
        :key="a.id"
        class="lib-card"
        data-testid="lib-card"
        :data-asset-id="a.id"
        :class="{ 'lib-card-selected': isSelected(a.id) }"
        @click="goToDetail(a.id)"
        @contextmenu.stop="onContextMenu($event, a)"
        tabindex="0"
        role="link"
        :aria-label="a.title"
        aria-keyshortcuts="Space"
        @keydown.enter.self.prevent="goToDetail(a.id)"
        @keydown.space.self.prevent="toggleSelect(a.id)"
        @keydown.shift.f10.self.prevent="onKeyboardMenu($event,a)"
      >
        <!-- Cover and overlays share one positioning box. -->
        <div class="lib-card-cover" :style="{aspectRatio:String(coverRatios[coverSource(a)] || .75)}">
        <!-- 普通模式保留鼠标悬停直接勾选，聚焦书卡时也可用空格勾选。 -->
        <div class="lib-card-check lib-cover-control" :class="{ 'lib-card-check-visible': selectMode }" @click.stop="toggleSelect(a.id)">
          <v-checkbox
            :model-value="isSelected(a.id)"
            :tabindex="selectMode ? 0 : -1"
            density="compact"
            hide-details
            color="primary"
            :aria-label="t('libraryUi.selectBook',{title:a.title})"
            @click.stop="toggleSelect(a.id)"
            class="lib-card-cb"
          />
        </div>

          <BookCoverArt
            :src="coverSource(a) && !failedCovers.has(coverSource(a)) ? coverSource(a) : null"
            :title="a.title || t('library.untitled')"
            :author="a.authors"
            :compact="display.view === 'list'"
            fit="cover"
            @load="coverLoaded($event, a)"
            @error="coverFailed(a)"
          />
          <div class="lib-card-gradient" />
          <span v-if="display.view==='poster'&&display.fields.status&&completionStatusLabel(a.completionStatus,key=>t(key))" class="lib-card-badge lib-cover-control" :class="`lib-card-badge-${completionStatusTone(a.completionStatus)}`" :title="completionStatusLabel(a.completionStatus,key=>t(key))">
            <v-icon :icon="statusIcons[completionStatusTone(a.completionStatus)]" size="12" class="lib-card-status-icon" aria-hidden="true" />
            <span>{{ completionStatusLabel(a.completionStatus,key=>t(key)) }}</span>
          </span>
          <span v-if="display.view==='poster' && a.readableFile?.format" class="lib-card-format-pill" aria-hidden="true">
            {{ a.readableFile.format }}
          </span>
          <span v-if="!selectMode && display.view==='poster' && a.readingStatus && a.readingStatus !== 'none'" class="lib-card-reading-pill" :class="`rs-${a.readingStatus}`">
            {{ t('readingStatus.' + a.readingStatus) }}
          </span>
          <button
            v-if="!selectMode && display.view==='poster' && a.readableFile"
            type="button"
            tabindex="-1"
            class="lib-card-read-btn"
            data-testid="lib-card-read-btn"
            :aria-label="t('assetDetail.readOnline')"
            :title="`${t('assetDetail.readOnline')} (${a.readableFile.format})`"
            @click.stop="openDirectRead(a)"
          >
            <v-icon icon="mdi-book-open-page-variant-outline" size="15" aria-hidden="true" />
            <span>{{ t('assetDetail.readOnline') }}</span>
          </button>
        </div>

        <!-- Info -->
        <div class="lib-card-body">
          <div class="lib-card-title" :title="a.title || ''">{{ a.title || t('library.untitled') }}</div>
          <div class="lib-card-meta">
            <div v-if="display.fields.author" class="lib-card-author">
              <span>{{ a.authors || t('library.anonymous') }}</span>
              <span v-if="a.publishYear" class="lib-card-year">· {{ a.publishYear }}</span>
            </div>
            <div v-if="display.fields.words" class="lib-card-words">
              {{ a.wordCount ? formatWordCount(a.wordCount) : '—' }}
            </div>
          </div>
          <div v-if="display.fields.category" class="lib-card-tags">
            <template v-if="a.categoryNames?.length || a.tagNames?.length">
              <span v-for="cat in [...new Set([...(a.categoryNames || []), ...(a.tagNames || [])])].slice(0, 3)" :key="cat" class="lib-card-tag" :title="cat">{{ cat }}</span>
            </template>
            <span v-else class="lib-card-tag lib-card-tag-empty">{{ t('library.uncategorized') }}</span>
          </div>
          <span v-if="display.view==='list'&&display.fields.status" class="lib-list-status">{{completionStatusLabel(a.completionStatus,key=>t(key))}}</span>
        </div>
      </div>

      <!-- Empty states -->
      <div v-if="!loading && !loadError && assets.length === 0 && hasActiveFilters" class="lib-empty">
        <v-icon icon="mdi-magnify-close" size="48" color="secondary" />
        <p>{{ t('library.noMatch') }}</p>
        <v-btn variant="text" data-testid="library-empty-clear-filters" @click="clearFilters">{{ t('libraryUi.clearFilters') }}</v-btn>
      </div>
      <div v-else-if="!loading && !loadError && assets.length === 0" class="lib-empty">
        <v-icon icon="mdi-bookshelf" size="48" color="secondary" />
        <p>{{ t('library.emptyLibrary') }}</p>
        <v-btn size="small" color="primary" prepend-icon="mdi-tools" @click="router.push('/workshop')">{{ t('library.goToWorkshop') }}</v-btn>
      </div>
    </div>

    <v-pagination v-if="!loadError && total>30" :model-value="page" :length="Math.ceil(total/30)" :total-visible="5"
      :disabled="loading" @update:model-value="value=>router.replace({query:{...route.query,page:value>1?value:undefined}})" />

    <!-- Context menu -->
    <v-menu v-model="ctxMenuVisible" :target="[ctxMenuX, ctxMenuY]" location="bottom start" scroll-strategy="close" content-class="lib-context-menu">
      <v-list density="compact" min-width="160" class="lib-action-menu">
        <v-list-item @click="ctxEdit">
          <template v-slot:prepend><v-icon icon="mdi-pencil" /></template>
          <v-list-item-title>{{ t('libraryUi.details') }}</v-list-item-title>
        </v-list-item>
        <v-list-item v-if="ctxAsset?.mediaType==='BOOK'" @click="ctxScrape">
          <template v-slot:prepend><v-icon icon="mdi-magnify" /></template>
          <v-list-item-title>{{ t('library.scrapeMetadata') }}</v-list-item-title>
        </v-list-item>
        <v-divider />
        <v-list-item @click="ctxDelete" class="text-error">
          <template v-slot:prepend><v-icon icon="mdi-delete" color="error" /></template>
          <v-list-item-title>{{ t('assetDetail.deleteFromLibrary') }}</v-list-item-title>
        </v-list-item>
      </v-list>
    </v-menu>

    <ScrapeSearchPanel
      v-if="scrapeTarget"
      :show="true"
      :task-id="undefined"
      :asset-id="scrapeTarget.id"
      :asset-title="scrapeTarget.title"
      :author-str="scrapeTarget.authors??undefined"
      @update:show="open=>{if(!open)scrapeTarget=null}"
      @applied="fetchData"
    />

    <!-- Confirm single delete -->
    <v-dialog v-model="confirmDeleteVisible" max-width="420" persistent>
      <v-card>
        <v-card-title>{{ t('assetDelete.dangerTitle') }}</v-card-title>
        <v-card-text>
          <p>{{ t('assetDelete.question', { name: deleteTarget?.title }) }}</p>
          <p class="text-medium-emphasis mt-3">{{ t('assetDelete.scope') }}</p>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" :disabled="deleting" @click="confirmDeleteVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="deleting" @click="doDelete">{{ t('assetDelete.permanentDelete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm batch delete -->
    <v-dialog v-model="confirmBatchDeleteVisible" max-width="480" persistent>
      <v-card>
        <v-card-title>{{ t('library.batchDeleteConfirm') }}</v-card-title>
        <v-card-text>
          <p>{{ t('assetDelete.batchQuestion', { count: selectedIds.size }) }}</p>
          <p class="text-medium-emphasis mt-3">{{ t('assetDelete.scope') }}</p>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" :disabled="batchDeleting" @click="confirmBatchDeleteVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" :loading="batchDeleting" @click="doBatchDelete">{{ t('assetDelete.permanentDelete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Merge Dialog -->
    <MergeDialog
      v-model="mergeDialogVisible"
      :target-id="mergeTargetId"
      :source-ids="mergeSourceIds"
      @merged="clearSelection(); fetchData()"
    />
    <BookWorkBatchAssociationDialog v-model="bookAssociationVisible" :asset-ids="bookAssociationIds" @associated="clearSelection(); fetchData()" />
    <LibraryBatchActionDialogs
      v-model:tag-dialog-open="batchTagVisible"
      v-model:convert-dialog-open="batchConvertVisible"
      :selected-ids="Array.from(selectedIds)"
      :selection-scope-text="selectionScopeText"
      @completed="fetchData()"
    />
  </div>
</template>

<style scoped>
.lib-page { width: 100%; max-width: none; padding: 24px clamp(20px, 2.8vw, 44px) 48px; }

.lib-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.lib-heading { display:flex;align-items:baseline;gap:12px; }
.lib-total { color:rgba(var(--v-theme-on-surface),.65);font-size:13px; }
.lib-toolbar { display:flex;align-items:center;flex-wrap:wrap;gap:8px;margin-bottom:22px;min-height:36px; }
.lib-toolbar-spacer{flex:1;min-width:8px}.lib-query-chip{max-width:180px}.lib-query-chip :deep(.v-chip__content){overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.lib-query-menu{width:320px;max-width:calc(100vw - 32px);padding:16px}.lib-query-heading{font-size:14px;font-weight:600;margin-bottom:12px}
.lib-filter-group { display:flex;align-items:center;flex-wrap:wrap;gap:8px;min-width:0;margin-left:auto; }
.lib-sort-control{display:inline-flex;align-items:center;flex-wrap:nowrap;height:32px;border-radius:18px;background:rgb(var(--v-theme-surface-variant));color:rgb(var(--v-theme-on-surface));overflow:hidden;transition:background-color .15s}.lib-sort-control:hover,.lib-sort-control:focus-within{background:rgba(var(--v-theme-on-surface),.12)}
.lib-sort-field,.lib-sort-direction{display:inline-flex;align-items:center;justify-content:center;height:32px;border:0;background:transparent;color:inherit;font:inherit;font-size:13px;cursor:pointer}
.lib-sort-field{gap:6px;padding:0 4px 0 12px;max-width:220px}
.lib-sort-field .lib-pill-key{white-space:nowrap}
.lib-sort-field .lib-pill-value{font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.lib-sort-direction{padding:0 10px 0 6px;gap:4px}
.lib-sort-direction .lib-direction-text{font-size:12px;white-space:nowrap}
.lib-sort-field:focus-visible,.lib-sort-direction:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:-2px}
.lib-filter-button { height:32px;max-width:180px;letter-spacing:0;text-transform:none; }
/* 可见文字胶囊：筛选、显示设置、批量操作都用明确的文字，不靠图标猜。 */
.lib-pill{display:inline-flex;align-items:center;gap:6px;height:32px;border-radius:18px;padding:0 12px;
  background:rgb(var(--v-theme-surface-variant));color:rgb(var(--v-theme-on-surface));font:inherit;font-size:13px;
  cursor:pointer;border:1px solid transparent;max-width:220px;transition:background-color .15s,border-color .15s}
.lib-pill:hover,.lib-pill:focus-visible{background:rgba(var(--v-theme-on-surface),.12)}
.lib-pill:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px}
.lib-pill>span{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.lib-pill-active{border-color:rgb(var(--v-theme-primary));color:rgb(var(--v-theme-primary))}
.lib-pill-count{display:inline-grid;place-items:center;min-width:18px;height:18px;border-radius:9px;padding:0 5px;
  background:rgb(var(--v-theme-primary));color:rgb(var(--v-theme-on-primary));font-size:11px;font-weight:700}
.lib-scope-field { display:inline-flex;align-items:center;height:32px;border-radius:18px;padding:0 12px;
  background:rgb(var(--v-theme-surface-variant));color:rgb(var(--v-theme-on-surface));font:inherit;font-size:13px;
  cursor:pointer;border:1px solid transparent;max-width:200px;transition:background-color .15s; }
.lib-scope-field:hover,.lib-scope-field:focus-visible { background:rgba(var(--v-theme-on-surface),.12); }
.lib-scope-field:focus-visible { outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px; }
.lib-scope-field span { white-space:nowrap;overflow:hidden;text-overflow:ellipsis; }
.lib-filter-button :deep(.v-btn__content) { overflow:hidden;text-overflow:ellipsis;display:block; }
.lib-filter-menu { min-width:160px;max-width:320px;overflow:auto; }
.lib-title { font-family: var(--font-serif, serif); font-size: 24px; font-weight: 600; letter-spacing: -0.02em; white-space: nowrap; }

.lib-batch-area {
  display: flex; align-items: center; gap: 8px;flex-wrap:wrap;
  min-height:32px;
}
.lib-sel-count { font-size:13px;font-weight:600;color:rgb(var(--v-theme-on-surface));white-space:nowrap;border-left:1px solid rgb(var(--v-theme-border-color));padding-left:12px; }
.lib-sel-scope { font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap; }
.lib-batch-button { width:32px !important;height:32px !important;min-width:32px !important;border-radius:4px; }
.lib-batch-button :deep(.v-icon) { font-size:20px; }
.lib-batch-entry{font-weight:600}
.lib-action-menu :deep(.v-list-item__spacer) { width:12px; }
.lib-action-menu :deep(.v-list-item-title) { font-size:13px; }
.lib-action-scope{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));padding:6px 16px 2px;white-space:normal;line-height:1.5}

/* ── Grid ── */
.lib-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(140px, var(--poster-width,190px)));
  gap: 20px;
  align-items:start;
}

/* ── Card ── */
.lib-card {
  position: relative;
  border-radius: 10px;
  overflow: hidden;
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.08);
  cursor: pointer;
  transition: transform .2s ease, border-color .18s ease, box-shadow .2s ease;
  outline: 2px solid transparent;
}
.lib-card:hover {
  transform: translateY(-3px);
  border-color: rgba(var(--v-theme-primary), 0.55);
  box-shadow: 0 12px 28px rgba(0, 0, 0, 0.2);
}
.lib-card:focus-visible { outline: 2px solid rgb(var(--v-theme-primary)); }
.lib-card-selected, .lib-card-selected:hover { border-color: rgb(var(--v-theme-primary)); box-shadow: 0 0 0 1px rgb(var(--v-theme-primary)); }

/* ── Checkbox overlay ── */
.lib-cover-control {
  position:absolute;top:8px;z-index:2;height:24px;
  border:1px solid rgb(var(--v-theme-border-color));border-radius:4px;
  background:rgb(var(--v-theme-surface));color:rgb(var(--v-theme-on-surface));
}
.lib-card-check {
  right:8px;width:24px;
  opacity: 0; transition: opacity .15s;
}
.lib-card:hover .lib-card-check,
.lib-card:focus-within .lib-card-check,
.lib-card-check-visible { opacity: 1; }

/* Card checkbox — ensure visible check mark */
.lib-card-cb {
  margin: 0 !important;
  padding: 0 !important;
  width:22px;height:22px;
}
.lib-card-cb :deep(.v-selection-control) {
  min-height:22px !important;
  height:22px !important;
}
.lib-card-cb :deep(.v-selection-control__wrapper),
.lib-card-cb :deep(.v-selection-control__input) {
  width:22px !important;
  height:22px !important;
}
.lib-card-cb :deep(.v-selection-control__input .v-icon) {
  font-size:18px !important;
  opacity:1;
}
.lib-card-cb :deep(.v-selection-control:not(.v-selection-control--dirty) .v-icon) { color:rgb(var(--v-theme-on-surface)); }

/* Select-all header checkbox */
.lib-select-all-cb {
  margin: 0 !important;
  padding: 0 !important;
}
.lib-select-all-cb :deep(.v-selection-control) {
  min-height: 32px !important;
}
.lib-select-all-cb :deep(.v-selection-control__wrapper),
.lib-select-all-cb :deep(.v-selection-control__input) { width:32px;height:32px; }
.lib-select-all-cb :deep(.v-selection-control__input .v-icon) {
  font-size: 22px !important;
}
.lib-select-all-cb :deep(.v-label) { opacity:1;font-size:13px;white-space:nowrap; }

/* ── Cover ── */
.lib-card-cover {
  position: relative;
  margin: 0;
  border-radius: 0;
  aspect-ratio: 3 / 4;
  overflow: hidden;
  background: rgb(var(--v-theme-surface-variant));
}

.lib-card-gradient {
  position: absolute; bottom: 0; left: 0; right: 0; height: 24%;
  background: linear-gradient(to top, rgba(0,0,0,.22), transparent);
  pointer-events: none;
}

.lib-card-badge {
  left:8px;
  max-width:calc(100% - 48px);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;
  font-size: 10px; font-weight: 600;
  padding:0 6px;
  display:flex;align-items:center;gap:3px;
}
.lib-card-badge span { overflow:hidden;text-overflow:ellipsis; }
.lib-card-badge-completed .lib-card-status-icon { color:rgb(var(--v-theme-book-completed)); }
.lib-card-badge-ongoing .lib-card-status-icon { color:rgb(var(--v-theme-book-ongoing)); }
.lib-card-badge-neutral .lib-card-status-icon { color:rgb(var(--v-theme-on-surface-variant)); }
.lib-card-format-pill {
  position: absolute; left: 8px; bottom: 8px; z-index: 2;
  font-size: 10px; font-weight: 700; letter-spacing: .04em;
  padding: 2px 7px; border-radius: 5px;
  background: rgba(16, 18, 20, 0.78); color: #eceae4;
  backdrop-filter: blur(6px); border: 1px solid rgba(255, 255, 255, 0.14);
}
.lib-card-reading-pill {
  position: absolute; right: 8px; top: 8px; z-index: 1;
  font-size: 10px; font-weight: 600; padding: 2px 7px; border-radius: 999px;
  background: rgba(var(--v-theme-primary), 0.9); color: rgb(var(--v-theme-on-primary));
  transition: opacity .15s;
}
.lib-card-reading-pill.rs-done { background: rgba(var(--v-theme-success), 0.9); color: #0c1514; }
.lib-card:hover .lib-card-reading-pill { opacity: 0; }
.lib-card-year { opacity: .72; flex-shrink: 0; }
.lib-card-read-btn {
  position: absolute; right: 8px; bottom: 8px; z-index: 3;
  display: inline-flex; align-items: center; gap: 4px;
  padding: 4px 9px; border-radius: 999px; border: 0; cursor: pointer;
  background: rgba(var(--v-theme-primary), 0.94); color: rgb(var(--v-theme-on-primary));
  font-size: 11px; font-weight: 600; line-height: 1.2;
  opacity: 0; transform: translateY(3px); transition: opacity .16s ease, transform .16s ease;
  box-shadow: 0 2px 8px rgba(0, 0, 0, .25);
}
.lib-card:hover .lib-card-read-btn,
.lib-card:focus-within .lib-card-read-btn { opacity: 1; transform: translateY(0); }
.lib-card-read-btn:hover { filter: brightness(1.06); }

/* ── Body ── */
.lib-card-body { position:relative;padding: 10px 10px 11px; display: flex; flex-direction: column; gap: 4px; }
.lib-card-title {
  font-family: var(--font-serif, serif);
  font-size: 14px; font-weight: 600; line-height: 1.4;
  overflow: hidden; display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow-wrap:anywhere;
}
.lib-card-author {
  font-size: 12px; color: rgb(var(--v-theme-on-surface-variant));
  display: flex; align-items: center; gap: 4px;
  overflow: hidden; white-space: nowrap; text-overflow: ellipsis;
}
.lib-card-meta{display:flex;align-items:baseline;gap:8px;min-width:0}.lib-card-meta .lib-card-author{min-width:0;flex:1}.lib-card-meta .lib-card-words{flex-shrink:0;font-size:11px}
.lib-card-author span { overflow:hidden;text-overflow:ellipsis; }
.lib-card-words {
  font-size: 12px; color: rgb(var(--v-theme-on-surface-variant));
  display: flex; align-items: center; gap: 3px; white-space: nowrap;
}
.lib-card-tags { display: flex; gap: 5px; flex-wrap: nowrap; overflow: hidden; margin-top: 3px; }
.lib-dialog-title{display:flex;align-items:center;justify-content:space-between;white-space:normal}.lib-dialog-fields{display:flex;flex-direction:column;gap:20px}.lib-list{display:flex;flex-direction:column;gap:8px}.lib-list .lib-card{display:flex;align-items:center;width:100%;min-height:88px}.lib-list .lib-card-cover{flex:0 0 56px;width:56px;margin:4px}.lib-list .lib-card-body{flex:1;min-width:0;padding:10px 12px}.lib-list .lib-card-meta{justify-content:flex-start}.lib-list .lib-card-author{flex:0 1 auto}.lib-list .lib-card-title{font-size:14px}.lib-list-status{font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.lib-card-tag {
  font-size: 10.5px; font-weight: 500; padding: 1px 7px; border-radius: 999px;
  background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant));
  border: 1px solid rgba(var(--v-border-color), var(--v-border-opacity)); white-space: nowrap;
  overflow: hidden; text-overflow: ellipsis; max-width: 78px;
}
.lib-card-tag-empty {
  opacity: .55; background: transparent; border-style: dashed;
}

/* ── Empty ── */
.lib-empty {
  grid-column: 1 / -1; display: flex; flex-direction: column;
  align-items: center; gap: 8px; padding: 60px 0;
  color: rgb(var(--v-theme-secondary)); font-size: 14px;
}
@media(max-width:900px) {
  /* 窄屏把筛选/排序与批量操作分成两行，按钮文字保持可读，不缩成图标。 */
  .lib-filter-group { margin-left:0; width:100%; }
  .lib-batch-area { width:100%; }
}
@media(max-width:600px) {
 .lib-page { padding:16px; }
 .lib-toolbar { gap:8px; row-gap:10px; }
 .lib-filter-group { flex-wrap:wrap; gap:6px; }
 .lib-pill,.lib-scope-field { max-width:100%; font-size:12px; padding:0 10px; }
 .lib-pill--grow { flex:1 1 auto; }
 .lib-sort-control { order:0 }
 .lib-sort-field { max-width:100%; font-size:12px }
 .lib-sort-direction .lib-direction-text { display:none }
 .lib-sort-direction { padding:0 10px }
 .lib-grid { grid-template-columns:repeat(2,minmax(0,1fr));gap:12px; }
 .lib-card { min-width:0; }
 .lib-card-body { padding:8px 5px; }
 .lib-card-tag { max-width:100%;font-weight:400; }
 .lib-title { font-size:18px; }
 .lib-header { flex-wrap:wrap; }
 .lib-sel-count { padding-left:8px }
 /* 窄屏先给数量与操作，范围说明单独一行，避免关闭按钮被挤到第三行。 */
 .lib-sel-scope { order:5; flex:1 0 100%; padding-left:8px; white-space:normal }
}
@media(hover:none) { .lib-card-check { opacity:1; } }
@media(prefers-reduced-motion:reduce) {
 .lib-card,.lib-card-check { transition:none; }
 .lib-card:hover { transform:none; }
}
</style>
