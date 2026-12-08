<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useDisplay } from 'vuetify'
import { useI18n } from 'vue-i18n'

/**
 * 「保存到」一级目标（2026-11-21 六续定案·方案 A / 八续入口反转）：只读结构化框＝唯一点击入口。
 * 桌面点字段弹 v-menu（可写库＋最近自定义＋底部「浏览全部目录…」）；
 * 移动端改用 Bottom Sheet 同内容大触控热区，底部同款入口滑入二级全屏抽屉。
 * 字段右侧不再放常驻「浏览」按钮——点字段即见全部选项，不猜点哪块。
 * 跨节点浏览、手输校验、新建文件夹全部在二级（OrganizerLocationPicker）里，这里只做一步直达。
 */
export interface SaveTargetPick {
  title: string
  subtitle: string
  icon: string
  /** library=资源库内容目录（点选即入库）；custom=最近自定义位置。 */
  kind: 'library' | 'custom'
  nodeId: string
  path: string
  displayPath: string
}
export interface SaveTargetSummary {
  title: string
  nodeName: string
  kind: 'library' | 'custom'
  displayPath: string
  icon: string
}
const props = defineProps<{ target: SaveTargetSummary | null; picks: SaveTargetPick[]; disabled?: boolean }>()
const emit = defineEmits<{ pick: [SaveTargetPick]; browse: [] }>()
const open = defineModel<boolean>('open', { default: false })
const { t } = useI18n()
const { width } = useDisplay()
const isMobile = computed(() => width.value < 600)
const root = ref<HTMLElement | null>(null)

const libraryPicks = computed(() => props.picks.filter(p => p.kind === 'library'))
const customPicks = computed(() => props.picks.filter(p => p.kind === 'custom'))
const isActive = (pick: SaveTargetPick) =>
  !!props.target && props.target.kind === pick.kind && props.target.displayPath === pick.displayPath
const chevron = ref(false)
watch(open, value => { chevron.value = value })

function choose(pick: SaveTargetPick) {
  open.value = false
  emit('pick', pick)
}
function openBrowse() {
  open.value = false
  emit('browse')
}
</script>

