import { ref, computed } from 'vue'
import { getLanguages, getCreators, getCategories, getTags, createTag, createCategory, updateAssetFull } from '@/api/endpoints'
import { useToast } from '@/composables/useToast'
import { CreatorRole } from '@/constants/creator-role'
import { MediaType } from '@/constants/media'
import type { Asset, AssetDetailResponse, Category, Tag, Language, Creator } from '@/api/types'

/**
 * 资产编辑表单 composable（单例模式）。
 * 封装编辑对话框的表单状态、参考数据加载、保存逻辑。
 * TaskDetailView 和 AssetDetailView / AssetEditDialog 共用同一份状态。
 *
 * 所有 ref 定义在模块级别，确保多次调用 useAssetEdit() 返回同一实例。
 *
 * ⚠️ 设计约束：本 composable 是模块级单例，不能在内部调用 useI18n()、
 * useToast() 等依赖组件实例上下文的 composable，否则会导致
 * "Cannot read properties of null (reading 'emitsOptions')" 崩溃。
 * saveEdit() 接受 i18nT 翻译函数作为参数，由调用方在 setup 内传入。
 */

// ── 单例状态（模块级别） ──

const editDialog = ref(false)
const editSaving = ref(false)

const editForm = ref({
  title: '', subtitle: '', summary: '', coverUrl: '',
  mediaType: MediaType.BOOK,
  originalTitle: '', tagline: '', publishYear: null as number | null,
  publisher: '', publishedDate: '', language: '',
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

const externalIdSources = ['douban', 'isbn10', 'isbn13', 'asin']

const allLanguages = ref<Language[]>([])
const allCreators = ref<Creator[]>([])
const allCategories = ref<Category[]>([])
const allTags = ref<Tag[]>([])

const creatorNameItems = computed(() => allCreators.value.map(x => x.name))

// ── 方法 ──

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

function openEditDialog(data: {
  asset: Asset
  bookDetail: AssetDetailResponse['bookDetail']
  creators: Array<{ id: string; name: string; role: string }>
  externalIds: Array<{ id: string; source: string; identifier: string }>
  currentTags: string[]
  currentCategories: string[]
}) {
  const { asset: a, bookDetail: bd, creators: cr, externalIds: extIds, currentTags: tags, currentCategories: cats } = data
  editForm.value = {
    title: a?.title || '',
    subtitle: bd?.subtitle || '',
    summary: a?.summary || '',
    coverUrl: a?.coverUrl || '',
    mediaType: a?.mediaType || MediaType.BOOK,
    originalTitle: a?.originalTitle || '',
    tagline: a?.tagline || '',
    publishYear: a?.publishYear ?? null,
    publisher: bd?.publisher || '',
    publishedDate: bd?.publishedDate ? bd.publishedDate.substring(0, 7) : '',
    language: bd?.language || '',
    pages: bd?.pages ?? null,
    wordCount: bd?.wordCount ?? null,
    chapterCount: bd?.chapterCount ?? null,
    seriesName: bd?.seriesName || '', seriesNumber: bd?.seriesNumber ?? null,
    totalBooks: bd?.totalBooks ?? null,
    completionStatus: bd?.completionStatus || '',
    rating: bd?.rating ?? null,
  }
  editTags.value = [...tags]
  editCategories.value = [...cats]
  editAuthors.value = cr.filter(c => !c.role || c.role === CreatorRole.AUTHOR).map(c => c.name)
  editTranslators.value = cr.filter(c => c.role === CreatorRole.TRANSLATOR).map(c => c.name)
  editExternalIds.value = (extIds || []).map(x => ({ source: x.source, identifier: x.identifier }))
  const aLocked: string[] = a?.lockedFields || []
  const bLocked: string[] = bd?.lockedFields || []
  editLocked.value = new Set([...aLocked, ...bLocked])
  editDialog.value = true
}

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

// ── 单例导出 ──

export function useAssetEdit() {
  /**
   * 保存编辑。
   * @param assetId 资产 ID
   * @param i18nT 翻译函数，由调用方在 setup() 内通过 useI18n() 获取后传入，
   *             因为本 composable 是模块级单例，不能自己调用 useI18n()。
   */
  async function saveEdit(assetId: string, i18nT: (key: string) => string): Promise<boolean> {
    const { toast } = useToast()
    editSaving.value = true
    try {
      const tagIds: string[] = []
      for (const name of editTags.value) {
        const n = name.trim(); if (!n) continue
        let t = allTags.value.find(x => x.name === n)
        if (!t) t = (await getTags()).data.find(x => x.name === n)
        if (!t) { t = (await createTag({ name: n })).data; allTags.value.push(t) }
        tagIds.push(t.id)
      }
      const catIds: string[] = []
      for (const name of editCategories.value) {
        const n = name.trim(); if (!n) continue
        let c = allCategories.value.find(x => x.name === n)
        if (!c) c = (await getCategories()).data.find(x => x.name === n)
        if (!c) { c = (await createCategory({ name: n })).data; allCategories.value.push(c) }
        catIds.push(c.id)
      }

      const seen = new Set<string>()
      const creatorList: { name: string; role: string }[] = []
      for (const name of editAuthors.value) {
        const n = name.trim(); if (!n) continue
        if (!seen.has(n + '|' + CreatorRole.AUTHOR)) { seen.add(n + '|' + CreatorRole.AUTHOR); creatorList.push({ name: n, role: CreatorRole.AUTHOR }) }
      }
      for (const name of editTranslators.value) {
        const n = name.trim(); if (!n) continue
        if (!seen.has(n + '|' + CreatorRole.TRANSLATOR)) { seen.add(n + '|' + CreatorRole.TRANSLATOR); creatorList.push({ name: n, role: CreatorRole.TRANSLATOR }) }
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
      await updateAssetFull(assetId, payload)
      editDialog.value = false
      toast.success(i18nT('assetDetail.saveSuccess'))
      return true
    } catch {
      toast.error(i18nT('assetDetail.saveFailed'))
      return false
    } finally { editSaving.value = false }
  }

  return {
    editDialog, editSaving, editForm,
    editTags, editCategories, editAuthors, editTranslators, editExternalIds,
    authorSearch, translatorSearch, editLocked, externalIdSources,
    allLanguages, allCreators, allCategories, allTags, creatorNameItems,
    loadRefData, openEditDialog, saveEdit,
    addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
  }
}
