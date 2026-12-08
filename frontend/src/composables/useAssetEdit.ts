import { ref, computed } from 'vue'
import { getLanguages, getCreators, getCategories, getTags, updateAssetFull, setAutomationLock, scrapeSources } from '@/api/endpoints'
import {sourceLabel} from '@/utils/bookSourcePresentation'
import { useToast } from '@/composables/useToast'
import { CreatorRole } from '@/constants/creator-role'
import { MediaType } from '@/constants/media'
import type { Asset, BookDetail, Category, Tag, Language, Creator } from '@/api/types'
import { extractApiError } from '@/utils/apiError'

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
const editContentVersionId = ref<string | null>(null), editContentVersionRevision = ref<number | null>(null)
const editTaskId = ref<string | null>(null)
const editAssetId = ref<string | null>(null), editSession = ref(0)
const editError = ref(''), editNeedsReload = ref(false)
/**
 * RF-4：页面展示值与编辑资料的来源提示——打开编辑器时由调用方传入"当前页面展示值来自资料库
 * 整理补充资料"的本地化字段名列表（依据详情响应的 displaySources）。列表非空时编辑对话框
 * 显式说明编辑的是作品/版本资料，展示仍以整理资料优先，避免用户把展示差异误判为保存失效。
 */
const editDisplayNote = ref<string[]>([])
let initialPublishedMonth = ''
const editMediaTypeImmutable = computed(() => editContentVersionId.value !== null || editTaskId.value !== null)

