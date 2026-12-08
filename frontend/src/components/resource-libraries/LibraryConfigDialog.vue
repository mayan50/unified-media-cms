<template>
  <v-dialog :model-value="modelValue" max-width="720" scrollable no-click-animation
            @update:model-value="v => !v && emit('update:modelValue', false)">
    <v-card class="rl-config-card" data-testid="rl-create-dialog">
      <v-card-title class="text-h6 px-5 pt-4">
        {{ existing ? t('resourceLibraries.dialogEditTitle') : t('resourceLibraries.dialogCreateTitle') }}
      </v-card-title>
      <v-card-text class="px-5">
        <v-alert v-if="formError" type="error" density="compact" class="mb-3" closable
                 data-testid="rl-form-error" @click:close="formError = ''">{{ formError }}</v-alert>
        <v-alert v-if="!localNodeId" type="warning" density="compact" class="mb-3" data-testid="rl-no-local-node">
          {{ t('resourceLibraries.noLocalNode') }}
        </v-alert>

        <!-- 一、基本信息：名称＋媒体类型（新建后两者固定） -->
        <section class="rl-form-section" data-testid="rl-section-basic">
          <v-text-field v-model="form.name" :label="t('resourceLibraries.name')" density="comfortable"
                        :disabled="isEdit" :error-messages="nameError" data-testid="rl-form-name" hide-details="auto" />
          <v-label class="d-block mb-1 mt-3">{{ t('resourceLibraries.mediaTypes') }}</v-label>
          <!-- 紧凑多选标签：勾选态用 ✓ 标记；保留多选语义、键盘可操作（原生按钮）、既有校验 -->
          <div class="rl-type-chips" role="group" :aria-label="t('resourceLibraries.mediaTypes')">
            <button v-for="ty in ['ALL', ...MEDIA_TYPE_VALUES]" :key="ty" type="button"
                    class="rl-type-chip" :class="{ active: form.allowedMediaTypes.includes(ty) }"
                    :aria-pressed="form.allowedMediaTypes.includes(ty)"
                    :disabled="isEdit" data-testid="rl-form-type"
                    @click="toggleType(ty)">
              <v-icon size="14" :icon="form.allowedMediaTypes.includes(ty) ? 'mdi-check' : 'mdi-plus'" />
              {{ ty === 'ALL' ? t('resourceLibraries.allTypes') : mediaTypeLabel(t, ty) }}
            </button>
          </div>
          <p v-if="mediaError" class="text-error text-caption mt-1" data-testid="rl-media-error">{{ mediaError }}</p>
          <p v-if="isEdit" class="text-caption text-medium-emphasis mt-2">
            <v-icon icon="mdi-lock-outline" size="13" class="mr-1" />{{ t('resourceLibraries.fixedAfterCreate') }}
          </p>
        </section>

        <!-- 二、资源库目录：正文和保留原件的位置，由用户决定 -->
        <section class="rl-form-section">
          <h2 class="rl-section-title">{{ t('resourceLibraries.contentRootTitle') }}</h2>
          <p class="text-caption text-medium-emphasis mb-3">{{ t('resourceLibraries.contentRootHint') }}</p>
          <StoragePathSelector v-model="contentSelection" selectable-type="directory" :output="false"
                               :placeholder="t('organizer.directory')" :disabled="isEdit"
                               :display-label="isEdit ? contentReadableLabel : undefined"
                               data-testid="rl-content-root" />
          <p v-if="contentError" class="text-error text-caption mt-1">{{ contentError }}</p>
        </section>

        <!-- 三、正式资料位置（可选） -->
        <section v-if="isEdit" class="rl-form-section" data-testid="rl-section-formal">
          <div class="rl-advanced-head">
            <v-icon size="18" icon="mdi-database-lock-outline" />
            <span class="rl-advanced-title">{{ t('resourceLibraries.formalSectionTitle') }}</span>
            <v-chip size="x-small" variant="tonal" :color="explicitFormal ? 'primary' : 'default'"
                    data-testid="rl-formal-state">
              {{ explicitFormal ? t('resourceLibraries.formalStateExplicit') : t('resourceLibraries.formalStateDefault') }}
            </v-chip>
          </div>
          <p v-if="formalError" class="text-error text-caption mt-2" data-testid="rl-formal-error">{{ formalError }}</p>
          <!-- 已有独立正式位置的库：只能更换，不能在这里退回系统默认（后端切换接口要求显式位置） -->
          <v-switch v-model="explicitFormal" density="compact" color="primary" hide-details class="mt-2 mb-1"
                    :label="t('resourceLibraries.formalExplicitLabel')"
                    :disabled="formalSwitchLocked" data-testid="rl-formal-explicit-switch" />
          <p v-if="formalSwitchLocked" class="text-caption text-medium-emphasis mb-2" data-testid="rl-formal-locked-hint">
            <v-icon icon="mdi-information-outline" size="13" class="mr-1" />{{ t('resourceLibraries.formalLockedHint') }}
          </p>
          <div v-if="explicitFormal" data-testid="rl-formal-wrap">
            <div v-if="!showFormalSelector" class="rl-loc-summary" data-testid="rl-formal-summary">
              <v-icon icon="mdi-database-outline" size="18" />
              <span class="rl-loc-path" :title="formalSelection.path">
                {{ formalReadableLabel || t('resourceLibraries.errFormalExplicitRequired') }}
              </span>
              <v-btn v-if="formalSelection.path" icon="mdi-content-copy" size="x-small" variant="text"
                     :aria-label="t('resourceLibraries.copyPath')" data-testid="rl-formal-copy"
                     @click="copyPath(formalSelection.path)" />
              <v-btn variant="text" size="small" density="comfortable"
                     data-testid="rl-formal-change" @click="showFormalSelector = true">
                {{ t('resourceLibraries.locChangeDir') }}
              </v-btn>
            </div>
            <template v-else>
              <StoragePathSelector v-model="formalSelection" selectable-type="directory" output
                                   :label="t('resourceLibraries.formalDirLabel')" />
              <div class="d-flex align-center flex-wrap ga-2 mt-1">
                <span class="text-caption text-medium-emphasis">{{ t('resourceLibraries.formalDirCacheHint') }}</span>
                <v-spacer />
                <v-btn v-if="formalSelection.path" variant="text" size="small" density="comfortable"
                       data-testid="rl-formal-collapse" @click="showFormalSelector = false">
                  {{ t('resourceLibraries.locDone') }}
                </v-btn>
              </div>
            </template>
            <p v-if="isEdit && formalChanged" class="text-caption text-medium-emphasis mt-1"
               data-testid="rl-formal-change-hint">
              <v-icon icon="mdi-information-outline" size="13" class="mr-1" />{{ t('resourceLibraries.formalChangeHint') }}
            </p>
          </div>
          <p v-else class="text-caption text-medium-emphasis" data-testid="rl-formal-default-hint">
            <v-icon icon="mdi-shield-check-outline" size="13" class="mr-1" />{{ t('resourceLibraries.formalDefaultValue') }}
          </p>
        </section>
      </v-card-text>
      <v-card-actions class="px-5 pb-4">
        <v-spacer />
        <v-btn variant="text" @click="emit('update:modelValue', false)">{{ t('common.cancel') }}</v-btn>
        <v-btn color="primary" variant="flat" :loading="saving" :disabled="!localNodeId"
               data-testid="rl-form-submit" @click="submit">
          {{ isEdit ? t('resourceLibraries.submitSave') : t('resourceLibraries.submitCreate') }}
        </v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import StoragePathSelector, { type StoragePathValue } from '../StoragePathSelector.vue'
