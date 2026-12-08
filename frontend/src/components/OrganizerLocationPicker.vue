<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useDisplay } from 'vuetify'
import { useI18n } from 'vue-i18n'
import { browseStorageNode, createStorageDirectory } from '../api/endpoints'
import type { BrowseEntry, StorageNode, StorageBreadcrumb } from '../api/types'
import { extractApiError } from '../utils/apiError'
import { storageProviderIcon, storageProviderLabel, isCloudStorageNode, storageNodeAvailability } from '../utils/storageNodes'

/**
 * 「保存到」二级完整浏览器（2026-11-21 六续定案·方案 A）：承载全部重交互——跨节点浏览、
 * 常驻直输路径框（面包屑下方，回车即校验；云盘可输名称路径——后端逐段先 ID 后名字解析，错路径如实拦下不静默建目录）、
 * 全节点通用的新建文件夹（云端未接建目录 API 时如实回显服务端 501，不静默假装成功）。
 * 桌面 880px 弹框：左轨 235px＝「快捷直达（点库即选即关）」＋「按存储节点浏览」；
 * 移动端 92vh 全屏单栏：节点改顶部横向胶囊，底部固定路径摘要与确认按钮。
 * 全链路只展示可读名称，内部始终传 {nodeId, path}；云盘数字 ID 不上屏。
 */
export interface OrganizerLocation { nodeId: string; path: string; displayPath: string }
export interface BrowserLibraryPick { id: string; name: string; nodeId: string; path: string; displayPath: string; icon: string }
const props = defineProps<{ open: boolean; nodes: StorageNode[]; initial?: { nodeId: string; path: string }; libraries: BrowserLibraryPick[] }>()
const emit = defineEmits<{ 'update:open': [boolean]; select: [OrganizerLocation]; selectLibrary: [BrowserLibraryPick]; back: [] }>()
const { t } = useI18n()
const { width } = useDisplay()
const isMobile = computed(() => width.value < 600)

const nodeId = ref(''), path = ref('/')
const directories = ref<BrowseEntry[]>([]), breadcrumbs = ref<StorageBreadcrumb[]>([])
const loading = ref(false), error = ref('')
const pathInput = ref(''), pathError = ref('')
/** 统一地址条：输入框常驻，未聚焦时盖面包屑浮层（点击穿透即聚焦）；Esc/失焦退回浮层态。 */
const barFocused = ref(false)
const barInputEl = ref<HTMLInputElement | null>(null)
/** 同名目录歧义（115/夸克允许同目录同名文件夹）：上级目录列出的同名候选，点选按 ID 直达。 */
const ambiguity = ref<{ parentPath: string; leaf: string; candidates: BrowseEntry[] } | null>(null)
/** 前端已知 (路径→名称)：点选列表项/新建文件夹时记下真实名称。旧版云盘 jar 浏览不回面包屑时兜底展示，ID 不裸奔。 */
const knownNames = ref<Record<string, string>>({})
const newFolderMode = ref(false), newFolderName = ref(''), creatingFolder = ref(false)
let seq = 0

const node = computed(() => props.nodes.find(n => n.id === nodeId.value))
const cloudNode = computed(() => isCloudStorageNode(node.value))
const nodeIcon = (n?: StorageNode) => storageProviderIcon(n)
/** 展示名段：云端优先用浏览接口带回的名称链；无面包屑（旧版云盘 jar）用已知名称/手输原文兜底，ID 不裸奔。 */
const displaySegments = computed(() => {
  if (breadcrumbs.value.length) return breadcrumbs.value.map(c => c.name)
  const segments = path.value.split('/').filter(Boolean)
  let cumulative = ''
  return segments.map(segment => { cumulative += '/' + segment; return knownNames.value[cumulative] ?? segment })
})
/** 展示面包屑：根就叫 '/'（用户定案：不搞「连接根目录」文案），其余按展示名段逐级可点。 */
const displayCrumbs = computed<StorageBreadcrumb[]>(() => {
  if (breadcrumbs.value.length) return breadcrumbs.value
  const segments = path.value.split('/').filter(Boolean)
  let cumulative = ''
  return [{ name: '/', path: '/' }, ...segments.map(segment => {
    cumulative += '/' + segment
    return { name: knownNames.value[cumulative] ?? segment, path: cumulative }
  })]
})
/** 提交附带的可读路径：云端是名称链（数字 ID 不外泄），LOCAL/WEBDAV 就是路径原文。 */
const displayPath = computed(() => cloudNode.value
  ? '/' + displaySegments.value.filter(Boolean).join('/').replace(/^\/+/, '')
  : path.value)
