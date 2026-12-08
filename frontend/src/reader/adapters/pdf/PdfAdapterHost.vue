<script setup lang="ts">
// P2a Host：既有 PdfReader.vue 的薄中继。vue-pdfz 原生工具栏（搜索/缩放/打印/下载/
// 快捷键/密码遮罩）全部保留在 PdfReader 内部，本壳不替换任何原生交互。
import { ref } from 'vue'
import type { PdfDocumentMeta } from 'vue-pdfz'
import PdfReader from '../../../components/reader/PdfReader.vue'

defineProps<{ url: string; initialPage?: number | null; wasmUrl?: string }>()
const emit = defineEmits<{
  ready: [meta: PdfDocumentMeta]
  page: [page: number, total: number]
  error: [message: string]
  'password-required': []
  'loading-progress': [progress: { percent: number }]
}>()

const reader = ref<InstanceType<typeof PdfReader> | null>(null)

function next(): void { reader.value?.next() }
function prev(): void { reader.value?.prev() }
function goToPage(n: number): void { reader.value?.goToPage(n) }

defineExpose({ next, prev, goToPage })
</script>

<template>
  <div class="rs-pdf-host" data-testid="rs-pdf-host">
    <PdfReader
      ref="reader"
      :url="url"
      :initial-page="initialPage ?? null"
      :wasm-url="wasmUrl"
      @ready="(meta: PdfDocumentMeta) => emit('ready', meta)"
      @page="(page: number, total: number) => emit('page', page, total)"
      @error="(message: string) => emit('error', message)"
      @password-required="emit('password-required')"
      @loading-progress="(progress: { percent: number }) => emit('loading-progress', progress)"
    />
  </div>
</template>

<style scoped>
.rs-pdf-host {
  height: 100%;
  width: 100%;
}
/* 决策 6：PDF 只调容器，不反转页面像素。vue-pdfz 自带深色舞台背景，这里保持透明承接外壳变量 */
.rs-pdf-host :deep(.pdf-reader) {
  background: transparent;
}
</style>
