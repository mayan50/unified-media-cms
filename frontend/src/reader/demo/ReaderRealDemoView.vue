<script setup lang="ts">
// P2a 真实文件验收页：隔离演示路由使用，正式 ReaderView 不引用本页。
// 真实引擎经薄适配器接入 ReaderShell；进度仍走 LocalProgressStore（V87 未实施）。
import { getCurrentInstance, onBeforeUnmount, ref, shallowRef } from 'vue'
import ReaderShell from '../shell/ReaderShell.vue'
import { EpubAdapter } from '../adapters/epub/EpubAdapter'
import { PdfAdapter } from '../adapters/pdf/PdfAdapter'
import { LocalProgressStore } from '../progress/LocalProgressStore'
import { progressStorageKey } from '../progress/ReaderProgressStore'
import { getAssetDetail } from '../../api/endpoints'
import type { ReaderAdapter } from '../adapters/adapter'
import type { ReaderFormat, ReaderSource, SavedLocation } from '../model/types'

interface Preset {
  id: string
  label: string
  assetId: string
  fileId: string
  broken?: boolean
  encrypted?: boolean
  /** 本地 Vite 夹具（tests/fixtures），不经过后端与数据库，仅隔离演示路由使用。 */
  fixtureUrl?: string
  fixtureFormat?: ReaderFormat
  fixtureFingerprint?: string
}

// 样本均取自隔离库 cms_reader_verify_20261104 真实记录，未改动任何后端数据。
const PRESETS: Preset[] = [
  { id: 'epub-biliang', label: 'EPUB｜逼良为妃（BOOK_DOCUMENT）', assetId: '6415b6db-6df1-4712-92d0-6f2a3bbefbea', fileId: '9fbb3353-79c4-4cf3-86b7-061d0d7ae7aa' },
  { id: 'epub-guihun', label: 'EPUB｜归魂（BOOK_DOCUMENT）', assetId: 'a1ffa749-ce1d-4f1e-b928-b58e760bfae3', fileId: 'fe05e126-f1fe-450e-96c3-7a6265baf608' },
  // 注：原“恋上女老师”转换样本在 2026-11-05 23:11 的外部环境重置中随 content 根一并清除且无源文件可恢复，已下架该预设。
  { id: 'epub-jingji', label: 'EPUB｜荆棘之城（azw3 本地重转 epub）', assetId: 'e393000d-18a9-46d1-8836-4a00185858b7', fileId: '2eae4fb6-7939-4212-a6ef-5a9645ea404a' },
  { id: 'pdf-qingtian', label: 'PDF｜轻舔丝绒（67MB 扫描件 / Range 加载）', assetId: 'fc287c6b-e77d-47a1-aa4b-6fd63621d7c9', fileId: 'cf5de66e-a515-46b7-bc5b-6693859752a1' },
  { id: 'pdf-encrypted', label: 'PDF｜加密样本（vue-pdfz 原生密码遮罩，密码 test1234）', assetId: 'fixture-asset', fileId: 'fixture-encrypted-pdf', encrypted: true },
  // 自建夹具：同一 spine XHTML 内含两个目录锚点 + 嵌套目录，仅供隔离演示/边界验收，不接后端
  {
    id: 'epub-anchors',
    label: '夹具｜EPUB 同 spine 多锚点目录（本地）',
    assetId: 'fixture-asset',
    fileId: 'fixture-multi-anchor',
    fixtureUrl: '/tests/fixtures/p2a-multi-anchor.epub',
    fixtureFormat: 'EPUB',
    fixtureFingerprint: 'fixture-multi-anchor-fingerprint'.padEnd(64, '0'),
  },
  { id: 'broken', label: '故障注入｜不存在的文件 ID（404）', assetId: 'fc287c6b-e77d-47a1-aa4b-6fd63621d7c9', fileId: '00000000-0000-4000-8000-deadbeefdead', broken: true },
]

const appContext = getCurrentInstance()!.appContext
const store = new LocalProgressStore()

const selectedId = ref(PRESETS[0].id)
const reloadKey = ref(0)
const generation = ref(0)
const sessions = ref(0)
const storeKey = ref('')
const savedRaw = ref('(空)')
const loadError = ref('')
const busy = ref(false)

const source = shallowRef<ReaderSource | null>(null)
const adapter = shallowRef<ReaderAdapter | null>(null)
const meta = ref({ title: '真实文件演示', authorsText: '作者未知' })
// 演示页请求世代：大文件 Range 流会占满同域连接，早先 openPreset 的接口响应可能
// 晚于新选择返回；迟到的响应不得覆盖当前会话（仅演示页守卫，Shell 另有 generation 闸门）。
let openRequestSeq = 0