const activeLibrary = computed(() => props.libraries.find(l => l.nodeId === nodeId.value && l.path === path.value))

watch(() => props.open, open => { if (open) initialize() })
function initialize() {
  const initialNode = props.initial?.nodeId && props.nodes.some(n => n.id === props.initial!.nodeId)
    ? props.initial!.nodeId : props.nodes[0]?.id ?? ''
  nodeId.value = initialNode
  path.value = initialNode && props.initial?.nodeId === initialNode && props.initial.path ? props.initial.path : '/'
  newFolderMode.value = false; pathError.value = ''; ambiguity.value = null
  knownNames.value = {}
  seedLibraryNames()
  if (initialNode) void browse(path.value)
}
/** 无面包屑云盘的名称预置：库的 contentDisplayPath 是存好的可读链，按叶对齐映射到 ID 段（display 段数≥path 段数才可信）。 */
function seedLibraryNames() {
  for (const lib of props.libraries) {
    if (!lib.displayPath || lib.displayPath === lib.path) continue
    const pathSegs = lib.path.split('/').filter(Boolean)
    const nameSegs = lib.displayPath.split('/').filter(Boolean)
    if (!pathSegs.length || nameSegs.length < pathSegs.length) continue
    let cumulative = ''
    for (let i = 0; i < pathSegs.length; i++) {
      cumulative += '/' + pathSegs[i]
      knownNames.value = { ...knownNames.value, [cumulative]: nameSegs[i + nameSegs.length - pathSegs.length]! }
    }
  }
}
function changeNode(id: string) {
  if (id === nodeId.value) return
  nodeId.value = id; path.value = '/'; pathError.value = ''; newFolderMode.value = false; ambiguity.value = null; knownNames.value = {}
  seedLibraryNames()
  void browse('/')
}
/** 加载目录；返回是否成功——失败时保持原位置，供直输框校验复用。knownName＝点击进入的列表项真实名称，用于无面包屑云盘的可读展示。 */
async function browse(target: string, knownName?: string): Promise<boolean> {
  if (!nodeId.value) return false
  const request = ++seq
  loading.value = true; error.value = ''
  try {
    const { data, breadcrumbs: crumbs } = await browseStorageNode(nodeId.value, target)
    if (request !== seq) return false
    directories.value = data.filter(entry => entry.is_dir && !entry.hidden)
    breadcrumbs.value = crumbs ?? []
    if (knownName) knownNames.value = { ...knownNames.value, [target]: knownName }
    // 云端手输名称路径时以浏览接口带回的面包屑末段（ID 链）为准归一，payload 永远落 canonical 形态；
    // LOCAL/WEBDAV 面包屑为空，保持用户输入原文。
    path.value = crumbs?.length ? crumbs[crumbs.length - 1]!.path : target
    return true
  } catch (e: unknown) {
    if (request === seq) error.value = extractApiError(e, t('organizer.browseFailed')).message
    return false
  } finally { if (request === seq) loading.value = false }
}
/** 未聚焦时输入值跟随当前展示路径（浮层内容与之一致）；聚焦后由用户接管。 */
watch(displayPath, value => { if (!barFocused.value) pathInput.value = value })
function onBarBlur() { barFocused.value = false; pathInput.value = displayPath.value }
function cancelBarEdit() { pathInput.value = displayPath.value; barInputEl.value?.blur() }
/** 地址条输入校验（全节点通用）：LOCAL/WEBDAV 是文件系统路径；云盘可输名称路径（后端逐段先 ID 后名字解析）。不存在如实拦下，绝不静默建目录。 */
async function submitBarInput() {
  const candidate = pathInput.value.trim()
  if (!candidate || loading.value) return
  ambiguity.value = null
  const ok = await browse(candidate.startsWith('/') ? candidate : '/' + candidate)
  if (ok) { pathError.value = ''; barInputEl.value?.blur(); return }
  if (await offerAmbiguity(candidate)) { barInputEl.value?.blur(); return }
  pathError.value = t('organizer.pathInvalid', { path: candidate })
}
/** 名称路径撞上同名目录（后端按冲突如实上抛，绝不随机猜一个）：向上级列出同名候选供多选一。 */
async function offerAmbiguity(candidate: string): Promise<boolean> {
  const slash = candidate.lastIndexOf('/')
  const leaf = slash >= 0 ? candidate.slice(slash + 1) : ''
  // 上级目录不带尾斜杠（云盘 segments 对空段按非法拒绝）；根就是 '/'。
  const parentPath = slash <= 0 ? '/' : candidate.slice(0, slash)
  if (!leaf || !nodeId.value) return false
  const request = ++seq
  try {
    const { data } = await browseStorageNode(nodeId.value, parentPath)
    if (request !== seq) return false
    const hits = data.filter(entry => entry.is_dir && !entry.hidden && entry.name === leaf)
    if (hits.length >= 2) {
      ambiguity.value = { parentPath, leaf, candidates: hits }
      pathError.value = t('organizer.pathAmbiguous', { name: leaf, count: hits.length })
      error.value = ''
      return true
    }
  } catch { /* 上级也解析不了：回落到普通失败如实提示 */ }
  return false
}
/** 点选同名候选：按其 ID 路径直达，无歧义。 */
function chooseAmbiguous(entry: BrowseEntry) {
  ambiguity.value = null; pathError.value = ''
  void browse(entry.path)
}
/** 新建文件夹：显式创建（幂等）后立即进入；云盘未接建目录 API 时如实回显服务端错误。 */
async function createNewFolder() {
  const name = newFolderName.value.trim()
  if (!name || !nodeId.value || creatingFolder.value) return
  creatingFolder.value = true; pathError.value = ''
  try {
    const parent = path.value === '/' ? '' : path.value.replace(/\/+$/, '')
    const { data } = await createStorageDirectory(nodeId.value, `${parent}/${name}`)
    newFolderMode.value = false; newFolderName.value = ''
    await browse(data.path || `${parent}/${name}`, name)
  } catch (e: unknown) {
    pathError.value = extractApiError(e, t('organizer.newFolderFailed')).message
  } finally { creatingFolder.value = false }
}
function chooseLibrary(lib: BrowserLibraryPick) { emit('selectLibrary', lib); emit('update:open', false) }
function choose() {
  if (!nodeId.value) return
  emit('select', { nodeId: nodeId.value, path: path.value, displayPath: displayPath.value })
  emit('update:open', false)
}
</script>