<template>
 <div ref="root" class="save-target" data-testid="organizer-save-target">
  <div class="save-target-row">
   <!-- 结构化目标框：点击只弹轻量快选，不放树/面包屑；空态显示占位。 -->
   <button type="button" class="target-field" :class="{ 'is-open': chevron }" :disabled="disabled"
           data-testid="organizer-target-field"
           @click="!disabled && (open = !open)">
    <span v-if="target" class="target-icon" :class="target.kind"><v-icon :icon="target.icon" size="18"/></span>
    <span v-else class="target-icon"><v-icon icon="mdi-folder-outline" size="18"/></span>
    <span v-if="target" class="target-main">
      <span class="target-title-row">
        <span class="target-title">{{ target.title }}</span>
        <span class="target-node-badge">{{ target.nodeName }}</span>
        <span class="target-kind-badge" :class="target.kind">{{ t(target.kind === 'library' ? 'organizer.libraryTarget' : 'organizer.customDirectory') }}</span>
      </span>
      <span class="target-path">{{ target.displayPath }}</span>
    </span>
    <span v-else class="target-placeholder">{{ t('organizer.noTargetPlaceholder') }}</span>
    <v-icon class="target-chevron" :class="{ rotated: chevron }" icon="mdi-chevron-down" size="18"/>
   </button>
  </div>

  <!-- 桌面一级：轻量 v-menu，只有快选与「浏览全部目录…」。 -->
  <v-menu v-if="!isMobile" v-model="open" :close-on-content-click="false" location="bottom start"
          :target="root ?? undefined" offset="6" max-width="460">
   <v-card class="quick-menu" data-testid="organizer-quick-menu">
    <div class="quick-scroll">
     <div class="quick-section-label">{{ t('organizer.writableLibraries') }}</div>
     <button v-for="pick in libraryPicks" :key="'l' + pick.nodeId + pick.path" type="button"
             class="quick-item" :class="{ active: isActive(pick) }" data-testid="organizer-quick-pick"
             @click="choose(pick)">
      <v-icon :icon="pick.icon" size="18"/>
      <span class="quick-text">
        <span class="quick-title">{{ pick.title }}</span>
        <span class="quick-sub">{{ pick.subtitle }}</span>
      </span>
      <v-icon v-if="isActive(pick)" icon="mdi-check" size="16" class="quick-check"/>
     </button>
     <template v-if="customPicks.length">
      <div class="quick-section-label quick-divider">{{ t('organizer.recentCustomLocations') }}</div>
      <button v-for="pick in customPicks" :key="'c' + pick.nodeId + pick.path" type="button"
              class="quick-item" :class="{ active: isActive(pick) }" data-testid="organizer-quick-pick"
              @click="choose(pick)">
       <v-icon :icon="pick.icon" size="18"/>
       <span class="quick-text">
         <span class="quick-title">{{ pick.title }}</span>
         <span class="quick-sub">{{ pick.subtitle }}</span>
       </span>
       <v-icon v-if="isActive(pick)" icon="mdi-check" size="16" class="quick-check"/>
      </button>
     </template>
    </div>
    <div class="quick-footer">
     <button type="button" class="quick-browse-all" data-testid="organizer-browse-all" @click="openBrowse">
      <v-icon icon="mdi-folder-open-outline" size="16"/>
      <span>{{ t('organizer.browseAll') }}</span>
     </button>
    </div>
   </v-card>
  </v-menu>

  <!-- 移动端一级：Bottom Sheet 快选（大触控热区），底部固定「浏览全部目录…」。 -->
  <v-bottom-sheet v-else v-model="open" :scrim="true" content-class="mobile-quick-sheet">
   <v-card class="quick-sheet" data-testid="organizer-quick-menu">
    <div class="sheet-grabber"></div>
    <div class="sheet-header">
     <span class="sheet-title">{{ t('organizer.selectSaveLocation') }}</span>
     <button type="button" class="sheet-close" @click="open = false">{{ t('common.cancel') }}</button>
    </div>
    <div class="quick-scroll">
     <div class="quick-section-label">{{ t('organizer.writableLibraries') }}<span class="quick-hint">{{ t('organizer.oneStepHint') }}</span></div>
     <button v-for="pick in libraryPicks" :key="'l' + pick.nodeId + pick.path" type="button"
             class="quick-item touch" :class="{ active: isActive(pick) }" data-testid="organizer-quick-pick"
             @click="choose(pick)">
      <v-icon :icon="pick.icon" size="18"/>
      <span class="quick-text">
        <span class="quick-title">{{ pick.title }}</span>
        <span class="quick-sub">{{ pick.subtitle }}</span>
      </span>
      <v-icon v-if="isActive(pick)" icon="mdi-check" size="16" class="quick-check"/>
     </button>
     <template v-if="customPicks.length">
      <div class="quick-section-label quick-divider">{{ t('organizer.recentCustomLocations') }}</div>
      <button v-for="pick in customPicks" :key="'c' + pick.nodeId + pick.path" type="button"
              class="quick-item touch" :class="{ active: isActive(pick) }" data-testid="organizer-quick-pick"
              @click="choose(pick)">
       <v-icon :icon="pick.icon" size="18"/>
       <span class="quick-text">
         <span class="quick-title">{{ pick.title }}</span>
         <span class="quick-sub">{{ pick.subtitle }}</span>
       </span>
       <v-icon v-if="isActive(pick)" icon="mdi-check" size="16" class="quick-check"/>
      </button>
     </template>
    </div>
    <div class="sheet-footer">
     <button type="button" class="sheet-browse-all" data-testid="organizer-browse-all" @click="openBrowse">
      <v-icon icon="mdi-folder-open-outline" size="16"/>
      <span>{{ t('organizer.browseAll') }}</span>
     </button>
    </div>
   </v-card>
  </v-bottom-sheet>
 </div>
</template>

