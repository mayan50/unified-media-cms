<script setup lang="ts">
import { computed, ref } from 'vue'

const props = withDefaults(defineProps<{
  path: string
  nodeName?: string | null
  copyValue?: string | null
  copyable?: boolean
}>(), {
  nodeName: null,
  copyValue: null,
  copyable: true,
})

const copied = ref(false)
let copyTimer: ReturnType<typeof setTimeout> | undefined

const parts = computed(() => {
  const raw = (props.path || '').trim()
  if (!raw) return { dir: '', file: '-' }
  const clean = raw.replace(/\/+$/, '')
  const slash = clean.lastIndexOf('/')
  if (slash < 0) return { dir: '', file: clean }
  return {
    dir: clean.slice(0, slash + 1),
    file: clean.slice(slash + 1) || clean,
  }
})

const tooltipText = computed(() => {
  const full = props.copyValue || props.path || ''
  return props.nodeName ? `${props.nodeName} · ${full}` : full
})

async function copy() {
  const text = props.copyValue || props.path
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    copied.value = true
    if (copyTimer) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 1600)
  } catch { /* clipboard unavailable */ }
}
</script>

<template>
  <span class="ui-path" :title="tooltipText">
    <span v-if="nodeName" class="ui-path-node">{{ nodeName }}</span>
    <span class="ui-path-text">
      <span v-if="parts.dir" class="ui-path-dir">{{ parts.dir }}</span>
      <span class="ui-path-file">{{ parts.file }}</span>
    </span>
    <button
      v-if="copyable && path"
      type="button"
      class="ui-path-copy"
      :class="{ 'is-copied': copied }"
      :aria-label="copied ? '已复制路径' : '复制路径'"
      :title="copied ? '已复制' : '复制路径'"
      @click.stop="copy"
    >
      <v-icon :icon="copied ? 'mdi-check' : 'mdi-content-copy'" size="13" />
    </button>
  </span>
</template>

<style scoped>
.ui-path {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  max-width: 100%;
  vertical-align: middle;
}
.ui-path-node {
  flex: none;
  font-size: 11px;
  line-height: 1.4;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface-variant));
  border: 1px solid rgb(var(--v-theme-border-color));
  font-family: var(--font-sans, system-ui, sans-serif);
}
.ui-path-text {
  display: inline-flex;
  min-width: 0;
  flex: 1 1 auto;
  font-family: var(--font-mono, ui-monospace, SFMono-Regular, Menlo, monospace);
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.ui-path-dir {
  flex: 1 1 0;
  min-width: 1.8em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ui-path-file {
  flex: 0 0 auto;
  max-width: 74%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: rgb(var(--v-theme-on-surface));
}
.ui-path-copy {
  flex: none;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  border: 0;
  background: transparent;
  color: rgb(var(--v-theme-on-surface-variant));
  display: inline-grid;
  place-items: center;
  cursor: pointer;
  opacity: 0.55;
  transition: opacity 0.15s, background-color 0.15s, color 0.15s;
}
.ui-path:hover .ui-path-copy,
.ui-path-copy:focus-visible,
.ui-path-copy.is-copied {
  opacity: 1;
}
.ui-path-copy:hover {
  background: rgba(var(--v-theme-on-surface), 0.08);
  color: rgb(var(--v-theme-on-surface));
}
.ui-path-copy.is-copied {
  color: rgb(var(--v-theme-success));
}
</style>
