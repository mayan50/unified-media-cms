<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { RouteLocationRaw } from 'vue-router'
import Sortable from 'sortablejs'

export interface SourceCard {
  id: string; name: string; enabled: boolean; disabled?: boolean
  status?: string; warning?: boolean; selectionLabel?: string; dragLabel?: string
  configureTo?: RouteLocationRaw; configurationDisabled?: boolean
  /** 可选来源分类：传入 categories 或卡片自带 category 后显示分类筛选条；不影响 items 的既有排序。 */
  category?: string; categoryLabel?: string
}
export interface SourceCategory { id: string; label: string }
const props = withDefaults(defineProps<{
  items: SourceCard[]; disabled?: boolean; search?: boolean; selectionReadOnly?:boolean; fixedCapability?:boolean; sortable?:boolean
  /** 批量勾选条：仅可勾选卡片参与，默认关闭以保持现有调用点行为不变。 */
  batch?: boolean; categories?: SourceCategory[]
}>(),{sortable:true,batch:false})
const emit = defineEmits<{ enabled: [id: string, value: boolean]; move: [id: string, index: number]; configure: [id: string] }>()
const { t } = useI18n(), container = ref<HTMLElement | null>(null), categoryFilter = ref('')
let sortController: Sortable | null = null
/** i18n 词条由 Gemini 串行合入；未合入前用中文默认值，合入后自动生效，不阻塞本组件验证。 */
const label = (key: string, fallback: string, params?: Record<string, string | number>) => {
  const value = t(key, params ?? {})
  return value === key ? fallback.replace(/\{(\w+)\}/g, (_, name: string) => String(params?.[name] ?? '')) : value
}
const batchEnabled = computed(() => props.batch && !props.selectionReadOnly && !props.fixedCapability)
const selectableCards = computed(() => props.items.filter(item => !item.disabled))
const selectedCount = computed(() => selectableCards.value.filter(item => item.enabled).length)
const availableCategories = computed<SourceCategory[]>(() => {
  if (props.categories?.length) return props.categories
  const found = new Map<string, string>()
  for (const item of props.items) if (item.category) found.set(item.category, item.categoryLabel ?? item.category)
  return [...found].map(([id, label]) => ({ id, label }))
})
function inCategory(item: SourceCard) { return !categoryFilter.value || item.category === categoryFilter.value }
/** 筛选只隐藏卡片，原始 items 顺序与拖拽索引不变；筛选期间禁用拖拽，避免可见下标与真实顺序错位。 */
const filtered = computed(() => !!categoryFilter.value)
const visibleCards = computed(() => selectableCards.value.filter(inCategory))
/** 批量操作范围明示：分类筛选时只显示当前分类，避免“全选作用于全部来源”的错觉。 */
const scopeLabel = computed(() => categoryFilter.value
  ? availableCategories.value.find(item => item.id === categoryFilter.value)?.label ?? categoryFilter.value
  : label('organizer.sourceBatchAll', '全部'))
function setVisible(value: boolean) {
  for (const item of visibleCards.value) if (item.enabled !== value) emit('enabled', item.id, value)
}
function invertVisible() { for (const item of visibleCards.value) emit('enabled', item.id, !item.enabled) }
watch(container, element => {
  sortController?.destroy(); sortController = null
  if (!element) return
  sortController = new Sortable(element, {
    draggable: '.metadata-source-row', handle: '.source-drag-handle', animation: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 180,
    easing: 'cubic-bezier(.2,0,0,1)', forceFallback: true, fallbackTolerance: 4, swapThreshold: .65, disabled: props.disabled||props.sortable===false||filtered.value,
    ghostClass: 'source-sortable-placeholder', chosenClass: 'source-sortable-chosen', fallbackClass: 'source-sortable-floating',
    onClone({ clone }) { clone.setAttribute('aria-hidden', 'true'); clone.inert = true; clone.removeAttribute('id'); for (const node of clone.querySelectorAll('[id]')) node.removeAttribute('id') },
    onStart() { const clone = element.querySelector<HTMLElement>('.source-sortable-floating'); if (clone) { clone.setAttribute('aria-hidden', 'true'); clone.inert = true } },
    onEnd(event) {
      const id = event.item.dataset.sourceId, target = event.newDraggableIndex, oldIndex = event.oldDraggableIndex
      // Sortable changes DOM first; restore it before Vue updates the keyed order.
      if (oldIndex !== undefined) { event.item.remove(); const rows = element.querySelectorAll('.metadata-source-row:not(.source-sortable-floating)'); element.insertBefore(event.item, rows[oldIndex] ?? element.querySelector(':scope > [data-fixed-card]')) }
      if (id && target !== undefined && !props.disabled && !filtered.value) emit('move', id, target)
    },
  })
}, { flush: 'post' })
watch(() => [props.disabled,props.sortable,filtered.value], () => sortController?.option('disabled', !!props.disabled||props.sortable===false||filtered.value))
onBeforeUnmount(() => sortController?.destroy())
</script>

