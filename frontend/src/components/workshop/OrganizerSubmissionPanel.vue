<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { classifyReadFailure, extractApiError } from '../../utils/apiError'
import { formatFileSize } from '../../utils/format'
import { browseStorageNode, getStorageNodes, getStorageRoutings, getOrganizerCapabilities, getOrganizerDefaultPolicy, previewOrganizerInput, previewOrganizerArchive, startOrganizer, type OrganizerInputPreview, type OrganizerCapability, type ArchivePreviewResponse } from '../../api/endpoints'
import { previewOrganizerArchiveBatch, type ArchiveFilePreview } from '../../api/endpoints'
import OrganizerArchivePreviewLine from './OrganizerArchivePreviewLine.vue'
import OrganizerTextAnalysisOptions from '../settings/OrganizerTextAnalysisOptions.vue'
import type { StorageNode, StorageRouting } from '../../api/types'
// REQ-LIBRARY-01 2026-11-16：裸目录选择器与 COPY/MOVE 单选已撤下，输出位置只来自目标库的内容目录；
// StoragePathValue 仍用于入口携带的首选输出类型，仅保留类型导入。
import OrganizerSaveTarget, { type SaveTargetPick, type SaveTargetSummary } from './OrganizerSaveTarget.vue'
import OrganizerLocationPicker, { type BrowserLibraryPick } from '../OrganizerLocationPicker.vue'
import type { StoragePathValue } from '../StoragePathSelector.vue'
import {listLibraries,updateLibraryDirectoryDisplayName,type MediaLibrary} from '../../api/resourceLibraries'
import OrganizerCapabilityConfig from '../../components/workshop/OrganizerCapabilityConfig.vue'
import SourcePriorityCards from '../../components/settings/SourcePriorityCards.vue'
import OrganizerConfigurationSection from '../settings/OrganizerConfigurationSection.vue'
import BasicMetadataExtractionSection from '../settings/BasicMetadataExtractionSection.vue'
import {orderedSources,moveSource,prioritiesForOrder} from '../../utils/sourceOrder'
import {ENRICHMENT_CATEGORY,categoryDefinition,sourceCategoriesFor,sourceCategoryFor,type SourceCategoryDefinition} from '../../utils/sourceCategories'
import { resolveDirectoryDisplayPath, readableCloudDirectory, useDirectoryDisplayPath } from '../../utils/directoryDisplay'
import { isCloudStorageNode, storageProviderIcon } from '../../utils/storageNodes'
import InternetMetadataEditor from '../../components/settings/InternetMetadataEditor.vue'
import OrganizerMetadataPicker from './OrganizerMetadataPicker.vue'
import AudiobookImportDialog from './AudiobookImportDialog.vue'
import type { AudiobookSelection } from '../../api/audiobooks'
import { isOrganizerAudioFile } from '../../utils/fileSelection'
import type {InternetConfiguration} from '@/api/internetMetadata'
const internetState=ref<{configuration:InternetConfiguration|null;dirty:boolean;valid:boolean;busy:boolean;reason?:string}>({configuration:null,dirty:false,valid:false,busy:true})
import OrganizerExtensionConfiguration from '../../components/settings/OrganizerExtensionConfiguration.vue'
import type {InternetSupplementPolicy,OrganizerDefaults} from '../../api/endpoints'
const internetSupplement=ref<InternetSupplementPolicy>({enabled:false,requiredFields:['summary','tags','categories']})
const internetChanged=ref(false)
const globalInternetSupplement=ref<InternetSupplementPolicy>({enabled:false,requiredFields:['summary','tags','categories']})

const { t, locale } = useI18n()
const router = useRouter()
const props=defineProps<{preferredOutput?:StoragePathValue;location:{nodeId:string;directory:string;paths?:string[];names?:Record<string,string>;directoryLabel?:string};returnTo:string}>()
const emit=defineEmits<{busy:[value:boolean];submitted:[]}>()
const fileSelection=props.location.paths?{paths:props.location.paths,directory:props.location.directory,returnTo:props.returnTo}:null
const invalidSelection=!!fileSelection&&(!fileSelection.paths.length||fileSelection.paths.length>200)
const manualTitle=ref(''),manualAuthor=ref('')
const metadataChoice=ref(''),lookupBusy=ref(false)
const singleFile=computed(()=>fileSelection?.paths.length===1)
const selectedAudioCount=fileSelection?.paths.filter(path=>isOrganizerAudioFile(props.location.names?.[path]??path)).length??0
const mixedSelection=selectedAudioCount>0&&selectedAudioCount!==fileSelection?.paths.length
const mediaTypeMode=ref<'AUTO'|'BOOK'|'AUDIO'>('AUTO')
const sourceNodeObj=computed(()=>nodes.value.find(n=>n.id===input.value.storage_node_id))
const audiobookSupported=computed(()=>sourceNodeObj.value?.providerType==='LOCAL'&&!sourceNodeObj.value?.isMaintaining)
const audiobookSelection=computed<AudiobookSelection>(()=>({
  sourceNodeId:input.value.storage_node_id,
  paths:fileSelection?fileSelection.paths:[input.value.path],
  directory:!fileSelection,
}))
const audiobookPanelRef=ref<InstanceType<typeof AudiobookImportDialog>|null>(null)
const capabilityOverrides=ref<Record<string,Record<string,string|number|boolean>>>({})
const capabilityValidity=ref<Record<string,boolean>>({})
const overridesValid=computed(()=>(policyMode.value==='inherit'||[...extensions.value,...metadataSources.value].every(item=>!sourceEnabled(item)||capabilityValidity.value[item.id]!==false))&&extensions.value.every(item=>!sourceEnabled(item)||item.configured))
const submitting = ref(false), submitError = ref('')
const sharedPolicy = ref<OrganizerDefaults>({ retries: 3, exhausted: 'continue' }), policyError = ref(false)
const nodes = ref<StorageNode[]>([]), capabilities = ref<OrganizerCapability[]>([]), routings = ref<StorageRouting[]>([])
const isCloudNode=(nodeId:string)=>isCloudStorageNode(nodes.value.find(n=>n.id===nodeId))
const loading = ref(true), storageError = ref(false), capabilityError = ref(false)
const input = ref<StoragePathValue>({ storage_node_id: props.location.nodeId, path: props.location.directory })
const batchPreviewRequested = ref(false)
// Folder previews own the frozen recursive scope; explicit file selections keep their existing contract.
const directoryPreview=ref<OrganizerInputPreview|null>(null),previewBusy=ref(false),previewError=ref('')
const directoryAudio=ref<'pending'|'found'|'absent'|'unavailable'>('pending')
const detectedMediaKind=computed(()=>{
  if(fileSelection)return mixedSelection?'MIXED':selectedAudioCount?'AUDIO':'BOOK'
  if(!audiobookSupported.value)return 'BOOK'
  if(directoryAudio.value==='absent')return 'BOOK'
  if(directoryAudio.value==='found'&&directoryPreview.value&&!previewBusy.value){
    if(directoryPreview.value.fileCount>0)return 'MIXED'
    if(!directoryPreview.value.truncated)return 'AUDIO'
  }
  return 'UNKNOWN'
})
const effectiveMediaType=computed(()=>{
  if(mixedSelection)return null
  if(mediaTypeMode.value!=='AUTO')return mediaTypeMode.value
  const kind=detectedMediaKind.value
  return kind==='AUDIO'||kind==='BOOK'?kind:null
})
const canChooseAudio=computed(()=>audiobookSupported.value&&
  (fileSelection?selectedAudioCount>0&&!mixedSelection:directoryAudio.value!=='absent'))