<style scoped>
.save-target-row { display: flex; align-items: stretch; gap: 8px; }
.target-field { flex: 1; min-width: 0; display: flex; align-items: center; gap: 10px; padding: 9px 12px; border: 1px solid rgba(128,128,128,.32); border-radius: 10px; background: rgba(255,255,255,.03); cursor: pointer; text-align: left; transition: border-color .15s; }
.target-field:hover, .target-field.is-open { border-color: rgba(var(--v-theme-primary), .55); }
.target-icon { width: 34px; height: 34px; flex-shrink: 0; display: flex; align-items: center; justify-content: center; border-radius: 8px; border: 1px solid rgba(128,128,128,.3); background: rgba(128,128,128,.12); }
.target-icon.library { border-color: rgba(var(--v-theme-primary), .4); background: rgba(var(--v-theme-primary), .12); color: rgb(var(--v-theme-primary)); }
.target-main { min-width: 0; flex: 1; display: flex; flex-direction: column; gap: 2px; }
.target-title-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.target-title { font-size: 13px; font-weight: 600; max-width: 220px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.target-node-badge { font-size: 10px; padding: 1px 6px; border-radius: 4px; background: rgba(128,128,128,.18); flex-shrink: 0; }
.target-kind-badge { font-size: 10px; padding: 1px 6px; border-radius: 4px; flex-shrink: 0; }
.target-kind-badge.library { background: rgba(var(--v-theme-primary), .16); color: rgb(var(--v-theme-primary)); }
.target-kind-badge.custom { background: rgba(128,128,128,.2); }
.target-path { font-size: 11px; font-family: ui-monospace, monospace; opacity: .62; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.target-placeholder { flex: 1; font-size: 13px; opacity: .5; }
.target-chevron { flex-shrink: 0; opacity: .55; transition: transform .18s; }
.target-chevron.rotated { transform: rotate(180deg); }
.quick-menu { max-height: 420px; display: flex; flex-direction: column; }
.quick-scroll { overflow-y: auto; padding: 6px; }
.quick-section-label { display: flex; align-items: center; justify-content: space-between; padding: 6px 8px 4px; font-size: 11px; color: rgba(255,255,255,.45); }
.quick-divider { margin-top: 6px; border-top: 1px solid rgba(128,128,128,.2); padding-top: 10px; }
.quick-hint { font-size: 10px; opacity: .7; }
.quick-item { width: 100%; display: flex; align-items: center; gap: 10px; padding: 8px 10px; border: 1px solid transparent; border-radius: 8px; cursor: pointer; text-align: left; }
.quick-item:hover { background: rgba(128,128,128,.12); }
.quick-item.active { background: rgba(var(--v-theme-primary), .12); border-color: rgba(var(--v-theme-primary), .3); }
.quick-item.touch { padding: 12px 12px; border-radius: 12px; }
.quick-text { min-width: 0; flex: 1; display: flex; flex-direction: column; gap: 1px; }
.quick-title { font-size: 13px; font-weight: 500; }
.quick-sub { font-size: 11px; font-family: ui-monospace, monospace; opacity: .55; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.quick-check { color: rgb(var(--v-theme-primary)); flex-shrink: 0; }
.quick-footer { border-top: 1px solid rgba(128,128,128,.2); padding: 6px; }
.quick-browse-all { width: 100%; display: flex; align-items: center; gap: 8px; padding: 8px 10px; border-radius: 8px; color: rgb(var(--v-theme-primary)); font-size: 12px; cursor: pointer; }
.quick-browse-all:hover { background: rgba(var(--v-theme-primary), .12); }
.quick-browse-hint { margin-left: auto; font-size: 11px; opacity: .6; }
.quick-sheet { border-radius: 16px 16px 0 0; max-height: 74vh; display: flex; flex-direction: column; overflow: hidden; }
.sheet-grabber { width: 36px; height: 4px; border-radius: 99px; background: rgba(128,128,128,.45); margin: 10px auto 4px; }
.sheet-header { display: flex; align-items: center; justify-content: space-between; padding: 6px 16px 10px; border-bottom: 1px solid rgba(128,128,128,.2); }
.sheet-title { font-size: 14px; font-weight: 600; }
.sheet-close { font-size: 12px; opacity: .6; cursor: pointer; border: none; background: none; padding: 4px 8px; }
.sheet-footer { border-top: 1px solid rgba(128,128,128,.2); padding: 10px 12px; }
.sheet-browse-all { width: 100%; display: flex; align-items: center; justify-content: center; gap: 8px; padding: 12px; border-radius: 12px; background: rgba(var(--v-theme-primary), .14); border: 1px solid rgba(var(--v-theme-primary), .3); color: rgb(var(--v-theme-primary)); font-size: 13px; font-weight: 500; cursor: pointer; }
</style>
