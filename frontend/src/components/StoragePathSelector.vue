<script setup lang="ts">
import { ref, computed, watch, nextTick, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { getStorageNodes, browseStorageNode, createStorageDirectory } from '../api/endpoints'
import { extractApiError } from '../utils/apiError'
import { storageProviderIcon, storageProviderLabel, isCloudProvider, isCloudStorageNode, storageNodeAvailability } from '../utils/storageNodes'
import { resolveDirectoryDisplayPath } from '../utils/directoryDisplay'
import { forgetStartDirectory, readStartDirectory, rememberStartDirectory, resolveStartDirectory } from '../utils/storageStartDirectory'
import type { StorageNode } from '../api/types'
const { t } = useI18n()
const props = withDefaults(defineProps<{
  modelValue?: StoragePathValue
  selectableType?: 'file' | 'directory' | 'both'
  label?: string
  placeholder?: string
  output?: boolean
  nodeId?: string
  disabled?: boolean
  displayLabel?: string
  /** 快选区（2026-11-21 融合版）：菜单顶部的常驻目标列表（如整理面板的可写资源库＋最近自定义位置），按 group 分小标题。 */
  quickPicks?: QuickPick[]
  /** 「新建文件夹」开关（默认关）：显式创建目录并即选中；云盘未接入建目录 API 时按钮自动隐藏。 */
  allowCreateDirectory?: boolean
}>(), { selectableType: 'both' })
const emit = defineEmits<{ 'update:modelValue': [value: StoragePathValue]; selectedLabel:[value:string] }>()
const safeValue = computed(() => props.modelValue || {storage_node_id: '', path: ''})
const pathNames=ref<Record<string,string>>({}),editingPath=ref(false)
function readablePath(path:string,id:string){
  const parts=path.split('/').filter(Boolean),prefix=path.startsWith('/')?'/':''
  return prefix+parts.map((name,index)=>pathNames.value[id+':'+prefix+parts.slice(0,index+1).join('/')]??name).join('/')
}
const resolvedPath=computed(()=>props.displayLabel||readablePath(safeValue.value.path,safeValue.value.storage_node_id))
const displayPath = computed(() => editingPath.value?safeValue.value.path:resolvedPath.value)
const browseDisplayPath=computed(()=>readablePath(browsePath.value,selectedNodeId.value))
const selectorElement = ref<HTMLElement>()
const menuOpen = ref(false), loading = ref(false), error = ref('')
const menuWidth = ref(540)
function syncMenuWidth() {
  const w = selectorElement.value?.getBoundingClientRect().width ?? 0
  if (w > 0) menuWidth.value = Math.round(Math.min(Math.max(w, 480), 660))
}
function providerSubLabel(node: Pick<StorageNodeItem, 'name' | 'providerType'>): string {
  const label = storageProviderLabel(node.providerType, t).trim()
  if (!label || node.name.trim().toLowerCase() === label.toLowerCase()) return ''
  return label
}
type StorageNodeItem = Pick<StorageNode, 'id' | 'name' | 'providerType' | 'isReadonly' | 'isMaintaining'>
const allStorageNodes = ref<StorageNodeItem[]>([])
const storageNodes = computed(() =>
  allStorageNodes.value.filter(n => !n.isMaintaining && (!props.output || !n.isReadonly) && (!props.nodeId || props.nodeId === n.id)),
)
const selectedNodeId = ref(''), selectedNodeName = ref('')
const boundNodeId = computed(() => props.nodeId || safeValue.value.storage_node_id)
const boundNode = computed(() => allStorageNodes.value.find(n => n.id === boundNodeId.value))
const browseBreadcrumbs = computed(() => {
  const raw = browsePath.value || '/'
  if (raw === '/') return [{ name: '/', path: '/' }]
  const parts = raw.split('/').filter(Boolean)
  const prefix = raw.startsWith('/') ? '/' : ''
  return [
    { name: '/', path: '/' },
    ...parts.map((part, idx) => {
      const cumulative = prefix + parts.slice(0, idx + 1).join('/')
      return { name: pathNames.value[selectedNodeId.value + ':' + cumulative] ?? part, path: cumulative }
    }),
  ]
})
const autoDisplayPath = ref('')
watch(
  () => [safeValue.value.storage_node_id, safeValue.value.path, props.displayLabel] as const,
  async ([nid, p, explicit]) => {
    autoDisplayPath.value = ''
    if (explicit || !nid || !p || p === '/') return
    const cached = readablePath(p, nid)
    if (cached !== p) { autoDisplayPath.value = cached; return }
    const node = storageNodes.value.find(n => n.id === nid)
    if (node && !isCloudProvider(node.providerType)) return
    const looksNumericCloud = /^\/[0-9]{6,}(\/[0-9]{6,})*$/.test(p)
    if (!node && !looksNumericCloud) return
    try {
      const resolved = await resolveDirectoryDisplayPath(nid, p)
      if (safeValue.value.storage_node_id === nid && safeValue.value.path === p && resolved) {
        autoDisplayPath.value = resolved
      }
    } catch { /* fallback to existing display */ }
  },
  { immediate: true },
)
const effectiveDisplayPath = computed(() =>
  editingPath.value ? safeValue.value.path : (props.displayLabel || autoDisplayPath.value || resolvedPath.value),
)
const rootItems = ref<TreeItem[]>([]), expandedPaths = ref(new Set<string>())
const showHidden = ref(false)
const visibleRootItems = computed(() => rootItems.value.filter(item => showHidden.value || !item.hidden))
const browsePath = ref('/')
const directoryName = computed(() => browseDisplayPath.value.replace(/\/+$/, '').split('/').pop() || t('organizer.root'))
let sequence = 0
let manualSequence = 0
let pathTimer: ReturnType<typeof setTimeout> | undefined
let deferredPath: string | undefined
const manualPathError = ref('')
const locating = ref(false)
/** 手输路径尚在防抖等待校验：这段空窗里「选择此目录」必须按下不误选旧位置。 */
const pathPending = ref(false)
function cancelLocation() {
  ++manualSequence
  clearTimeout(pathTimer)
  deferredPath=undefined
  locating.value=false
  pathPending.value=false
}
const nodeSelectItems = computed(() => storageNodes.value.map(n => ({
  title: n.name,
  value: n.id,
  providerType: n.providerType,
  providerLabel: storageProviderLabel(n.providerType, t),
  isReadonly: n.isReadonly,
  isMaintaining: n.isMaintaining,
})))
function filterNodeItem(_val: string, query: string, item?: { raw?: { title?: string; providerLabel?: string } }) {
  const q = query.trim().toLowerCase()
  if (!q) return true
  return (item?.raw?.title ?? '').toLowerCase().includes(q)
    || (item?.raw?.providerLabel ?? '').toLowerCase().includes(q)
}
const pillRefs = ref<HTMLButtonElement[]>([])
function onNodePillKeydown(event: KeyboardEvent, index: number) {
  const count = storageNodes.value.length
  if (count <= 1) return
  let nextIndex = -1
  if (event.key === 'ArrowRight' || event.key === 'ArrowDown') nextIndex = (index + 1) % count
  else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') nextIndex = (index - 1 + count) % count
  else if (event.key === 'Home') nextIndex = 0
  else if (event.key === 'End') nextIndex = count - 1
  if (nextIndex < 0) return
  event.preventDefault()
  const target = storageNodes.value[nextIndex]
  if (target) {
    void onNodePillClick(target.id)
    void nextTick(() => pillRefs.value[nextIndex]?.focus())
  }
}
function finishLoading(request: number) {
  if (request !== sequence) return
  loading.value = false
  if (deferredPath && menuOpen.value) {
    const nextPath = deferredPath
    deferredPath = undefined
    void locateTypedDirectory(nextPath)
  }
}
async function readDirectory(path: string, id: string): Promise<TreeItem[]> {
  const {data,breadcrumbs} = await browseStorageNode(id, path)
  for(const crumb of breadcrumbs)pathNames.value[id+':'+crumb.path]=crumb.name
  return data.filter(e => props.selectableType !== 'directory' || e.is_dir)
    .map(e => ({name: e.name, hidden: e.hidden === true || e.name.startsWith('.'), is_dir: e.is_dir, path: e.path, children: [], loaded: false, loading: false}))
}
/**
 * 浏览起点（B08）：显式路径 > 本节点有效记忆 > 节点默认根目录。
 * 记忆只决定从哪开始看，不会写进已选值——用户仍需自己选定，避免把上次路径当成这次的位置。
 */
function startPathFor(nodeId: string): string {
  if (props.selectableType !== 'directory') return '/'
  const explicit = safeValue.value.storage_node_id === nodeId ? safeValue.value.path : ''
  return resolveStartDirectory(explicit, readStartDirectory(nodeId))
}
/** 点击节点：切到别的节点才重置已选路径；点当前节点＝按当前目录重试读取。 */
function onNodePillClick(id: string) {
  if (!id) return
  void selectStorageNode(id, id !== safeValue.value.storage_node_id)
}
async function selectStorageNode(id: string, clearPath = true) {
  if (clearPath && id === selectedNodeId.value && !error.value) return
  cancelLocation(); manualPathError.value=''
  const request = ++sequence
  const node = storageNodes.value.find(n => n.id === id)
  selectedNodeId.value = node?.id || ''; selectedNodeName.value = node?.name || ''
  rootItems.value = []; expandedPaths.value = new Set(); error.value = ''
  if (!node) { loading.value = false; return }
  if (clearPath) emit('update:modelValue', {storage_node_id: id, path: ''})
  loading.value = true
  try {
    // Directory-only pickers open at the bound location, else the remembered one, else the node root.
    const path = startPathFor(id)
    browsePath.value=path
    let entries: TreeItem[]
    try { entries = await readDirectory(path, id) }
    catch (failure) {
      if(path === '/' || request !== sequence) throw failure
      // 记忆读不出来：忘掉它并退回根目录，别每次打开都落回同一个坏位置。
      // 起点来自已选值时不清记忆——那是用户当前的选择，重试仍从这里开始。
      const explicit = safeValue.value.storage_node_id === id ? safeValue.value.path : ''
      if (path !== explicit) forgetStartDirectory(id, path)
      entries = await readDirectory('/',id)
      if(request === sequence){browsePath.value='/';manualPathError.value=t('directoryPicker.pathNotFound')}
    }
    if (request !== sequence) return
    rootItems.value = entries
  } catch (e: unknown) {
    if (request === sequence) error.value = extractApiError(e, t('organizer.browseFailed')).message
  } finally {
    finishLoading(request)
  }
}
async function onMenuOpen(open: boolean) {
  if (!open) { ++sequence; cancelLocation(); loading.value=false; return }
  if (props.disabled) return
  syncMenuWidth()
  const request = ++sequence; loading.value = true; error.value = ''
  try {
    const {data} = await getStorageNodes()
    if (request !== sequence) return
    allStorageNodes.value = data
    const requested = props.nodeId || safeValue.value.storage_node_id
    // Do not silently choose another connection when the saved one no longer exists.
    await selectStorageNode(requested || storageNodes.value[0]?.id || '', false)
    if (requested && !storageNodes.value.some(n => n.id === requested)) error.value = t('organizer.noStorage')
    if(!requested && selectedNodeId.value && safeValue.value.path.trim() && props.selectableType==='directory') {
      const path=safeValue.value.path
      emit('update:modelValue',{storage_node_id:selectedNodeId.value,path})
      await locateTypedDirectory(path)
    }
    if (safeValue.value.path && props.selectableType !== 'directory') await expandToPath(safeValue.value.path)
  } catch (e: unknown) {
    if (request === sequence) {error.value = extractApiError(e, t('organizer.storageReadFailed')).message; loading.value = false}
  }
}
async function toggleExpand(item: TreeItem) {
  if (!item.is_dir) return
  if (expandedPaths.value.has(item.path)) {expandedPaths.value.delete(item.path); expandedPaths.value = new Set(expandedPaths.value); return}
  if (!item.loaded) {
    const request=sequence, node=selectedNodeId.value
    item.loading = true; error.value = ''
    try {
      const children = await readDirectory(item.path, node)
      if (request !== sequence) return
      item.children = children; item.loaded = true
    } catch (e: unknown) {
      if(request === sequence) error.value=extractApiError(e, t('organizer.browseFailed')).message
      return
    } finally {item.loading=false}
  }
  expandedPaths.value.add(item.path); expandedPaths.value=new Set(expandedPaths.value)
}
function selectItem(item: TreeItem) {
  if (props.disabled || (props.selectableType === 'file' && item.is_dir) || (props.selectableType === 'directory' && !item.is_dir)) return
  cancelLocation()
  pathNames.value[selectedNodeId.value+':'+item.path]=item.name
  // 只记目录：下次打开从这次选定的目录继续，但值仍要用户自己确认。
  if (item.is_dir) rememberStartDirectory(selectedNodeId.value, item.path)
  editingPath.value=false;emit('update:modelValue', {storage_node_id: selectedNodeId.value, path: item.path});emit('selectedLabel',readablePath(item.path,selectedNodeId.value));menuOpen.value=false
}
function selectRoot() {
  if (!selectedNodeId.value || props.selectableType === 'file' || loading.value || error.value) return
  selectItem({name:directoryName.value, path:browsePath.value, is_dir:true, children:[], loaded:true, loading:false})
}
async function navigateDirectory(path: string) {
  if (!selectedNodeId.value || loading.value) return
  cancelLocation();manualPathError.value=''
  const request=++sequence, id=selectedNodeId.value
  loading.value=true;error.value='';rootItems.value=[];expandedPaths.value=new Set()
  browsePath.value=path
  try {
    const entries=await readDirectory(path,id)
    if(request===sequence && !deferredPath)rootItems.value=entries
  } catch(e:unknown) {
    if(request===sequence && !deferredPath)error.value=extractApiError(e,t('organizer.browseFailed')).message
  } finally { finishLoading(request) }
}
const parentPath=computed(()=>{
  const path=browsePath.value.replace(/\/+$/,'')
  return path.substring(0,path.lastIndexOf('/')) || '/'
})
function onManualInput(path: string) {
  editingPath.value=true
  emit('update:modelValue', {storage_node_id: props.nodeId || safeValue.value.storage_node_id || selectedNodeId.value, path})
  emit('selectedLabel',path)
  cancelLocation();manualPathError.value=''
  if(!menuOpen.value || props.selectableType!=='directory' || !path.trim())return
  pathPending.value=true
  pathTimer=setTimeout(()=>{pathPending.value=false;void locateTypedDirectory(path)},350)
}
function openBrowser(event: MouseEvent, activate: (event: MouseEvent) => void) {
  if(!props.disabled && !menuOpen.value)activate(event)
}
async function locateTypedDirectory(path: string) {
  const id=selectedNodeId.value, request=++manualSequence, browsing=sequence
  if(!menuOpen.value || props.disabled)return
  if(!id || loading.value){deferredPath=path;pathPending.value=true;return}
  locating.value=true
  try {
    const entries=await readDirectory(path,id)
    if(request!==manualSequence || browsing!==sequence || !menuOpen.value)return
    browsePath.value=path;rootItems.value=entries;expandedPaths.value=new Set();error.value=''
  } catch {
    if(request===manualSequence && browsing===sequence && menuOpen.value)manualPathError.value=t('directoryPicker.pathNotFound')
  } finally {if(request===manualSequence){locating.value=false;pathPending.value=false}}
}
async function expandToPath(path: string) {
  if (!path || path === '/' || !selectedNodeId.value) return
  const request=sequence
  const parts=path.split('/').filter(Boolean), prefix=path.startsWith('/')?'/':''
  let items=rootItems.value
  for(let i=0;i<parts.length;i++) {
    const current=prefix+parts.slice(0,i+1).join('/')
    const item=items.find(e=>e.path===current)
    if(!item || !item.is_dir)break
    if(!item.loaded)await toggleExpand(item)
    if(request!==sequence)return
    expandedPaths.value.add(item.path); items=item.children
  }
  expandedPaths.value=new Set(expandedPaths.value)
  await nextTick()
  if(request!==sequence)return
  Array.from(document.querySelectorAll<HTMLElement>('.browser-panel [data-path]'))
    .find(e=>e.dataset.path===path)?.scrollIntoView({block:'nearest'})
}
/** 快选：点击即成值并收起菜单——与树上选目录同一 emit 契约，调用方无需感知两套来源。 */
function chooseQuickPick(pick: QuickPick) {
  cancelLocation()
  editingPath.value=false; manualPathError.value=''
  rememberStartDirectory(pick.nodeId, pick.path)
  emit('update:modelValue', {storage_node_id: pick.nodeId, path: pick.path})
  emit('selectedLabel', pick.displayPath)
  menuOpen.value=false
}
const quickPickGroups = computed(() => {
  const groups: {label?: string; items: QuickPick[]}[] = []
  for (const pick of props.quickPicks ?? []) {
    const last = groups[groups.length - 1]
    if (last && last.label === pick.group) last.items.push(pick)
    else groups.push({label: pick.group, items: [pick]})
  }
  return groups
})
// 「新建文件夹」仅非云盘直连存储（LOCAL/WEBDAV）：云盘插件未接入建目录 API，按钮如实隐藏、不装能。
const canCreateDirectory = computed(() => {
  const node = storageNodes.value.find(n => n.id === selectedNodeId.value)
  return !!node && !isCloudStorageNode(node)
})
const newFolderMode = ref(false), newFolderName = ref(''), creatingFolder = ref(false), newFolderError = ref('')
/** 显式建目录后即进入并选中（创建即选它，与写入时的自动建目录解耦）；失败如实展示错误、位置不动。 */
async function createNewFolder() {
  const name = newFolderName.value.trim()
  if (!name || !selectedNodeId.value || creatingFolder.value) return
  creatingFolder.value = true; newFolderError.value = ''
  try {
    const parent = browsePath.value === '/' ? '' : browsePath.value.replace(/\/+$/, '')
    const { data } = await createStorageDirectory(selectedNodeId.value, `${parent}/${name}`)
    const entries = await readDirectory(data.path, selectedNodeId.value)
    newFolderMode.value = false; newFolderName.value = ''
    rootItems.value = entries; expandedPaths.value = new Set(); browsePath.value = data.path
    selectItem({name, path: data.path, is_dir: true, children: [], loaded: true, loading: false})
  } catch (e: unknown) {
    newFolderError.value = extractApiError(e, t('directoryPicker.newFolderFailed')).message
  } finally { creatingFolder.value = false }
}

watch(() => props.nodeId, (nextNodeId) => {
  ++sequence;cancelLocation();menuOpen.value=false;rootItems.value=[]
  selectedNodeId.value = nextNodeId || ''
  selectedNodeName.value = allStorageNodes.value.find(n => n.id === selectedNodeId.value)?.name || ''
})
onBeforeUnmount(() => {++sequence;cancelLocation()})
</script>

<template>
  <div ref="selectorElement" class="storage-path-selector" data-testid="storage-path-selector">
  <v-menu
    v-model="menuOpen"
    :close-on-content-click="false"
    location="bottom start"
    :target="selectorElement"
    offset="0 4"
    :min-width="0"
    :width="menuWidth"
    max-width="calc(100vw - 32px)"
    @update:model-value="onMenuOpen"
  >
    <template #activator="{ props: menuProps }">
      <v-text-field
        v-bind="{...menuProps, onClick: (event: MouseEvent) => openBrowser(event,menuProps.onClick)}"
        :model-value="effectiveDisplayPath"
        :title="effectiveDisplayPath"
        :readonly="!editingPath&&resolvedPath!==safeValue.path"
        @blur="editingPath=false"
        :disabled="disabled"
        :label="label"
        :placeholder="placeholder"
        hide-details
        @update:model-value="onManualInput"
      >
        <template v-if="boundNode" #prepend-inner>
          <span class="sps-node-tag" :title="`${boundNode.name} · ${storageProviderLabel(boundNode.providerType, t)}`">
            <v-icon :icon="storageProviderIcon(boundNode.providerType)" size="15" />
            <span class="sps-node-tag-name">{{ boundNode.name }}</span>
          </span>
        </template>
        <template #append-inner>
          <v-btn v-if="resolvedPath!==safeValue.path" icon="mdi-pencil-outline" size="x-small" variant="text" :aria-label="t('fileManagerLayout.editPath')" :disabled="disabled" @click.stop="editingPath=!editingPath"/>
          <v-btn
            @click.stop="openBrowser($event,menuProps.onClick)"
            icon="mdi-folder-open-outline"
            size="x-small"
            variant="text"
            :aria-label="t('organizer.browse')"
            :disabled="disabled"
            class="folder-trigger"
          />
        </template>
      </v-text-field>
    </template>

    <v-card class="browser-panel" rounded="lg" elevation="6">
      <template v-if="quickPickGroups.length">
        <div class="pa-2 pt-3 border-b" data-testid="directory-picker-quick-picks">
          <template v-for="(group, groupIndex) in quickPickGroups" :key="groupIndex">
            <div v-if="group.label" class="text-caption text-medium-emphasis px-2 mb-1">{{ group.label }}</div>
            <v-list density="compact" class="quick-pick-list">
              <v-list-item v-for="pick in group.items" :key="pick.nodeId + pick.path" rounded="md" @click="chooseQuickPick(pick)">
                <template #prepend><v-icon :icon="pick.icon ?? 'mdi-folder-outline'" size="18"/></template>
                <v-list-item-title>{{ pick.title }}</v-list-item-title>
                <v-list-item-subtitle v-if="pick.subtitle">{{ pick.subtitle }}</v-list-item-subtitle>
              </v-list-item>
            </v-list>
          </template>
        </div>
      </template>
      <div class="sps-nodes-section border-b">
        <div class="sps-section-head">
          <span class="text-caption text-medium-emphasis">{{ t('settings.storage') }}</span>
          <span v-if="storageNodes.length > 6" class="text-caption text-medium-emphasis">共 {{ storageNodes.length }} 个节点 · 支持搜索</span>
        </div>
        <div v-if="!nodeId && storageNodes.length > 0 && storageNodes.length <= 6" class="sps-node-pills" role="radiogroup" :aria-label="t('settings.storage')">
          <button
            v-for="(n, idx) in storageNodes"
            :key="n.id"
            :ref="el => { if (el) pillRefs[idx] = el as HTMLButtonElement }"
            type="button"
            role="radio"
            class="sps-node-pill"
            :class="{ active: n.id === selectedNodeId }"
            :aria-checked="n.id === selectedNodeId"
            :tabindex="n.id === selectedNodeId || (!selectedNodeId && idx === 0) ? 0 : -1"
            @click="onNodePillClick(n.id)"
            @keydown="onNodePillKeydown($event, idx)"
          >
            <v-icon :icon="storageProviderIcon(n.providerType)" size="15" />
            <span class="sps-node-pill-name">{{ n.name }}</span>
            <span v-if="providerSubLabel(n)" class="sps-node-pill-type">{{ providerSubLabel(n) }}</span>
            <span v-if="storageNodeAvailability(n, t)" class="sps-node-pill-state" :class="storageNodeAvailability(n, t)!.color">
              {{ storageNodeAvailability(n, t)!.text }}
            </span>
          </button>
        </div>
        <v-autocomplete
          v-else
          :model-value="selectedNodeId"
          :items="nodeSelectItems"
          :custom-filter="filterNodeItem"
          :placeholder="storageNodes.length > 6 ? '输入节点名称或类型快速筛选…' : undefined"
          density="compact"
          :disabled="!!nodeId"
          hide-details
          @update:model-value="onNodePillClick($event)"
        >
          <template #selection="{ item }">
            <span class="d-inline-flex align-center ga-1 text-truncate">
              <v-icon :icon="storageProviderIcon(item.raw.providerType)" size="15" />
              <span>{{ item.title }}</span>
              <span v-if="providerSubLabel({ name: item.title, providerType: item.raw.providerType })" class="sps-node-pill-type">
                {{ providerSubLabel({ name: item.title, providerType: item.raw.providerType }) }}
              </span>
              <span v-if="storageNodeAvailability(item.raw, t)" class="sps-node-pill-state" :class="storageNodeAvailability(item.raw, t)!.color">
                {{ storageNodeAvailability(item.raw, t)!.text }}
              </span>
            </span>
          </template>
          <template #item="{ props: itemProps, item }">
            <v-list-item v-bind="itemProps" :title="item.title">
              <template #prepend><v-icon :icon="storageProviderIcon(item.raw.providerType)" size="16" /></template>
              <template v-if="providerSubLabel({ name: item.title, providerType: item.raw.providerType })" #subtitle>
                {{ providerSubLabel({ name: item.title, providerType: item.raw.providerType }) }}
              </template>
              <template v-if="storageNodeAvailability(item.raw, t)" #append>
                <span class="sps-node-pill-state" :class="storageNodeAvailability(item.raw, t)!.color">
                  {{ storageNodeAvailability(item.raw, t)!.text }}
                </span>
              </template>
            </v-list-item>
          </template>
        </v-autocomplete>
      </div>

      <div class="sps-crumbs-bar border-b">
        <v-icon size="16" color="primary" icon="mdi-folder-outline" class="flex-shrink-0" />
        <div class="sps-crumbs" :title="browseDisplayPath">
          <template v-for="(crumb, idx) in browseBreadcrumbs" :key="crumb.path">
            <span v-if="idx > 0 && !(idx === 1 && browseBreadcrumbs[0]?.name === '/')" class="sps-crumb-sep">/</span>
            <button
              type="button"
              class="sps-crumb"
              :class="{ current: idx === browseBreadcrumbs.length - 1 }"
              :disabled="loading || idx === browseBreadcrumbs.length - 1"
              @click="navigateDirectory(crumb.path)"
            >{{ crumb.name }}</button>
          </template>
        </div>
        <v-btn
          v-if="selectableType === 'directory' && browsePath !== '/'"
          icon="mdi-arrow-up"
          size="x-small"
          variant="text"
          :disabled="loading"
          :title="t('directoryPicker.parent')"
          :aria-label="t('directoryPicker.parent')"
          @click="navigateDirectory(parentPath)"
        />
      </div>

      <v-checkbox v-model="showHidden" :label="t('directoryPicker.showHidden')" density="compact" hide-details class="browser-hidden-toggle px-3"/>
      <v-progress-linear v-if="loading || locating" indeterminate />
      <div v-if="manualPathError" class="px-3 py-2 text-caption" role="status">{{ manualPathError }}</div>
      <v-alert v-if="error" type="error" variant="tonal" class="ma-3">{{ error }}<v-btn variant="text" @click="onMenuOpen(true)">{{ t('common.refresh') }}</v-btn></v-alert>
      <div class="browser-tree">
        <template v-if="visibleRootItems.length">
          <TreeItemRow
            v-for="item in visibleRootItems"
            :key="item.path"
            :item="item"
            :depth="0"
            :expanded-paths="expandedPaths"
            :selected-path="safeValue.path"
            :selected-node-id="safeValue.storage_node_id"
            :selectable-type="selectableType"
            :show-hidden="showHidden"
            :handle-toggle="toggleExpand"
            :handle-select="selectItem"
          />
        </template>
        <div v-else class="pa-5 text-center">
          <span class="text-caption text-disabled">{{ loading ? t('common.loading') : t('organizer.noSubdirectories') }}</span>
        </div>
      </div>
      <div v-if="newFolderError" class="px-3 pb-1 text-caption" role="status">{{ newFolderError }}</div>
      <div v-if="selectableType !== 'file'" class="browser-footer">
        <template v-if="allowCreateDirectory && canCreateDirectory">
          <div v-if="!newFolderMode" class="browser-footer-create">
            <v-btn size="small" variant="text" prepend-icon="mdi-folder-plus" data-testid="directory-picker-new-folder"
                   @click="newFolderMode = true; newFolderError = ''">{{ t('directoryPicker.newFolder') }}</v-btn>
          </div>
          <div v-else class="browser-new-folder">
            <v-text-field v-model="newFolderName" density="compact" hide-details
                          :placeholder="t('directoryPicker.newFolderName')" style="max-width: 200px"
                          data-testid="directory-picker-new-folder-input" @keydown.enter.prevent="createNewFolder"/>
            <v-btn size="small" color="primary" :loading="creatingFolder" @click="createNewFolder">{{ t('directoryPicker.createAndSelect') }}</v-btn>
            <v-btn size="small" variant="text" @click="newFolderMode = false; newFolderError = ''">{{ t('common.cancel') }}</v-btn>
          </div>
          <v-spacer/>
        </template>
        <v-btn class="choose-directory" color="primary" variant="flat" size="small" :disabled="loading || locating || pathPending || !!error || !selectedNodeId" @click="selectRoot">{{ t('organizer.chooseCurrent') }}</v-btn>
      </div>
    </v-card>
  </v-menu>
  </div>
</template>


<script lang="ts">
import { defineComponent, h, type PropType, type VNode } from 'vue'

export interface StoragePathValue {
  storage_node_id: string
  path: string
}

/** 快选项（2026-11-21 融合版）：菜单顶部的常驻目标（资源库目录/最近自定义位置），点击即成值。 */
export interface QuickPick {
  /** 分组小标题；相邻同 group 项归入同一组。 */
  group?: string
  title: string
  subtitle?: string
  icon?: string
  nodeId: string
  path: string
  displayPath: string
}

export interface TreeItem {
  hidden?: boolean
  name: string
  is_dir: boolean
  path: string
  children: TreeItem[]
  loaded: boolean
  loading: boolean
}

export const TreeItemRow = defineComponent({
  name: 'TreeItemRow',
  props: {
    item: { type: Object as PropType<TreeItem>, required: true },
    depth: { type: Number, default: 0 },
    expandedPaths: { type: Object as PropType<Set<string>>, required: true },
    selectedPath: String,
    selectedNodeId: String,
    selectableType: String as PropType<'file' | 'directory' | 'both'>,
    showHidden: { type: Boolean, default: false },
    handleToggle: Function as PropType<(item: TreeItem) => void>,
    handleSelect: Function as PropType<(item: TreeItem) => void>,
  },
  setup(props) {
    const { t } = useI18n()
    const indent = props.depth * 16 + 12
    return () => {
      const item = props.item
      const children: VNode[] = []
      const isExpanded = props.expandedPaths.has(item.path)
      const isActive = props.selectedPath === item.path
      const canSelect = props.selectableType === 'both'
        || (props.selectableType === 'file' && !item.is_dir)
        || (props.selectableType === 'directory' && item.is_dir)

      // Render children if expanded
      if (item.is_dir && isExpanded && item.children.length > 0) {
        for (const child of item.children.filter(child=>props.showHidden||!child.hidden)) {
          children.push(h(TreeItemRow, {
            key: child.path,
            item: child,
            depth: props.depth + 1,
            expandedPaths: props.expandedPaths,
            selectedPath: props.selectedPath,
            selectedNodeId: props.selectedNodeId,
            selectableType: props.selectableType,
            showHidden: props.showHidden,
            handleToggle: props.handleToggle,
            handleSelect: props.handleSelect,
          }))
        }
      }

      return h('div', {}, [
        h('div', {
          'data-path': item.path,
          class: ['tree-row', { active: isActive, selectable: canSelect }],
          style: { paddingLeft: indent + 'px' },
          onClick: (e: Event) => { if (canSelect) { e.stopPropagation(); props.handleSelect?.(item) } },
        }, [
          item.is_dir ? h('button', {
            type: 'button',
            class: 'tree-chevron',
            'aria-label': `${isExpanded ? t('taskDetail.collapse') : t('taskDetail.expandAll')} ${item.name}`,
            'aria-expanded': isExpanded,
            disabled: item.loading,
            onKeydown: (e: KeyboardEvent) => { if(e.key==='Enter'||e.key===' ')e.stopPropagation() },
            onClick: (e: Event) => { e.stopPropagation(); props.handleToggle?.(item) },
          }, [
            h('span', { class: ['mdi', item.loading ? 'mdi-loading mdi-spin' : isExpanded ? 'mdi-chevron-down' : 'mdi-chevron-right'] }),
          ]) : h('span', { class:'chevron-blank' }),
          h('span', { class: ['tree-icon mdi', item.is_dir ? 'mdi-folder-outline' : 'mdi-file-outline'] }),
          h('button', {
            type: 'button',
            class: 'tree-name',
            disabled: !canSelect,
            title: item.name,
            onKeydown: (e: KeyboardEvent) => { if(e.key==='Enter'||e.key===' ')e.stopPropagation() },
            onClick: (e: Event) => { e.stopPropagation(); props.handleSelect?.(item) },
          }, item.name),
        ]),
        ...children,
      ])
    }
  },
})

</script>

<style>
/* Tree rows (unscoped since they're in v-menu teleported) */
.browser-new-folder { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.browser-panel .tree-row {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 12px;
  cursor: default;
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface));
  transition: background 0.1s;
}
.browser-panel .tree-row:hover {
  background: rgba(var(--v-theme-on-surface), 0.05);
}
.browser-panel .tree-row.active {
  background: rgba(var(--v-theme-primary), 0.12);
}
.browser-panel .tree-row.selectable .tree-name {
  cursor: pointer;
}
.browser-panel .tree-row.selectable .tree-name:hover {
  color: rgb(var(--v-theme-primary));
}