import { useToast } from '../../composables/useToast'
import { extractApiError } from '../../utils/apiError'
import type { StorageNode } from '../../api/types'
import {
  createLibrary, updateFormalLocation,
  type MediaLibrary,
} from '../../api/resourceLibraries'
import { MEDIA_TYPE_VALUES, mediaTypeLabel } from '../../utils/rlLabels'
import { readableCloudDirectory, useDirectoryDisplayPath } from '../../utils/directoryDisplay'
import { isCloudStorageNode } from '../../utils/storageNodes'

const props = defineProps<{
  modelValue: boolean
  existing: MediaLibrary | null
  nodes: StorageNode[]
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: [library: MediaLibrary]
}>()

const { t, locale } = useI18n()
function directoryNameUnavailable(): string {
  const key = 'resourceLibraries.directoryNameUnavailable'
  const value = t(key)
  return value === key ? (locale.value === 'en' ? 'Directory name unavailable' : '目录名称暂不可用') : value
}
const { toast } = useToast()

const isEdit = computed(() => props.existing !== null)
const localNodeId = computed(() =>
  props.nodes.find(n => n.providerType === 'LOCAL' && !n.isReadonly && !n.isMaintaining)?.id ?? '')

const form = ref({
  name: '',
  allowedMediaTypes: ['ALL'] as string[],
})
const contentSelection = ref<StoragePathValue>({storage_node_id:'', path:''})
const contentError = ref('')
const formalSelection = ref<StoragePathValue>({ storage_node_id: '', path: '' })
/** 是否另行指定正式资料位置；默认关闭=系统安排持久位置，普通建库不需要关心缓存或资料目录。 */
const explicitFormal = ref(false)
const saving = ref(false)
const nameError = ref('')
const mediaError = ref('')
const formalError = ref('')
const formError = ref('')
const showFormalSelector = ref(false)

