<script setup lang="ts">
import { computed, ref, watch } from 'vue'

const props = withDefaults(defineProps<{
  src?: string | null
  title: string
  author?: string | null
  compact?: boolean
  fit?: 'cover' | 'contain'
}>(), {
  src: null,
  author: null,
  compact: false,
  fit: 'cover',
})

const emit = defineEmits<{
  (e: 'load', event: Event): void
  (e: 'error'): void
}>()

const failed = ref(false)
watch(() => props.src, () => { failed.value = false })

const showImage = computed(() => !!props.src && !failed.value)

// Curated archival bookbinding cloth palettes (bg start, bg end, subtle accent rule)
const JACKETS: ReadonlyArray<[string, string, string]> = [
  ['#16302b', '#0d1f1c', '#2ec4b6'], // Deep Celadon Pine
  ['#1c2a3a', '#111924', '#6ba3be'], // Prussian Slate
  ['#361c24', '#211015', '#d4a259'], // Oxblood Burgundy
  ['#252338', '#151424', '#a29bfe'], // Dusk Indigo
  ['#33281b', '#1f170f', '#d4a259'], // Burnished Ochre
  ['#2d1e2f', '#1a111c', '#c98bb9'], // Plum Ink
  ['#1b2e33', '#0f1c20', '#58b4ae'], // Charcoal Teal
  ['#2f241d', '#1c1511', '#c7956d'], // Cedar Umber
]

const palette = computed(() => {
  const seed = (props.title || 'Book').trim()
  let hash = 5381
  for (let i = 0; i < seed.length; i++) {
    hash = ((hash << 5) + hash) ^ seed.charCodeAt(i)
  }
  const [c1, c2, accent] = JACKETS[Math.abs(hash) % JACKETS.length]
  return {
    '--jacket-c1': c1,
    '--jacket-c2': c2,
    '--jacket-accent': accent,
  }
})

const monogram = computed(() => {
  const clean = (props.title || '书').replace(/^[《「【\s]+/, '').trim()
  return Array.from(clean)[0] || '书'
})

function onLoad(event: Event) {
  emit('load', event)
}

function onError() {
  failed.value = true
  emit('error')
}
</script>

<template>
  <div class="book-cover-art" :class="{ 'is-compact': compact, 'has-img': showImage }">
    <img
      v-if="showImage"
      :src="src!"
      :alt="title"
      :class="['book-cover-img', `fit-${fit}`]"
      referrerpolicy="no-referrer"
      @load="onLoad"
      @error="onError"
    />
    <div v-else class="book-jacket" :style="palette" aria-hidden="true">
      <div class="jacket-spine" />
      <div class="jacket-frame">
        <template v-if="compact">
          <span class="jacket-monogram">{{ monogram }}</span>
        </template>
        <template v-else>
          <span class="jacket-ornament" />
          <div class="jacket-title">{{ title || '未命名作品' }}</div>
          <div v-if="author" class="jacket-author">{{ author }}</div>
          <div class="jacket-footer">
            <span class="jacket-rule" />
            <span class="jacket-seal">{{ monogram }}</span>
            <span class="jacket-rule" />
          </div>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.book-cover-art {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  border-radius: inherit;
  background: rgb(var(--v-theme-surface-variant));
}

.book-cover-img {
  width: 100%;
  height: 100%;
  display: block;
}
.book-cover-img.fit-cover {
  object-fit: cover;
}
.book-cover-img.fit-contain {
  object-fit: contain;
  background: rgb(var(--v-theme-surface));
}

/* Archival cloth-bound book jacket fallback */
.book-jacket {
  position: relative;
  width: 100%;
  height: 100%;
  display: flex;
  background:
    repeating-linear-gradient(
      135deg,
      rgba(255, 255, 255, 0.018) 0px,
      rgba(255, 255, 255, 0.018) 1px,
      transparent 1px,
      transparent 4px
    ),
    radial-gradient(115% 85% at 88% 12%, rgba(255, 255, 255, 0.09), transparent 58%),
    linear-gradient(155deg, var(--jacket-c1), var(--jacket-c2));
  color: #f0ece3;
  user-select: none;
  overflow: hidden;
}

.jacket-spine {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  width: 9%;
  min-width: 6px;
  max-width: 14px;
  background: linear-gradient(90deg, rgba(0, 0, 0, 0.36), rgba(255, 255, 255, 0.06) 65%, rgba(0, 0, 0, 0.24));
  border-right: 1px solid rgba(255, 255, 255, 0.08);
}

.jacket-frame {
  flex: 1;
  margin: 10px 10px 10px 16px;
  padding: 12px 10px 10px;
  border: 1px solid color-mix(in srgb, var(--jacket-accent) 34%, transparent);
  border-radius: 3px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  min-width: 0;
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.03), transparent 45%);
}

.is-compact .jacket-frame {
  margin: 4px 4px 4px 8px;
  padding: 2px;
  align-items: center;
  justify-content: center;
}

.jacket-monogram {
  font-family: var(--font-serif, serif);
  font-size: 16px;
  font-weight: 600;
  color: rgba(240, 236, 227, 0.92);
  line-height: 1;
}

.jacket-ornament {
  display: block;
  width: 24px;
  height: 2px;
  border-radius: 2px;
  background: var(--jacket-accent);
  opacity: 0.85;
}

.jacket-title {
  font-family: var(--font-serif, serif);
  font-size: clamp(13px, 1.15vw, 17px);
  font-weight: 600;
  line-height: 1.42;
  letter-spacing: 0.02em;
  color: #f5f2ea;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow-wrap: anywhere;
  margin: auto 0 6px;
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.35);
}

.jacket-author {
  font-size: 11px;
  line-height: 1.4;
  color: rgba(240, 236, 227, 0.68);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  margin-bottom: 8px;
}

.jacket-footer {
  display: flex;
  align-items: center;
  gap: 6px;
  opacity: 0.68;
}

.jacket-rule {
  flex: 1;
  height: 1px;
  background: color-mix(in srgb, var(--jacket-accent) 45%, transparent);
}

.jacket-seal {
  font-family: var(--font-serif, serif);
  font-size: 10px;
  color: var(--jacket-accent);
  line-height: 1;
}
</style>
