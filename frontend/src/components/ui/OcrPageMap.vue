<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(defineProps<{
  totalPages: number
  completedPages?: number | null
  warningPages?: number[]
  running?: boolean
  maxCells?: number
  clickable?: boolean
}>(), {
  completedPages: null,
  warningPages: () => [],
  running: false,
  maxCells: 100,
  clickable: false,
})

const emit = defineEmits<{
  selectPage: [page: number]
}>()

interface PageBucket {
  index: number
  startPage: number
  endPage: number
  state: 'done' | 'current' | 'todo' | 'warn'
  warnings: number[]
  title: string
}

const safeTotal = computed(() => Math.max(0, Math.floor(props.totalPages || 0)))
const bucketSize = computed(() => {
  if (safeTotal.value <= 0) return 1
  return Math.max(1, Math.ceil(safeTotal.value / Math.max(10, props.maxCells)))
})

const buckets = computed<PageBucket[]>(() => {
  const total = safeTotal.value
  if (total <= 0) return []
  const size = bucketSize.value
  const count = Math.ceil(total / size)
  const doneUntil = props.completedPages != null
    ? Math.max(0, Math.min(total, props.completedPages))
    : total
  const warnSet = new Set(
    (props.warningPages ?? []).filter(p => Number.isFinite(p) && p >= 1 && p <= total),
  )

  const list: PageBucket[] = []
  for (let i = 0; i < count; i++) {
    const startPage = i * size + 1
    const endPage = Math.min(total, (i + 1) * size)
    const warnings: number[] = []
    for (let p = startPage; p <= endPage; p++) {
      if (warnSet.has(p)) warnings.push(p)
    }

    let state: PageBucket['state'] = 'todo'
    if (warnings.length) {
      state = 'warn'
    } else if (props.running) {
      if (endPage <= doneUntil) state = 'done'
      else if (startPage <= doneUntil + 1) state = 'current'
      else state = 'todo'
    } else {
      state = startPage <= doneUntil ? 'done' : 'todo'
    }

    const rangeLabel = startPage === endPage ? `第 ${startPage} 页` : `第 ${startPage}–${endPage} 页`
    const title = warnings.length
      ? `${rangeLabel} · 提醒页：第 ${warnings.join('、')} 页${props.clickable ? '（点击跳转核对）' : ''}`
      : state === 'current'
        ? `${rangeLabel} · 识别中`
        : state === 'done'
          ? `${rangeLabel} · 已处理`
          : `${rangeLabel} · 待处理`

    list.push({ index: i, startPage, endPage, state, warnings, title })
  }
  return list
})

const percent = computed(() => {
  if (safeTotal.value <= 0 || props.completedPages == null) return null
  return Math.min(100, Math.round((props.completedPages / safeTotal.value) * 100))
})

function onCellClick(cell: PageBucket) {
  if (!props.clickable || !cell.warnings.length) return
  emit('selectPage', cell.warnings[0]!)
}
</script>

<template>
  <div v-if="buckets.length" class="ocr-map" :class="{ 'is-running': running }" data-testid="ocr-page-map">
    <div class="ocr-map-head">
      <span class="ocr-map-caption">
        共 {{ safeTotal }} 页<template v-if="bucketSize > 1"> · 每格 {{ bucketSize }} 页（{{ buckets.length }} 格）</template>
      </span>
      <span v-if="running && completedPages != null && percent != null" class="ocr-map-progress">
        {{ completedPages }} / {{ safeTotal }} 页 · {{ percent }}%
      </span>
      <span v-else-if="warningPages.length && clickable" class="ocr-map-hint">
        点击黄色方格可打开对应页核对
      </span>
    </div>
    <div class="ocr-map-grid" role="img" :aria-label="`共 ${safeTotal} 页，${warningPages.length} 页有提醒`">
      <button
        v-for="cell in buckets"
        :key="cell.index"
        type="button"
        class="ocr-cell"
        :class="[`is-${cell.state}`, { 'is-clickable': clickable && cell.warnings.length > 0 }]"
        :title="cell.title"
        :disabled="!(clickable && cell.warnings.length > 0)"
        @click="onCellClick(cell)"
      />
    </div>
    <div class="ocr-map-legend">
      <span><i class="lg-done" />{{ running ? '已识别' : '已完成' }}</span>
      <span v-if="warningPages.length"><i class="lg-warn" />建议复核（{{ warningPages.length }} 页）</span>
      <span v-if="running"><i class="lg-todo" />待识别</span>
    </div>
  </div>
</template>

<style scoped>
.ocr-map {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ocr-map-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.ocr-map-progress {
  font-family: var(--font-mono, monospace);
  font-variant-numeric: tabular-nums;
  color: rgb(var(--v-theme-on-surface));
  font-weight: 600;
}
.ocr-map-hint {
  font-size: 11.5px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.ocr-map-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(8px, 1fr));
  gap: 3px;
}
.ocr-cell {
  height: 11px;
  border: 0;
  padding: 0;
  border-radius: 2px;
  background: rgba(var(--v-theme-on-surface), 0.1);
  cursor: default;
  transition: transform 0.12s ease;
}
.ocr-cell.is-done {
  background: rgba(var(--v-theme-success), 0.42);
}
.ocr-map.is-running .ocr-cell.is-done {
  background: rgba(var(--v-theme-primary), 0.55);
}
.ocr-cell.is-current {
  background: rgb(var(--v-theme-primary));
  animation: ocr-blink 1s ease-in-out infinite;
}
.ocr-cell.is-warn {
  background: rgb(var(--v-theme-warning));
  box-shadow: 0 0 0 1px rgba(var(--v-theme-warning), 0.65);
}
.ocr-cell.is-clickable {
  cursor: pointer;
}
.ocr-cell.is-clickable:hover {
  transform: scaleY(1.3);
}
@keyframes ocr-blink { 50% { opacity: 0.35; } }
.ocr-map-legend {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 11.5px;
  color: rgb(var(--v-theme-on-surface-variant));
}
.ocr-map-legend span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.ocr-map-legend i {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 2px;
}
.lg-done { background: rgba(var(--v-theme-success), 0.52); }
.ocr-map.is-running .lg-done { background: rgba(var(--v-theme-primary), 0.65); }
.lg-warn { background: rgb(var(--v-theme-warning)); }
.lg-todo { background: rgba(var(--v-theme-on-surface), 0.14); }
@media (prefers-reduced-motion: reduce) { .ocr-cell.is-current { animation: none; } }
</style>
