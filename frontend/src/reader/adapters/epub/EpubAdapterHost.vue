<script setup lang="ts">
// P2a Host：只做既有 EpubReader.vue 的事件/方法中继，不含任何契约逻辑。
// 既有 EpubReader 的 props、emits、生命周期保持不变，本组件是它外面的薄壳。
import { onBeforeUnmount, onErrorCaptured, ref } from 'vue'
import type { Location, NavItem, Rendition } from 'epubjs'
import EpubReader from '../../../components/reader/EpubReader.vue'

const props = defineProps<{ url: string; initialChapterTitle?: string }>()
const emit = defineEmits<{
  ready: []
  rendition: [rendition: Rendition]
  relocated: [location: Location]
  location: [cfi: string]
  toc: [items: NavItem[]]
  error: [message: string]
}>()

const reader = ref<InstanceType<typeof EpubReader> | null>(null)
let rendition: Rendition | null = null
// 卸载窗口标记：仅在本宿主主动卸载时拦截子树错误，运行期错误仍按原通道上报。
let unmounting = false

// epub.js 在 rendition 未完成初始化即被销毁时，DefaultViewManager.removeEventListeners
// 会因 this.container 为 undefined 而在 EpubView 的 unmounted 钩子里同步抛错。
// Vue 3 开发态对未处理钩子错误会 warn 后重抛（logError 的 throwInDev），而命令式
// render(null) 尾部会嵌套执行 flushPostFlushCbs：该重抛会中断 post 回调遍历，使
// activePostFlushCbs 滞留非空，后续新会话的 mounted 钩子被并入死数组永不执行，
// 外壳表现为“标题已切换、舞台永久空白”（整轮 PDF 打开偶发失败的根因）。
// 在卸载窗口于宿主边界返回 false 截获，保护刷新队列；运行期错误不拦截。
onErrorCaptured((error: unknown) => {
  if (!unmounting) return
  console.warn('[reader] EPUB 引擎卸载异常已隔离，不影响后续会话', error)
  return false
})

function onRelocated(location: Location): void {
  emit('relocated', location)
}
function onRendition(next: Rendition): void {
  rendition = next
  rendition.on('relocated', onRelocated)
  emit('rendition', next)
}
function next(): Promise<void> | undefined {
  return reader.value?.next()
}
function prev(): Promise<void> | undefined {
  return reader.value?.prev()
}
function setLocation(href: string): Promise<void> | undefined {
  return reader.value?.setLocation(href)
}

onBeforeUnmount(() => {
  // 先置位再触发子树卸载：EpubView 卸载时会 book.destroy()，其抛出的销毁竞争错误
  // 由上方 onErrorCaptured 在本宿主边界截获。
  unmounting = true
  // EpubView 卸载时会 book.destroy()；这里摘掉本壳注册的 relocated 监听。
  rendition?.off('relocated', onRelocated)
  rendition = null
})

defineExpose({ next, prev, setLocation })
</script>

<template>
  <div class="rs-epub-host" data-testid="rs-epub-host">
    <EpubReader
      ref="reader"
      :url="props.url"
      :initial-chapter-title="props.initialChapterTitle"
      @ready="emit('ready')"
      @rendition="onRendition"
      @location="(cfi: string) => emit('location', cfi)"
      @toc="emit('toc', $event)"
      @error="(message: string) => emit('error', message)"
    />
  </div>
</template>

<style scoped>
.rs-epub-host {
  height: 100%;
  width: 100%;
}
/* Width is constrained on the stage. Clamping the iframe independently breaks epub.js columns. */
</style>
