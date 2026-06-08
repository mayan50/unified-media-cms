<template>
  <v-dialog v-model="visible" max-width="520">
    <v-card>
      <v-card-title class="d-flex align-center">
        <span>{{ title }}</span>
        <v-chip size="small" color="primary" variant="tonal" class="ml-2">{{ roleLabel }}</v-chip>
        <v-spacer />
        <v-btn icon="mdi-close" variant="text" density="compact" @click="close" />
      </v-card-title>

      <v-card-text>
        <!-- 已有附件：多个封面位置 -->
        <div class="slot-grid">
          <div v-for="slot in slots" :key="slot.id || slot.key"
               class="slot-card"
               :class="{ primary: slot.isPrimary, empty: !slot.hasImage }"
               @click="slot.hasImage ? null : triggerUpload(slot)">
            <!-- 有图片 -->
            <template v-if="slot.hasImage">
              <div class="slot-preview">
                <img :src="slot.proxyUrl!" :alt="slot.fileName"
                     referrerpolicy="no-referrer" @error="slot.imageFailed = true" />
                <div v-if="slot.isPrimary" class="primary-badge">主</div>
              </div>
              <div class="slot-footer">
                <div class="slot-name">{{ slot.fileName }}</div>
                <div class="slot-size">{{ formatSize(slot.fileSize) }}</div>
                <div class="slot-btns">
                  <v-btn v-if="!slot.isPrimary" size="x-small" variant="tonal" color="primary"
                          @click.stop="handleSetPrimary(slot)">设为主</v-btn>
                  <v-btn size="x-small" variant="tonal" color="error"
                          @click.stop="handleDelete(slot)">删除</v-btn>
                </div>
              </div>
            </template>

            <!-- 无图片：空位 -->
            <template v-else>
              <div class="slot-empty">
                <v-icon icon="mdi-plus" size="32" color="grey" />
                <span>上传{{ roleLabel }}</span>
              </div>
            </template>
          </div>

          <!-- "添加更多"空位 -->
          <div class="slot-card empty add-more" @click="triggerUpload(null)">
            <div class="slot-empty">
              <v-icon icon="mdi-plus-circle-outline" size="28" color="primary" />
              <span>添加更多</span>
            </div>
          </div>
        </div>
      </v-card-text>

      <!-- 隐藏的上传 input -->
      <input ref="fileInput" type="file" accept="image/*" style="display:none"
             @change="onFileSelected" />
    </v-card>
  </v-dialog>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { uploadAttachment, setAttachmentPrimary, deleteAttachment } from '@/api/modules'
import type { AssetAttachmentDTO } from '@/api/types'

const props = defineProps<{
  modelValue: boolean
  assetId: string
  role: string            // COVER, BACKDROP 等
  attachments: AssetAttachmentDTO[]
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'uploaded', attachment: AssetAttachmentDTO): void
  (e: 'deleted', attachmentId: string): void
  (e: 'primary-changed', attachmentId: string): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

const fileInput = ref<HTMLInputElement | null>(null)
const uploadingSlot = ref<string | null>(null)

const roleLabels: Record<string, string> = {
  COVER: '封面', BACKDROP: '背景图', THUMBNAIL: '缩略图',
  SUBTITLE: '字幕', ATTACHMENT: '附件'
}
const roleLabel = computed(() => roleLabels[props.role] || props.role)
const title = computed(() => `${roleLabel.value}管理`)

interface SlotItem {
  id: string
  key: string
  fileName: string
  fileSize: number | null
  proxyUrl: string | null
  isPrimary: boolean
  hasImage: boolean
  imageFailed: boolean
}

const slots = computed<SlotItem[]>(() => {
  return props.attachments
    .filter(a => a.attachmentRole === props.role)
    .map(a => ({
      id: a.id,
      key: a.id,
      fileName: a.fileName,
      fileSize: a.fileSize,
      proxyUrl: a.proxyUrl,
      isPrimary: a.isPrimary,
      hasImage: !!a.proxyUrl,
      imageFailed: false
    }))
})

function close() { visible.value = false }

function triggerUpload(slot: SlotItem | null) {
  fileInput.value?.click()
}

async function onFileSelected(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  if (!file) return
  ;(e.target as HTMLInputElement).value = ''

  try {
    const res = await uploadAttachment(props.assetId, file, props.role)
    emit('uploaded', res.data)
  } catch (e2: any) {
    alert('上传失败: ' + (e2?.response?.data?.message || e2.message))
  }
}

async function handleSetPrimary(slot: SlotItem) {
  try {
    await setAttachmentPrimary(slot.id)
    emit('primary-changed', slot.id)
  } catch (e: any) {
    alert('设置失败: ' + (e?.response?.data?.message || e.message))
  }
}

async function handleDelete(slot: SlotItem) {
  if (!confirm(`确定删除 "${slot.fileName}" 吗？`)) return
  try {
    await deleteAttachment(slot.id)
    emit('deleted', slot.id)
  } catch (e: any) {
    alert('删除失败: ' + (e?.response?.data?.message || e.message))
  }
}

function formatSize(bytes: number | null) {
  if (!bytes) return ''
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB'
}
</script>

<style scoped>
.slot-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(140px, 1fr));
  gap: 12px;
  padding: 4px 0;
}

.slot-card {
  border: 2px solid rgb(var(--v-theme-surface-variant));
  border-radius: 10px;
  overflow: hidden;
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s;
  position: relative;
}
.slot-card:hover { box-shadow: 0 2px 8px rgba(0,0,0,0.08); }
.slot-card.primary { border-color: rgb(var(--v-theme-primary)); }
.slot-card.empty { border-style: dashed; }

.slot-preview {
  width: 100%;
  height: 140px;
  position: relative;
  overflow: hidden;
  background: rgb(var(--v-theme-surface-variant));
}
.slot-preview img { width: 100%; height: 100%; object-fit: cover; }
.primary-badge {
  position: absolute; top: 4px; left: 4px;
  background: rgb(var(--v-theme-primary)); color: #fff;
  padding: 1px 6px; border-radius: 4px;
  font-size: 10px; font-weight: 600;
}

.slot-footer {
  padding: 6px 8px;
  background: rgb(var(--v-theme-surface));
}
.slot-name {
  font-size: 11px; font-weight: 500;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.slot-size { font-size: 10px; color: rgb(var(--v-theme-on-surface-variant)); }
.slot-btns { display: flex; gap: 4px; margin-top: 4px; }

.slot-empty {
  width: 100%; height: 170px;
  display: flex; flex-direction: column;
  align-items: center; justify-content: center;
  gap: 6px;
  font-size: 12px; color: rgb(var(--v-theme-on-surface-variant));
}

.add-more { border-color: rgb(var(--v-theme-primary)); border-style: dashed; }
.add-more .slot-empty { color: rgb(var(--v-theme-primary)); }
</style>
