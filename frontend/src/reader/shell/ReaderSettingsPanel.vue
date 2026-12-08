<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { THEME_LIST } from '../model/themes'
import type { ReaderCapability, ReaderOptions } from '../model/types'

const props = defineProps<{
  open: boolean
  options: ReaderOptions
  capabilities: ReadonlySet<ReaderCapability>
}>()

const emit = defineEmits<{
  close: []
  change: [next: ReaderOptions]
}>()

const has = (cap: ReaderCapability): boolean => props.capabilities.has(cap)
const fontCapable = computed(() => has('fontSize'))
const closeButton = ref<HTMLButtonElement | null>(null)

watch(() => props.open, open => {
  if (open) closeButton.value?.focus()
}, { flush: 'post' })

function patch(partial: Partial<ReaderOptions>): void {
  emit('change', { ...props.options, ...partial })
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.stopPropagation()
    emit('close')
  }
}
</script>

<template>
  <aside
    class="rs-settings" :class="{ 'is-open': open }" role="dialog" aria-modal="true"
    aria-label="阅读设置" data-testid="rs-settings-panel" :inert="!open" @keydown="onKeydown"
  >
    <div class="rs-drawer-head">
      <span class="rs-drawer-title">阅读设置</span>
      <button ref="closeButton" class="rs-icon-btn" aria-label="关闭设置" data-testid="rs-settings-close" @click="emit('close')">×</button>
    </div>
    <div class="rs-settings-body">
      <div v-if="has('theming')" class="rs-field">
        <span>主题</span>
        <div class="rs-theme-row">
          <button
            v-for="theme in THEME_LIST" :key="theme.name"
            class="rs-theme-swatch" :class="{ 'is-active': options.theme === theme.name }"
            :style="{ background: theme.bg, color: theme.text }"
            :data-testid="`rs-theme-${theme.name}`"
            @click="patch({ theme: theme.name })"
          >{{ theme.label }}</button>
        </div>
      </div>
      <div v-if="fontCapable" class="rs-field">
        <label for="rs-font-size">字号（{{ options.fontSize }}%）</label>
        <input
          id="rs-font-size" data-testid="rs-font-size" type="range" min="80" max="160" step="10"
          :value="options.fontSize" @input="patch({ fontSize: Number(($event.target as HTMLInputElement).value) })"
        >
      </div>
      <div v-if="fontCapable" class="rs-field">
        <label for="rs-line-height">行距（{{ options.lineHeight.toFixed(1) }}）</label>
        <input
          id="rs-line-height" data-testid="rs-line-height" type="range" min="1.4" max="2.2" step="0.1"
          :value="options.lineHeight" @input="patch({ lineHeight: Number(($event.target as HTMLInputElement).value) })"
        >
      </div>
      <div class="rs-field">
        <label for="rs-content-width">正文最大宽度（{{ options.maxContentWidth }}px）</label>
        <input
          id="rs-content-width" data-testid="rs-content-width" type="range" min="480" max="1100" step="20"
          :value="options.maxContentWidth"
          @input="patch({ maxContentWidth: Number(($event.target as HTMLInputElement).value) })"
        >
      </div>
      <p v-if="!has('theming') && !fontCapable" class="rs-toc-empty">
        当前格式仅支持容器级设置，页面内容不做反转或缩放改写。
      </p>
    </div>
  </aside>
</template>