function streamUrl(assetId: string, fileId: string, fileName: string, format: ReaderFormat): string {
  const name = fileName?.trim() || `document.${format.toLowerCase()}`
  return `/api/assets/${assetId}/reader-source/${fileId}/${encodeURIComponent(name)}`
}

async function openPreset(id: string, versionOverride?: string, fingerprintOverride?: string): Promise<void> {
  const preset = PRESETS.find((item) => item.id === id)
  if (!preset) return
  // 同步下拉选中态：remount/rotateFingerprint/switchVersion 都依赖 selectedId，
  // 否则它们会错误地重新打开页面初始预设而非当前可见样本。
  selectedId.value = id
  const requestSeq = ++openRequestSeq
  const isStale = () => requestSeq !== openRequestSeq
  busy.value = true
  loadError.value = ''
  try {
    if (preset.fixtureUrl) {
      // 纯本地夹具：Vite 静态可达，不经过后端/数据库；进度仍走同一 LocalProgressStore
      const key = { assetId: preset.assetId, versionId: 'fixture-version', fileId: preset.fileId }
      const initialLocation: SavedLocation | null = await store.load(key)
      if (isStale()) return
      storeKey.value = progressStorageKey(key)
      savedRaw.value = initialLocation ? JSON.stringify(initialLocation, null, 2) : '(空)'
      source.value = {
        url: preset.fixtureUrl,
        format: preset.fixtureFormat ?? 'EPUB',
        fileName: preset.fixtureUrl.split('/').pop() ?? 'fixture',
        assetId: preset.assetId,
        contentVersionId: 'fixture-version',
        fileId: preset.fileId,
        renditionFingerprint: preset.fixtureFingerprint ?? 'fixture-fingerprint'.padEnd(64, '0'),
        initialLocation,
      }
      adapter.value = source.value.format === 'PDF' ? new PdfAdapter(appContext) : new EpubAdapter(appContext)
      meta.value = { title: '多锚点目录夹具', authorsText: '作者未知' }
      reloadKey.value += 1
      return
    }
    if (preset.encrypted) {
      // 测试夹具（tests/fixtures），Vite dev 静态可达；不经过后端与数据库
      const key = { assetId: preset.assetId, versionId: 'fixture-version', fileId: preset.fileId }
      storeKey.value = progressStorageKey(key)
      savedRaw.value = '(空)'
      source.value = {
        url: '/tests/fixtures/p2a-encrypted.pdf',
        format: 'PDF',
        fileName: 'p2a-encrypted.pdf',
        assetId: preset.assetId,
        contentVersionId: 'fixture-version',
        fileId: preset.fileId,
        renditionFingerprint: 'fixture-encrypted-fingerprint'.padEnd(64, '0'),
        initialLocation: null,
      }
      adapter.value = new PdfAdapter(appContext)
      meta.value = { title: '加密 PDF 夹具', authorsText: '作者未知' }
      reloadKey.value += 1
      return
    }
    if (preset.broken) {
      // 不经过文件查找：直接构造 404 流地址，验证适配器错误态与 Shell 重试/切换恢复
      const key = { assetId: preset.assetId, versionId: 'broken-version', fileId: preset.fileId }
      storeKey.value = progressStorageKey(key)
      savedRaw.value = '(空)'
      source.value = {
        url: streamUrl(preset.assetId, preset.fileId, 'broken.pdf', 'PDF'),
        format: 'PDF',
        fileName: 'broken.pdf',
        assetId: preset.assetId,
        contentVersionId: 'broken-version',
        fileId: preset.fileId,
        renditionFingerprint: 'broken-fingerprint'.padEnd(64, '0'),
        initialLocation: null,
      }
      adapter.value = new PdfAdapter(appContext)
      meta.value = { title: '故障注入样本', authorsText: '作者未知' }
      reloadKey.value += 1
      return
    }
    const { data } = await getAssetDetail(preset.assetId)
    if (isStale()) return
    const file = data.files.find((f) => f.id === preset.fileId)
    if (!file || !file.mediaFormat) throw new Error('资产下找不到指定文件')
    const format = file.mediaFormat as ReaderFormat
    const fingerprint = fingerprintOverride ?? file.contentHash ?? file.id
    const versionId = versionOverride ?? file.contentVersionId ?? `noversion-${file.id}`
    const key = { assetId: preset.assetId, versionId, fileId: file.id }
    const initialLocation: SavedLocation | null = await store.load(key)
    if (isStale()) return
    storeKey.value = progressStorageKey(key)
    savedRaw.value = initialLocation ? JSON.stringify(initialLocation, null, 2) : '(空)'
    source.value = {
      url: streamUrl(preset.assetId, file.id, file.fileName, format),
      format,
      fileName: file.fileName,
      assetId: preset.assetId,
      contentVersionId: versionId,
      fileId: file.id,
      renditionFingerprint: fingerprint,
      initialLocation,
    }
    adapter.value = format === 'PDF' ? new PdfAdapter(appContext) : new EpubAdapter(appContext)
    meta.value = {
      title: data.asset?.title || data.effectiveTitle || file.fileName,
      authorsText: (data.creators ?? []).map((c) => c.name).join(', ') || '作者未知',
    }
    reloadKey.value += 1
  } catch (error) {
    if (!isStale()) loadError.value = error instanceof Error ? error.message : String(error)
  } finally {
    if (!isStale()) busy.value = false
  }
}

