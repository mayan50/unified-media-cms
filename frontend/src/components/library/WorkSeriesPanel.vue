<script setup lang="ts">
import { onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import api from '../../api'
import { extractApiError } from '../../utils/apiError'
interface Member { assetId: string; title: string; number: number | null; evidence: string }
interface SeriesPage { name: string; evidence: string; authorQualified: boolean; members: Member[]; total: number; page: number; size: number }
const props = defineProps<{ assetId: string; libraryId?: string; revision?: number | string }>()
const result = shallowRef<SeriesPage | null>(null)
const page = ref(0)
const loading = ref(false)
const error = ref('')
let generation = 0
async function load() {
  const gen = ++generation; loading.value = true; error.value = ''
  try {
    const response = await api.get<SeriesPage>(`/assets/${props.assetId}/series`, { params: { library: props.libraryId, page: page.value, size: 20 } })
    if (gen === generation) result.value = response.data
  } catch (failure) { if (gen === generation) error.value = extractApiError(failure, '系列资料读取失败').message }
  finally { if (gen === generation) loading.value = false }
}
watch(() => [props.assetId, props.libraryId, props.revision], () => { page.value = 0; result.value = null; void load() }, { immediate: true })
watch(page, () => { void load() })
onBeforeUnmount(() => { generation++ })
</script>
<template>
  <section v-if="error || result?.name" class="series-panel" data-testid="work-series-panel">
    <v-alert v-if="error" type="warning" variant="tonal">{{ error }} <v-btn variant="text" size="small" @click="load">重试</v-btn></v-alert>
    <template v-else-if="result">
      <div class="series-heading"><h2>{{ result.name }}</h2><span>系列 · {{ result.total }} 部已入库作品</span></div>
      <p class="series-note">各部作品独立保存正文、版本和资料。系列及序号可在作品资料中修改。</p>
      <p v-if="!result.authorQualified" class="series-note">作者依据不足，暂不自动关联同名系列。</p>
      <nav class="series-members" aria-label="同系列作品">
        <router-link v-for="member in result.members" :key="member.assetId" :to="{ path: `/asset/${member.assetId}`, query: libraryId ? { lib: libraryId } : {} }"
          :aria-current="member.assetId === assetId ? 'page' : undefined" :class="['series-member', { 'is-current': member.assetId === assetId }]">
          <span v-if="member.number !== null" class="series-number">{{ member.number }}</span><span>{{ member.title }}</span>
        </router-link>
      </nav>
      <div v-if="result.total > result.size" class="series-paging">
        <v-btn size="small" variant="text" :disabled="loading || page === 0" @click="page--">上一页</v-btn>
        <span>{{ page + 1 }} / {{ Math.ceil(result.total / result.size) }}</span>
        <v-btn size="small" variant="text" :disabled="loading || (page + 1) * result.size >= result.total" @click="page++">下一页</v-btn>
      </div>
    </template>
  </section>
</template>
<style scoped>
.series-panel { margin-top: 24px; padding: 20px; border: 1px solid rgba(var(--v-theme-on-surface),.15); border-radius: 12px; }
.series-heading { display:flex; align-items:baseline; gap:12px; flex-wrap:wrap; }.series-heading h2 { font-size:18px; }.series-heading>span,.series-note { font-size:13px; color:rgb(var(--v-theme-on-surface-variant)); }.series-note { margin:8px 0 14px; }
.series-members { display:flex; flex-wrap:wrap; gap:10px; }.series-member { display:flex; align-items:center; gap:10px; padding:10px 14px; border:1px solid rgba(var(--v-theme-on-surface),.2); border-radius:8px; color:rgb(var(--v-theme-on-surface)); text-decoration:none; overflow-wrap:anywhere; }.series-member.is-current { border-color:rgb(var(--v-theme-primary)); background:rgba(var(--v-theme-primary),.1); }.series-member:focus-visible { outline:2px solid rgb(var(--v-theme-primary)); outline-offset:2px; }.series-number { font-variant-numeric:tabular-nums; color:rgb(var(--v-theme-primary)); }.series-paging { display:flex; align-items:center; justify-content:flex-end; gap:12px; margin-top:12px; }
</style>