const canChooseBook=computed(()=>!mixedSelection&&selectedAudioCount===0)
watch([audiobookSupported,()=>input.value.storage_node_id,()=>input.value.path],async ([local,node,path],_,onCleanup)=>{
  if(fileSelection||!local||!path)return
  let current=true
  onCleanup(()=>{current=false})
  directoryAudio.value='pending'
  try {
    const {data}=await browseStorageNode(node,path)
    if(current)directoryAudio.value=data.some(entry=>!entry.is_dir&&isOrganizerAudioFile(entry.name))?'found':'absent'
  } catch {
    if(current)directoryAudio.value='unavailable'
  }
})
let previewGeneration=0,expiryTimer:ReturnType<typeof setTimeout>|undefined
const previewReady=computed(()=>!!fileSelection||!!directoryPreview.value&&!previewBusy.value&&!previewError.value&&directoryPreview.value.fileCount>0)
async function refreshDirectoryPreview(){
  if(fileSelection)return
  const current=++previewGeneration
  if(expiryTimer)clearTimeout(expiryTimer)
  directoryPreview.value=null;previewError.value='';previewBusy.value=true
  try{
    const {data}=await previewOrganizerInput({storageNodeId:input.value.storage_node_id,path:input.value.path})
    if(current!==previewGeneration)return
    if(data.input.storageNodeId!==input.value.storage_node_id||!data.recursive)throw new Error(t('folderOrganizer.scopeMismatch'))
    if(data.expiresAt&&Date.parse(data.expiresAt)<=Date.now())throw new Error(t('folderOrganizer.expired'))
    directoryPreview.value=data
    if(data.expiresAt)expiryTimer=setTimeout(()=>{void refreshDirectoryPreview()},Math.min(Math.max(0,Date.parse(data.expiresAt)-Date.now()),2147483647))
  }catch(error){if(current===previewGeneration)previewError.value=extractApiError(error,t('folderOrganizer.failed')).message}
  finally{if(current===previewGeneration)previewBusy.value=false}
}
watch(()=>[input.value.storage_node_id,input.value.path],()=>{if(!fileSelection)void refreshDirectoryPreview()})
onBeforeUnmount(()=>{previewGeneration++;if(expiryTimer)clearTimeout(expiryTimer)})
const output=ref<StoragePathValue>({storage_node_id:'',path:''})
const sourceFileAction=ref<'COPY'|'MOVE'>('COPY')
const singleFileName=computed(()=>singleFile.value?(props.location.names?.[fileSelection!.paths[0]!]??fileSelection!.paths[0]!.split('/').pop()??''):'')
const serverArchivePreview=ref<ArchivePreviewResponse|null>(null)
const archivePreviewState=ref<'idle'|'loading'|'ready'|'error'>('idle')
let archivePreviewSeq=0
const hasActiveMetadataSources=computed(()=>metadataSources.value.some(source=>sourceEnabled(source)))
const confirmSameNameConflict=computed(()=>serverArchivePreview.value?.sameNameConflict===true)
const conflictCheckPending=computed(()=>{
  if(archivePreviewState.value==='error')return t('organizer.confirmPreviewUnavailable')
  switch(serverArchivePreview.value?.conflictCheckStatus){
    case 'UNCHECKED_CLOUD': return serverArchivePreview.value.conflictCheckNote||t('organizer.confirmConflictUncheckedCloud')
    case 'UNCHECKED_LOCAL': return t('organizer.confirmConflictUncheckedLocal')
    case 'PENDING_SCRAPE': return t('organizer.confirmConflictPendingName')
    default: return ''
  }
})
const confirmStorageUnsupported=computed(()=>{
  if(serverArchivePreview.value&&!serverArchivePreview.value.supported)return serverArchivePreview.value.unsupportedReason
  if(sourceFileAction.value==='MOVE'){
    const srcNode=nodes.value.find(n=>n.id===input.value.storage_node_id)
    if(srcNode&&(srcNode.isReadonly||srcNode.isMaintaining||srcNode.sourceFileOperationsSupported===false))
      return '来源存储不支持移动（删除原文件），请改用复制'
  }
  return null
})
const confirmTargetDirPreview=computed(()=>{
  if(archivePreviewState.value==='error')return ''
  if(archivePreviewState.value==='loading'||!serverArchivePreview.value)return ''
  if(!serverArchivePreview.value.supported)return ''
  const base=confirmReadableBase.value
  const sub=serverArchivePreview.value.targetSubdir
  if(!base)return sub||''
  return sub?`${base.replace(/\/+$/,'')}/${sub}`:base
})
const confirmFileNamePreview=computed(()=>{
  if(archivePreviewState.value!=='ready'||!serverArchivePreview.value?.supported)return ''
  return serverArchivePreview.value.targetFileName||''
})
async function refreshArchivePreview(){
  if(effectiveMediaType.value!=='BOOK'||!output.value.storage_node_id||!output.value.path.trim()){
    ++archivePreviewSeq
    serverArchivePreview.value=null
    archivePreviewState.value='idle'
    return
  }
  const seq=++archivePreviewSeq
  serverArchivePreview.value=null
  archivePreviewState.value='loading'
  try{
    const {data}=await previewOrganizerArchive({
      inputStorageNodeId:input.value.storage_node_id||undefined,
      outputStorageNodeId:output.value.storage_node_id,
      outputPath:output.value.path,
      fileName:singleFile.value?singleFileName.value:undefined,
      sourceFileAction:sourceFileAction.value,
      manualTitle:singleFile.value?manualTitle.value.trim():undefined,
      manualAuthor:singleFile.value?manualAuthor.value.trim():undefined,
      hasMetadataSources:hasActiveMetadataSources.value,
    })
    if(seq!==archivePreviewSeq)return
    if(data&&typeof data.supported==='boolean'){
      serverArchivePreview.value=data
      archivePreviewState.value='ready'
    } else {
      serverArchivePreview.value=null
      archivePreviewState.value='error'
    }
  }catch{
    if(seq!==archivePreviewSeq)return
    serverArchivePreview.value=null
    archivePreviewState.value='error'
  }
}
// 保存到的回显名：库目录用存库可读名（云端面包屑名链，不闪数字），树上选择/手输由选择器回话同步。
const outputDisplay=ref('')
const outputLibraries=ref<MediaLibrary[]>([])
// 2026-11-20 定案（部分推翻 REQ-LIBRARY-01 2026-11-17 “输出位置只来自目标库内容目录”）：
// 输出位置改为单个可选可输输入框——值就是路径。选中库内容目录即入库（输入框内以标签标注库名），
// 手输库根下的子目录仍归该库节点；其余任意路径视为自定义（标签“自定义”），落到来源节点。
// 用户手动改过输出后，后台 load()/能力刷新都不能覆盖本次选择（沿用 2026-11-16 定案）。
const userTouchedOutput=ref(false)
// 手动多选明细按需分页；目录预览由服务端采样上限 50，永远不需要分页。
const PREVIEW_PAGE_SIZE=50
const selectionVisibleCount=ref(PREVIEW_PAGE_SIZE)
// 2026-11-20 预览卡片重设计（借鉴外部设计稿的可取部分）：目录名/路径/计数合并为一张常驻卡片，明细折叠成抽屉。
// 超大目录不再展示"来源目录约 N 项"——那个 N 只描述根层规模，报了反而误导，改为一句不承诺数字的说明。
const sourceCloudDisplay=useDirectoryDisplayPath(()=>input.value.storage_node_id,()=>input.value.path,()=>isCloudNode(input.value.storage_node_id))
const directoryDisplayName=computed(()=>{
  const readable=isCloudNode(input.value.storage_node_id)
    ?readableCloudDirectory(input.value.path,props.location.directoryLabel,sourceCloudDisplay.value)
    :(props.location.directoryLabel&&props.location.directoryLabel!==input.value.path?props.location.directoryLabel:input.value.path)
  if(!readable)return `${inputName.value||t('resourceLibraries.directoryNameUnavailable')} · ${t('resourceLibraries.directoryNameUnavailable')}`
  return readable.split('/').filter(Boolean).pop()||readable
})
// 跳过项计数行用真实总数（skippedCount），旧后端不带时回退明细行数。
const skippedTotal=computed(()=>directoryPreview.value?(directoryPreview.value.skippedCount??directoryPreview.value.skipped.length):0)
// 二续（取设计稿视觉精华）：格式色彩体系贯穿徽章/图标/彩条；抽屉平滑展开。
// 用户定案：卡片只留一个纯展开按钮（重新预览按钮撤下——过期自动重读、失败态走重试）；说明性文案全部不展示。
const previewOpen=ref(false)
/** 来源行手风琴（应用户裁决：点目录名/路径/存储徽章区即开明细；统计行与彩条不加点击）；chevron 自身不挂处理器靠冒泡，避免双翻。 */
function togglePreview(){if(directoryPreview.value?.files.length){previewOpen.value=!previewOpen.value;if(previewOpen.value)batchPreviewRequested.value=true}}
// 每格式一套克制配色（与冷紫主色和谐）；未知格式统一中性灰，不猜不装。
const FORMAT_FALLBACK={bar:'#94a3b8',text:'#b6c2d4',chip:'rgba(148,163,184,.15)'}
const FORMAT_COLORS:Record<string,{bar:string;text:string;chip:string}>={
  EPUB:{bar:'#8473f7',text:'#a599ff',chip:'rgba(132,115,247,.15)'},
  PDF:{bar:'#f46b6b',text:'#fb8b8b',chip:'rgba(244,107,107,.15)'},
  AZW3:{bar:'#e5a93c',text:'#f2be5c',chip:'rgba(229,169,60,.15)'},
  TXT:{bar:'#5ec2b7',text:'#7fd6cc',chip:'rgba(94,194,183,.15)'},
  ZIP:{bar:'#94a3b8',text:'#b6c2d4',chip:'rgba(148,163,184,.15)'}
}
function formatStyle(format?:string){return FORMAT_COLORS[format??'']??FORMAT_FALLBACK}
// 占比彩条只在完整走完时展示——截断时占比是采样的、假的，绝不给（2026-11-20 定案沿用）。
const formatDistribution=computed(()=>{
  const preview=directoryPreview.value
  if(!preview||preview.truncated||!preview.fileCount)return []
  const counts=new Map<string,number>()
  for(const file of preview.files){const format=file.format??'UNKNOWN';counts.set(format,(counts.get(format)??0)+1)}
  return [...counts.entries()].sort((a,b)=>b[1]-a[1]||a[0].localeCompare(b[0])).map(([format,count])=>({format,count,share:count/preview.fileCount,...formatStyle(format)}))
})
// 总大小同理：只有完整走完时才是真总量，截断时不展示。
const previewTotalSize=computed(()=>{
  const preview=directoryPreview.value
  if(!preview||preview.truncated||!preview.fileCount)return ''
  return t('folderOrganizer.totalSize',{size:formatFileSize(preview.files.reduce((sum,file)=>sum+(file.size??0),0))})
})
function previewFileIcon(format?:string){
  switch(format){
    case 'TXT':return 'mdi-file-document-outline'
    case 'PDF':return 'mdi-file-pdf-box'
    case 'EPUB':return 'mdi-book-open-page-variant-outline'
    case 'ZIP':return 'mdi-folder-zip-outline'
    default:return 'mdi-file-outline'
  }
}