<template>
 <!-- 桌面：880px 弹框，左轨快捷直达＋存储节点，右区完整浏览 -->
 <v-dialog v-if="!isMobile" :model-value="open" max-width="880" @update:model-value="emit('update:open', $event)">
  <v-card data-testid="organizer-directory-browser" class="browser-card">
   <v-card-title class="d-flex align-center justify-space-between">
    <span>{{ t('organizer.selectSaveLocation') }}</span>
    <v-btn icon="mdi-close" variant="text" size="small" :aria-label="t('common.cancel')" @click="emit('update:open', false)" />
   </v-card-title>
   <v-divider />
   <div class="browser-body">
    <div class="browser-rail">
     <div v-if="libraries.length" class="rail-section-label">{{ t('organizer.quickDirect') }}</div>
     <button v-for="lib in libraries" :key="lib.id" type="button" class="rail-lib" :class="{ active: activeLibrary?.id === lib.id }"
             data-testid="organizer-browser-lib" @click="chooseLibrary(lib)">
      <v-icon :icon="lib.icon" size="15"/>
      <span class="rail-lib-text">
        <span class="rail-lib-name">{{ lib.name }}</span>
        <span class="rail-lib-path">{{ lib.displayPath }}</span>
      </span>
     </button>
     <div class="rail-section-label" :class="{ 'rail-divider': libraries.length }">{{ t('organizer.browseByNode') }}</div>
     <button v-for="n in nodes" :key="n.id" type="button" class="rail-node" :class="{ active: n.id === nodeId }"
             data-testid="organizer-browser-node" @click="changeNode(n.id)">
      <v-icon :icon="nodeIcon(n)" size="15"/>
      <span class="rail-node-main">
        <span class="rail-node-name">{{ n.name }}</span>
        <span class="rail-node-type">{{ storageProviderLabel(n.providerType, t) }}</span>
      </span>
      <span v-if="storageNodeAvailability(n, t)" class="rail-node-badge">{{ storageNodeAvailability(n, t)!.text }}</span>
     </button>
    </div>
    <div class="browser-main">
     <!-- 统一地址条：输入常驻，未聚焦盖可点面包屑浮层（点击穿透即聚焦开输）；右端回车箭头热区＋新建文件夹。 -->
     <div class="browser-toolbar">
      <div class="location-bar">
       <input ref="barInputEl" v-model="pathInput" type="text" class="location-input" :class="{ dimmed: !barFocused }"
              data-testid="organizer-path-input" spellcheck="false" :placeholder="t('organizer.pathInputPlaceholder')"
              @focus="barFocused = true" @blur="onBarBlur"
              @keydown.enter.prevent="submitBarInput" @keydown.esc.prevent="cancelBarEdit"/>
       <div v-if="!barFocused" class="bar-overlay">
        <v-icon icon="mdi-folder-marker-outline" size="15" class="location-icon"/>
        <div class="bar-crumbs" data-testid="organizer-browser-crumbs">
         <template v-for="(crumb, index) in displayCrumbs" :key="crumb.path">
          <span v-if="index && !(index === 1 && displayCrumbs[0]!.name === '/')" class="crumb-sep">/</span>
          <button type="button" class="crumb" :class="{'crumb-current': index === displayCrumbs.length - 1}"
                  @click="browse(crumb.path)">{{ crumb.name }}</button>
         </template>
        </div>
       </div>
       <button v-if="!loading" type="button" class="location-go" :title="t('organizer.pathInputPlaceholder')"
               @mousedown.prevent @click="submitBarInput">
        <v-icon icon="mdi-keyboard-return" size="15"/>
       </button>
       <v-progress-circular v-else indeterminate size="15" width="2" class="location-loading"/>
      </div>
      <v-btn size="small" variant="tonal" color="primary" prepend-icon="mdi-folder-plus"
             data-testid="organizer-new-folder" @click="newFolderMode = !newFolderMode; newFolderName = ''">{{ t('organizer.newFolder') }}</v-btn>
     </div>
     <!-- 同名目录多选一：云盘允许同目录同名文件夹，冲突时绝不随机猜，列出候选（修改时间＋ID 尾段）点选直达。 -->
     <div v-if="ambiguity" class="ambiguity-panel" data-testid="organizer-path-ambiguous">
      <div class="ambiguity-head">
       <span>{{ t('organizer.pathAmbiguous', { name: ambiguity.leaf, count: ambiguity.candidates.length }) }}</span>
       <v-btn icon="mdi-close" size="x-small" variant="text" :aria-label="t('common.cancel')"
              @click="ambiguity = null; pathError = ''"/>
      </div>
      <button v-for="candidate in ambiguity.candidates" :key="candidate.path" type="button" class="ambiguity-item"
              data-testid="organizer-ambiguity-option" @click="chooseAmbiguous(candidate)">
       <v-icon icon="mdi-folder-outline" size="16"/>
       <span class="ambiguity-name">{{ candidate.name }}</span>
       <span class="ambiguity-meta">{{ candidate.modifiedAt ? new Date(candidate.modifiedAt).toLocaleString() : '—' }}</span>
       <span class="ambiguity-id">{{ candidate.path }}</span>
      </button>
     </div>
     <v-alert v-if="pathError" type="error" variant="tonal" density="compact" class="mb-2" data-testid="organizer-path-error">
      {{ pathError }}
      <template #append><v-btn icon="mdi-close" size="x-small" variant="text" :aria-label="t('common.clear')" @click="pathError = ''" /></template>
     </v-alert>
     <div v-if="newFolderMode" class="browser-new-folder">
      <v-text-field v-model="newFolderName" density="compact" hide-details :placeholder="t('organizer.newFolderName')"
                    data-testid="organizer-new-folder-input" @keydown.enter.prevent="createNewFolder"/>
      <v-btn size="small" color="primary" :loading="creatingFolder" data-testid="organizer-create-folder" @click="createNewFolder">{{ t('organizer.createAndEnter') }}</v-btn>
      <v-btn size="small" variant="text" @click="newFolderMode = false">{{ t('common.cancel') }}</v-btn>
     </div>
     <v-progress-linear v-if="loading" indeterminate class="mb-1"/>
     <v-alert v-else-if="error" type="error" variant="tonal" density="compact" class="mb-2">
      {{ error }}<v-btn variant="text" @click="browse(path)">{{ t('common.refresh') }}</v-btn>
     </v-alert>
     <v-list v-if="!loading && !error" density="compact" class="browser-list" data-testid="organizer-browser-entries">
      <v-list-item v-for="entry in directories" :key="entry.path" :title="entry.name"
                   prepend-icon="mdi-folder-outline" append-icon="mdi-chevron-right" @click="browse(entry.path, entry.name)"/>
      <div v-if="!directories.length" class="pa-4 text-caption text-medium-emphasis">{{ t('organizer.noSubdirectories') }}</div>
     </v-list>
    </div>
   </div>
   <v-divider />
   <v-card-actions class="browser-footer">
    <span class="text-caption text-medium-emphasis">{{ t('organizer.currentSelected') }}</span>
    <span class="footer-node">{{ node?.name }}</span>
    <span class="footer-path" :title="path">{{ displayPath }}</span>
    <v-spacer />
    <v-btn variant="text" @click="emit('update:open', false)">{{ t('common.cancel') }}</v-btn>
    <v-btn color="primary" variant="flat" :disabled="!nodeId || loading || !!error" data-testid="organizer-choose-current" @click="choose">{{ t('organizer.chooseCurrent') }}</v-btn>
   </v-card-actions>
  </v-card>
 </v-dialog>

 <!-- 移动端：92vh 全屏单栏抽屉，节点改顶部横向胶囊，底部固定摘要与确认 -->
 <v-bottom-sheet v-else :model-value="open" :scrim="true" content-class="mobile-browser-sheet" @update:model-value="emit('update:open', $event)">
  <v-card data-testid="organizer-directory-browser" class="browser-sheet">
   <div class="sheet-header">
    <button type="button" class="sheet-back" :aria-label="t('organizer.backToQuick')" data-testid="organizer-back-quick" @click="emit('back')">
     <v-icon icon="mdi-chevron-left" size="20"/>
    </button>
    <span class="sheet-title">{{ t('organizer.browseAll') }}</span>
    <button type="button" class="sheet-close" @click="emit('update:open', false)">{{ t('common.cancel') }}</button>
   </div>
   <div class="sheet-nodes" data-testid="organizer-browser-nodes">
    <button v-for="n in nodes" :key="n.id" type="button" class="sheet-node-pill" :class="{ active: n.id === nodeId }"
            :aria-pressed="n.id === nodeId"
            data-testid="organizer-browser-node" @click="changeNode(n.id)">
     <v-icon :icon="nodeIcon(n)" size="14"/>
     <span>{{ n.name }}</span>
     <span class="sheet-node-type">{{ storageProviderLabel(n.providerType, t) }}</span>
     <span v-if="storageNodeAvailability(n, t)" class="rail-node-badge">{{ storageNodeAvailability(n, t)!.text }}</span>
    </button>
   </div>
   <!-- 统一地址条（移动同款）：输入常驻，未聚焦盖可点面包屑浮层（点击穿透即聚焦开输）。 -->
   <div class="browser-toolbar sheet-toolbar mx-3">
    <div class="location-bar">
     <input ref="barInputEl" v-model="pathInput" type="text" class="location-input" :class="{ dimmed: !barFocused }"
            data-testid="organizer-path-input" spellcheck="false" :placeholder="t('organizer.pathInputPlaceholder')"
            @focus="barFocused = true" @blur="onBarBlur"
            @keydown.enter.prevent="submitBarInput" @keydown.esc.prevent="cancelBarEdit"/>
     <div v-if="!barFocused" class="bar-overlay">
      <v-icon icon="mdi-folder-marker-outline" size="15" class="location-icon"/>
      <div class="bar-crumbs" data-testid="organizer-browser-crumbs">
       <template v-for="(crumb, index) in displayCrumbs" :key="crumb.path">
        <span v-if="index && !(index === 1 && displayCrumbs[0]!.name === '/')" class="crumb-sep">/</span>
        <button type="button" class="crumb" :class="{'crumb-current': index === displayCrumbs.length - 1}"
                @click="browse(crumb.path)">{{ crumb.name }}</button>
       </template>
      </div>
     </div>
     <button v-if="!loading" type="button" class="location-go" :title="t('organizer.pathInputPlaceholder')"
             @mousedown.prevent @click="submitBarInput">
      <v-icon icon="mdi-keyboard-return" size="15"/>
     </button>
     <v-progress-circular v-else indeterminate size="15" width="2" class="location-loading"/>
    </div>
    <v-btn size="x-small" variant="tonal" color="primary" prepend-icon="mdi-folder-plus"
           data-testid="organizer-new-folder" @click="newFolderMode = !newFolderMode; newFolderName = ''">{{ t('organizer.newFolder') }}</v-btn>
   </div>
   <div v-if="ambiguity" class="ambiguity-panel mx-3 my-1" data-testid="organizer-path-ambiguous">
    <div class="ambiguity-head">
     <span>{{ t('organizer.pathAmbiguous', { name: ambiguity.leaf, count: ambiguity.candidates.length }) }}</span>
     <v-btn icon="mdi-close" size="x-small" variant="text" :aria-label="t('common.cancel')"
            @click="ambiguity = null; pathError = ''"/>
    </div>
    <button v-for="candidate in ambiguity.candidates" :key="candidate.path" type="button" class="ambiguity-item"
            data-testid="organizer-ambiguity-option" @click="chooseAmbiguous(candidate)">
     <v-icon icon="mdi-folder-outline" size="16"/>
     <span class="ambiguity-name">{{ candidate.name }}</span>
     <span class="ambiguity-meta">{{ candidate.modifiedAt ? new Date(candidate.modifiedAt).toLocaleString() : '—' }}</span>
     <span class="ambiguity-id">{{ candidate.path }}</span>
    </button>
   </div>
   <v-alert v-if="pathError" type="error" variant="tonal" density="compact" class="mx-3 my-1" data-testid="organizer-path-error">
    {{ pathError }}
    <template #append><v-btn icon="mdi-close" size="x-small" variant="text" :aria-label="t('common.clear')" @click="pathError = ''" /></template>
   </v-alert>
   <div v-if="newFolderMode" class="browser-new-folder mx-3 my-1">
    <v-text-field v-model="newFolderName" density="compact" hide-details :placeholder="t('organizer.newFolderName')"
                  data-testid="organizer-new-folder-input" @keydown.enter.prevent="createNewFolder"/>
    <v-btn size="small" color="primary" :loading="creatingFolder" data-testid="organizer-create-folder" @click="createNewFolder">{{ t('organizer.createAndEnter') }}</v-btn>
    <v-btn size="small" variant="text" @click="newFolderMode = false">{{ t('common.cancel') }}</v-btn>
   </div>
   <div class="sheet-body">
    <v-progress-linear v-if="loading" indeterminate class="mb-1"/>
    <v-alert v-else-if="error" type="error" variant="tonal" density="compact" class="mx-3 my-1">
     {{ error }}<v-btn variant="text" @click="browse(path)">{{ t('common.refresh') }}</v-btn>
    </v-alert>
    <v-list v-if="!loading && !error" density="compact" class="browser-list" data-testid="organizer-browser-entries">
     <v-list-item v-for="entry in directories" :key="entry.path" :title="entry.name"
                  prepend-icon="mdi-folder-outline" append-icon="mdi-chevron-right" @click="browse(entry.path, entry.name)"/>
     <div v-if="!directories.length" class="pa-4 text-caption text-medium-emphasis">{{ t('organizer.noSubdirectories') }}</div>
    </v-list>
   </div>
   <div class="sheet-footer">
    <div class="sheet-footer-summary">
     <span class="footer-node">{{ node?.name }}</span>
     <span class="footer-path" :title="path">{{ displayPath }}</span>
    </div>
    <v-btn block color="primary" :disabled="!nodeId || loading || !!error" data-testid="organizer-choose-current" @click="choose">{{ t('organizer.chooseCurrent') }}</v-btn>
   </div>
  </v-card>
 </v-bottom-sheet>
