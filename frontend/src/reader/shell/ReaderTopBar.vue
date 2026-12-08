<script setup lang="ts">
import type { ReaderFormat } from '../model/types'

defineProps<{
  title: string
  authorsText: string
  format: ReaderFormat
  tocAvailable: boolean
  tocCount?: number
  searchAvailable: boolean
}>()

const emit = defineEmits<{
  back: []
  openToc: []
  openSearch: []
  openSettings: []
}>()
</script>

<template>
  <header class="rs-topbar" data-testid="rs-topbar">
    <button class="rs-icon-btn" data-testid="rs-back" aria-label="返回" title="返回" @click="emit('back')">‹</button>
    <div class="rs-title-block">
      <div class="rs-title" data-testid="rs-title">{{ title }}</div>
      <div class="rs-sub">
        <span class="rs-format-chip" data-testid="rs-format-chip">{{ format }}</span>
        <span class="rs-hide-mobile" data-testid="rs-authors">{{ authorsText }}</span>
      </div>
    </div>
    <div class="rs-top-actions">
      <button
        v-if="tocAvailable"
        class="rs-text-btn"
        data-testid="rs-open-toc"
        aria-haspopup="dialog"
        @click="emit('openToc')"
      >目录<span v-if="tocCount" class="rs-toc-count">{{ tocCount }}</span></button>
      <button
        v-else
        class="rs-text-btn"
        data-testid="rs-open-toc"
        disabled
        title="该文档无内置目录"
      >目录</button>
      <!-- C05 书内搜索：EPUB/TXT 外壳统一入口；PDF 保留其原生工具栏搜索，不重复造入口。 -->
      <button
        v-if="searchAvailable"
        class="rs-text-btn"
        data-testid="rs-open-search"
        aria-haspopup="dialog"
        @click="emit('openSearch')"
      >搜索</button>
      <button class="rs-text-btn" data-testid="rs-open-settings" aria-haspopup="dialog" @click="emit('openSettings')">设置</button>
    </div>
  </header>
</template>