const editForm = ref({
  title: '', subtitle: '', summary: '',
  mediaType: MediaType.BOOK as string,
  aliases: [] as string[], originalTitle: '', tagline: '', publishYear: null as number | null,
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
/** PLUGIN-03C：全本自动化锁（编辑对话框开关；仅阻止流水线自动修改，人工不受限） */
const editAutomationLocked = ref(false)

const registeredSources=ref<{source:string;label:string}[]>([])
const externalSourcesLoading=ref(false), externalSourcesFailed=ref(false)
const externalIdSources=computed(()=>{
  const names=new Map(registeredSources.value.map(s=>[s.source,s.label]))
  for(const source of [...editExternalIds.value.map(id=>id.source),'isbn','isbn10','isbn13','asin'])if(source&&!names.has(source))names.set(source,sourceLabel(source))
  return [...names].map(([value,title])=>({value,title}))
})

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

async function loadExternalSources() {
  const session=editSession.value
  externalSourcesLoading.value=true
  externalSourcesFailed.value=false
  try {
    const {data}=await scrapeSources(editForm.value.mediaType)
    if(session===editSession.value)registeredSources.value=data||[]
  } catch {
    if(session===editSession.value)externalSourcesFailed.value=true
  } finally {
    if(session===editSession.value)externalSourcesLoading.value=false
  }
}

function openEditDialog(data: {
  taskId?: string | null
  contentVersionId?: string | null
  contentVersionRevision?: number | null
  asset: Asset | null | undefined
  bookDetail: BookDetail | null | undefined
  creators: Array<{ id: string; name: string; role: string }>
  externalIds: Array<{ id: string; source: string; identifier: string }>
  currentTags: string[]
  currentCategories: string[]
  displayNote?: string[]
}) {
  const { asset: a, bookDetail: bd, creators: cr, externalIds: extIds, currentTags: tags, currentCategories: cats } = data
  editContentVersionId.value = data.contentVersionId ?? null
  editContentVersionRevision.value = data.contentVersionRevision ?? null
  editTaskId.value = data.taskId ?? null
  editAssetId.value = a?.id ?? null; editSession.value++
  editSaving.value = false
  editError.value = ''; editNeedsReload.value = false
  editDisplayNote.value = data.displayNote ?? []
  const sourceDate = typeof bd?.extraData?.publishedDateText === 'string'
    ? bd.extraData.publishedDateText : (bd?.publishedDate ?? '')
  initialPublishedMonth = /^\d{4}-(0[1-9]|1[0-2])(?:$|\D)/.test(sourceDate) ? sourceDate.substring(0, 7) : ''
  editForm.value = {
    title: a?.title || '',
    subtitle: bd?.subtitle || '',
    summary: a?.summary || '',
    mediaType: a?.mediaType || MediaType.BOOK,
    aliases: [...(a?.aliases || [])], originalTitle: a?.originalTitle || '',
    tagline: a?.tagline || '',
    publishYear: a?.publishYear ?? null,
    publisher: bd?.publisher || '',
    publishedDate: initialPublishedMonth,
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
  const isbn=bd?.extraData?.isbn
  if(typeof isbn==='string'&&isbn.trim()&&!editExternalIds.value.some(id=>/^isbn(?:10|13)?$/i.test(id.source)))
    editExternalIds.value.push({source:'isbn',identifier:isbn})
  const aLocked: string[] = a?.lockedFields || []
  const bLocked: string[] = bd?.lockedFields || []
  editLocked.value = new Set([...aLocked, ...bLocked])
  editAutomationLocked.value = a?.automationLocked ?? false
  registeredSources.value=[]
  void loadExternalSources()
  editDialog.value = true
}

function addExternalId() { editExternalIds.value.push({ source: registeredSources.value[0]?.source??'', identifier: '' }) }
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
    if (editNeedsReload.value) { editSaving.value = false; return false }
    if (assetId !== editAssetId.value) {
      editError.value = i18nT('assetEdit.targetChanged'); editNeedsReload.value = true
      editSaving.value = false; return false
    }
    const session = editSession.value, automationLocked = editAutomationLocked.value
    try {
      // Let the owned write transaction resolve/create dictionaries. A rejected
      // edition edit must not have separately committed new tags beforehand.
      const tagNames = [...new Set(editTags.value.map(name => name.trim()).filter(Boolean))]
      const categoryNames = [...new Set(editCategories.value.map(name => name.trim()).filter(Boolean))]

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
        // A month control must not shorten an unchanged full source date.
        publishedDate: editForm.value.publishedDate === initialPublishedMonth ? undefined : editForm.value.publishedDate,
        completionStatus: editForm.value.completionStatus ?? '',
        ...(editContentVersionId.value ? { contentVersionId: editContentVersionId.value } : {}),
        ...(editContentVersionRevision.value !== null ? { expectedRowVersion: editContentVersionRevision.value } : {}),
        ...(editTaskId.value ? { taskId: editTaskId.value } : {}),
        tagNames,
        categoryNames,
        creators: creatorList,
        externalIds: extIdList,
        lockedFields: JSON.stringify([...editLocked.value]),
      }
      await updateAssetFull(assetId, payload)
      // PLUGIN-03C：自动化锁独立端点（仅阻止流水线自动修改；人工操作不受限）
      try {
        await setAutomationLock(assetId, automationLocked)
      } catch {
        if (session === editSession.value) toast.warning(i18nT('assetEdit.lockSaveFailed'))
      }
      if (session !== editSession.value) return false
      editDialog.value = false
      toast.success(i18nT('assetDetail.saveSuccess'))
      return true
    } catch (failure) {
      if (session !== editSession.value) return false
      const error = extractApiError(failure, i18nT('assetDetail.saveFailed'))
      editError.value = error.message
      editNeedsReload.value = error.status === 409 || error.status === null || error.status >= 500
      toast.error(editError.value)
      return false
    } finally { if (session === editSession.value) editSaving.value = false }
  }

  return {
    editDialog, editSaving, editForm,
    editError, editNeedsReload, editContentVersionId, editMediaTypeImmutable, editDisplayNote,
    editAssetId, editSession,
    editTags, editCategories, editAuthors, editTranslators, editExternalIds,
    authorSearch, translatorSearch, editLocked, externalIdSources,
    allLanguages, allCreators, allCategories, allTags, creatorNameItems,
    editAutomationLocked,
    loadRefData, openEditDialog, saveEdit, loadExternalSources, externalSourcesLoading, externalSourcesFailed,
    addExternalId, removeExternalId, addAuthorFromSearch, addTranslatorFromSearch, toggleLock,
  }
}
