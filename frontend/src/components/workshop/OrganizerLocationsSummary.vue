<script setup lang="ts">
defineProps<{ inputLabel: string; outputLabel: string; inputName: string; outputName: string; inputPath: string; outputPath: string; action: string; actionLabel: string; emptyLabel: string; warning?: string }>()
</script>
<template>
  <div class="locations-summary">
    <div class="location-title"><h3>{{ actionLabel }}</h3><span class="action-badge">{{ action }}</span></div>
    <dl class="summary-choices">
      <div class="summary-choice"><dt>{{ inputLabel }}</dt><dd :title="`${inputName} · ${inputPath}`">{{ inputName || emptyLabel }}<span v-if="inputPath" class="location-path">{{ inputPath }}</span></dd></div>
      <div class="summary-choice"><dt>{{ outputLabel }}</dt><dd :title="`${outputName} · ${outputPath}`">{{ outputName || emptyLabel }}<span v-if="outputPath" class="location-path">{{ outputPath }}</span></dd></div>
    </dl>
    <p v-if="warning" class="location-warning">{{ warning }}</p>
  </div>
</template>
<style scoped>
.location-title { display:flex; gap:10px; align-items:center; margin-bottom:14px; } h3 { font-size:14px; margin:0; }
.action-badge { font-size:12px; padding:3px 10px; border-radius:6px; background:rgba(var(--v-theme-primary),.1); color:rgb(var(--v-theme-primary)); }
.summary-choices { display:grid; grid-template-columns:minmax(0,1fr) minmax(0,1fr); gap:12px; margin:0; }
.summary-choice { border:1px solid rgba(var(--v-border-color),.25); border-radius:10px; padding:14px 16px; min-width:0; }
dt { font-size:12px; color:rgba(var(--v-theme-on-surface),.55); margin-bottom:8px; }
dd { margin:0; min-width:0; font-size:13px; white-space:normal; overflow-wrap:anywhere; line-height:1.65; }
.location-path { display:block; margin-top:4px; }
.location-warning { font-size:12px; color:rgb(var(--v-theme-warning)); margin:12px 0 0; }
@media(max-width:650px) { .summary-choices { grid-template-columns:minmax(0,1fr); } }
</style>
