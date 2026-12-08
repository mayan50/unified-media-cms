<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import api from '../../api'
import { extractApiError } from '../../utils/apiError'
interface Candidate { fileId: string; groupId: string; groupTitle: string; name: string; sha256: string; selectable: boolean; identityConfirmed?: boolean }
interface Comparison { token: string; left: Candidate; right: Candidate; evidence: { kind: string; leftCharacters: number; rightCharacters: number; leftAdLines: number; rightAdLines: number; containedAt: number | null; forwardOverlap: number; reverseOverlap: number; firstDifference: number; leftExcerpt: string; rightExcerpt: string; recommendation: string; explanation: string; leftAdExamples: { line: number; text: string }[]; rightAdExamples: { line: number; text: string }[] } }
interface AutomaticItem { leftName: string; rightName: string; relation: string; explanation: string; leftExcerpt: string; rightExcerpt: string; leftCharacters: number; rightCharacters: number; leftAdLines: number; rightAdLines: number; identityConfirmed: boolean }
interface AutomaticReport { state: string; message: string; omitted: number; items: AutomaticItem[] }
const props = defineProps<{ groupId: string; automatic?: unknown }>()
const router = useRouter()
const candidates = ref<Candidate[]>([])
const left = ref<string | null>(null), right = ref<string | null>(null)
const result = ref<Comparison | null>(null)
const busy = ref(false), expanded = ref(false), error = ref('')
let generation = 0
const labels: Record<string, string> = { RAW_IDENTICAL: '原文件完全相同', FORMATTING_ONLY: '编码或换行形式不同', AD_ONLY: '仅明确广告行不同', RIGHT_CONTAINS_LEFT: '右份包含左份正文', LEFT_CONTAINS_RIGHT: '左份包含右份正文', BOUNDARY_OVERLAP: '首尾存在精确重叠', DIFFERENT: '正文存在差异', INSUFFICIENT_CONTENT: '可比较正文不足' }
const automaticStates: Record<string, string> = { READY: '已完成', NO_COMPARABLE: '暂无同作品的其他TXT副本', SKIPPED_FRAGMENT: '分段不是副本，不按重复正文比较', SKIPPED_NO_ORIGINAL_TXT: '没有可比较的TXT', FAILED: '未完成，可手动重试', PARTIAL: '部分完成', SYNC_PENDING: '结果待同步', STALE: '资料已变化，需要重新比较' }
// The portable report is external JSON. Validate its display shape once at this boundary.
const automaticReport = computed<AutomaticReport | null>(() => {
  if (!props.automatic || typeof props.automatic !== 'object' || Array.isArray(props.automatic)) return null
  const raw = props.automatic as Record<string, unknown>
  if (typeof raw.state !== 'string') return null
  const text = (value: unknown) => typeof value === 'string' ? value : ''
  const count = (value: unknown) => typeof value === 'number' && Number.isFinite(value) && value >= 0 ? Math.floor(value) : 0
  const items = (Array.isArray(raw.items) ? raw.items : []).slice(0, 8).flatMap((value: unknown): AutomaticItem[] => {
    if (!value || typeof value !== 'object' || Array.isArray(value)) return []
    const item = value as Record<string, unknown>
    return [{ leftName: text(item.leftName), rightName: text(item.rightName), relation: text(item.relation), explanation: text(item.explanation),
      leftExcerpt: text(item.leftExcerpt), rightExcerpt: text(item.rightExcerpt), leftCharacters: count(item.leftCharacters), rightCharacters: count(item.rightCharacters), leftAdLines: count(item.leftAdLines), rightAdLines: count(item.rightAdLines), identityConfirmed: item.identityConfirmed === true || item.identityConfirmed === undefined }]
  })
  return { state: raw.state, message: text(raw.message), omitted: count(raw.omittedCandidateCount), items }
})
const options = computed(() => candidates.value.map(c => ({ title: `${c.name} · ${c.groupTitle}${c.identityConfirmed === false ? '（身份待确认候选）' : c.selectable ? '' : '（其他版本）'}`, value: c.fileId })))
watch(() => props.groupId, async () => {
  const gen = ++generation; candidates.value = []; result.value = null; left.value = null; right.value = null; error.value = ''; busy.value = false
  try { const { data } = await api.get<Candidate[]>(`/collections/${props.groupId}/text-variants`); if (gen === generation) candidates.value = data }
  catch (cause) { if (gen === generation) error.value = extractApiError(cause, '正文列表读取失败').message }
}, { immediate: true })
watch([left, right], () => { result.value = null })
onBeforeUnmount(() => { generation++ })
async function compare() {
  const gen = ++generation; busy.value = true; error.value = ''
  try { const { data } = await api.post<Comparison>(`/collections/${props.groupId}/text-variants/compare`, { leftId: left.value, rightId: right.value }); if (gen === generation) result.value = data }
  catch (cause) { if (gen === generation) error.value = extractApiError(cause, '正文比较失败').message }
  finally { if (gen === generation) busy.value = false }
}
async function select(file: Candidate) {
  if (!result.value) return
  const gen = ++generation
  busy.value = true; error.value = ''
  try {
    const { data } = await api.post<{ jobId: string; runId: string }>(`/collections/${props.groupId}/text-variants/select`, { leftId: result.value.left.fileId, rightId: result.value.right.fileId, selectedId: file.fileId, token: result.value.token })
    if (gen !== generation) return
    await router.push({ path: `/workshop/pipeline/jobs/${data.jobId}`, query: { runId: data.runId } })
  } catch (cause) { if (gen === generation) error.value = extractApiError(cause, '选用提交失败').message }
  finally { if (gen === generation) busy.value = false }
}
</script>
<template>
  <v-card v-if="candidates.length > 1 || error || automaticReport" class="mb-4" data-testid="text-variant-panel">
    <v-card-title class="d-flex align-center flex-wrap ga-2"><span>正文副本比较</span><v-btn v-if="candidates.length > 1" size="small" variant="text" :aria-expanded="expanded" @click="expanded = !expanded">{{ expanded ? '收起' : '选择两份比较' }}</v-btn></v-card-title>
    <v-card-text v-if="automaticReport" data-testid="automatic-text-comparison">
      <p class="text-body-2"><strong>自动比较：{{ automaticStates[automaticReport.state] || '结果待核对' }}</strong><span v-if="automaticReport.items.length"> · 已检查 {{ automaticReport.items.length }} 份</span><span v-if="automaticReport.omitted"> · 另有 {{ automaticReport.omitted }} 份未自动检查，可手动选择</span></p>
      <p v-if="automaticReport.message" class="text-body-2 mt-1">{{ automaticReport.message }}</p>
      <details v-for="(item,i) in automaticReport.items" :key="i" class="automatic-item">
        <summary>{{ item.leftName || '当前正文' }} ↔ {{ item.rightName || '另一份正文' }} · {{ labels[item.relation] || '暂不可比较' }}</summary>
        <p v-if="!item.identityConfirmed" class="text-body-2 mt-2">身份待确认候选：只因已采用的题名和已知作者一致列入，正文比较不自动确认作品归属。</p>
        <p class="text-body-2 mt-2">{{ item.explanation }}</p>
        <p v-if="item.relation !== 'UNAVAILABLE'" class="text-body-2 text-medium-emphasis">左份 {{ item.leftCharacters }} 字／明确广告 {{ item.leftAdLines }} 行；右份 {{ item.rightCharacters }} 字／明确广告 {{ item.rightAdLines }} 行。</p>
        <div v-if="item.leftExcerpt || item.rightExcerpt" class="variant-inputs mt-2"><div><strong>左份差异附近</strong><pre>{{ item.leftExcerpt || '（已到结尾）' }}</pre></div><div><strong>右份差异附近</strong><pre>{{ item.rightExcerpt || '（已到结尾）' }}</pre></div></div>
      </details>
      <p class="text-caption text-medium-emphasis mt-2">自动分析不修改原件，也不自动切换阅读文件。</p>
    </v-card-text>
    <v-alert v-if="error" type="error" variant="tonal" class="mx-4 mb-3">{{ error }}</v-alert>
    <v-card-text v-if="expanded">
      <p class="text-body-2 mb-3">比较本库已关联版本及同书线索候选的TXT，原件始终保留；建议不会自动改动正文或切换阅读文件。</p>
      <div class="variant-inputs"><v-select v-model="left" :items="options" label="左份正文" :disabled="busy" hide-details /><v-select v-model="right" :items="options" label="右份正文" :disabled="busy" hide-details /></div>
      <v-btn class="mt-3" variant="outlined" :loading="busy" :disabled="!left || !right || left === right || busy" @click="compare">比较正文</v-btn>
      <section v-if="result" class="mt-4" data-testid="text-variant-result">
        <h3>{{ labels[result.evidence.kind] || result.evidence.kind }}</h3><p class="my-2">{{ result.evidence.explanation }}</p>
        <p v-if="result.left.identityConfirmed === false || result.right.identityConfirmed === false" class="text-body-2 mb-2">包含身份待确认候选：已采用题名和已知作者一致只是线索，不自动合并作品；请查看所属版本核对。</p>
        <p class="text-body-2">左份 {{ result.evidence.leftCharacters }} 字，明确广告 {{ result.evidence.leftAdLines }} 行；右份 {{ result.evidence.rightCharacters }} 字，明确广告 {{ result.evidence.rightAdLines }} 行。</p>
        <details v-if="result.evidence.leftAdExamples.length || result.evidence.rightAdExamples.length" class="mt-2"><summary>查看广告行依据（每份最多10行，每行最多300字）</summary><p v-for="ad in result.evidence.leftAdExamples" :key="`l-${ad.line}`" class="text-break">左份第{{ ad.line }}行：{{ ad.text }}</p><p v-for="ad in result.evidence.rightAdExamples" :key="`r-${ad.line}`" class="text-break">右份第{{ ad.line }}行：{{ ad.text }}</p></details>
        <p v-if="result.evidence.containedAt !== null">被包含正文的起始字符位置：{{ result.evidence.containedAt + 1 }}</p>
        <p v-if="result.evidence.forwardOverlap || result.evidence.reverseOverlap">左尾→右首重叠 {{ result.evidence.forwardOverlap }} 字；右尾→左首重叠 {{ result.evidence.reverseOverlap }} 字。</p>
        <p v-if="result.evidence.recommendation !== 'NONE'" class="mt-2">建议优先查看{{ result.evidence.recommendation === 'LEFT' ? '左' : '右' }}份，仍由你决定选用。</p>
        <div v-if="result.evidence.firstDifference >= 0" class="variant-inputs mt-3"><div><strong>左份差异附近</strong><pre>{{ result.evidence.leftExcerpt || '（已到结尾）' }}</pre></div><div><strong>右份差异附近</strong><pre>{{ result.evidence.rightExcerpt || '（已到结尾）' }}</pre></div></div>
        <div class="d-flex flex-wrap ga-2 mt-3" v-for="(file,i) in [result.left,result.right]" :key="file.fileId">
          <v-btn v-if="file.selectable" variant="tonal" :disabled="busy" @click="select(file)">选用{{ i === 0 ? '左' : '右' }}份阅读（原件保留）</v-btn>
          <v-btn v-else variant="text" :to="`/resource-libraries/collections/${file.groupId}`">查看所属版本：{{ file.groupTitle }}</v-btn>
        </div>
      </section>
    </v-card-text>
  </v-card>
</template>
<style scoped>
.variant-inputs { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: 12px; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; padding: 10px; background: rgba(var(--v-theme-on-surface),.05); border-radius: 6px; font: inherit; }
.automatic-item { margin-top: 8px; overflow-wrap: anywhere; }
.automatic-item summary { cursor: pointer; font-size: 14px; }
@media(max-width:600px) { .variant-inputs { grid-template-columns: minmax(0,1fr); } }
</style>