/** 已有独立正式位置的旧库保留使用；切换接口要求显式位置，因此这里不能把它退回默认。 */
const formalSwitchLocked = computed(() =>
  isEdit.value && !!props.existing?.formalMetadataNodeId)

const formalChanged = computed(() => {
  if (!isEdit.value) return false
  const oldNode = props.existing?.formalMetadataNodeId ?? ''
  const oldRoot = props.existing?.formalMetadataRoot ?? ''
  // 路径按原值比较：尾随空格属于路径本身，截断后比较会误判“未改动”。
  return formalSelection.value.storage_node_id !== oldNode
    || formalSelection.value.path !== oldRoot
})

/** 网盘（115/夸克等）的 canonical 路径是平台文件 ID 串：编辑回显换成浏览接口解析的可读名称链，
 *  保存值仍是原始 ID 路径；LOCAL/WEBDAV 路径本身就是名称，不解析。 */
const isCloudNode = (nodeId: string) => isCloudStorageNode(props.nodes.find(n => n.id === nodeId))
const contentDisplayLabel = useDirectoryDisplayPath(
  () => (isEdit.value ? props.existing?.contentStorageNodeId ?? '' : ''),
  () => (isEdit.value ? props.existing?.contentRoot ?? '' : ''),
  () => isEdit.value && isCloudNode(props.existing?.contentStorageNodeId ?? ''),
)
const contentReadableLabel = computed(() => {
  if (!isEdit.value) return undefined
  const nodeId = props.existing?.contentStorageNodeId ?? ''
  const rawPath = props.existing?.contentRoot ?? ''
  if (!isCloudNode(nodeId)) return rawPath || undefined
  const readable = readableCloudDirectory(rawPath, props.existing?.contentDisplayPath, contentDisplayLabel.value)
  if (readable) return readable
  const nodeName = props.nodes.find(n => n.id === nodeId)?.name
  return nodeName ? `${nodeName} · ${directoryNameUnavailable()}` : directoryNameUnavailable()
})
const formalDisplayLabel = useDirectoryDisplayPath(
  () => formalSelection.value.storage_node_id,
  () => (explicitFormal.value ? formalSelection.value.path : ''),
  () => isCloudNode(formalSelection.value.storage_node_id),
)
const formalReadableLabel = computed(() => {
  const rawPath = formalSelection.value.path
  if (!rawPath) return ''
  const nodeId = formalSelection.value.storage_node_id
  if (!isCloudNode(nodeId)) return rawPath
  const readable = readableCloudDirectory(rawPath, formalDisplayLabel.value)
  if (readable) return readable
  const nodeName = props.nodes.find(n => n.id === nodeId)?.name
  return nodeName ? `${nodeName} · ${directoryNameUnavailable()}` : directoryNameUnavailable()
})