/**
 * 可用目标库（REQ-LIBRARY-01 2026-11-17 定案）：内容目录已配置、节点存在且非只读/非维护中。
 * 库声明的 allowedMediaTypes 不再作为可选门槛——图书可以整理进视频类型库，资料自身媒体类型保持真实；
 * 真正不可写（只读/维护中/缺少必要输出配置）的库仍排除。
 * 顺序严格采用服务端持久化优先级（displayOrder），与资源库管理页一致；容量路由优先级不参与这里的排序。
 */
const usableLibraries=computed(()=>[...outputLibraries.value]
  .sort((a,b)=>a.displayOrder-b.displayOrder||a.id.localeCompare(b.id))
  .filter(l=>{
    if(!l.contentStorageNodeId||!l.contentRoot)return false
    const node=nodes.value.find(n=>n.id===l.contentStorageNodeId)
    if(!node||node.isReadonly||node.isMaintaining)return false
    return true
  }))
// 保存到融合版（2026-11-21 定案）：全站通用 StoragePathSelector 即目标本体——快选可写库＋跨节点浏览＋
// 手输校验（错路径如实拦下不静默）＋显式新建文件夹都在同一个菜单里，与自动整理/资源库配置同一交互。
// 云端数字 ID 不再闪现：可读名随配置落库（LibraryView.contentDisplayPath）首屏直读，浏览解析仅作校对与回填。
const cloudRootDisplay=ref<Record<string,string>>({})
const nodeNameFor=(id:string)=>nodes.value.find(n=>n.id===id)?.name??''
function directoryNameUnavailable(){
  const key='resourceLibraries.directoryNameUnavailable'
  const value=t(key)
  return value===key?(locale.value==='en'?'Directory name unavailable':'目录名称暂不可用'):value
}
function libraryReadablePath(library:MediaLibrary):string|undefined{
  if(!library.contentStorageNodeId||!library.contentRoot)return undefined
  return isCloudNode(library.contentStorageNodeId)
    ?readableCloudDirectory(library.contentRoot,library.contentDisplayPath,cloudRootDisplay.value[library.id])
    :library.contentRoot
}
function libraryDisplayPath(library:MediaLibrary):string{
  const readable=libraryReadablePath(library)
  if(readable)return readable
  const node=nodeNameFor(library.contentStorageNodeId??'')
  return node?`${node} · ${directoryNameUnavailable()}`:directoryNameUnavailable()
}
const customOutputCloudDisplay=useDirectoryDisplayPath(()=>output.value.storage_node_id,()=>output.value.path,()=>isCloudNode(output.value.storage_node_id))
const selectedOutputLibrary=computed(()=>usableLibraries.value.find(l=>l.contentStorageNodeId===output.value.storage_node_id&&l.contentRoot===output.value.path)??null)
const confirmReadableBase=computed(()=>{
  const lib=selectedOutputLibrary.value
  if(lib){
    const readable=libraryReadablePath(lib)
    if(readable)return readable
    const node=nodeNameFor(lib.contentStorageNodeId??'')
    return node?`${lib.name}（${node}）`:lib.name
  }
  if(!output.value.storage_node_id||!output.value.path.trim())return ''
  const readable=isCloudNode(output.value.storage_node_id)
    ?readableCloudDirectory(output.value.path,outputDisplay.value,customOutputCloudDisplay.value)
    :(outputDisplay.value||output.value.path)
  if(readable)return readable
  const node=nodeNameFor(output.value.storage_node_id)
  return node?`${node} · ${directoryNameUnavailable()}`:directoryNameUnavailable()
})
async function resolveDisplayRoots(){
  for(const l of usableLibraries.value){
    if(!l.contentStorageNodeId||!l.contentRoot||!isCloudNode(l.contentStorageNodeId))continue
    const resolved=await resolveDirectoryDisplayPath(l.contentStorageNodeId,l.contentRoot)
    if(resolved){
      cloudRootDisplay.value={...cloudRootDisplay.value,[l.id]:resolved}
      // 养：目录在云端改名或历史库未回填时写回库里，下次任何入口首屏直读（静默尽力，失败不吵用户）。
      if(resolved!==l.contentDisplayPath&&l.contentDirectoryId)
        void updateLibraryDirectoryDisplayName(l.id,l.contentDirectoryId,resolved).catch(()=>{})
    }
  }
}
watch(usableLibraries,()=>{void resolveDisplayRoots()},{immediate:true})
const writableNodes=computed(()=>nodes.value.filter(n=>!n.isReadonly&&!n.isMaintaining))
const nodeIconFor=(id:string)=>storageProviderIcon(nodes.value.find(n=>n.id===id))
/** 最近自定义位置：仅本地浏览器存储，不入库不打扰服务端。 */
const RECENT_TARGETS_KEY='organizer-recent-custom-targets'
interface RecentTarget{title:string;nodeId:string;path:string;displayPath:string}
function loadRecentTargets():RecentTarget[]{try{return JSON.parse(localStorage.getItem(RECENT_TARGETS_KEY)??'[]') as RecentTarget[]}catch{return []}}
const recentTargets=ref<RecentTarget[]>(loadRecentTargets())
function persistRecentTargets(){try{localStorage.setItem(RECENT_TARGETS_KEY,JSON.stringify(recentTargets.value.slice(0,3)))}catch{/* 浏览器存储不可用则仅本次会话可用 */}}
/** 一级快选（2026-11-21 六续·方案 A）：可写资源库（管理页持久化优先级）＋最近自定义位置，点一下即成值。 */
const savePicks=computed<SaveTargetPick[]>(()=>[
  ...usableLibraries.value.map(l=>({title:l.name,subtitle:libraryDisplayPath(l),kind:'library' as const,
    icon:nodeIconFor(l.contentStorageNodeId!),nodeId:l.contentStorageNodeId!,path:l.contentRoot!,displayPath:libraryDisplayPath(l)})),
  ...recentTargets.value.map(r=>({title:r.title,subtitle:r.displayPath,kind:'custom' as const,
    icon:nodeIconFor(r.nodeId),nodeId:r.nodeId,path:r.path,displayPath:r.displayPath})),
])
/** 结构化目标框回显：库根精确命中＝资源库；其余＝自定义目录（名字取路径末段，绝不拿数字 ID 充当标题）。 */
const currentTarget=computed<SaveTargetSummary|null>(()=>{
  if(!output.value.storage_node_id||!output.value.path.trim())return null
  const lib=selectedOutputLibrary.value
  if(lib)return {title:lib.name,nodeName:nodeNameFor(lib.contentStorageNodeId!),kind:'library',
    displayPath:libraryDisplayPath(lib),icon:nodeIconFor(lib.contentStorageNodeId!)}
  const readable=isCloudNode(output.value.storage_node_id)
    ?readableCloudDirectory(output.value.path,outputDisplay.value,customOutputCloudDisplay.value)
    :(outputDisplay.value||output.value.path)
  const nodeName=nodeNameFor(output.value.storage_node_id)
  const display=readable??(nodeName?`${nodeName} · ${directoryNameUnavailable()}`:directoryNameUnavailable())
  return {title:readable?(readable.split('/').filter(Boolean).pop()||readable):(nodeName||directoryNameUnavailable()),nodeName,
    kind:'custom',displayPath:display,icon:nodeIconFor(output.value.storage_node_id)}
})
/** 二级浏览器左轨「快捷直达」用同一份库列表（点库即选即关）。 */
const browserLibraries=computed<BrowserLibraryPick[]>(()=>usableLibraries.value.map(l=>({id:l.id,name:l.name,
  nodeId:l.contentStorageNodeId!,path:l.contentRoot!,displayPath:libraryDisplayPath(l),icon:nodeIconFor(l.contentStorageNodeId!)})))
const targetMenuOpen=ref(false),browserOpen=ref(false)
/** 目标落值（用户动作才会触发）：标记手动优先、同步回显名；非库根精确命中记入最近自定义。 */
function applyTarget(nodeId:string,path:string,displayPath:string){
  userTouchedOutput.value=true
  output.value={storage_node_id:nodeId,path}
  outputDisplay.value=displayPath
  const libraryHit=usableLibraries.value.find(l=>l.contentStorageNodeId===nodeId&&l.contentRoot===path)
  if(!libraryHit&&nodeId&&path.trim()){
    const entry:RecentTarget={title:displayPath.split('/').filter(Boolean).pop()||displayPath,nodeId,path,displayPath}
    recentTargets.value=[entry,...recentTargets.value.filter(r=>!(r.nodeId===entry.nodeId&&r.path===entry.path))].slice(0,3)
    persistRecentTargets()
  }
}
function onQuickPick(pick:SaveTargetPick){
  if(pick.kind==='library'){
    const lib=usableLibraries.value.find(l=>l.contentStorageNodeId===pick.nodeId&&l.contentRoot===pick.path)
    if(lib){applyTarget(pick.nodeId,pick.path,libraryDisplayPath(lib));return}
  }
  applyTarget(pick.nodeId,pick.path,pick.displayPath)
}
/** 二级回话：树上选择/手输校验落值走这里；左轨点库即选即关；移动端「返回快选」重开一级。 */
function onBrowserSelect(location:{nodeId:string;path:string;displayPath:string}){applyTarget(location.nodeId,location.path,location.displayPath)}
function onBrowserLibrary(lib:BrowserLibraryPick){applyTarget(lib.nodeId,lib.path,lib.displayPath)}
function onBrowserBack(){browserOpen.value=false;targetMenuOpen.value=true}
/**
 * 自动预填（2026-11-17 定案沿用）：入口显式携带的首选输出（从某库“文件管理”发起，保留该库上下文）
 * → 持久化优先级最靠前的可写库内容目录。用户手动改过（快选/树上选/手输/清空）后本函数直接跳过。
 */
