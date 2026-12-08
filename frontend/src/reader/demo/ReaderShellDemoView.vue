<script setup lang="ts">
// P1 演示/验收页：只组装 Mock 场景与 ReaderShell，不包含任何真实阅读引擎。
import { computed, onBeforeUnmount, ref, shallowRef } from 'vue'
import ReaderShell from '../shell/ReaderShell.vue'
import { MockAdapter } from '../adapters/mock/MockAdapter'
import { MOCK_SCENARIOS, MOCK_VERSION_SCENARIOS, type MockScenario } from '../adapters/mock/mockScenarios'
import { LocalProgressStore } from '../progress/LocalProgressStore'
import { progressStorageKey } from '../progress/ReaderProgressStore'
import type { ReaderAdapter } from '../adapters/adapter'
import type { ReaderSource, SavedLocation } from '../model/types'

const store = new LocalProgressStore()
const DEMO_ASSET_ID = '00000000-0000-4000-8000-000000000001'
const FP_A = 'a1'.repeat(32)
const FP_B = 'b2'.repeat(32)

const allScenarios = computed(() => [...MOCK_SCENARIOS, MOCK_VERSION_SCENARIOS.v1, MOCK_VERSION_SCENARIOS.v2])
const selectedId = ref(MOCK_SCENARIOS[0].id)
const reloadKey = ref(0)
const generation = ref(0)
const sessions = ref(0)
const savedRaw = ref('')
const storeKey = ref('')
const droppedStale = ref(0)

const source = shallowRef<ReaderSource | null>(null)
const adapter = shallowRef<ReaderAdapter | null>(null)
let previousAdapter: MockAdapter | null = null

function versionCarrier(scenario: MockScenario): { versionId: string; fileId: string; fingerprint: string } {
  if (scenario.id === 'epub-v2') {
    return { versionId: '00000000-0000-4000-9000-0000000000b2', fileId: '00000000-0000-4000-9000-0000000000c2', fingerprint: FP_B }
  }
  if (scenario.id === 'epub-v1') {
    return { versionId: '00000000-0000-4000-9000-0000000000b1', fileId: '00000000-0000-4000-9000-0000000000c1', fingerprint: FP_A }
  }
  return {
    versionId: `00000000-0000-4000-9000-${scenario.id.padEnd(12, '0').slice(0, 12)}`,
    fileId: `00000000-0000-4000-9001-${scenario.id.padEnd(12, '0').slice(0, 12)}`,
    fingerprint: `f${scenario.id}`.padEnd(64, '0'),
  }
}

async function applyScenario(id: string): Promise<void> {
  const scenario = allScenarios.value.find((item) => item.id === id)
  if (!scenario) return
  if (previousAdapter) {
    const old = previousAdapter
    // 迟到事件在 destroy 之后 150ms 才触发，延迟取样以验证闸门丢弃计数。
    setTimeout(() => { droppedStale.value = old.droppedStaleEventCount }, 350)
  }
  const carrier = versionCarrier(scenario)
  const key = { assetId: DEMO_ASSET_ID, versionId: carrier.versionId, fileId: carrier.fileId }
  const initialLocation: SavedLocation | null = await store.load(key)
  storeKey.value = progressStorageKey(key)
  savedRaw.value = initialLocation ? JSON.stringify(initialLocation, null, 2) : '(空)'
  source.value = {
    url: `/mock/reader-source/${scenario.fileName}`,
    format: scenario.format,
    fileName: scenario.fileName,
    assetId: DEMO_ASSET_ID,
    contentVersionId: carrier.versionId,
    fileId: carrier.fileId,
    renditionFingerprint: carrier.fingerprint,
    initialLocation,
  }
  previousAdapter = adapter.value as MockAdapter | null
  adapter.value = new MockAdapter(scenario)
  reloadKey.value += 1
}

function onSaved(location: SavedLocation): void {
  savedRaw.value = JSON.stringify(location, null, 2)
}

function remount(): void {
  void applyScenario(selectedId.value)
}

/** 同一存储 key 下模拟转换产物指纹变化：旧 SavedLocation 必须被拒绝恢复并软提示。 */
function rotateFingerprint(): void {
  if (!source.value) return
  const scenario = allScenarios.value.find((item) => item.id === selectedId.value)
  if (!scenario) return
  const rotated = `rotated-${Date.now()}`.padEnd(64, '0')
  // 新 Shell 必须配新适配器：旧实例已随上一会话 destroy，不能复用
  source.value = { ...source.value, renditionFingerprint: rotated }
  previousAdapter = adapter.value as MockAdapter | null
  adapter.value = new MockAdapter(scenario)
  reloadKey.value += 1
}

function goBack(): void {
  window.history.length > 1 ? window.history.back() : undefined
}

applyScenario(selectedId.value)
onBeforeUnmount(() => { /* shell 自行 destroy；演示页无额外资源 */ })
</script>

<template>
  <div style="position:fixed;inset:0">
    <div
      v-if="source && adapter"
      :key="`${selectedId}-${reloadKey}`"
      style="position:absolute;inset:0"
      data-testid="rs-demo-shell-wrap"
    >
      <ReaderShell
        :source="source"
        :adapter="adapter"
        :meta="{ title: '统一外壳演示书', authorsText: '蓝汐 著' }"
        :store="store"
        @back="goBack"
        @generation="(gen) => { generation = gen; sessions += 1 }"
        @saved="onSaved"
      />
    </div>

    <Teleport to="body">
    <div
      style="position:fixed;right:10px;bottom:76px;z-index:3000;max-width:340px"
      class="rs-demo-panel"
      data-testid="rs-demo-panel"
    >
      <label style="font-size:12px">Mock 场景
        <select
          :value="selectedId"
          data-testid="rs-demo-scenario-select"
          @change="applyScenario(($event.target as HTMLSelectElement).value)"
        >
          <option v-for="item in allScenarios" :key="item.id" :value="item.id">{{ item.label }}</option>
        </select>
      </label>
      <button class="rs-text-btn" data-testid="rs-demo-remount" @click="remount">重新挂载</button>
      <button class="rs-text-btn" data-testid="rs-demo-rotate-fp" @click="rotateFingerprint">模拟指纹变更</button>
      <div data-testid="rs-demo-generation">generation={{ generation }}</div>
      <div data-testid="rs-demo-sessions">sessions={{ sessions }}</div>
      <div data-testid="rs-demo-dropped">droppedStale={{ droppedStale }}</div>
      <details>
        <summary>存储观测</summary>
        <div style="font-size:11px;word-break:break-all" data-testid="rs-demo-store-key">{{ storeKey }}</div>
        <pre data-testid="rs-demo-saved-raw" style="font-size:11px;max-height:180px;overflow:auto">{{ savedRaw }}</pre>
      </details>
    </div>
    </Teleport>
  </div>
</template>

<style scoped>
/* Teleport 到 body 后拿不到 .rs-root 的 CSS 变量，配色必须自包含（浅底深字）。 */
.rs-demo-panel {
  z-index: 3000;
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
.rs-demo-panel select {
  width: 100%;
  margin-top: 4px;
  color: #1f2328;
  background: #fff;
  border: 1px solid #d8d4cc;
  border-radius: 6px;
  padding: 4px;
}
.rs-demo-panel .rs-text-btn {
  color: #1f2328;
  background: #fff;
  border-color: #d8d4cc;
}
.rs-demo-panel pre {
  color: #1f2328;
  white-space: pre-wrap;
  word-break: break-all;
  margin: 4px 0 0;
}
</style>