watch(() => props.modelValue, open => {
  if (!open) return
  formError.value = ''
  nameError.value = ''
  mediaError.value = ''
  formalError.value = ''
  contentError.value = ''
  showFormalSelector.value = false
  contentSelection.value = {storage_node_id:props.existing?.contentStorageNodeId ?? '',path:props.existing?.contentRoot ?? ''}
  if (props.existing) {
    form.value = {
      name: props.existing.name,
      allowedMediaTypes: props.existing.allowedMediaTypes.length ? [...props.existing.allowedMediaTypes] : ['ALL'],
    }
    if (props.existing.formalMetadataNodeId && props.existing.formalMetadataRoot) {
      formalSelection.value = {
        storage_node_id: props.existing.formalMetadataNodeId,
        path: props.existing.formalMetadataRoot,
      }
      explicitFormal.value = true
    } else {
      formalSelection.value = { storage_node_id: '', path: '' }
      explicitFormal.value = false
    }
  } else {
    form.value = { name: '', allowedMediaTypes: ['ALL'] }
    formalSelection.value = { storage_node_id: '', path: '' }
    explicitFormal.value = false
  }
})

watch(explicitFormal, on => {
  formalError.value = ''
  // 打开“另行指定”时直接展开选择器；已有位置的库先给摘要，避免强制重选。
  if (on && !formalSelection.value.path) showFormalSelector.value = true
  if (!on) showFormalSelector.value = false
})

function toggleType(ty: string) {
  if (ty === 'ALL') { form.value.allowedMediaTypes = ['ALL']; mediaError.value = ''; return }
  const set = new Set(form.value.allowedMediaTypes.filter(value => value !== 'ALL'))
  if (set.has(ty)) set.delete(ty); else set.add(ty)
  form.value.allowedMediaTypes = [...set]
  mediaError.value = ''
}

async function copyPath(path: string) {
  try {
    await navigator.clipboard.writeText(path)
    toast.info(t('resourceLibraries.copied'))
  } catch {
    toast.warning(extractApiError(new Error('clipboard'), t('toast.operationFailed')).message)
  }
}

function validate(): boolean {
  nameError.value = ''
  mediaError.value = ''
  formalError.value = ''
  let ok = true
  if (!isEdit.value && (!contentSelection.value.storage_node_id || !contentSelection.value.path.trim())) {
    contentError.value = t('resourceLibraries.contentRootRequired'); ok = false
  }
  if (!isEdit.value && !form.value.name.trim()) {
    nameError.value = t('resourceLibraries.errNameRequired')
    ok = false
  }
  if (!isEdit.value && form.value.allowedMediaTypes.length === 0) {
    mediaError.value = t('resourceLibraries.errMediaTypeRequired')
    ok = false
  }
  if (explicitFormal.value && (!formalSelection.value.storage_node_id || !formalSelection.value.path.trim())) {
    formalError.value = t('resourceLibraries.errFormalExplicitRequired')
    ok = false
  }
  return ok
}

/** 后端中文错误尽量定位到对应字段，同时保留完整原文在顶部告警。 */
function mapBackendError(message: string) {
  formError.value = message
  if (message.includes('名称')) nameError.value = message
  if (message.includes('正式') || message.includes('隔离') || message.includes('重叠')
      || message.includes('包含') || message.includes('不可写') || message.includes('存储节点不存在')) {
    formalError.value = message
  }
}

function isConfigUnchanged(): boolean {
  if (!props.existing) return false
  const oldNode = props.existing.formalMetadataNodeId ?? ''
  const oldRoot = props.existing.formalMetadataRoot ?? ''
  if (!explicitFormal.value) return oldNode === '' && oldRoot === ''
  return formalSelection.value.storage_node_id === oldNode && formalSelection.value.path === oldRoot
}