function autoPickOutput() {
  if(userTouchedOutput.value)return
  const preferred=props.preferredOutput?.storage_node_id
    ? usableLibraries.value.find(l=>l.contentStorageNodeId===props.preferredOutput!.storage_node_id&&l.contentRoot===props.preferredOutput!.path)
    : undefined
  const picked=preferred??usableLibraries.value[0]
  if(picked){output.value={storage_node_id:picked.contentStorageNodeId!,path:picked.contentRoot!};outputDisplay.value=libraryDisplayPath(picked)}
  else{output.value={storage_node_id:'',path:''};outputDisplay.value=''}
}
watch(usableLibraries,()=>autoPickOutput(),{immediate:true})
const visiblePreviewFiles=computed(()=>directoryPreview.value?.files??[])
const visibleSelectionFiles=computed(()=>(fileSelection?.paths??[]).slice(0,selectionVisibleCount.value))
const batchFiles = computed(() => fileSelection
  ? fileSelection.paths.map(path => ({path, name: props.location.names?.[path] ?? path.split('/').pop() ?? path}))
  : directoryPreview.value?.files ?? [])
const batchArchiveRows = ref<Record<string, ArchiveFilePreview>>({})
const batchArchiveError = ref('')
const batchArchiveLoading = ref(false)
const batchPreviewRetry = ref(0)
watch([batchPreviewRequested, batchPreviewRetry, batchFiles, () => input.value.storage_node_id,
  () => output.value.storage_node_id, () => output.value.path, sourceFileAction],
async ([requested, , files, inputNode, outputNode, outputPath, action], _, onCleanup) => {
  batchArchiveRows.value = {}
  batchArchiveError.value = ''
  batchArchiveLoading.value = false
  if (!requested || singleFile.value || !files.length || !outputNode || !outputPath) return

  const request = new AbortController()
  onCleanup(() => request.abort())
  batchArchiveLoading.value = true
  try {
    const {data} = await previewOrganizerArchiveBatch({inputStorageNodeId: inputNode, outputStorageNodeId: outputNode,
      outputPath, sourceFileAction: action, fileNames: files.map(file => file.name)}, request.signal)
    if (request.signal.aborted) return
    if (data.unavailableReason) batchArchiveError.value = data.unavailableReason
    else if (Array.isArray(data.files) && data.files.length === files.length) {
      batchArchiveRows.value = Object.fromEntries(files.map((file, index) => [file.path, data.files[index]!]))
    } else batchArchiveError.value = t('batchArchive.failed')
  } catch (failure) {
    if (!request.signal.aborted) batchArchiveError.value = classifyReadFailure(failure, t, 'batchArchive.failed').message
  } finally {
    if (!request.signal.aborted) batchArchiveLoading.value = false
  }
})
const policyMode = ref<'inherit' | 'custom'>('inherit'), retries = ref(3), exhausted = ref<'continue' | 'stop'>('continue')
const targetConflictPolicy = ref<import('../../api/endpoints').TargetConflictPolicy | 'inherit'>('inherit')
const conflictPolicyItems = computed(() => ([
  { title: t('organizer.conflictPolicyInherit', {policy: t(`targetConflict.policies.${sharedPolicy.value.targetConflictPolicy ?? 'ASK'}`)}), value: 'inherit' },
  { title: t('targetConflict.policies.ASK'), value: 'ASK' },
  { title: t('targetConflict.policies.SKIP'), value: 'SKIP' },
  { title: t('targetConflict.policies.OVERWRITE'), value: 'OVERWRITE' },
  { title: t('targetConflict.policies.LARGER'), value: 'LARGER' },
  { title: t('targetConflict.policies.NEWER'), value: 'NEWER' },
  { title: t('targetConflict.policies.LATEST'), value: 'LATEST' },
]))
const identityAi=ref(true)
const recognizeFragments=ref(true),compareTexts=ref(true)
// 2026-11-16 定案：入库前分段确认流程撤下，面板不再持有 confirmedFragments/忙闲/校验状态；
// recognizeFragments 开关与后端 ConfirmedFragments 兼容契约保留（无确认即不冻结分段）。
const runPriorities=ref<Record<string,number>>({})
const metadataSources=computed(()=>orderedSources(capabilities.value.filter(capability=>capability.id.startsWith('metadata.')),policyMode.value==='custom'?runPriorities.value:globalPriorities.value))
const extensionOrder=ref<string[]>([])
const globalExtensionOrder=ref<string[]>([])
const extensions=computed(()=>[...capabilities.value.filter(item=>item.group==='enrichment')].sort((a,b)=>{
  const index=(id:string)=>{const at=extensionOrder.value.indexOf(id);return at<0?Number.MAX_SAFE_INTEGER:at}
  return index(a.id)-index(b.id)||a.id.localeCompare(b.id)
}))
const configuring=ref<OrganizerCapability|null>(null)
async function refreshExtensions(){try{capabilities.value=(await getOrganizerCapabilities()).data;capabilityError.value=false}catch{capabilityError.value=true}}
const globalSelections=ref<Record<string,boolean>>({})
const globalPriorities=ref<Record<string,number>>({})
const sourceSelections=ref<Record<string,boolean>>({})
function sourceEnabled(source:OrganizerCapability) { return (policyMode.value==='custom'?sourceSelections.value[source.id]:undefined)??globalSelections.value[source.id]??source.enabledByDefault }
watch(policyMode,(mode)=>{
  if(mode==='custom') {
    runPriorities.value={...globalPriorities.value};extensionOrder.value=[...globalExtensionOrder.value]
    sourceSelections.value=Object.fromEntries([...metadataSources.value,...extensions.value].map(source=>[source.id,globalSelections.value[source.id]??source.enabledByDefault]))
    retries.value=sharedPolicy.value.retries;exhausted.value=sharedPolicy.value.exhausted
    identityAi.value=sharedPolicy.value.capabilities?.identityAi??sharedPolicy.value.identityAi??true
    recognizeFragments.value=sharedPolicy.value.recognizeFragments??true;compareTexts.value=sharedPolicy.value.compareTexts??true
    internetSupplement.value={enabled:globalInternetSupplement.value.enabled,requiredFields:[...globalInternetSupplement.value.requiredFields]}
  }
  capabilityOverrides.value={};capabilityValidity.value={};internetChanged.value=false
})
watch([submitting,lookupBusy],states=>emit('busy',states.some(Boolean)),{flush:'sync'})
const validRetries = computed(() => String(retries.value).trim() !== '' && Number.isSafeInteger(Number(retries.value)) && Number(retries.value) >= 0 && Number(retries.value)<=10)
const validInheritedRetries=computed(()=>Number.isSafeInteger(sharedPolicy.value.retries)&&sharedPolicy.value.retries>=0&&sharedPolicy.value.retries<=10)
const internetReady=computed(()=>internetState.value.valid&&!internetState.value.busy&&!!internetState.value.configuration?.modelSelection&&internetState.value.configuration.providers.some(provider=>provider.enabled))
const internetReason=computed(()=>internetState.value.reason||(!internetState.value.configuration?.modelSelection?t('internetMetadata.modelMissing'):!internetState.value.configuration.providers.some(provider=>provider.enabled)?t('internetMetadata.noProviders'):''))
const canSubmit = computed(() => {
  if(submitting.value)return false
  if(effectiveMediaType.value==='AUDIO')return mediaTypeMode.value==='AUDIO'&&canChooseAudio.value&&Boolean(audiobookPanelRef.value?.canSubmit)
  if(effectiveMediaType.value!=='BOOK')return false
  return previewReady.value && !invalidSelection && !loading.value && !storageError.value && !capabilityError.value && !confirmStorageUnsupported.value && !!input.value.storage_node_id && !!input.value.path.trim()
    && !!output.value.storage_node_id && !!output.value.path.trim() && !policyError.value && (policyMode.value === 'inherit' ? validInheritedRetries.value : validRetries.value) && overridesValid.value && !submitting.value && !lookupBusy.value
    && !(!metadataChoice.value&&policyMode.value==='custom'&&internetSupplement.value.enabled&&!internetReady.value)
})
const inputName = computed(() => nodes.value.find(n => n.id === input.value.storage_node_id)?.name ?? '')
const unconfiguredExtensions=computed(()=>extensions.value.filter(item=>sourceEnabled(item)&&!item.configured))
const categoryLabel=(def:SourceCategoryDefinition)=>{const value=t(def.i18nKey);return value===def.i18nKey?(locale.value==='en'?def.labelEn:def.label):value}
const categoryOptions=(defs:SourceCategoryDefinition[])=>defs.map(def=>({id:def.id,label:categoryLabel(def)}))
const metadataCategoryDefs=computed(()=>sourceCategoriesFor(metadataSources.value))
const metadataById=computed(()=>Object.fromEntries(metadataSources.value.map(source=>[source.id,source])))
const metadataCards=computed(()=>metadataSources.value.map(source=>{
  const category=sourceCategoryFor(source)
  return {id:source.id,name:source.name,enabled:sourceEnabled(source),status:capabilityStatus(source.id),category,categoryLabel:categoryLabel(categoryDefinition(category))}
}))
const extensionCards=computed(()=>extensions.value.map(item=>({id:item.id,name:item.name,enabled:sourceEnabled(item),status:capabilityStatus(item.id),warning:!item.configured,category:'enrichment',categoryLabel:categoryLabel(ENRICHMENT_CATEGORY)})))
function moveMetadata(id:string,target:number){
  const original=orderedSources(capabilities.value.filter(item=>item.id.startsWith('metadata.')),globalPriorities.value).map(item=>item.id)
  runPriorities.value=prioritiesForOrder(moveSource(metadataSources.value.map(item=>item.id),id,target),original,globalPriorities.value)
}
function changeMetadata(id:string,values:Record<string,string|number|boolean>){
  capabilityOverrides.value[id]=values
  if(typeof values.sourcePriority==='number')runPriorities.value={...runPriorities.value,[id]:values.sourcePriority}
}
const effectiveOverrides=computed(()=>{
  const values:Record<string,Record<string,string|number|boolean>>=Object.fromEntries(Object.entries(capabilityOverrides.value).map(([id,value])=>[id,{...value}]))
  for(const source of metadataSources.value)if(runPriorities.value[source.id]!==undefined&&runPriorities.value[source.id]!==globalPriorities.value[source.id])values[source.id]={...values[source.id],sourcePriority:runPriorities.value[source.id]!}
  return values
})
async function load() {
  loading.value = true; storageError.value = false; capabilityError.value = false
  const [storage, config, policy, libraries, routingRes] = await Promise.allSettled([getStorageNodes(), getOrganizerCapabilities(), getOrganizerDefaultPolicy(),listLibraries(),getStorageRoutings()])
  // 契约始终是数组；对异常/旧夹具响应兜底为空数组，避免展开非可迭代对象把整个面板打挂。
  if(libraries.status==='fulfilled')outputLibraries.value=Array.isArray(libraries.value.data)?libraries.value.data:[]
  if(routingRes.status==='fulfilled')routings.value=Array.isArray(routingRes.value.data)?routingRes.value.data:[]
  policyError.value = policy.status !== 'fulfilled'
  if (policy.status === 'fulfilled') {
    sharedPolicy.value = policy.value.data
    globalSelections.value=policy.value.data.capabilities??{}
    globalPriorities.value=policy.value.data.sourcePriorities??{}
    globalInternetSupplement.value=policy.value.data.internetSupplement??{enabled:false,requiredFields:['summary','tags','categories']}
    if(!internetChanged.value)internetSupplement.value={enabled:globalInternetSupplement.value.enabled,requiredFields:[...globalInternetSupplement.value.requiredFields]}
    globalExtensionOrder.value=policy.value.data.extensionOrder??[];extensionOrder.value=[...globalExtensionOrder.value]
  }
  if (storage.status === 'fulfilled') nodes.value = storage.value.data
  else { nodes.value = []; storageError.value = true }
  if (config.status === 'fulfilled') capabilities.value = config.value.data
  else { capabilities.value = []; capabilityError.value = true }
  // A connection removed or made unavailable must not remain a selectable draft.
  if (!storageError.value) {
    if (!nodes.value.some(n => n.id === input.value.storage_node_id && !n.isMaintaining)) input.value = { storage_node_id: '', path: '' }
  }
  // 后台刷新只在用户未手动选择时重算默认预填；手动选择/手输保持不动（即使暂时不可用也保留并提示）。
  autoPickOutput()
  loading.value = false
}
function capabilityStatus(id: string) {
  const item = capabilities.value.find(c => c.id === id)
  if (capabilityError.value || !item) return t('organizer.statusReadFailed')
  if (item.state === 'NOT_INSTALLED') return t('organizer.notInstalled')
  if (item.state === 'READY_UNCHECKED') return item.group==='enrichment'?item.description||item.reason:''
  return item.reason || t('organizer.notConfigured')
}
watch(()=>[effectiveMediaType.value,input.value.storage_node_id,output.value.storage_node_id,output.value.path,sourceFileAction.value,manualTitle.value,manualAuthor.value,hasActiveMetadataSources.value],()=>{void refreshArchivePreview()})
onMounted(()=>{void load();if(!fileSelection)void refreshDirectoryPreview()})
async function submit() {
  if (!canSubmit.value) return
  if(effectiveMediaType.value==='AUDIO'){
    submitting.value = true
    try {
      const run = await audiobookPanelRef.value?.submit()
      if (run) await openRun(run)
    } finally {
      submitting.value = false
    }
    return
  }
  if(!fileSelection&&directoryPreview.value?.expiresAt&&Date.parse(directoryPreview.value.expiresAt)<=Date.now()){await refreshDirectoryPreview();return}
  submitting.value = true; submitError.value = ''
  try {
    const options = policyMode.value === 'inherit' ? { policyMode: 'inherit' } : {
      ...Object.fromEntries([...metadataSources.value,...extensions.value].map(source=>[source.id,sourceEnabled(source)])),
      extensionOrder: extensionOrder.value,
      identityAi: identityAi.value,
      recognizeFragments: recognizeFragments.value, compareTexts: compareTexts.value,
      ...(internetChanged.value ? {internetSupplement:internetSupplement.value.enabled,internetSupplementFields:internetSupplement.value.requiredFields} : {}),
      policyMode: policyMode.value,
      retries: Number(retries.value), exhausted: exhausted.value,
    }
    const { data } = await startOrganizer({ input: { storageNodeId: input.value.storage_node_id, path: input.value.path },
      output:{storageNodeId:output.value.storage_node_id,path:output.value.path},sourceFileAction:sourceFileAction.value,
      ...(fileSelection?{selectedPaths:fileSelection.paths}:{directoryPreviewId:directoryPreview.value!.id}),
      ...(singleFile.value&&metadataChoice.value?{metadataChoiceId:metadataChoice.value}:singleFile.value&&(manualTitle.value.trim()||manualAuthor.value.trim())?{identity:Object.fromEntries(Object.entries({title:manualTitle.value.trim(),author:manualAuthor.value.trim()}).filter(([,value])=>!!value))}:{}),
      ...(policyMode.value==='custom'&&internetSupplement.value.enabled&&internetState.value.configuration?{internetPlan:{model:internetState.value.configuration.modelSelection??null,mode:internetState.value.configuration.mode,providers:internetState.value.configuration.providers}}:{}),
      capabilityOverrides:policyMode.value==='inherit'?{}:Object.fromEntries(Object.entries(effectiveOverrides.value).filter(([id,values])=>[...metadataSources.value,...extensions.value].some(source=>source.id===id)&&Object.keys(values).length>0)),
      options: { ...options, targetConflictPolicy: targetConflictPolicy.value === 'inherit' ? (sharedPolicy.value?.targetConflictPolicy ?? 'ASK') : targetConflictPolicy.value } })
    await openRun(data)
  } catch (e: unknown) {
    const err = extractApiError(e, t('organizer.submitFailed'))
    if (err.jobId && err.runId) {
      await openRun({ jobId: err.jobId, runId: err.runId })
      return
    }
    submitError.value = err.message
  }
  finally { submitting.value = false }
}
async function openRun({jobId,runId}:{jobId:string;runId:string}) {
  emit('submitted')
  await router.push({ name: 'PipelineJobDetail', params: { id: jobId }, query: { runId, returnTo: props.returnTo } })
}
defineExpose({submit,canSubmit,submitting})
</script>
<template>
 <div class="organizer-submission">
  <v-alert v-if="submitError||policyError||storageError||capabilityError" type="error" variant="tonal" class="mb-4">{{submitError||t(policyError?'organizer.policyReadFailed':storageError?'organizer.storageReadFailed':'organizer.statusReadFailed')}}<v-btn variant="text" :disabled="submitting" @click="load">{{t('common.retry')}}</v-btn></v-alert>
  <v-progress-linear v-if="loading" indeterminate/>
  <v-alert v-if="!loading&&unconfiguredExtensions.length" type="warning" variant="tonal" class="mb-4">{{t('organizer.configureBeforeStart',{names:unconfiguredExtensions.map(item=>item.name).join('、')})}}</v-alert>

  <!-- 1. 统一内容类型选择：自动识别 / 电子书 / 有声书，不再拆分多个整理入口 -->
  <section class="org-type-row mb-4">
   <span class="org-row-label">{{ t('organizer.contentType') }}</span>
   <v-btn-toggle v-model="mediaTypeMode" mandatory density="compact" variant="outlined" color="primary" :disabled="loading||submitting" data-testid="organizer-media-type">
    <v-btn value="AUTO" size="small">{{ t(loading ? 'organizer.contentAuto' : detectedMediaKind==='AUDIO' ? 'organizer.contentAutoAudio' : detectedMediaKind==='BOOK' ? 'organizer.contentAutoBook' : 'organizer.contentAuto') }}</v-btn>
    <v-btn value="BOOK" size="small" prepend-icon="mdi-book-open-page-variant-outline" :disabled="!canChooseBook">{{ t('organizer.contentBook') }}</v-btn>
    <v-btn value="AUDIO" size="small" prepend-icon="mdi-headphones" :disabled="!canChooseAudio">{{ t('audiobook.mediaType') }}</v-btn>
   </v-btn-toggle>
  </section>

  <p v-if="!loading && effectiveMediaType==='AUDIO' && mediaTypeMode==='AUTO' && canChooseAudio"
     class="footnote mb-4" role="status">{{ t('organizer.confirmAudioContent') }}</p>
  <p v-else-if="!loading && !fileSelection && mediaTypeMode==='AUDIO'"
     class="footnote mb-4">{{ t('organizer.audioDirectoryScope') }}</p>
  <AudiobookImportDialog
   v-if="!loading && effectiveMediaType==='AUDIO' && canChooseAudio"
   ref="audiobookPanelRef"
   :selection="audiobookSelection"
   :nodes="nodes"
   :libraries="outputLibraries"
  />
  <v-alert v-else-if="!loading && effectiveMediaType==='AUDIO'" type="info" variant="tonal" density="compact">
   {{ t('organizer.audioSourceUnavailable') }}
  </v-alert>
  <v-alert v-else-if="mixedSelection" type="info" variant="tonal" density="compact" data-testid="organizer-mixed-selection">
   {{ t('organizer.mixedSelection') }}
  </v-alert>
  <p v-else-if="!loading && effectiveMediaType===null" role="status" class="footnote mb-4">
   {{ t(detectedMediaKind==='MIXED' ? 'organizer.mixedDirectory' : directoryAudio==='pending'||previewBusy ? 'organizer.detectingContent' : 'organizer.chooseContentType') }}
  </p>

  <template v-else-if="effectiveMediaType==='BOOK'">
  <!-- 2. 来源摘要（单文件精简一行，文件夹展示格式统计条；不再重复念文件名和防御式免责） -->
  <div v-if="fileSelection" class="file-selection-summary mb-4" data-testid="organizer-confirm-summary">
   <div class="selection-file-icon"><v-icon :icon="singleFile?'mdi-file-document-outline':'mdi-folder-outline'" size="20"/></div>
   <div class="selection-file-info">
    <h2>{{singleFile?(props.location.names?.[fileSelection!.paths[0]!]??fileSelection!.paths[0]!.split('/').pop()):t('metadataSelection.fileCount',{count:fileSelection.paths.length})}}</h2>
    <p class="selection-location" :title="`${inputName} · ${props.location.directoryLabel??fileSelection.directory}`">{{inputName}} · {{props.location.directoryLabel??fileSelection.directory}}</p>
    <details v-if="fileSelection&&!singleFile" class="selection-details" data-testid="selection-details"
      @toggle="event => { if ((event.currentTarget as HTMLDetailsElement).open) batchPreviewRequested = true }">
      <summary>{{ t('folderOrganizer.viewDetails') }}（{{ fileSelection.paths.length }}）</summary>
      <p v-if="batchArchiveLoading" role="status" class="footnote">{{ t('batchArchive.loading') }}</p>
      <p v-else-if="batchArchiveError" class="footnote" role="alert">{{ batchArchiveError }} <v-btn variant="text" size="small" @click="batchPreviewRetry++">{{ t('common.retry') }}</v-btn></p>
      <ul class="directory-preview-list">
        <li v-for="file in visibleSelectionFiles" :key="file" :title="file">
          {{ props.location.names?.[file]??file.split('/').pop() }}
          <OrganizerArchivePreviewLine v-if="batchArchiveRows[file]" :preview="batchArchiveRows[file]" />
        </li>
      </ul>
      <v-btn v-if="selectionVisibleCount < fileSelection.paths.length" variant="text" size="small"
             data-testid="selection-load-more"
             @click="selectionVisibleCount += PREVIEW_PAGE_SIZE">{{ t('folderOrganizer.loadMore') }}</v-btn>
    </details>
   </div>
  </div>
  <section v-if="!fileSelection" class="directory-preview mb-4" data-testid="organizer-directory-preview" aria-live="polite">
   <div v-if="previewBusy" role="status"><v-progress-linear indeterminate class="mb-2"/>{{t('folderOrganizer.loading')}}</div>
   <v-alert v-else-if="previewError" type="error" variant="tonal">{{previewError}}<v-btn variant="text" @click="refreshDirectoryPreview">{{t('common.retry')}}</v-btn></v-alert>
   <template v-else-if="directoryPreview">
    <div class="preview-card" :class="{'preview-card-empty':!directoryPreview.fileCount,'preview-card-truncated':directoryPreview.fileCount>0&&directoryPreview.truncated}">
     <div class="preview-card-head" :class="{'preview-clickable':directoryPreview.files.length>0}" @click="togglePreview">
      <div class="preview-folder-icon"><v-icon :icon="directoryPreview.fileCount?'mdi-folder-outline':'mdi-folder-off-outline'" size="22"/></div>
      <div class="preview-source">
       <div class="preview-source-title">
        <h2 data-testid="directory-preview-title">{{directoryDisplayName}}</h2>
        <span class="preview-badge">{{inputName}}</span>
        <span v-if="directoryPreview.directoryCount>1" class="preview-badge">{{t('folderOrganizer.recursiveBadge')}}</span>
       </div>
       <p class="preview-path" :title="input.path">{{input.path}}</p>
      </div>
      <v-btn v-if="directoryPreview.files.length" icon="mdi-chevron-down" variant="text" size="small" class="preview-toggle" data-testid="directory-preview-toggle" :aria-expanded="previewOpen" :aria-label="t('folderOrganizer.viewDetails')" :title="t('folderOrganizer.viewDetails')"/>
     </div>
     <div class="preview-summary">
      <p v-if="!directoryPreview.fileCount" class="preview-summary-text preview-summary-empty" data-testid="directory-preview-counts">{{t('folderOrganizer.empty')}}</p>
      <template v-else-if="directoryPreview.truncated">
       <p class="preview-summary-text" data-testid="directory-preview-counts">{{t('folderOrganizer.tooLarge')}}</p>
       <span class="preview-meta">{{t('folderOrganizer.sampledMeta',{listed:directoryPreview.fileCount})}}</span>
      </template>
      <template v-else>
       <p class="preview-summary-text tabular" data-testid="directory-preview-counts"><strong class="preview-count-number">{{directoryPreview.fileCount}}</strong><span class="preview-count-unit">{{t('folderOrganizer.filesUnit')}}<span v-if="skippedTotal" class="preview-skipped-count"> · {{skippedTotal}} {{t('folderOrganizer.skippedUnit')}}</span></span></p>
       <span v-if="previewTotalSize" class="preview-meta tabular">{{previewTotalSize}}</span>
      </template>
     </div>
     <div v-if="formatDistribution.length" class="preview-format-bar" data-testid="directory-format-bar">
      <div class="preview-format-track"><span v-for="item in formatDistribution" :key="item.format" class="preview-format-segment" :style="{width:(item.share*100).toFixed(2)+'%',background:item.bar}" :title="`${item.format}: ${item.count}`"/></div>
      <div class="preview-format-legend"><span v-for="item in formatDistribution" :key="item.format"><i :style="{background:item.bar}"/>{{item.format}} {{item.count}}</span></div>
     </div>
     <v-expand-transition>
      <div v-show="previewOpen&&directoryPreview.files.length" class="preview-drawer" data-testid="directory-details">
       <p v-if="batchArchiveLoading" role="status" class="footnote">{{ t('batchArchive.loading') }}</p>
       <p v-else-if="batchArchiveError" class="footnote" role="alert">{{ batchArchiveError }} <v-btn variant="text" size="small" @click="batchPreviewRetry++">{{ t('common.retry') }}</v-btn></p>
       <p v-else-if="Object.keys(batchArchiveRows).length" class="footnote">{{ t(directoryPreview.truncated ? 'batchArchive.sampleOnly' : 'batchArchive.folderRescan') }}</p>
       <ul class="preview-file-list" data-testid="directory-file-list">
        <li v-for="file in visiblePreviewFiles" :key="file.path" :title="file.path" class="preview-file-row">
          <span class="preview-file-blob" :style="{background:formatStyle(file.format).chip,color:formatStyle(file.format).text}"><v-icon size="14" :icon="previewFileIcon(file.format)"/></span>
          <div class="preview-file-description">
           <span class="preview-file-name">{{file.name}}</span>
           <OrganizerArchivePreviewLine v-if="batchArchiveRows[file.path]" :preview="batchArchiveRows[file.path]" />
          </div>
          <span class="preview-file-size tabular">{{formatFileSize(file.size??null)}}</span>
          <span class="preview-file-format" :style="{color:formatStyle(file.format).text,background:formatStyle(file.format).chip,borderColor:formatStyle(file.format).bar}">{{file.format}}</span>
        </li>
       </ul>
      </div>
     </v-expand-transition>
     <details v-if="skippedTotal" class="selection-details preview-drawer" data-testid="directory-skipped"><summary>{{t('folderOrganizer.skipped')}}（{{ skippedTotal }}）</summary><ul class="directory-preview-list"><li v-for="item in directoryPreview.skipped" :key="item.path" :title="item.path"><span>{{item.name??item.path}} — {{item.reason}}</span></li></ul></details>
    </div>
   </template>
  </section>

  <!-- 3. 保存到（单行轻预估，去掉重复的巨型核对框） -->
  <section class="mb-4">
   <h3 class="org-sec-label mb-2">{{t('resourceLibraries.organizeDestination')}}</h3>
   <div v-if="usableLibraries.length||writableNodes.length">
    <OrganizerSaveTarget v-model:open="targetMenuOpen" :target="currentTarget" :picks="savePicks"
                        :disabled="submitting" @pick="onQuickPick" @browse="browserOpen=true"/>
    <OrganizerLocationPicker v-model:open="browserOpen" :nodes="writableNodes" :libraries="browserLibraries"
                             :initial="output.storage_node_id?{nodeId:output.storage_node_id,path:output.path}:undefined"
                             @select="onBrowserSelect" @select-library="onBrowserLibrary" @back="onBrowserBack"/>
    <p v-if="singleFile && confirmTargetDirPreview && confirmFileNamePreview" class="org-dest-preview" :title="`${confirmTargetDirPreview}/${confirmFileNamePreview}`">
     预计路径：<code>{{ confirmTargetDirPreview }}/{{ confirmFileNamePreview }}</code>
    </p>
   </div>
   <v-alert v-else-if="!loading" type="warning" variant="tonal" class="mb-3"
             data-testid="organizer-no-writable-library">
    {{ t('resourceLibraries.noWritableLibrary') }}
    <v-btn variant="text" size="small"
           @click="router.push('/settings/resource-libraries')">{{ t('resourceLibraries.configureLibraryCta') }}</v-btn>
   </v-alert>
  </section>

  <!-- 仅真正存在冲突或不支持时才出现紧凑提示，平时零噪点 -->
  <v-alert v-if="confirmStorageUnsupported" type="error" variant="tonal" density="compact" class="mb-4" data-testid="confirm-storage-unsupported">{{ confirmStorageUnsupported }}</v-alert>
  <v-alert v-else-if="confirmSameNameConflict" type="warning" variant="tonal" density="compact" class="mb-4" data-testid="confirm-conflict-warning">{{ t('organizer.confirmSameNameConflict') }}</v-alert>
  <div v-if="!loading && !policyError" class="org-custom-conflict mb-4" data-testid="confirm-conflict-policy">
   <v-select v-model="targetConflictPolicy" :items="conflictPolicyItems" :label="t('targetConflict.policyLabel')"
     :disabled="submitting" variant="outlined" density="compact" hide-details />
   <p v-if="targetConflictPolicy!=='inherit'" class="footnote mt-1">{{ t('organizer.confirmPolicyThisRun') }}</p>
   <p v-if="conflictCheckPending" class="footnote mt-1" data-testid="confirm-conflict-unchecked">{{ conflictCheckPending }}</p>
  </div>

  <!-- 4. 原文件处置（长说明收进 tooltip，不铺满屏防御式文案） -->
  <section class="mb-4 source-action-section" data-testid="organizer-source-action">
   <div class="org-sec-head mb-1">
    <h3 class="org-sec-label">{{ t('organizer.sourceActionTitle') }}</h3>
    <v-tooltip location="top" max-width="340">
     <template #activator="{ props: tip }">
      <v-icon v-bind="tip" icon="mdi-information-outline" size="14" class="text-disabled org-tip-icon" />
     </template>
     {{ t('organizer.sourceActionMoveHint') }}
    </v-tooltip>
   </div>
   <v-radio-group v-model="sourceFileAction" inline hide-details color="primary" :disabled="submitting" class="configuration-mode">
    <v-radio value="COPY" label="复制（保留原文件）" data-testid="source-action-copy"/>
    <v-radio value="MOVE" label="移动（入库后移除）" data-testid="source-action-move"/>
   </v-radio-group>
  </section>

  <div class="organizer-columns"><div class="form-column">
          <OrganizerMetadataPicker v-if="singleFile" v-model:title="manualTitle" v-model:author="manualAuthor" v-model:choice="metadataChoice" :node-id="input.storage_node_id" :path="fileSelection!.paths[0]!" :disabled="submitting" :internet-configuration="policyMode==='custom'?internetState.configuration:null" @busy="lookupBusy=$event"/>
          <section class="organizer-options advanced-options" :aria-label="t('organizer.advanced')">
          <div class="options-content">
            <v-radio-group v-model="policyMode" inline hide-details color="primary" :disabled="loading||policyError||submitting" :aria-label="t('organizer.configurationMode')" class="configuration-mode">
              <v-radio value="inherit" :label="t('organizer.inheritAll')" />
              <v-radio value="custom" :label="t('organizer.customizeRun')" />
            </v-radio-group>
            <p class="footnote configuration-hint">{{t(policyMode==='inherit'?'organizer.inheritAllHint':'organizer.customizeRunHint')}} <router-link v-if="policyMode==='inherit'" to="/settings/organizer">{{t('organizer.settingsTitle')}}</router-link></p>
            <v-alert v-if="capabilityError" type="warning" variant="tonal" class="mt-4">{{t('organizer.statusReadFailed')}}<v-btn variant="text" @click="refreshExtensions">{{t('common.retry')}}</v-btn></v-alert>
            <div v-if="policyMode==='custom'" class="custom-configuration">
            <BasicMetadataExtractionSection v-model:identity-ai="identityAi" show-identity-ai :items="capabilities.filter(item=>item.group==='extraction')" :disabled="submitting" @configure="item=>configuring=item"/>
            <OrganizerTextAnalysisOptions v-model:recognize-fragments="recognizeFragments" v-model:compare-texts="compareTexts" :disabled="submitting"/>
            <OrganizerConfigurationSection :title="t('organizer.sourcesTitle')" :description="t('organizer.singleRunSourcesHint')">
            <SourcePriorityCards :items="metadataCards" :disabled="submitting" batch :categories="categoryOptions(metadataCategoryDefs)" @move="moveMetadata" @enabled="(id,value)=>sourceSelections[id]=value">
              <template #actions="{item}"><OrganizerCapabilityConfig :plugin="metadataById[item.id]!.pluginId" :type="metadataById[item.id]!.nodeType" :configuration-target="metadataById[item.id]" :source-priority="runPriorities[item.id]" :enabled="item.enabled" @updated="refreshExtensions" @change="changeMetadata(item.id,$event)" @valid="capabilityValidity[item.id]=$event"/></template>
            </SourcePriorityCards>
            </OrganizerConfigurationSection>
            <OrganizerConfigurationSection :title="t('internetMetadata.title')">
              <div class="internet-enablement"><v-switch v-model="internetSupplement.enabled" :disabled="submitting" :label="t('organizerInternet.enabled')" color="primary" hide-details density="compact" @update:model-value="internetChanged=true"/><p class="footnote">{{t('organizerInternet.hint')}}</p></div>
              <p class="text-caption text-medium-emphasis mt-3">{{t('organizerIdentity.internetRunHint')}}</p>
              <InternetMetadataEditor embedded :disabled="submitting" @state="internetState=$event"/>
              <p v-if="internetSupplement.enabled&&!internetReady&&internetReason" class="text-warning text-caption" role="status">{{internetReason}}</p>
            </OrganizerConfigurationSection>
            <OrganizerConfigurationSection :title="t('organizerExtensions.title')" :description="t('organizerExtensions.hint')">
            <SourcePriorityCards :items="extensionCards" :disabled="submitting" batch :categories="categoryOptions([ENRICHMENT_CATEGORY])" @move="(id,target)=>extensionOrder=moveSource(extensions.map(item=>item.id),id,target)" @enabled="(id,value)=>sourceSelections[id]=value" @configure="id=>configuring=extensions.find(item=>item.id===id)??null">
              <template #actions="{item}"><OrganizerCapabilityConfig :plugin="extensions.find(extension=>extension.id===item.id)!.pluginId" :type="extensions.find(extension=>extension.id===item.id)!.nodeType" :configuration-target="extensions.find(extension=>extension.id===item.id)" :enabled="item.enabled" @updated="refreshExtensions" @change="capabilityOverrides[item.id]=$event" @valid="capabilityValidity[item.id]=$event"/></template>
            </SourcePriorityCards>
          </OrganizerConfigurationSection>
          <OrganizerConfigurationSection :title="t('organizer.failurePolicy')" :description="t('organizer.retryMeaning')">
            <div class="policy-fields"><v-text-field v-model.number="retries" :disabled="submitting" type="number" min="0" max="10" :label="t('organizer.retryCount')" :error-messages="validRetries ? [] : t('organizer.retryInvalid')" variant="outlined" density="comfortable" hide-details="auto" />
              <v-select v-model="exhausted" :disabled="submitting" :items="[{title:t('organizer.continue'),value:'continue'},{title:t('organizer.stop'),value:'stop'}]" :label="t('organizer.exhausted')" variant="outlined" density="comfortable" hide-details="auto" /></div>
          </OrganizerConfigurationSection>
          </div></div></section>
        </div>
      </div>

 <OrganizerExtensionConfiguration v-model="configuring" @updated="refreshExtensions"/>
 </template>
 </div>