<template>
  <div ref="container" class="source-choices" :class="{'source-choices--search':search,'source-choices--single':items.length===1&&!$slots.default}">
    <div v-if="batchEnabled" class="source-batch-bar" data-testid="source-batch-bar">
      <div v-if="availableCategories.length > 1" class="source-category-tabs" role="group" :aria-label="label('organizer.sourceBatchCategories','来源分类')">
        <button type="button" class="source-category-tab" :class="{active:!categoryFilter}"
                :aria-pressed="!categoryFilter" data-testid="source-category-all"
                @click="categoryFilter=''">{{ label('organizer.sourceBatchAll','全部') }}</button>
        <button v-for="category in availableCategories" :key="category.id" type="button" class="source-category-tab"
                :class="{active:categoryFilter===category.id}" :aria-pressed="categoryFilter===category.id"
                :data-testid="`source-category-${category.id}`" @click="categoryFilter=category.id">{{ category.label }}</button>
      </div>
      <div class="source-batch-actions">
        <span v-if="filtered" class="source-batch-scope" role="status" data-testid="source-batch-scope">{{ label('organizer.sourceBatchScope','作用范围：{scope} · {visible} 项，其中已选 {selected}',{scope:scopeLabel,visible:visibleCards.length,selected:visibleCards.filter(item=>item.enabled).length}) }}</span>
        <span class="source-selected-count" role="status" data-testid="source-selected-count">{{ label('organizer.sourceBatchSelected','已选 {count} 项',{count:selectedCount}) }}</span>
        <v-btn size="x-small" variant="text" :disabled="disabled||!selectableCards.length" data-testid="source-select-all" @click="setVisible(true)">{{ label('organizer.sourceBatchSelectAll','全选') }}</v-btn>
        <v-btn size="x-small" variant="text" :disabled="disabled||!selectableCards.length" data-testid="source-invert" @click="invertVisible">{{ label('organizer.sourceBatchInvert','反选') }}</v-btn>
        <v-btn size="x-small" variant="text" :disabled="disabled||!selectableCards.length" data-testid="source-clear" @click="setVisible(false)">{{ label('organizer.sourceBatchClear','清空') }}</v-btn>
      </div>
    </div>
    <div v-for="(item,index) in items" :key="item.id" v-show="inCategory(item)" class="metadata-source-row" :class="{ 'search-provider-row': search }" :data-source-id="item.id" :data-provider-id="search ? item.id : undefined" role="group" :aria-label="item.name">
      <div class="source-card-header">
        <div v-if="selectionReadOnly||fixedCapability" class="source-readonly-title"><v-icon :icon="fixedCapability?'mdi-text-box-search-outline':item.enabled?'mdi-check-circle':'mdi-circle-outline'" :color="item.enabled?'primary':undefined" size="20" aria-hidden="true"/><span>{{item.name}}</span></div>
        <v-checkbox v-else :model-value="item.enabled" @update:model-value="emit('enabled',item.id,!!$event)" :disabled="disabled || item.disabled" :label="item.name" :aria-label="item.selectionLabel || item.name" color="primary" hide-details density="compact" />
        <button v-if="items.length>1&&sortable!==false" type="button" class="source-drag-handle" :disabled="disabled||filtered" :aria-label="item.dragLabel || t('organizer.moveSource',{name:item.name})" :title="t('organizer.dragSourceHint')" @keydown.up.prevent="emit('move',item.id,index-1)" @keydown.down.prevent="emit('move',item.id,index+1)"><v-icon icon="mdi-drag-vertical" size="20" aria-hidden="true" /></button>
      </div>
      <p v-if="item.categoryLabel && availableCategories.length > 1" class="source-category-label text-caption" data-testid="source-card-category">{{item.categoryLabel}}</p>
      <p v-if="item.status" class="source-status text-caption" :class="item.warning ? 'text-warning' : 'text-medium-emphasis'">{{item.status}}</p>
      <div class="source-card-actions">
        <div class="source-move-buttons"><template v-if="items.length>1&&sortable!==false"><v-btn icon="mdi-chevron-left" size="28" variant="text" :aria-label="t('organizer.moveSourceUp',{name:item.name})" :disabled="disabled || filtered || index===0" @click="emit('move',item.id,index-1)" /><v-btn icon="mdi-chevron-right" size="28" variant="text" :aria-label="t('organizer.moveSourceDown',{name:item.name})" :disabled="disabled || filtered || index===items.length-1" @click="emit('move',item.id,index+1)" /></template></div>
        <slot name="actions" :item="item"><v-btn size="small" variant="text" prepend-icon="mdi-cog-outline" :disabled="disabled || item.configurationDisabled" :to="item.configureTo" :aria-label="search ? t('coverStyle.configurePlugin',{name:item.name}) : undefined" @click="!item.configureTo && emit('configure',item.id)">{{t('coverStyle.configure')}}</v-btn></slot>
      </div>
    </div>
    <slot />
  </div>
