<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import api from '../../api'
interface File { assetFileId: string; fileName: string; mediaFormat: string; role?: string }
interface Preview { hash: string; characters: number; orderedFiles: string[]; removed: { part: number; line: number; text: string }[]; overlaps: number[]; continuity: string }
const props = defineProps<{ groupId: string; files: File[]; preferredFileId?: string; canUndo?: boolean }>()
const router = useRouter()
const expanded = ref(false)
const selected = ref<string[]>([])
const removeAds = ref(true)
const removeOverlap = ref(true)
const exactText = ref('')
const preview = ref<Preview | null>(null)
const busy = ref(false)
const error = ref('')
const candidates = computed(() => props.files.filter(f => f.mediaFormat === 'TXT'))
watch(() => props.groupId, () => { selected.value = []; preview.value = null }, { immediate: true })
watch([selected, removeAds, removeOverlap, exactText], () => { preview.value = null }, { deep: true })
function toggle(id: string) { selected.value = selected.value.includes(id) ? selected.value.filter(x => x !== id) : [...selected.value, id] }
function move(index: number, delta: number) {
  const list = [...selected.value]; const other = index + delta
  if (other < 0 || other >= list.length) return
  ;[list[index], list[other]] = [list[other]!, list[index]!]; selected.value = list
}
function request() { return { fileIds: selected.value, removeAds: removeAds.value, removeOverlap: removeOverlap.value,
  exactLines: exactText.value.split('\n').map(s => s.trim()).filter(Boolean), previewHash: preview.value?.hash } }
async function inspect() {
  busy.value = true; error.value = ''
  try { preview.value = (await api.post<Preview>(`/collections/${props.groupId}/text-assembly/preview`, request())).data }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '预览失败' }
  finally { busy.value = false }
}
async function submit(undo = false) {
  busy.value = true; error.value = ''
  try {
    const url = `/collections/${props.groupId}/text-assembly${undo ? `/${props.preferredFileId}/undo` : ''}`
    const { data } = await api.post<{ jobId: string; runId: string }>(url, undo ? {} : request())
    await router.push({ path: `/workshop/pipeline/jobs/${data.jobId}`, query: { runId: data.runId } })
  } catch (cause) { error.value = cause instanceof Error ? cause.message : '提交失败' }
  finally { busy.value = false }
}
</script>
<template>
  <v-card v-if="candidates.length" class="mb-4" data-testid="text-assembly-panel">
    <v-card-title class="d-flex align-center flex-wrap ga-2">
      <span>TXT 合并与净化</span>
      <v-btn variant="text" size="small" :aria-expanded="expanded" @click="expanded = !expanded">{{ expanded ? '收起' : '生成新文件' }}</v-btn>
    </v-card-title>
    <v-card-text v-if="expanded">
      <p class="mb-3">只生成新的 TXT，原件保留。确认同一作品后按顺序选择分段；无法据文件顺序证明内容完整。</p>
      <div v-for="file in candidates" :key="file.assetFileId" class="d-flex align-center ga-2">
        <v-checkbox-btn :model-value="selected.includes(file.assetFileId)" :aria-label="file.fileName" :disabled="busy" @update:model-value="toggle(file.assetFileId)" />
        <span class="text-break">{{ file.fileName }}</span>
      </div>
      <ol class="assembly-order">
        <li v-for="(id, i) in selected" :key="id">
          <span>{{ candidates.find(f => f.assetFileId === id)?.fileName }}</span>
          <v-btn icon="mdi-arrow-up" size="x-small" variant="text" :disabled="busy || i === 0" aria-label="上移分段" @click="move(i, -1)" />
          <v-btn icon="mdi-arrow-down" size="x-small" variant="text" :disabled="busy || i === selected.length - 1" aria-label="下移分段" @click="move(i, 1)" />
        </li>
      </ol>
      <v-checkbox v-model="removeAds" :disabled="busy" density="compact" hide-details label="移除带网址的明确广告标记独立行" />
      <v-checkbox v-model="removeOverlap" :disabled="busy" density="compact" hide-details label="去除首尾至少64字的完全一致重叠" />
      <v-textarea v-model="exactText" :disabled="busy" label="另外要删除的完整独立行（可选，每行一条）" rows="2" auto-grow class="mt-3" />
      <v-alert v-if="error" type="error" variant="tonal" class="mb-3">{{ error }}</v-alert>
      <v-btn variant="outlined" :disabled="!selected.length || busy" :loading="busy" @click="inspect">预览改动</v-btn>
      <div v-if="preview" class="mt-3" data-testid="text-assembly-preview">
        <p>{{ preview.orderedFiles.length }} 份文件 → {{ preview.characters }} 字；移除 {{ preview.removed.length }} 行，首尾重复 {{ preview.overlaps.reduce((a,b) => a+b, 0) }} 字。</p>
        <p class="text-medium-emphasis">{{ preview.continuity }}</p>
        <details v-if="preview.removed.length"><summary>查看将删除的独立行</summary><p v-for="(line,i) in preview.removed" :key="i">第{{ line.part }}份／第{{ line.line }}行：{{ line.text }}</p></details>
        <v-btn color="primary" class="mt-3" :disabled="busy" @click="submit()">生成新 TXT 并选用</v-btn>
      </div>
      <v-btn v-if="preferredFileId && canUndo" class="mt-3" variant="text" :disabled="busy" @click="submit(true)">撤销本次合并选用（文件保留）</v-btn>
    </v-card-text>
  </v-card>
</template>
<style scoped>
.assembly-order { margin: 12px 0; padding-left: 24px; }
.assembly-order li { overflow-wrap: anywhere; margin: 4px 0; }
</style>