.browser-panel .tree-chevron {
  border:0;background:none;padding:0;
  width: 22px;
  text-align: center;
  cursor: pointer;
  user-select: none;
  flex-shrink: 0;
  font-size: 20px;
  line-height: 1;
  color: rgb(var(--v-theme-secondary));
}
.browser-panel .chevron-blank {
  display: inline-block;
  width: 11px;
}
.browser-panel .tree-icon {
  font-size: 13px;
  flex-shrink: 0;
}
.browser-panel .tree-name {
  border:0;background:none;padding:0;color:inherit;font:inherit;text-align:left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>

<style scoped>
.folder-trigger {
  cursor: pointer;
  color: rgb(var(--v-theme-secondary));
  transition: color 0.15s;
}
.folder-trigger:hover {
  color: rgb(var(--v-theme-primary));
}

.browser-panel {
  width: 100%;
  max-height: min(460px, 70vh);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid rgb(var(--v-theme-border-color));
}

.sps-node-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  margin-right: 4px;
  border-radius: 6px;
  background: rgba(var(--v-theme-on-surface), 0.06);
  color: rgb(var(--v-theme-on-surface-variant));
  font-size: 12px;
  max-width: 120px;
  flex-shrink: 0;
}
.sps-node-tag-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.sps-nodes-section { padding: 10px 12px; }
.sps-section-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.sps-node-pills { display: flex; flex-wrap: wrap; gap: 6px; max-height: 92px; overflow-y: auto; }
.sps-node-pill {
  display: inline-flex; align-items: center; gap: 5px;
  padding: 5px 10px; border-radius: 8px;
  border: 1px solid rgb(var(--v-theme-border-color));
  background: transparent; color: rgb(var(--v-theme-on-surface));
  font-size: 12px; cursor: pointer; transition: border-color .12s, background .12s;
  max-width: 100%;
}
.sps-node-pill:hover { background: rgba(var(--v-theme-on-surface), 0.04); }
.sps-node-pill.active {
  border-color: rgb(var(--v-theme-primary));
  background: rgba(var(--v-theme-primary), 0.1);
  color: rgb(var(--v-theme-primary));
  font-weight: 500;
}
.sps-node-pill-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 140px; }
.sps-node-pill-type { font-size: 11px; opacity: 0.72; }
.sps-node-pill-state { font-size: 10px; padding: 1px 5px; border-radius: 4px; }
.sps-node-pill-state.warning { background: rgba(var(--v-theme-warning), 0.16); color: rgb(var(--v-theme-warning)); }
.sps-node-pill-state.error { background: rgba(var(--v-theme-error), 0.16); color: rgb(var(--v-theme-error)); }

