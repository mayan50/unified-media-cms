<script setup lang="ts">
import { computed } from 'vue'
import type { ReaderCapability, SavedLocation } from '../model/types'
import { describeLocation } from '../model/locator'

const props = defineProps<{
  capabilities: ReadonlySet<ReaderCapability>
  location: SavedLocation | null
  pageCount?: number
  sectionTotal?: number
  ready: boolean
}>()

const emit = defineEmits<{
  nextPage: []
  prevPage: []
  nextChapter: []
  prevChapter: []
}>()

const has = (cap: ReaderCapability): boolean => props.capabilities.has(cap)

const label = computed(() => describeLocation(props.location, {
  pageCount: props.pageCount,
  sectionTotal: props.sectionTotal,
}))

const positionNumber = computed<number | null>(() => {
  const p = props.location?.position
  if (!p) return null
  if (p.kind === 'pdf-page') return p.page
  if (p.kind === 'cbz-section') return p.section
  return null
})

const atStart = computed(() => positionNumber.value !== null && positionNumber.value === 1)
const atEnd = computed(() => {
  if (positionNumber.value === null) return false
  if (props.location?.position.kind === 'pdf-page') return positionNumber.value === props.pageCount
  if (props.location?.position.kind === 'cbz-section') return positionNumber.value === props.sectionTotal
  return false
})
</script>

<template>
  <footer class="rs-bottombar" data-testid="rs-bottombar">
    <button
      v-if="has('chapterNavigation')"
      class="rs-text-btn" data-testid="rs-prev-chapter" :disabled="!ready"
      @click="emit('prevChapter')"
    >上一章</button>
    <button
      v-if="has('paginate')"
      class="rs-text-btn rs-page-btn" data-testid="rs-prev-page"
      :disabled="!ready || atStart" @click="emit('prevPage')"
    >上一页</button>

    <div class="rs-bottom-center" data-testid="rs-location-label" aria-live="polite">{{ label }}</div>

    <button
      v-if="has('paginate')"
      class="rs-text-btn rs-page-btn" data-testid="rs-next-page"
      :disabled="!ready || atEnd" @click="emit('nextPage')"
    >下一页</button>
    <button
      v-if="has('chapterNavigation')"
      class="rs-text-btn" data-testid="rs-next-chapter" :disabled="!ready"
      @click="emit('nextChapter')"
    >下一章</button>
  </footer>
</template>

<style scoped>
.rs-page-btn { flex: none; white-space: nowrap; }
</style>
