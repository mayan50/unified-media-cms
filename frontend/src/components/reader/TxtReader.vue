<script setup lang="ts">
// Lightweight TXT reader over the existing VFS proxy. Encoding fallback: strict UTF-8
// decode first, then gb18030 (TextDecoder ships it in Chromium-based webviews).
import { onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps<{
  url: string
  initial?: { scrollTop: number; fraction: number } | null
}>()
const emit = defineEmits<{
  ready: []
  error: [message: string]
  progress: [scrollTop: number, fraction: number]
}>()

const scroller = ref<HTMLElement | null>(null)
const text = ref('')
const loading = ref(true)
const loadError = ref('')
let saveTimer: ReturnType<typeof setTimeout> | null = null
let restored = false

function decode(buffer: ArrayBuffer): string {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(buffer)
  } catch {
    return new TextDecoder('gb18030').decode(buffer)
  }
}

function onScroll() {
  const el = scroller.value
  if (!el) return
  if (!restored && props.initial?.scrollTop) {
    el.scrollTop = props.initial.scrollTop
    restored = true
  }
  if (saveTimer) clearTimeout(saveTimer)
  saveTimer = setTimeout(() => {
    const max = el.scrollHeight - el.clientHeight
    const fraction = max > 0 ? el.scrollTop / max : 0
    emit('progress', el.scrollTop, Math.min(1, Math.max(0, fraction)))
  }, 600)
}

onMounted(async () => {
  try {
    const res = await fetch(props.url, { credentials: 'same-origin' })
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    text.value = decode(await res.arrayBuffer())
    loading.value = false
    emit('ready')
    requestAnimationFrame(() => {
      const el = scroller.value
      if (el && props.initial?.scrollTop) {
        el.scrollTop = props.initial.scrollTop
        restored = true
      }
    })
  } catch (e) {
    loading.value = false
    loadError.value = e instanceof Error ? e.message : String(e)
    emit('error', 'TXT 打开失败')
  }
})

onBeforeUnmount(() => {
  if (saveTimer) clearTimeout(saveTimer)
})
</script>

<template>
  <div ref="scroller" class="reader-fill txt-reader" @scroll="onScroll">
    <div v-if="loading" class="reader-state"><v-progress-circular indeterminate size="36" /><span>正在打开文本…</span></div>
    <div v-else-if="loadError" class="reader-state reader-state-error">
      <v-icon icon="mdi-file-document-alert-outline" size="32" color="error" />
      <span>TXT 打开失败：{{ loadError }}</span>
    </div>
    <pre v-else class="txt-content">{{ text }}</pre>
  </div>
</template>

<style scoped>
.txt-reader {
  overflow-y: auto;
  background: var(--cms-reader-bg, #f7f3ea);
}
.txt-content {
  max-width: 760px;
  margin: 0 auto;
  padding: 32px 24px 120px;
  font-family: 'Songti SC', 'Noto Serif CJK SC', serif;
  font-size: 17px;
  line-height: 1.9;
  white-space: pre-wrap;
  word-break: break-word;
  color: #2b2620;
  font-variant-ligatures: none;
}
</style>
