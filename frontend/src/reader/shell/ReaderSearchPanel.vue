<script setup lang="ts">
// C05 书内搜索面板：与目录抽屉同构的入口与反馈。
// 只展示外壳传入的状态；搜索由外壳执行（适配器只读检索），选择结果才由外壳跳转。
import { computed, nextTick, ref, watch } from 'vue'
import type { ReaderSearchHit } from '../model/types'

const props = defineProps<{
  open: boolean
  query: string
  state: 'idle' | 'searching' | 'done' | 'error'
  hits: ReaderSearchHit[]
  capped: boolean
  unsearchedSections: number
  errorMessage: string
  selectedHitId: string | null
}>()

const emit = defineEmits<{
  close: []
  'update:query': [value: string]
  search: []
  select: [hit: ReaderSearchHit]
}>()

const inputRef = ref<HTMLInputElement | null>( null)
const listRef = ref<HTMLDivElement | null>(null)

const statusText = computed(() => {
  if (props.state === 'searching') return '正在检索…'
  if (props.state === 'error') return ''
  if (props.state !== 'done') return '输入词句后开始检索；只查找当前打开的文件。'
  if (!props.hits.length && !props.unsearchedSections) return '本书没有匹配内容。'
  const parts = [props.hits.length ? `${props.hits.length} 处匹配` : '已检索章节没有匹配内容']
  if (props.capped) parts.push('已达上限，仅显示前 500 处，可细化词句')
  if (props.unsearchedSections > 0) parts.push(`${props.unsearchedSections} 个章节未能读取，未纳入检索`)
  return parts.join('。')
})

watch(() => props.open, async (open) => {
  if (open) {
    await nextTick()
    inputRef.value?.focus()
    inputRef.value?.select()
  }
})

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.stopPropagation()
    emit('close')
  }
}
</script>

<template>
  <div>
    <div
      class="rs-drawer-scrim" :class="{ 'is-open': open }"
      data-testid="rs-search-scrim" @click="emit('close')"
    />
    <aside
      class="rs-drawer" :class="{ 'is-open': open }" :inert="!open" role="dialog" aria-modal="true"
      aria-label="书内搜索" data-testid="rs-search-drawer" @keydown="onKeydown"
    >
      <div class="rs-drawer-head">
        <span class="rs-drawer-title">书内搜索</span>
        <button class="rs-icon-btn" aria-label="关闭搜索" data-testid="rs-search-close" @click="emit('close')">×</button>
      </div>
      <div class="rs-drawer-meta">
        <form class="rs-search-form" @submit.prevent="emit('search')">
          <input
            ref="inputRef"
            :value="query"
            class="rs-search-input"
            type="search"
            maxlength="200"
            placeholder="查找书内文字"
            data-testid="rs-search-input"
            @input="emit('update:query', ($event.target as HTMLInputElement).value)"
          >
          <button
            type="submit"
            class="rs-text-btn"
            data-testid="rs-search-submit"
            :disabled="state === 'searching' || !query.trim()"
          >{{ state === 'searching' ? '检索中' : '查找' }}</button>
        </form>
      </div>
      <p class="rs-search-status" role="status" data-testid="rs-search-status">{{ statusText }}</p>
      <div v-if="state === 'error'" class="rs-search-error" role="alert" data-testid="rs-search-error">
        <span>{{ errorMessage || '检索未能完成。' }}</span>
        <button class="rs-text-btn" data-testid="rs-search-retry" @click="emit('search')">重试</button>
      </div>
      <div v-if="state === 'done' && hits.length" ref="listRef" class="rs-search-list" data-testid="rs-search-list">
        <button
          v-for="hit in hits"
          :key="hit.id"
          class="rs-search-item"
          :class="{ 'is-active': hit.id === selectedHitId }"
          :data-testid="`rs-search-hit-${hit.id}`"
          @click="emit('select', hit)"
        >
          <span v-if="hit.chapterTitle" class="rs-search-chapter" data-testid="rs-search-hit-chapter">{{ hit.chapterTitle }}</span>
          <span class="rs-search-excerpt">{{ hit.excerpt.slice(0, hit.matchStart) }}<mark>{{ hit.excerpt.slice(hit.matchStart, hit.matchStart + hit.matchLength) }}</mark>{{ hit.excerpt.slice(hit.matchStart + hit.matchLength) }}</span>
        </button>
      </div>
    </aside>
  </div>
</template>
