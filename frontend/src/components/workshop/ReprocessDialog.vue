<script setup lang="ts">
import {computed, ref, watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {
  getReprocessOptions,
  getStorageNodes,
  reprocessRecord,
  type ReprocessOptions,
  type ReprocessRequestBody,
} from '@/api/endpoints'
import {listLibraries, type MediaLibrary} from '@/api/resourceLibraries'
import type {StorageNode} from '@/api/types'
import {extractApiError} from '@/utils/apiError'

/**
 * 重新处理入口：既有「重新处理」上的目标库选择 + 资料复用开关，外加可选的「纠正归档」。
 *
 * 默认行为不变：不改任何开关时按当前配置整份重跑，旧成果留在原处，仍由删除入口清理。
 * 勾选「纠正归档并清理旧成果」后＝识别错了书，把这次整理按正确的书名（必填）和作者（可选）
 * 重新归档到选定资源库；新归档核验并登记成功后，才清理这一版的旧成果，其他版本和独立来源保留。
 * 该模式与「复用上次资料」互斥：复用会把错误身份原样带过来。
 *
 * 目标库可写性口径与整理弹窗一致；复用走后端 selected-metadata 快照通道，不触发刮削/联网/AI。
 */
const props = defineProps<{ kind: 'task' | 'run'; recordId: string }>()
const opened = defineModel<boolean>({ default: false })
const emit = defineEmits<{
  submitted: [response: { jobId: string; runId: string; status: string; warnings: string[] }]
}>()
const { t } = useI18n()

// 弹窗实例在 v-dialog 下会被复用：关闭重开/切换记录必须换代，迟到响应不得写回新状态。
let generation = 0
const loading = ref(false)
const busy = ref(false)
const error = ref('')
// 加载失败与“已加载但没有可写库”是两种状态：前者必须禁用确认并提供重试，
// 后者仍允许按默认位置提交（兼容旧行为）。
const loadFailed = ref(false)
const libraries = ref<MediaLibrary[]>([])
const nodes = ref<StorageNode[]>([])
const options = ref<ReprocessOptions | null>(null)
const chosenLibraryId = ref<string | null>(null)
const reuse = ref(false)
/** 纠正归档模式：默认关闭，保持原有「重新处理」行为。 */
const correcting = ref(false)
const correctTitle = ref('')
const correctAuthor = ref('')
/**
 * 提交已被服务端受理、但派发失败：运行已经创建。
 * 此时不再允许「再点一次确认」（会再建一个运行），只提供查看这次运行的出口。
 */
const dispatchedRun = ref<{ jobId: string; runId: string } | null>(null)

const usableLibraries = computed(() => [...libraries.value]
  .sort((a, b) => a.displayOrder - b.displayOrder || a.id.localeCompare(b.id))
  .filter((l) => {
    if (!l.contentStorageNodeId || !l.contentRoot) return false
    const node = nodes.value.find((n) => n.id === l.contentStorageNodeId)
    return !!node && !node.isReadonly && !node.isMaintaining
  }))
const libraryChoices = computed(() => usableLibraries.value.map((l) => ({ title: l.name, value: l.id })))
const reuseAvailable = computed(() => options.value?.reuseAvailable ?? false)
const reuseReason = computed(() => options.value?.reuseReason ?? '')
// 后端未返回这两个字段时按「不可纠正」处理：不因为缺字段就放出会删旧成果的入口。
const replaceAvailable = computed(() => options.value?.replaceAvailable === true)
const replaceReason = computed(() => options.value?.replaceReason ?? '')
/** 纠正只对单个文件的记录开放；批次入口维持普通重新处理。 */
const canCorrect = computed(() => props.kind === 'task' && replaceAvailable.value)
/**
 * 没有可写目标库时不能纠正：纠错必须落到一个明确的资源库，
 * 不能像普通重处理那样退回系统默认位置（那会「纠正」到原处）。
 */
const noWritableLibrary = computed(() => !loading.value && !loadFailed.value && libraryChoices.value.length === 0)
const correctBlocked = computed(() => canCorrect.value && noWritableLibrary.value)
const correctBusy = computed(() => busy.value || loading.value || loadFailed.value)
/** 纠正要求填正确书名；空白不算填。 */
const correctTitleMissing = computed(() => correcting.value && !correctTitle.value.trim())

// 单一监听覆盖打开/重开与记录切换：父级可能在同一 tick 同时翻转 opened 与 recordId，
// 合并成一个多源 watcher 可合并为一次回调，避免重复加载；旧请求一律由 generation 防护作废。
watch([opened, () => props.kind, () => props.recordId], ([open]) => {
  if (open) void load()
})

// 将焦点落到标题，从其后的第一个控件开始 Tab。
const dialogStart = ref<HTMLElement | null>(null)
function focusDialog() {
  if (opened.value && !dialogStart.value?.closest('.v-card')?.contains(document.activeElement))
    dialogStart.value?.focus({ preventScroll: true })
}

async function load() {
  const gen = ++generation
  loading.value = true
  busy.value = false
  error.value = ''
  loadFailed.value = false
  reuse.value = false
  correcting.value = false
  correctTitle.value = ''
  correctAuthor.value = ''
  dispatchedRun.value = null
  chosenLibraryId.value = null
  options.value = null
  libraries.value = []
  nodes.value = []
  try {
    const [optionResult, libraryResult, nodeResult] = await Promise.all([
      getReprocessOptions(props.kind, props.recordId),
      listLibraries(),
      getStorageNodes(),
    ])
    if (gen !== generation || !opened.value) return
    options.value = optionResult.data
    libraries.value = libraryResult.data
    nodes.value = nodeResult.data
    chosenLibraryId.value = usableLibraries.value[0]?.id ?? null
  } catch (failure) {
    // 加载失败：保留错误信息并禁用确认，绝不退化成按默认位置重跑；用户通过重试重新 load()。
    if (gen === generation) {
      error.value = extractApiError(failure, t('common.failed')).message
      loadFailed.value = true
    }
  } finally {
    if (gen === generation) loading.value = false
  }
}

/** 书名必填提示：只在用户清空后提示，不在打开时先红一片。 */
const requiredRule = (value: string) => !!value?.trim() || t('reprocessDialog.correctTitleRequired')

function setCorrecting(value: boolean) {
  correcting.value = value
  // 与「复用上次资料」互斥：纠正要重新按正确身份识别，复用会把错误身份带过来。
  if (value) reuse.value = false
}

function setReuse(value: boolean) {
  reuse.value = value
  if (value) correcting.value = false
}

async function confirm() {
  // 加载中或加载失败时确认必须保持禁用；双击由 busy 兜底，任何状态下都不产生第二个请求。
  if (busy.value || loading.value || loadFailed.value) return
  // 运行已创建但派发失败：不再重复提交，避免又建一个运行。
  if (dispatchedRun.value) return
  // 纠正要求正确书名与可写目标库；缺一项都不提交，原因留在原地，已填内容不清空。
  if (correcting.value && (correctTitleMissing.value || correctBlocked.value)) return
  const gen = generation
  busy.value = true
  error.value = ''
  try {
    const library = usableLibraries.value.find((l) => l.id === chosenLibraryId.value)
    const body: ReprocessRequestBody = {}
    if (library?.contentStorageNodeId && library.contentRoot) {
      body.output = { storageNodeId: library.contentStorageNodeId, path: library.contentRoot }
    }
    if (correcting.value) {
      // 纠正不走复用；书名必填、作者可选，空作者不提交空串。
      body.replacePreviousResult = true
      const author = correctAuthor.value.trim()
      body.identity = author
        ? { title: correctTitle.value.trim(), author }
        : { title: correctTitle.value.trim() }
    } else if (reuseAvailable.value && reuse.value) {
      // 显式勾选才复用；未勾选时按当前配置重新识别，绝不静默复用旧资料。
      body.reuseMetadata = true
    }
    const { data } = await reprocessRecord(props.kind, props.recordId, body)
    if (gen !== generation) return
    emit('submitted', data)
    opened.value = false
  } catch (failure) {
    if (gen !== generation) return
    const info = extractApiError(failure, t('common.failed'))
    // 503 + jobId/runId：服务端已经创建了运行，只是没能派发。
    // 这不是「参数错了、改一下重试」，而是「已经发生了一件事，去看它」。
    if (info.status === 503 && info.jobId && info.runId) {
      dispatchedRun.value = { jobId: info.jobId, runId: info.runId }
      error.value = ''
      return
    }
    // 其余失败（含普通参数错误）：原因就地显示，标题/作者/目标库保持原样，用户改一处即可重试。
    error.value = info.message
  } finally {
    if (gen === generation) busy.value = false
  }
}
</script>

<template>
  <v-dialog :model-value="opened" :persistent="busy" max-width="520" @after-enter="focusDialog"
            @update:model-value="(value: boolean | null) => { if (!busy) opened = !!value }">
    <v-card>
      <v-card-title><span ref="dialogStart" tabindex="-1" data-testid="reprocess-card">{{ t('processingActions.restart') }}</span></v-card-title>
      <v-card-text>
        <v-progress-linear v-if="loading" indeterminate class="mb-3" />
        <p class="text-body-2 mb-3">{{ t('reprocessDialog.intro') }}</p>
        <div class="reprocess-scope-box mb-4" data-testid="reprocess-scope-summary">
          <div><strong>{{ t('reprocessDialog.scopeLabel') }}：</strong>{{ props.kind === 'run' ? t('reprocessDialog.scopeRun') : t('reprocessDialog.scopeTask') }}</div>
          <div><strong>{{ t('reprocessDialog.settingsLabel') }}：</strong>{{ t('reprocessDialog.settingsCurrent') }}</div>
        </div>
        <v-select v-if="libraryChoices.length" v-model="chosenLibraryId" :items="libraryChoices"
                  :label="t('reprocessDialog.targetLibrary')" hide-details class="mb-3"
                  :disabled="busy || loading || loadFailed" data-testid="reprocess-target-library" />
        <!-- 没有可写库：普通重处理仍可退回默认位置；纠正不行，所以分开说明 -->
        <v-alert v-else-if="!loading && !loadFailed" type="warning" variant="tonal" class="mb-3"
                 data-testid="reprocess-no-writable-library">
          {{ correctBlocked ? t('reprocessDialog.noWritableLibraryForCorrect') : t('reprocessDialog.noWritableLibrary') }}
        </v-alert>
        <v-alert v-if="loadFailed" type="error" variant="tonal" class="mb-3"
                 data-testid="reprocess-load-failed">
          <div class="d-flex align-center flex-wrap" style="gap: 8px">
            <span class="text-body-2">{{ t('reprocessDialog.loadFailed') }}</span>
            <v-btn size="small" variant="tonal" :loading="loading" :disabled="loading"
                   data-testid="reprocess-load-retry" @click="void load()">
              {{ t('common.retry') }}
            </v-btn>
          </div>
          <p v-if="error" class="text-caption mb-0 mt-2">{{ error }}</p>
        </v-alert>
        <!-- 默认关闭：不勾选就是原来的「重新处理」行为，旧成果留在原处 -->
        <v-switch :model-value="correcting" :disabled="!canCorrect || correctBlocked || correctBusy"
                  :label="t('reprocessDialog.correctArchive')" density="comfortable" color="primary"
                  data-testid="reprocess-correct"
                  @update:model-value="(value: boolean | null) => setCorrecting(!!value)" />
        <p v-if="correctBlocked" class="text-caption text-medium-emphasis mb-2" data-testid="reprocess-correct-blocked">
          {{ t('reprocessDialog.correctNeedsWritableLibrary') }}
        </p>
        <p v-else-if="canCorrect" class="text-caption text-medium-emphasis mb-2" data-testid="reprocess-correct-hint">
          {{ t('reprocessDialog.correctHint') }}
        </p>
        <p v-else class="text-caption text-medium-emphasis mb-2" data-testid="reprocess-correct-unavailable">
          {{ t('reprocessDialog.correctUnavailable', { reason: replaceReason || t('reprocessDialog.correctUnavailableUnknown') }) }}
        </p>

        <!-- 纠错时的正确身份：必填书名，作者可选 -->
        <div v-if="correcting" class="correct-fields" data-testid="reprocess-correct-fields">
          <v-text-field v-model="correctTitle" :label="t('reprocessDialog.correctTitle')" :rules="[requiredRule]"
                        required maxlength="512" counter="512" hide-details="auto" class="mb-3"
                        :disabled="correctBusy" data-testid="reprocess-correct-title" />
          <v-text-field v-model="correctAuthor" :label="t('reprocessDialog.correctAuthor')"
                        :hint="t('reprocessDialog.correctAuthorHint')" persistent-hint
                        maxlength="256" class="mb-4" :disabled="correctBusy"
                        data-testid="reprocess-correct-author" />
        </div>

        <v-switch :model-value="reuse" :disabled="!reuseAvailable || correcting || correctBusy"
                  :label="t('reprocessDialog.reuseMetadata')" density="comfortable"
                  data-testid="reprocess-reuse-metadata"
                  @update:model-value="(value: boolean | null) => setReuse(!!value)" />
        <p class="text-caption text-medium-emphasis mb-3" data-testid="reprocess-reuse-hint">
          {{ correcting
            ? t('reprocessDialog.reuseBlockedByCorrect')
            : reuseAvailable ? t('reprocessDialog.reuseHint') : t('reprocessDialog.reuseUnavailable', { reason: reuseReason }) }}
        </p>
        <!-- 两种模式的后果不同，提交前就写清楚：纠正会清理这一版旧成果，普通重处理不会 -->
        <v-alert :type="correcting ? 'warning' : 'info'" variant="tonal" class="mb-3" density="comfortable"
                 data-testid="reprocess-cleanup-hint">
          {{ correcting ? t('reprocessDialog.correctCleanupHint') : t('reprocessDialog.cleanupHint') }}
        </v-alert>
        <!-- 运行已创建、只是派发失败：说清楚现状，并给查看这次运行的出口 -->
        <v-alert v-if="dispatchedRun" type="warning" variant="tonal" data-testid="reprocess-dispatch-failed">
          <p class="text-body-2 mb-0">{{ t('reprocessDialog.dispatchFailedCreated') }}</p>
          <p class="text-caption mb-0 mt-1">{{ t('reprocessDialog.dispatchFailedHint') }}</p>
        </v-alert>
        <v-alert v-if="error && !loadFailed" type="error" variant="tonal" data-testid="reprocess-error">{{ error }}</v-alert>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn :disabled="busy" data-testid="reprocess-cancel" @click="opened = false">{{ t('common.cancel') }}</v-btn>
        <v-btn v-if="dispatchedRun" color="primary" data-testid="reprocess-view-run"
               @click="emit('submitted', { ...dispatchedRun, status: 'CREATED', warnings: [] }); opened = false">
          {{ t('reprocessDialog.viewCreatedRun') }}
        </v-btn>
        <v-btn v-else color="primary" :loading="busy"
               :disabled="loading || loadFailed || correctTitleMissing || (correcting && (!canCorrect || correctBlocked))"
               data-testid="reprocess-confirm" @click="confirm">{{ t('common.confirm') }}</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>
<style scoped>
.reprocess-scope-box {
  font-size: 12px;
  line-height: 1.65;
  padding: 10px 12px;
  border-radius: 8px;
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface-variant));
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.reprocess-scope-box strong {
  color: rgb(var(--v-theme-on-surface));
}
/* 纠正字段与上方开关同一条竖向节奏，窄屏不挤压 */
.correct-fields { padding: 12px 12px 4px; border-radius: 8px; background: rgb(var(--v-theme-surface-variant)); margin-bottom: 4px; }
@media (max-width: 420px) {
  .correct-fields { padding: 10px 8px 2px; }
}
</style>
