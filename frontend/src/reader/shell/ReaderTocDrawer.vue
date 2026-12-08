<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import type { ReaderTocItem } from '../model/types'

const props = defineProps<{
  open: boolean
  items: ReaderTocItem[]
  activeId: string | null
  bookTitle: string
  authorsText: string
}>()

const emit = defineEmits<{
  close: []
  navigate: [item: ReaderTocItem]
}>()

const firstItemRef = ref<HTMLButtonElement | null>(null)

watch(() => props.open, async (open) => {
  if (open) {
    await nextTick()
    firstItemRef.value?.focus()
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
      data-testid="rs-drawer-scrim" @click="emit('close')"
    />
    <aside
      class="rs-drawer" :class="{ 'is-open': open }" role="dialog" aria-modal="true"
      aria-label="目录" data-testid="rs-toc-drawer" :inert="!open" @keydown="onKeydown"
    >
      <div class="rs-drawer-head">
        <span class="rs-drawer-title">目录</span>
        <button class="rs-icon-btn" aria-label="关闭目录" data-testid="rs-toc-close" @click="emit('close')">×</button>
      </div>
      <div class="rs-drawer-meta">
        <div style="font-weight:650;color:var(--rs-text)">{{ bookTitle }}</div>
        <div>{{ authorsText }}</div>
      </div>
      <ul v-if="items.length" class="rs-toc-list">
        <template v-for="item in items" :key="item.id">
          <li>
            <button
              :ref="(el) => { if (item === items[0]) firstItemRef = el as HTMLButtonElement | null }"
              class="rs-toc-item"
              :class="{ 'is-active': item.id === activeId }"
              :style="{ paddingLeft: `${10 + item.level * 16}px` }"
              :data-testid="`rs-toc-item-${item.id}`"
              @click="emit('navigate', item)"
            >{{ item.title }}</button>
          </li>
          <template v-if="item.children?.length">
            <li v-for="child in item.children" :key="child.id">
              <button
                class="rs-toc-item"
                :class="{ 'is-active': child.id === activeId }"
                :style="{ paddingLeft: `${10 + child.level * 16}px` }"
                :data-testid="`rs-toc-item-${child.id}`"
                @click="emit('navigate', child)"
              >{{ child.title }}</button>
            </li>
          </template>
        </template>
      </ul>
      <div v-else class="rs-toc-empty" data-testid="rs-toc-empty">该文档无内置目录</div>
    </aside>
  </div>
</template>