.sps-crumbs-bar {
  display: flex; align-items: center; gap: 6px;
  padding: 8px 12px; background: rgba(var(--v-theme-on-surface), 0.02);
  min-height: 38px;
}
.sps-crumbs {
  display: flex; align-items: center; gap: 2px; flex: 1; min-width: 0;
  overflow-x: auto; scrollbar-width: none; font-size: 12.5px;
}
.sps-crumbs::-webkit-scrollbar { display: none; }
.sps-crumb {
  border: 0; background: none; padding: 2px 4px; border-radius: 4px;
  color: rgb(var(--v-theme-on-surface-variant)); cursor: pointer; white-space: nowrap;
}
.sps-crumb:hover:not(:disabled) { background: rgba(var(--v-theme-on-surface), 0.06); color: rgb(var(--v-theme-on-surface)); }
.sps-crumb.current { color: rgb(var(--v-theme-on-surface)); font-weight: 600; cursor: default; }
.sps-crumb-sep { color: rgb(var(--v-theme-on-surface-variant)); opacity: 0.5; font-size: 11px; }

.border-b {
  border-bottom: 1px solid rgba(var(--v-border-color),var(--v-border-opacity));
}
.browser-location { display:flex;align-items:center;gap:8px;min-width:0; }
.browser-directory-name { font-size:.875rem;overflow:hidden;text-overflow:ellipsis;white-space:nowrap; }
.browser-current-path { display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin:4px 0 8px;text-align:left; }
.browser-footer { display:flex;flex-wrap:wrap;gap:6px;justify-content:flex-end;padding:10px 12px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));flex-shrink:0; }
.browser-hidden-toggle{flex:0 0 auto;font-size:12px;border-bottom:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}
.choose-directory { text-transform:none;letter-spacing:normal; }
.browser-panel button:focus-visible { outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px; }

.browser-tree {
  flex: 1;
  overflow-y: auto;
  padding: 4px 0;
}
</style>
