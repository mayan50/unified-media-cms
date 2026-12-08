<script setup lang="ts">
// foliate line — CBZ ONLY (spike 03 security gate: its iframe sandbox is
// allow-same-origin + allow-scripts and untrusted EPUB scripts execute there).
import { ref } from 'vue'
import { VueReader as FoliateView } from 'vue-book-reader'
import 'vue-book-reader/dist/index.css'

const props = defineProps<{ url: string; initialHref?: string | null }>()
const emit = defineEmits<{
  ready: []
  error: [message: string]
  section: [section: number, href: string]
  toc: [items: unknown[]]
}>()

// shim has no exposed-method types; keep the loose surface we actually call
const view = ref<{ nextPage?: () => unknown; prevPage?: () => unknown; setLocation?: (href: string) => unknown } | null>(null)

function onRendition(rendition: unknown) {
  emit('ready')
  const r = rendition as {
    addEventListener?: (event: string, fn: (e: { detail?: { tocItem?: { href?: string }; section?: { current?: number } } }) => void) => void
  }
  r?.addEventListener?.('relocate', (e) => {
    const section = e.detail?.section?.current
    const href = e.detail?.tocItem?.href
    if (typeof section === 'number') emit('section', section, href ?? '')
  })
}
function next() { return view.value?.nextPage?.() }
function prev() { return view.value?.prevPage?.() }
defineExpose({ next, prev })
void props
</script>

<template>
  <div class="reader-fill cbz-reader">
    <FoliateView
      ref="view"
      :url="url"
      :location="props.initialHref || undefined"
      :show-toc="false"
      :toc-changed="(items: unknown[]) => emit('toc', items)"
      :get-rendition="onRendition"
    >
      <template #loadingView>
        <div class="reader-state"><v-progress-circular indeterminate size="36" /><span>正在打开漫画…</span></div>
      </template>
      <template #errorView>
        <div class="reader-state reader-state-error">
          <v-icon icon="mdi-image-alert" size="32" color="error" />
          <span>CBZ 打开失败，请检查压缩包内容</span>
        </div>
      </template>
    </FoliateView>
  </div>
</template>