function remount(): void {
  void openPreset(selectedId.value)
}

/** 同 key 下模拟转换产物指纹变化：旧 SavedLocation 必须被拒绝恢复。 */
function rotateFingerprint(): void {
  void openPreset(selectedId.value, undefined, `rotated-${Date.now()}`.padEnd(64, '0'))
}

/** 同文件不同内容版本：存储 key 不同，进度天然隔离（V87 前的本地验证手段）。 */
function switchVersion(): void {
  void openPreset(selectedId.value, `sim-v2-${Date.now()}`)
}

function onSaved(location: SavedLocation): void {
  savedRaw.value = JSON.stringify(location, null, 2)
}

function goBack(): void {
  window.history.length > 1 ? window.history.back() : undefined
}

void openPreset(selectedId.value)
onBeforeUnmount(() => { /* Shell 自行 destroy 适配器与引擎 */ })
</script>

<template>
  <div style="position:fixed;inset:0">
    <div v-if="loadError" class="rs-real-fatal" data-testid="rs-real-fatal">{{ loadError }}</div>
    <!-- key 只跟随提交后的 reloadKey：selectedId 在 openPreset 入口即同步（保下拉选中态），
         若参与 key 会在新 source/adapter 尚未提交时触发一次“旧 props 空转重挂载”，
         与引擎销毁竞争叠加会中断刷新队列（2026-11-06 整轮 PDF 打开失败根因）。 -->
    <div
      v-if="source && adapter"
      :key="`real-${reloadKey}`"
      style="position:absolute;inset:0"
      data-testid="rs-real-shell-wrap"
    >
      <ReaderShell
        :source="source"
        :adapter="adapter"
        :meta="meta"
        :store="store"
        @back="goBack"
        @generation="(gen) => { generation = gen; sessions += 1 }"
        @saved="onSaved"
      />
    </div>

    <Teleport to="body">
      <div class="rs-real-panel" data-testid="rs-real-panel">
        <label style="font-size:12px">真实样本
          <select
            :value="selectedId"
            data-testid="rs-real-select"
            :disabled="busy"
            @change="openPreset(($event.target as HTMLSelectElement).value)"
          >
            <option v-for="preset in PRESETS" :key="preset.id" :value="preset.id">{{ preset.label }}</option>
          </select>
        </label>
        <div class="rs-real-actions">
          <button class="rs-real-btn" data-testid="rs-real-remount" @click="remount">重新挂载</button>
          <button class="rs-real-btn" data-testid="rs-real-rotate-fp" @click="rotateFingerprint">模拟指纹变更</button>
          <button class="rs-real-btn" data-testid="rs-real-switch-version" @click="switchVersion">模拟版本切换</button>
        </div>
        <div data-testid="rs-real-generation">generation={{ generation }}</div>
        <div data-testid="rs-real-sessions">sessions={{ sessions }}</div>
        <details>
          <summary>存储观测</summary>
          <div class="rs-real-key" data-testid="rs-real-store-key">{{ storeKey }}</div>
          <pre class="rs-real-raw" data-testid="rs-real-saved-raw">{{ savedRaw }}</pre>
        </details>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.rs-real-fatal {
  position: fixed;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #b3261e;
  background: #fff;
  z-index: 4000;
}
.rs-real-panel {
  position: fixed;
  right: 10px;
  bottom: 76px;
  z-index: 3000;
  max-width: 340px;
  background: #ffffff;
  color: #1f2328;
  border: 1px solid #d8d4cc;
  border-radius: 10px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 12px;
  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.18);
}
.rs-real-panel select {
  width: 100%;
  margin-top: 4px;
  color: #1f2328;
  background: #fff;
  border: 1px solid #d8d4cc;
  border-radius: 6px;
  padding: 4px;
}
.rs-real-actions { display: flex; flex-wrap: wrap; gap: 6px; }
.rs-real-btn {
  color: #1f2328;
  background: #fff;
  border: 1px solid #d8d4cc;
  border-radius: 6px;
  padding: 4px 8px;
  font-size: 12px;
  cursor: pointer;
}
.rs-real-key { font-size: 11px; word-break: break-all; }
.rs-real-raw {
  color: #1f2328;
  white-space: pre-wrap;
  word-break: break-all;
  margin: 4px 0 0;
  font-size: 11px;
  max-height: 200px;
  overflow: auto;
}
</style>
