<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { ArchiveFilePreview } from '../../api/endpoints'

defineProps<{ preview: ArchiveFilePreview }>()
const { t } = useI18n()
</script>

<template>
  <div class="archive-preview-line">
    <div v-if="preview.relativePath" :title="preview.relativePath" class="archive-preview-path">
      {{ t(preview.estimated ? 'batchArchive.estimatedPath' : 'batchArchive.targetPath') }} {{ preview.relativePath }}
    </div>
    <div class="archive-preview-status" :class="{'text-warning': preview.conflictCheckStatus === 'CONFLICT' || preview.sameBatchConflict}">
      {{ t(`batchArchive.status.${preview.conflictCheckStatus}`) }}
      <span v-if="preview.sameBatchConflict"> · {{ t('batchArchive.sameBatchConflict') }}</span>
    </div>
  </div>
</template>

<style scoped>
.archive-preview-line{color:rgb(var(--v-theme-on-surface-variant));font-size:12px;line-height:1.5;overflow-wrap:anywhere}
.archive-preview-status{font-size:11px}
</style>
