<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

const { t } = useI18n()

const props = defineProps<{
  loading?: boolean
}>()

const emit = defineEmits<{
  confirm: [deleteAsset: boolean, deleteSource: boolean]
}>()

const dialog = defineModel<boolean>({ default: false })
const deleteAssetOpt = ref(false)
const deleteSourceOpt = ref(false)
watch(dialog, opened => {
  if (opened) { deleteAssetOpt.value = false; deleteSourceOpt.value = false }
})

function doDelete() {
  emit('confirm', deleteAssetOpt.value, deleteSourceOpt.value)
}
</script>

<template>
  <v-dialog v-model="dialog" max-width="420">
    <v-card>
      <v-card-title>{{ t('dialog.confirmDelete') }}</v-card-title>
      <v-card-text>
        <p class="mb-4">{{ t('workshop.deleteTaskConfirmMessage') }}</p>
        <v-checkbox v-model="deleteAssetOpt" :label="t('workshop.deleteAssetOpt') " density="compact" hide-details class="mb-2" />
        <v-checkbox v-model="deleteSourceOpt" :label="t('workshop.deleteSourceOpt') " density="compact" hide-details />
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn variant="text" @click="dialog = false">{{ t('common.cancel') }}</v-btn>
        <v-btn color="error" :loading="loading" @click="doDelete">{{ t('dialog.confirmDelete') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>
