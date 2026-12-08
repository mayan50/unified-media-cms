<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { ScrapeSearchResult } from '@/api/types'
const props = defineProps<{ result: ScrapeSearchResult; compact?: boolean }>()
const { t } = useI18n()
const field = (...keys: string[]) => {
  for (const key of keys) {
    for (const source of [props.result.detailDraft, props.result.extraData]) {
      const value = source?.[key]
      if ((typeof value === 'string' && value.trim()) || (typeof value === 'number' && Number.isFinite(value))) return String(value)
    }
  }
  return ''
}
const publication = computed(() => {
  const date=field('sourcePublishedDateText','publishedDate')
  const displayed=props.compact&&/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/.test(date)?date.slice(0,10):date
  return [field('publisher'),displayed].filter(Boolean).join(' · ')
})
const edition = computed(() => [field('isbn') && `ISBN ${field('isbn')}`, field('pages') && `${field('pages')} ${t('assetDetail.pages')}`, field('price')].filter(Boolean).join(' · '))
const translators = computed(() => props.result.assetDraft?.pendingCreators?.TRANSLATOR?.join('、') || field('translator'))
</script>

<template>
  <div v-if="publication || edition || translators" class="book-search-publication" :class="{compact,'has-edition':!!edition||!!translators}" data-testid="book-search-publication">
    <div v-if="publication">{{ publication }}</div>
    <div v-if="edition" class="edition">{{ edition }}</div>
    <div v-if="translators" class="edition">{{ t('assetEdit.translators') }}：{{ translators }}</div>
  </div>
</template>

<style scoped>
.book-search-publication { margin: 6px 0 8px; font-size: 13px; line-height: 1.65; color: rgb(var(--v-theme-on-surface)); overflow-wrap: anywhere; }
.edition { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); }
.book-search-publication.compact {display:flex;flex-wrap:wrap;gap:0 10px;margin:0;font-size:12px;line-height:20px;color:rgb(var(--v-theme-on-surface-variant));}
.book-search-publication.compact.has-edition {flex-basis:100%;}
</style>
