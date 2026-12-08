<script setup lang="ts">
// pdf.js line via vue-pdfz (spike-verified on a 67MB/478-page book: lazy + virtualized,
// 206 Range transport, error event + retry slot).
import { computed, onErrorCaptured, ref } from 'vue'
import { PdfViewer } from 'vue-pdfz'
import 'vue-pdfz/style.css'
import type { PdfDocumentMeta, PdfError, PdfSource, PdfSourceProp } from 'vue-pdfz'

const props = defineProps<{
  url: string
  initialPage?: number | null
  /**
   * P2a 增量（可选）：pdfjs 6.x wasm 资产目录（带尾斜杠）。仅统一阅读器适配器
   * 传入，用于扫描件 JBIG2/OpenJPEG 解码；MVP 调用方不传，source 仍是原字符串，
   * 运行时行为逐字节不变。vue-pdfz@1.0.3 的 PdfSource 类型未声明该字段，
   * 运行时透传由 build/vue-pdfz-wasm-patch.ts 保证。
   */
  wasmUrl?: string
}>()

interface PdfSourceWithWasm extends PdfSource {
  wasmUrl?: string
}

const pdfSource = computed<PdfSourceProp>(() => {
  if (!props.wasmUrl) return props.url
  return { url: props.url, wasmUrl: props.wasmUrl } as PdfSourceWithWasm
})
const emit = defineEmits<{
  ready: [meta: PdfDocumentMeta]
  error: [message: string]
  page: [page: number, total: number]
  /** P2a 增量：原生密码遮罩由 vue-pdfz 自处理，外壳仅让出遮罩层。 */
  'password-required': []
  /** P2a 增量：真实加载百分比，供统一外壳进度条使用；MVP 链路不消费。 */
  'loading-progress': [progress: { percent: number }]
}>()

const viewer = ref<InstanceType<typeof PdfViewer> | null>(null)
const page = ref(props.initialPage && props.initialPage > 1 ? props.initialPage : 1)
const total = ref(0)
// 错误边界：vue-pdfz 导出的 PdfViewer 是无 errorComponent 的 defineAsyncComponent，
// 懒加载 chunk 请求失败（dev 依赖优化抖动、部署后旧 hash、网络中断）时渲染抛错且不发任何
// 组件事件，旧现场只剩注释节点——无工具栏、无错误遮罩、底栏永久“位置未知”。在此捕获并
// 转入既有 error 事件通道（适配器→Shell 错误态+重试），每个组件生命周期只上报一次。
// 文档级失败仍由 vue-pdfz 内部捕获并 emit('error')，不会走到这里。
const boundaryFailed = ref(false)
onErrorCaptured((error: unknown) => {
  if (!boundaryFailed.value) {
    boundaryFailed.value = true
    emit('error', error instanceof Error && error.message ? error.message : 'PDF 组件加载失败')
  }
  return false
})

function onLoaded(meta: PdfDocumentMeta) {
  total.value = meta.pageCount
  emit('ready', meta)
}
function onError(e: PdfError | Error | unknown) {
  emit('error', e instanceof Error ? e.message : 'PDF 加载失败')
}
function onPageChange(n: number) {
  page.value = n
  emit('page', n, total.value)
}
function next() { viewer.value?.nextPage() }
function prev() { viewer.value?.prevPage() }
// P2a 增量：页码直达（目录/续读恢复），复用 vue-pdfz 既有 goToPage。
function goToPage(n: number) { viewer.value?.goToPage(n) }
defineExpose({ next, prev, goToPage })
</script>

<template>
  <div class="reader-fill pdf-reader">
    <PdfViewer
      ref="viewer"
      :source="pdfSource"
      v-model:page="page"
      :lazy="true"
      :virtualization="true"
      locale="zh"
      @loaded="onLoaded"
      @error="onError"
      @page-change="onPageChange"
      @password-required="emit('password-required')"
      @loading-progress="(p: { percent: number }) => emit('loading-progress', p)"
    >
      <template #loading="{ progress }">
        <div class="reader-state">
          <v-progress-circular indeterminate size="36" />
          <span>正在打开 PDF…{{ progress?.percent != null ? ` ${Math.round(progress.percent)}%` : '' }}</span>
        </div>
      </template>
      <template #error="{ error, retry }">
        <div class="reader-state reader-state-error">
          <v-icon icon="mdi-file-pdf-box" size="32" color="error" />
          <span>PDF 打开失败</span>
          <v-btn size="small" variant="outlined" @click="retry">重试</v-btn>
          <span class="reader-state-detail">{{ String((error as Error)?.message ?? '') }}</span>
        </div>
      </template>
    </PdfViewer>
  </div>
</template>

<style scoped>
.pdf-reader { height: 100%; min-height: 0; }
.pdf-reader :deep(.vue-pdfz-viewer) { height: 100%; }
</style>
