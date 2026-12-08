<script setup lang="ts">
// epub.js line (spike-verified). Hard rule: never pass allowScriptedContent,
// so the iframe sandbox stays "allow-same-origin" without allow-scripts.
// Contract note: EpubView emits only update:location; errors surface solely via errorView slot.
import { ref, shallowRef } from 'vue'
import { EpubView } from 'vue-reader'
import type { NavItem, Rendition } from 'epubjs'
import type { RenditionOptions } from 'epubjs/types/rendition'

const props = defineProps<{ url: string; initialChapterTitle?: string }>()
const emit = defineEmits<{
  ready: []
  /** P2a 增量：透传 epub.js Rendition，供 ReaderShell 薄适配层注册主题/监听 relocated；MVP 链路不消费。 */
  rendition: [rendition: Rendition]
  error: [message: string]
  location: [cfi: string]
  toc: [items: NavItem[]]
}>()

const view = ref<InstanceType<typeof EpubView> | null>(null)
const epubOptions: RenditionOptions = { manager: 'continuous', flow: 'scrolled-continuous' }
const initialHref = shallowRef<string>()

function onToc(items: NavItem[]) {
  if (props.initialChapterTitle) {
    const matches: string[] = []
    const visit = (entries: NavItem[]) => {
      for (const item of entries) {
        if (item.label.trim() === props.initialChapterTitle) matches.push(item.href)
        if (item.subitems) visit(item.subitems)
      }
    }
    visit(items)
    if (matches.length === 1) initialHref.value = matches[0]
  }
  emit('toc', items)
}

function onRendition(rendition: Rendition) {
  rendition.on('keydown', (event: KeyboardEvent) => {
    if (event.defaultPrevented || event.ctrlKey || event.metaKey || event.altKey) return
    const target = event.target as Element | null
    if (target?.closest('a, button, input, select, textarea, [contenteditable]')) return
    if (event.key === 'ArrowRight' || event.key === 'PageDown' || (event.key === ' ' && !event.shiftKey)) {
      event.preventDefault()
      void next()
    } else if (event.key === 'ArrowLeft' || event.key === 'PageUp' || event.key === ' ') {
      event.preventDefault()
      void prev()
    }
  })
  emit('ready')
  emit('rendition', rendition)
}
function onLocation(cfi: string) {
  if (typeof cfi === 'string' && cfi) emit('location', cfi)
}
function reportSlotError() {
  emit('error', 'EPUB 加载失败')
}
function next() { return view.value?.nextPage() }
function prev() { return view.value?.prevPage() }
// P2a 增量：目录 href / CFI 直达，复用 vue-reader 既有 setLocation，不新造渲染机制。
function setLocation(href: string) { return view.value?.setLocation(href) }
defineExpose({ next, prev, setLocation })
</script>

<template>
  <div class="reader-fill epub-reader">
    <EpubView
      ref="view"
      :url="url"
      :location="initialHref"
      :epub-options="epubOptions"
      :enable-key="false"
      :enable-swipe="false"
      :toc-changed="onToc"
      :get-rendition="onRendition"
      @update:location="onLocation"
    >
      <template #loadingView>
        <div class="reader-state"><v-progress-circular indeterminate size="36" /><span>正在打开 EPUB…</span></div>
      </template>
      <template #errorView>
        <div @vue:mounted="reportSlotError" class="reader-state reader-state-error">
          <v-icon icon="mdi-book-alert-outline" size="32" color="error" />
          <span>EPUB 打开失败，请检查文件或返回后重试</span>
        </div>
      </template>
    </EpubView>
  </div>
</template>

<style scoped>
/* epub.js sizes its reading viewport from this containing block. */
.epub-reader { position: relative; width: 100%; height: 100%; min-height: 0; overflow: hidden; }
.epub-reader :deep(.epub-container) {
  /* epub.js 自己补偿前方章节挂载时的位移。 */
  overflow-anchor: none;
  scrollbar-width: thin;
  scrollbar-color: var(--rs-muted) transparent;
}
</style>