</template>

<style scoped>
.browser-card { display: flex; flex-direction: column; max-height: 86vh; overflow: hidden; }
.browser-body { display: flex; min-height: 430px; max-height: calc(86vh - 160px); }
.browser-rail { width: 248px; flex-shrink: 0; border-right: 1px solid rgb(var(--v-theme-border-color)); background: rgba(var(--v-theme-on-surface),.03); padding: 10px; overflow-y: auto; }
.rail-section-label { display: flex; align-items: center; justify-content: space-between; padding: 4px 8px; font-size: 11px; font-weight: 500; color: rgb(var(--v-theme-on-surface-variant)); }
.rail-divider { margin-top: 10px; border-top: 1px solid rgb(var(--v-theme-border-color)); padding-top: 12px; }
.rail-hint { font-size: 10px; opacity: .7; }
.rail-lib { width: 100%; display: flex; align-items: center; gap: 8px; padding: 7px 8px; border: 1px solid transparent; border-radius: 8px; cursor: pointer; text-align: left; }
.rail-lib:hover { background: rgba(var(--v-theme-primary), .08); }
.rail-lib.active { background: rgba(var(--v-theme-primary), .12); border-color: rgba(var(--v-theme-primary), .3); }
.rail-lib-text { min-width: 0; display: flex; flex-direction: column; }
.rail-lib-name { font-size: 12px; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rail-lib-path { font-size: 10px; font-family: ui-monospace, monospace; opacity: .62; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rail-node { width: 100%; display: flex; align-items: center; gap: 8px; padding: 7px 8px; border: 1px solid transparent; border-radius: 8px; font-size: 12px; cursor: pointer; text-align: left; color: rgb(var(--v-theme-on-surface)); }
.rail-node:hover { background: rgba(var(--v-theme-on-surface),.06); }
.rail-node.active { background: rgba(var(--v-theme-primary), .14); border-color: rgba(var(--v-theme-primary), .3); color: rgb(var(--v-theme-primary)); }
.rail-node-main { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.rail-node-name { font-size: 12px; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rail-node-type { font-size: 10px; color: rgb(var(--v-theme-on-surface-variant)); }
.rail-node.active .rail-node-type { color: inherit; opacity: .8; }
.rail-node-badge { font-size: 10px; padding: 1px 5px; border-radius: 4px; background: rgba(var(--v-theme-warning),.15); color: rgb(var(--v-theme-warning)); flex-shrink: 0; }
.browser-main { flex: 1; min-width: 0; padding: 10px 14px; display: flex; flex-direction: column; }
.browser-toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; }
.bar-crumbs { flex: 1; min-width: 0; display: flex; align-items: center; gap: 2px; overflow-x: auto; padding: 2px 0; scrollbar-width: none; }
.bar-crumbs::-webkit-scrollbar { display: none; }
.bar-overlay { position: absolute; inset: 0; display: flex; align-items: center; gap: 4px; padding: 0 34px 0 10px; pointer-events: none; }
.bar-overlay .crumb, .bar-overlay .crumb-sep { pointer-events: auto; }

.crumb { border: none; background: none; cursor: pointer; padding: 2px 4px; border-radius: 4px; white-space: nowrap; color: rgba(var(--v-theme-on-surface), .62); font-size: 13px; }
.crumb:hover { background: rgba(128, 128, 128, .16); }
.crumb-current { color: rgba(var(--v-theme-on-surface), .95); font-weight: 600; }
.crumb-sep { color: rgba(var(--v-theme-on-surface), .38); }
.location-bar { position: relative; flex: 1; min-width: 0; display: flex; align-items: center; gap: 4px; height: 32px; padding: 0 4px 0 0; border: 1px solid rgba(128,128,128,.25); border-radius: 8px; background: rgba(255,255,255,.03); cursor: text; }
.location-bar:focus-within { border-color: rgba(var(--v-theme-primary), .55); }
.location-icon { opacity: .5; flex-shrink: 0; }
.location-input { flex: 1; min-width: 0; height: 100%; padding: 0 2px 0 10px; border: none; outline: none; background: transparent; font-size: 12px; font-family: ui-monospace, monospace; color: rgba(var(--v-theme-on-surface), .9); }
.location-input.dimmed { color: transparent; }
.location-input.dimmed::placeholder { color: transparent; }
.location-input::placeholder { color: rgba(128,128,128,.5); font-family: inherit; }
.location-go { width: 28px; height: 24px; display: flex; align-items: center; justify-content: center; border: none; border-radius: 6px; background: transparent; cursor: pointer; opacity: .55; flex-shrink: 0; }
.location-go:hover { background: rgba(var(--v-theme-primary), .14); opacity: 1; color: rgb(var(--v-theme-primary)); }
.location-loading { flex-shrink: 0; opacity: .7; }
.ambiguity-panel { border: 1px solid rgba(var(--v-theme-warning), .45); border-radius: 10px; background: rgba(var(--v-theme-warning), .07); padding: 8px 10px; margin-bottom: 6px; display: flex; flex-direction: column; gap: 4px; }
.ambiguity-head { display: flex; align-items: center; justify-content: space-between; font-size: 12px; color: rgba(var(--v-theme-on-surface), .82); }
.ambiguity-item { width: 100%; display: flex; align-items: center; gap: 8px; padding: 6px 8px; border: 1px solid rgba(128,128,128,.25); border-radius: 8px; background: rgba(255,255,255,.03); cursor: pointer; text-align: left; }
.ambiguity-item:hover { background: rgba(var(--v-theme-primary), .1); }
.ambiguity-name { font-size: 13px; font-weight: 500; white-space: nowrap; }
.ambiguity-meta { font-size: 11px; opacity: .6; white-space: nowrap; }
.ambiguity-id { flex: 1; min-width: 0; text-align: right; font-size: 10px; font-family: ui-monospace, monospace; opacity: .45; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.browser-new-folder { display: flex; align-items: center; gap: 6px; margin-bottom: 8px; }
.browser-list { overflow: auto; }
.browser-footer { flex-wrap: wrap; gap: 6px; }
.footer-node { font-size: 12px; font-weight: 600; padding: 1px 8px; border-radius: 8px; background: rgba(var(--v-theme-primary), .14); color: rgb(var(--v-theme-primary)); }
.footer-path { font-family: ui-monospace, monospace; font-size: 12px; opacity: .7; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 45%; }
.browser-sheet { border-radius: 16px 16px 0 0; height: 92vh; display: flex; flex-direction: column; overflow: hidden; }
.sheet-header { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px 8px 6px; border-bottom: 1px solid rgba(128,128,128,.2); flex-shrink: 0; }
.sheet-back { border: none; background: none; padding: 6px; border-radius: 8px; cursor: pointer; opacity: .7; }
.sheet-back:active { background: rgba(128,128,128,.16); }
.sheet-title { font-size: 14px; font-weight: 600; }
.sheet-close { font-size: 12px; opacity: .6; cursor: pointer; border: none; background: none; padding: 4px 8px; }
.sheet-nodes { display: flex; align-items: center; gap: 6px; padding: 8px 12px; border-bottom: 1px solid rgba(128,128,128,.2); overflow-x: auto; scrollbar-width: none; flex-shrink: 0; }
.sheet-nodes::-webkit-scrollbar { display: none; }
.sheet-node-pill { display: flex; align-items: center; gap: 4px; padding: 5px 10px; border-radius: 99px; border: 1px solid transparent; background: rgba(128,128,128,.14); font-size: 12px; white-space: nowrap; cursor: pointer; }
.sheet-node-pill.active { background: rgba(var(--v-theme-primary), .16); border-color: rgba(var(--v-theme-primary), .3); color: rgb(var(--v-theme-primary)); }
.sheet-node-type { font-size: 10px; opacity: .72; }
.sheet-toolbar { padding: 0 12px; flex-shrink: 0; }
.sheet-body { flex: 1; min-height: 0; overflow-y: auto; padding: 4px 0; }
.sheet-footer { border-top: 1px solid rgba(128,128,128,.2); padding: 10px 12px; display: flex; flex-direction: column; gap: 8px; flex-shrink: 0; }
.sheet-footer-summary { display: flex; align-items: center; gap: 6px; min-width: 0; }
.sheet-footer-summary .footer-path { max-width: 70%; }
</style>
