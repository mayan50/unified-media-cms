<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { useThemeStore, materials, accentPresets } from '@/stores/theme'
const theme = useThemeStore()
const { t } = useI18n()
</script>
<template>
  <v-menu :close-on-content-click="false" location="bottom end">
    <template #activator="{ props }">
      <v-btn v-bind="props" icon="mdi-palette-outline" size="small" variant="plain" class="theme-toggle-btn" :aria-label="t('theme.appearance')" />
    </template>
    <div class="theme-picker" data-testid="theme-picker">
      <h2>{{ t('theme.appearance') }}</h2>
      <div class="theme-modes" role="group" :aria-label="t('theme.brightness')">
        <button v-for="mode in (['light','dark'] as const)" :key="mode" :aria-pressed="theme.mode === mode" @click="theme.mode = mode">
          <v-icon :icon="mode === 'dark' ? 'mdi-weather-night' : 'mdi-white-balance-sunny'" size="15" />
          <span>{{ t(`theme.${mode}`) }}</span>
        </button>
      </div>

      <div class="theme-section-label">主题色</div>
      <div class="theme-accents" role="group" aria-label="主题色">
        <button
          v-for="preset in accentPresets"
          :key="preset.id"
          type="button"
          class="accent-pill"
          :class="{ 'is-active': theme.accent === preset.id }"
          :aria-pressed="theme.accent === preset.id"
          :data-testid="`theme-accent-${preset.id}`"
          @click="theme.accent = preset.id"
        >
          <span class="accent-dot" :style="{ background: preset.swatch }" aria-hidden="true" />
          <span>{{ preset.label }}</span>
        </button>
      </div>

      <div class="theme-section-label">{{ t('theme.material') }}</div>
      <div class="theme-materials" role="group" :aria-label="t('theme.material')">
        <button v-for="material in materials" :key="material" :aria-pressed="theme.material === material" @click="theme.material = material">
          <span class="theme-swatch" :class="material" aria-hidden="true"><span></span></span>
          <span>{{ t(`theme.${material}`) }}</span>
          <span v-if="theme.material === material" class="theme-check" aria-hidden="true">✓</span>
        </button>
      </div>
    </div>
  </v-menu>
</template>
<style scoped>
.theme-picker{width:min(324px,calc(100vw - 32px));padding:18px 20px;background:rgb(var(--v-theme-surface));color:rgb(var(--v-theme-on-surface));border:1px solid rgb(var(--v-theme-border-color));border-radius:18px;box-shadow:var(--shadow-float)}
h2{font-family:var(--font-serif,serif);font-size:16px;margin:0 0 14px;font-weight:600}
.theme-section-label{font-size:11px;font-weight:600;letter-spacing:.06em;color:rgb(var(--v-theme-on-surface-variant));margin:14px 0 8px}
.theme-modes{display:flex;gap:4px;padding:4px;border-radius:12px;background:rgb(var(--v-theme-surface-variant))}
.theme-modes button{flex:1;display:inline-flex;align-items:center;justify-content:center;gap:6px;padding:7px 8px;border-radius:8px;font-size:13px;cursor:pointer;color:rgb(var(--v-theme-on-surface-variant));transition:all .15s}
.theme-modes button[aria-pressed=true]{background:rgb(var(--v-theme-surface));color:rgb(var(--v-theme-on-surface));box-shadow:var(--shadow-card);font-weight:600}
.theme-accents{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}
.accent-pill{display:inline-flex;align-items:center;gap:6px;padding:7px 9px;border-radius:10px;font-size:12px;border:1px solid rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-surface-variant));color:rgb(var(--v-theme-on-surface));cursor:pointer;transition:all .15s}
.accent-pill:hover{border-color:rgba(var(--v-theme-primary),.5)}
.accent-pill.is-active{border-color:rgb(var(--v-theme-primary));background:var(--accent-soft);font-weight:600}
.accent-dot{width:12px;height:12px;border-radius:50%;flex-shrink:0;box-shadow:0 0 0 2px rgba(255,255,255,.15)}
.theme-materials{display:grid;gap:6px}
.theme-materials button{display:flex;align-items:center;gap:12px;padding:8px 10px;border-radius:12px;text-align:left;font-size:13px;border:1px solid transparent;cursor:pointer;transition:all .15s}
.theme-materials button:hover{background:var(--accent-soft)}
.theme-materials button[aria-pressed=true]{border-color:var(--accent);background:var(--accent-soft);font-weight:500}
button:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.theme-check{margin-left:auto;color:var(--accent);font-weight:700}
.theme-swatch{width:46px;height:34px;border-radius:8px;background:rgb(var(--v-theme-surface-variant));display:grid;place-items:center;overflow:hidden;flex-shrink:0}
.theme-swatch>span{width:30px;height:20px;border-radius:4px;border:1px solid rgb(var(--v-theme-border-color));background:rgb(var(--v-theme-surface))}
.theme-swatch.frosted,.theme-swatch.liquid{background:linear-gradient(135deg,#6f8eaf,#a2c7c6 45%,#8b74b5)}
.theme-swatch.frosted>span{background:rgba(255,255,255,.55);backdrop-filter:blur(8px);border-color:#ffffff70}
.theme-swatch.liquid>span{background:linear-gradient(145deg,#ffffffa0,#ffffff18);border-color:#ffffff90;border-radius:8px;box-shadow:inset 1px 1px 2px #ffffffc0,0 2px 6px #182b4535}
</style>
