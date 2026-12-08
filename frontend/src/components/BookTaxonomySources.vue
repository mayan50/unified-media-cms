<script setup lang="ts">
import { computed } from 'vue'
import { sourceLabel } from '@/utils/bookSourcePresentation'

const props = defineProps<{ value: unknown }>()
// Extra data is an extensible API boundary. Only this component interprets these records.
const sources = computed(() => {
  if (!Array.isArray(props.value)) return []
  return props.value.flatMap((item: unknown) => {
    if (!item || typeof item !== 'object') return []
    const record = item as Record<string, unknown>
    if (typeof record.source !== 'string' || !['categories', 'tags'].includes(String(record.field))
      || !Array.isArray(record.terms) || !record.terms.every((term: unknown) => typeof term === 'string')) return []
    return [{ source: record.source, field: record.field === 'categories' ? '分类' : '标签', terms: record.terms as string[] }]
  }).filter(item => item.terms.length > 0)
})
</script>

<template>
  <details v-if="sources.length" class="taxonomy-sources">
    <summary>来源分类与标签</summary>
    <dl>
      <template v-for="(item, index) in sources" :key="index">
        <dt>{{ sourceLabel(item.source) }} · {{ item.field }}</dt>
        <dd>{{ item.terms.join('、') }}</dd>
      </template>
    </dl>
  </details>
</template>

<style scoped>
.taxonomy-sources { margin: 16px 0; padding: 14px 18px; border: 1px solid rgba(var(--v-theme-on-surface), .14); border-radius: 12px; }
summary { cursor: pointer; font-weight: 600; }
dl { display: grid; grid-template-columns: minmax(100px, 180px) 1fr; gap: 10px 18px; margin: 16px 0 0; font-size: .9rem; }
dt { opacity: .7; }
dd { margin: 0; overflow-wrap: anywhere; }
@media (max-width: 600px) { dl { grid-template-columns: 1fr; gap: 4px; } dd { margin-bottom: 10px; } }
</style>