async function submit() {
  formError.value = ''
  if (!validate()) return
  saving.value = true
  try {
    if (isEdit.value && props.existing) {
      if (isConfigUnchanged()) {
        toast.info(t('resourceLibraries.configUnchanged'))
        emit('update:modelValue', false)
        return
      }
      // 更改正式资料位置只影响后续写入：既有资料继续在原位置读取，不复制历史清单/封面，不删旧目录。
      const { data } = await updateFormalLocation(props.existing.id, {
        formalMetadataNodeId: formalSelection.value.storage_node_id,
        formalMetadataRoot: formalSelection.value.path,
      })
      toast.success(t('resourceLibraries.configSaved'))
      emit('saved', data)
      emit('update:modelValue', false)
      return
    }
    const { data } = await createLibrary({
      name: form.value.name.trim(),
      allowedMediaTypes: form.value.allowedMediaTypes.includes('ALL') ? [] : form.value.allowedMediaTypes,
      // 不提交资料策略、本地资料目录与正式资料位置：正式位置由系统安排默认持久目录，
      // 新建界面已撤下该区块（explicitFormal 在新建恒为 false），确有需要建库后在编辑里指定。
      contentStorageNodeId: contentSelection.value.storage_node_id,
      contentRoot: contentSelection.value.path,
    })
    toast.success(t('resourceLibraries.createSuccess'))
    emit('saved', data)
    emit('update:modelValue', false)
  } catch (e) {
    mapBackendError(extractApiError(e, t('toast.operationFailed')).message)
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.rl-form-section { padding: 14px 0; border-top: 1px solid rgb(var(--v-border-color)); }
.rl-form-section:first-of-type { border-top: 0; padding-top: 4px; }
.rl-section-title { font-size: .82rem; font-weight: 700; letter-spacing: .4px; margin: 0 0 12px;
  color: rgb(var(--v-theme-on-surface-variant)); text-transform: uppercase; }
/* 媒体类型紧凑标签：与名称、资源库目录区留白一致；选中态主题色＋✓，未选中为描边＋＋ */
.rl-type-chips { display: flex; flex-wrap: wrap; gap: 8px; }
.rl-type-chip { display: inline-flex; align-items: center; gap: 4px; font: inherit;
  border: 1px solid rgb(var(--v-border-color)); background: rgb(var(--v-theme-surface));
  color: rgb(var(--v-theme-on-surface)); border-radius: 18px; padding: 5px 12px; font-size: .84rem;
  cursor: pointer; transition: border-color .15s, background .15s; }
.rl-type-chip:hover:not(:disabled) { border-color: rgb(var(--v-theme-primary)); }
.rl-type-chip.active { border-color: rgb(var(--v-theme-primary));
  background: rgba(var(--v-theme-primary), .1); color: rgb(var(--v-theme-primary)); font-weight: 600; }
.rl-type-chip:disabled { opacity: .6; cursor: not-allowed; }
/* 正式资料位置区头：静态标题行（折叠已撤下），不做点击目标 */
.rl-advanced-head { display: flex; align-items: center; gap: 8px; width: 100%; padding: 0; }
.rl-advanced-title { font-size: .82rem; font-weight: 700; letter-spacing: .4px;
  color: rgb(var(--v-theme-on-surface-variant)); text-transform: uppercase; }
/* 位置摘要行：单行省略＋title 提示完整路径＋复制／更改入口 */
.rl-loc-summary { display: flex; align-items: center; gap: 6px; min-width: 0;
  border: 1px solid rgb(var(--v-border-color)); border-radius: 8px; padding: 8px 10px; }
.rl-loc-path { flex: 1; min-width: 0; font-size: .82rem; white-space: nowrap;
  overflow: hidden; text-overflow: ellipsis; color: rgb(var(--v-theme-on-surface)); }
</style>
