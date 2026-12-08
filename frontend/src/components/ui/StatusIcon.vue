<script setup lang="ts">
export type StatusIconState = 'ok' | 'warn' | 'fail' | 'run' | 'wait' | 'todo'

withDefaults(defineProps<{
  state: StatusIconState
  size?: number
}>(), {
  size: 16,
})
</script>

<template>
  <span class="ui-si" :class="`is-${state}`" :style="{ width: `${size}px`, height: `${size}px` }" aria-hidden="true">
    <!-- ok: subtle check -->
    <svg v-if="state === 'ok'" viewBox="0 0 24 24"><path d="M20 6 9 17l-5-5" /></svg>
    <!-- warn: triangle alert -->
    <svg v-else-if="state === 'warn'" viewBox="0 0 24 24"><path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z" /><line x1="12" y1="9" x2="12" y2="13" /><line x1="12" y1="17" x2="12.01" y2="17" /></svg>
    <!-- fail: crisp cross -->
    <svg v-else-if="state === 'fail'" viewBox="0 0 24 24"><line x1="18" y1="6" x2="6" y2="18" /><line x1="6" y1="6" x2="18" y2="18" /></svg>
    <!-- run: animated spinner arc -->
    <svg v-else-if="state === 'run'" class="ui-si-spin" viewBox="0 0 24 24"><path d="M21 12a9 9 0 1 1-6.22-8.56" /></svg>
    <!-- wait: circle alert -->
    <svg v-else-if="state === 'wait'" viewBox="0 0 24 24"><circle cx="12" cy="12" r="9" /><line x1="12" y1="8" x2="12" y2="12" /><line x1="12" y1="16" x2="12.01" y2="16" /></svg>
    <!-- todo: muted dashed circle -->
    <svg v-else viewBox="0 0 24 24"><circle cx="12" cy="12" r="8" stroke-dasharray="3 3" /></svg>
  </span>
</template>

<style scoped>
.ui-si {
  display: inline-grid;
  place-items: center;
  flex: none;
}
.ui-si svg {
  width: 100%;
  height: 100%;
  fill: none;
  stroke: currentColor;
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.ui-si.is-ok { color: rgb(var(--v-theme-success)); }
.ui-si.is-warn { color: rgb(var(--v-theme-warning)); }
.ui-si.is-fail { color: rgb(var(--v-theme-error)); }
.ui-si.is-run { color: rgb(var(--v-theme-primary)); }
.ui-si.is-wait { color: rgb(var(--v-theme-warning)); }
.ui-si.is-todo { color: rgba(var(--v-theme-on-surface), 0.34); }
.ui-si-spin { animation: ui-si-rotate 1s linear infinite; }
@keyframes ui-si-rotate { to { transform: rotate(360deg); } }
@media (prefers-reduced-motion: reduce) { .ui-si-spin { animation: none; } }
</style>