</template>

<style scoped>
.directory-preview-list li{margin-bottom:8px}
.directory-preview{overflow-wrap:anywhere}.directory-preview-list{max-height:220px;overflow:auto;padding-left:20px;margin:12px 0;font-size:13px;line-height:1.8}
.identity-correction{margin-bottom:20px;padding:16px;border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:12px}.identity-correction summary{font-size:14px;font-weight:600;cursor:pointer}
.file-selection-summary{display:flex;align-items:center;gap:12px;padding:12px 14px;border:1px solid rgb(var(--v-theme-border-color));border-radius:10px;background:rgba(var(--v-theme-on-surface),.025);overflow-wrap:anywhere}
.selection-file-icon{background:rgba(var(--v-theme-primary),.1);color:rgb(var(--v-theme-primary));display:grid;place-items:center;width:38px;height:38px;border-radius:8px;flex-shrink:0}
.selection-file-info{min-width:0;flex:1}
.selection-file-info h2{font-size:14.5px;line-height:1.4;font-weight:600;margin:0}
.selection-location{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin:2px 0 0}
.org-type-row{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;padding-bottom:12px;border-bottom:1px solid rgb(var(--v-theme-border-color))}
.org-row-label,.org-sec-label{font-size:13px;font-weight:600;color:rgb(var(--v-theme-on-surface));margin:0}
.org-sec-head{display:flex;align-items:center;gap:6px}
.org-tip-icon{cursor:help;opacity:.72}
.org-dest-preview{margin:6px 0 0;font-size:12px;color:rgb(var(--v-theme-on-surface-variant));overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.org-dest-preview code{font-family:var(--font-mono,monospace);font-size:11.5px;color:rgb(var(--v-theme-on-surface));opacity:.85}
.org-custom-conflict{max-width:380px}
.organizer-columns { display:grid; grid-template-columns:minmax(0,1fr); gap:22px; align-items:start; } .form-column { display:grid; gap:20px; }
.organizer-options { border:1px solid rgb(var(--v-theme-border-color)); border-radius:10px; background:rgb(var(--v-theme-surface)); overflow:hidden; }
.organizer-options>summary { cursor:pointer; position:relative; padding:22px 54px 22px 26px; list-style:none; }
.organizer-options>summary::-webkit-details-marker { display:none; }
.organizer-options>summary::after { content:'›'; position:absolute; right:26px; top:25px; font-size:23px; line-height:1; color:rgba(var(--v-theme-on-surface),.65); transform:rotate(90deg); }
.organizer-options[open]>summary::after { transform:rotate(-90deg); }
.organizer-options>summary:focus-visible { outline:2px solid rgb(var(--v-theme-primary)); outline-offset:-4px; border-radius:10px; }
.options-title { display:block; font-size:18px; font-weight:650; }
.options-summary { display:block; font-size:12px; margin-top:7px; line-height:1.6; color:rgba(var(--v-theme-on-surface),.6); }
.organizer-options[open]>summary { border-bottom:1px solid rgb(var(--v-theme-border-color)); }
.options-content { padding:14px 18px 18px; }
.options-content>.footnote:first-child { margin-top:0; }
.configuration-mode{margin:0}.configuration-mode :deep(.v-selection-control-group){gap:12px 28px}.configuration-hint{margin-top:8px}.custom-configuration{display:grid;gap:24px;margin-top:24px}
.footnote { font-size:12px; line-height:1.8; color:rgba(var(--v-theme-on-surface),.6); margin:16px 0 0; }
.policy-fields { display:grid; grid-template-columns:minmax(0,1fr) minmax(0,1fr); gap:20px; }
.form-column{min-width:0}
@media(max-width:650px) { .organizer-options>summary { padding-left:20px; } .options-content { padding:20px; } .policy-fields { grid-template-columns:1fr; } }
.organizer-submission{min-width:0}.file-selection-summary ul{max-height:150px}
/* 结构化目标框：主位目标名＋节点徽章＋可读路径；值只能来自下拉可写库或目录浏览器确认存在的目录 */
.selection-details{margin-top:10px;min-width:0}.selection-details summary{cursor:pointer;font-size:13px;color:rgb(var(--v-theme-primary));user-select:none}
.selection-details .directory-preview-list{margin-top:8px}
.preview-file-list li{margin-bottom:2px;line-height:1.5}
.preview-file-row{display:flex;align-items:center;gap:10px;padding:6px 10px;border-radius:8px}
.preview-file-row:hover{background:rgba(var(--v-theme-on-surface),.05)}
.preview-file-description{flex:1;min-width:0}
.preview-file-description .preview-file-name{display:block}
.preview-file-name{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.preview-file-size{color:rgb(var(--v-theme-on-surface-variant));font-size:12px;white-space:nowrap}
.preview-file-format{font-size:11px;border:1px solid;border-radius:6px;padding:0 6px;white-space:nowrap}
/* 2026-11-20 预览卡片：来源信息＋计数＋明细抽屉合并为一张常驻卡片（借鉴外部设计稿，翻译成本项目主题变量） */
.preview-card{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:12px;padding:14px 16px;overflow-wrap:anywhere}
.preview-card-head{display:flex;align-items:flex-start;gap:12px;flex-wrap:wrap}
.preview-folder-icon{display:grid;place-items:center;width:40px;height:40px;flex-shrink:0;border-radius:10px;background:rgba(var(--v-theme-primary),.08);border:1px solid rgba(var(--v-theme-primary),.22);color:rgb(var(--v-theme-primary))}
.preview-card-empty .preview-folder-icon{background:rgba(var(--v-theme-amber),.1);border-color:rgba(var(--v-theme-amber),.3);color:rgb(var(--v-theme-amber))}
.preview-source{min-width:0;flex:1 1 220px}
.preview-source-title{display:flex;align-items:center;gap:8px;flex-wrap:wrap;min-width:0}
.preview-source-title h2{font-size:16px;line-height:1.4;font-weight:650;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:100%}
.preview-badge{font-size:11px;padding:1px 7px;border-radius:6px;background:rgba(var(--v-theme-on-surface),.06);color:rgba(var(--v-theme-on-surface),.6);white-space:nowrap}
.preview-path{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.preview-actions{display:flex;align-items:center;gap:4px;flex-shrink:0;margin-top:2px;margin-left:auto}
.preview-toggle{flex-shrink:0;margin-top:2px}
.preview-clickable{cursor:pointer}
.preview-clickable:hover{background:rgba(128,128,128,.05);border-radius:8px}
/* Vuetify 把图标渲染在 v-btn 子组件内部，scoped 样式必须 :deep() 穿透，否则 chevron 旋转不生效 */
.preview-toggle :deep(.v-icon){transition:transform .2s ease}
.preview-toggle[aria-expanded="true"] :deep(.v-icon){transform:rotate(180deg)}
.preview-chevron-open{transform:rotate(180deg)}
.preview-card-truncated .preview-folder-icon{background:rgba(56,189,248,.12);border-color:rgba(56,189,248,.3);color:#38bdf8}
.preview-summary{margin-top:12px;padding-top:10px;border-top:1px solid rgba(var(--v-border-color),var(--v-border-opacity));display:flex;align-items:baseline;justify-content:space-between;gap:10px;flex-wrap:wrap}
.preview-count-number{font-size:20px;font-weight:700;line-height:1;margin-right:6px}
.preview-count-unit{font-size:13px;color:rgba(var(--v-theme-on-surface),.75)}
.preview-meta{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));white-space:nowrap}
.preview-summary-text{font-size:13px;margin:0}
.preview-summary-empty{color:rgb(var(--v-theme-amber))}
.preview-meta{font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.preview-skipped-count{color:rgb(var(--v-theme-amber))}
.preview-format-bar{margin-top:10px}
.preview-format-track{display:flex;height:6px;border-radius:999px;overflow:hidden;gap:2px;background:rgba(var(--v-theme-on-surface),.05)}
.preview-format-segment{display:block;height:100%}
.preview-format-legend{display:flex;gap:14px;flex-wrap:wrap;margin-top:6px;font-size:11px;color:rgba(var(--v-theme-on-surface),.6)}
.preview-format-legend i{display:inline-block;width:6px;height:6px;border-radius:999px;margin-right:5px}
.tabular{font-variant-numeric:tabular-nums}
.preview-drawer{margin-top:10px}
.preview-file-list{list-style:none;margin:0;padding:0 6px 4px 0;max-height:248px;overflow-y:auto;-webkit-mask-image:linear-gradient(to bottom,#000 0%,#000 94%,transparent 100%);mask-image:linear-gradient(to bottom,#000 0%,#000 94%,transparent 100%)}
.preview-file-list::-webkit-scrollbar{width:5px}
.preview-file-list::-webkit-scrollbar-thumb{background:rgba(255,255,255,.12);border-radius:999px}
.preview-file-list::-webkit-scrollbar-thumb:hover{background:rgba(255,255,255,.22)}
.preview-file-blob{display:grid;place-items:center;width:26px;height:26px;border-radius:7px;flex-shrink:0}
.selection-file-icon{display:grid;place-items:center;padding:0;width:44px;height:48px;flex-shrink:0}.file-selection-summary{padding-top:0}
.confirm-plan-card{border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:10px;padding:12px 14px;background:rgba(var(--v-theme-surface-variant),.25)}
.confirm-plan-title{font-size:13px;font-weight:650;margin-bottom:8px}
.confirm-plan-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px 16px;margin:0;font-size:12px}
.confirm-plan-grid dt{color:rgb(var(--v-theme-on-surface-variant));margin-bottom:2px}
.confirm-plan-grid dd{margin:0;overflow-wrap:anywhere;font-weight:500}
.confirm-plan-full{grid-column:1/-1}
.confirm-estimated-badge{display:inline-block;margin-left:6px;padding:0 6px;border-radius:999px;font-size:10px;font-weight:600;background:rgba(var(--v-theme-warning),.15);color:rgb(var(--v-theme-warning));vertical-align:middle}
.confirm-estimated-hint{margin:4px 0 0;font-size:11px;line-height:1.4;color:rgb(var(--v-theme-on-surface-variant))}
@media(max-width:600px){.confirm-plan-grid{grid-template-columns:1fr}}
</style>