</template>

<style scoped>
.source-choices{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:12px}
.source-batch-bar{grid-column:1/-1;display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:10px;padding:8px 10px;border:1px solid rgb(var(--v-theme-border-color));border-radius:10px;background:rgb(var(--v-theme-surface))}
.source-category-tabs{display:flex;flex-wrap:wrap;gap:6px}
.source-category-tab{padding:4px 10px;border-radius:14px;border:1px solid rgb(var(--v-theme-border-color));background:transparent;color:rgb(var(--v-theme-on-surface-variant));font-size:12px;cursor:pointer}
.source-category-tab.active{border-color:rgb(var(--v-theme-primary));color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.08)}
.source-category-tab:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px}
.source-batch-actions{display:flex;flex-wrap:wrap;align-items:center;gap:4px}
.source-batch-scope,.source-selected-count{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-right:4px}
.metadata-source-row{display:flex;flex-direction:column;gap:8px;border:1px solid rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-surface-variant));border-radius:10px;padding:12px;min-width:0}
.source-card-header{display:grid;grid-template-columns:minmax(0,1fr) 28px;gap:8px;align-items:center}
.source-readonly-title{display:flex;align-items:center;gap:8px;min-height:40px;padding-left:8px;font-size:14px;overflow-wrap:anywhere}
.source-card-actions{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-top:auto}
.source-category-label{margin:0 0 0 10px;color:rgb(var(--v-theme-on-surface-variant))}
.metadata-source-row :deep(.v-label){white-space:normal;overflow-wrap:anywhere;opacity:1}
.source-status{margin:0 0 0 10px}.source-move-buttons{display:flex;gap:4px}
.source-drag-handle{display:flex;align-items:center;justify-content:center;width:28px;height:28px;color:rgb(var(--v-theme-on-surface-variant));cursor:grab;touch-action:none;border-radius:4px}
.source-drag-handle:active{cursor:grabbing}.source-drag-handle:disabled{cursor:default}.source-drag-handle:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px}
.source-sortable-placeholder{opacity:.3;border:1px dashed rgb(var(--v-theme-primary))}.source-sortable-chosen{border-color:rgb(var(--v-theme-primary))}
.source-sortable-floating{opacity:1!important;box-shadow:0 12px 28px rgba(var(--v-theme-on-background),.2);pointer-events:none;cursor:grabbing;z-index:3000}
</style>
