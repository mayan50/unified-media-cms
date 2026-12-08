<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { MediaLibrary } from '../../api/resourceLibraries'
import type { StorageNode } from '../../api/types'
import {
  importAudiobook, previewAudiobook, searchAudiobookMetadata,
  type AudiobookCollectionMode, type AudiobookMetadataCandidate, type AudiobookPreview, type AudiobookSelection,
} from '../../api/audiobooks'
import { audioDuration } from '../../utils/audioDuration'
import { extractApiError } from '../../utils/apiError'

const props = defineProps<{ selection: AudiobookSelection; nodes: StorageNode[]; libraries: MediaLibrary[] }>()
const { t } = useI18n()
const controller = new AbortController()
const preview = shallowRef<AudiobookPreview>()
const targets = computed(() => {
  const writableLocalNodes = new Set(props.nodes
    .filter(node => node.providerType === 'LOCAL' && !node.isReadonly && !node.isMaintaining)
    .map(node => node.id))
  return props.libraries.filter(library => library.contentRoot && library.contentStorageNodeId &&
    writableLocalNodes.has(library.contentStorageNodeId) &&
    (!library.allowedMediaTypes.length || library.allowedMediaTypes.includes('AUDIO') || library.allowedMediaTypes.includes('AUDIOBOOK')))
})
const loading = shallowRef(false)
const submitting = shallowRef(false)
const searching = shallowRef(false)
const loadError = shallowRef('')
const submitError = shallowRef('')
const lookupError = shallowRef('')
const orderError = shallowRef('')
const ordering = shallowRef(false)
const collectionMode = shallowRef<AudiobookCollectionMode>('ORDERED')
const candidates = shallowRef<AudiobookMetadataCandidate[] | null>(null)
const selectedCandidate = shallowRef<AudiobookMetadataCandidate>()
const form = reactive({ targetLibraryId: '', title: '', author: '', narrator: '', description: '', region: 'CN' })
const canSubmit = computed(() => !ordering.value && !orderError.value && !!preview.value?.tracks.length &&
  !!form.targetLibraryId && !!form.title.trim())
const previewTracks = computed(() => (preview.value?.tracks ?? []).map(track => {
  const metadata = track.metadata
  const credits = [
    metadata?.album && t('audiobook.trackAlbum', { name: metadata.album }),
    metadata?.author && t('audiobook.trackAuthor', { name: metadata.author }),
    metadata?.narrator && t('audiobook.narratedBy', { name: metadata.narrator }),
    metadata?.artist && t('audiobook.trackArtist', { name: metadata.artist }),
    metadata?.albumArtist && t('audiobook.trackAlbumArtist', { name: metadata.albumArtist }),
  ].filter(Boolean).join(' · ')
  return { track, credits }
}))
const regionItems = computed(() => [
  { title: t('audiobook.regionCN'), value: 'CN' },
  { title: t('audiobook.regionUS'), value: 'US' },
  { title: t('audiobook.regionGB'), value: 'GB' },
  { title: t('audiobook.regionJP'), value: 'JP' },
])
const collectionModes = computed(() => [
  { title: t('audiobook.orderedCollection'), value: 'ORDERED' },
  { title: t('audiobook.independentCollection'), value: 'INDEPENDENT' },
])

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await previewAudiobook(props.selection, collectionMode.value, controller.signal)
    if (controller.signal.aborted) return
    if (targets.value.length === 1) form.targetLibraryId = targets.value[0]!.id
    preview.value = data
    form.title = data.title
    form.author = data.author ?? ''
    form.narrator = data.narrator ?? ''
  } catch (error) {
    if (!controller.signal.aborted) loadError.value = extractApiError(error, t('audiobook.previewFailed')).message
  } finally {
    loading.value = false
  }
}

async function refreshTrackOrder() {
  if (!preview.value || ordering.value) return
  ordering.value = true
  orderError.value = ''
  try {
    const selection = {
      sourceNodeId: props.selection.sourceNodeId,
      directory: false,
      paths: preview.value.tracks.map(track => track.sourcePath),
    }
    const { data } = await previewAudiobook(selection, collectionMode.value, controller.signal)
    if (!controller.signal.aborted) preview.value = data
  } catch (error) {
    if (!controller.signal.aborted) orderError.value = extractApiError(error, t('audiobook.previewFailed')).message
  } finally {
    ordering.value = false
  }
}

function changeCollectionMode(mode: AudiobookCollectionMode) {
  if (mode === collectionMode.value || ordering.value || submitting.value) return
  collectionMode.value = mode
  void refreshTrackOrder()
}

async function lookup() {
  if (!form.title.trim() || searching.value) return
  searching.value = true
  lookupError.value = ''
  candidates.value = null
  try {
    const { data } = await searchAudiobookMetadata(form.title.trim(), form.author.trim(), form.region, controller.signal)
    candidates.value = data
  } catch (error) {
    if (!controller.signal.aborted) lookupError.value = extractApiError(error, t('audiobook.lookupFailed')).message
  } finally {
    searching.value = false
  }
}

function useCandidate(candidate: AudiobookMetadataCandidate) {
  selectedCandidate.value = candidate
  form.title = candidate.title
  if (candidate.author) form.author = candidate.author
  if (candidate.narrator) form.narrator = candidate.narrator
}

async function submit() {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  submitError.value = ''
  try {
    const candidate = selectedCandidate.value
    const { data } = await importAudiobook({
      sourceNodeId: props.selection.sourceNodeId, paths: preview.value!.tracks.map(track => track.sourcePath),
      directory: false, targetLibraryId: form.targetLibraryId, title: form.title.trim(),
      collectionMode: collectionMode.value,
      author: form.author.trim() || undefined, narrator: form.narrator.trim() || undefined,
      description: form.description.trim() || undefined, source: candidate?.source, externalId: candidate?.externalId,
      sourceUrl: candidate?.url, publishedDate: candidate?.publishedDate,
    })
    return { jobId: data.jobId, runId: data.runId }
  } catch (error) {
    const result = extractApiError(error, t('audiobook.importFailed'))
    if (result.jobId && result.runId) return { jobId: result.jobId, runId: result.runId }
    submitError.value = result.message
  } finally {
    submitting.value = false
  }
}

onMounted(load)
onBeforeUnmount(() => controller.abort())
defineExpose({ submit, canSubmit })
</script>

<template>
  <div class="audiobook-embedded" data-testid="audiobook-import-dialog">
    <v-progress-linear v-if="loading" indeterminate color="primary" :aria-label="t('common.loading')" />
    <v-alert v-else-if="loadError" type="error" variant="tonal">
      {{ loadError }}
      <v-btn variant="text" @click="load">{{ t('common.retry') }}</v-btn>
    </v-alert>
    <template v-else-if="preview">
      <v-alert v-if="!targets.length" type="info" variant="tonal" class="mb-4">
        {{ t('audiobook.noTarget') }}
        <v-btn variant="text" to="/settings/resource-libraries">{{ t('audiobook.manageLibraries') }}</v-btn>
      </v-alert>
      <div v-else class="audiobook-top-grid mb-4">
        <v-select v-model="form.targetLibraryId" :items="targets" item-title="name" item-value="id"
                  :label="t('audiobook.destination')" variant="outlined" density="compact" hide-details :disabled="submitting" />
        <v-select :model-value="collectionMode" :items="collectionModes" :label="t('audiobook.collectionMode')"
                  variant="outlined" density="compact" hide-details :disabled="ordering || submitting"
                  @update:model-value="changeCollectionMode" />
      </div>
      <p class="text-caption text-medium-emphasis mb-3">
        {{ t(collectionMode === 'ORDERED' ? 'audiobook.copyHint' : 'audiobook.independentHint') }}
      </p>
      <div class="audiobook-identity mb-3">
        <v-text-field v-model="form.title" :label="t('audiobook.title')" variant="outlined"
                      density="compact" hide-details maxlength="250" :disabled="submitting" />
        <v-text-field v-model="form.author" :label="t('audiobook.author')" variant="outlined"
                      density="compact" hide-details maxlength="100" :disabled="submitting" />
        <v-text-field v-model="form.narrator" :label="t('audiobook.narrator')" variant="outlined"
                      density="compact" hide-details maxlength="250" :disabled="submitting" />
      </div>
      <v-textarea v-model="form.description" :label="t('audiobook.collectionSummary')" variant="outlined"
                  density="compact" rows="2" hide-details maxlength="4000" class="mb-3" :disabled="submitting" />
      <details class="audiobook-search mb-4">
        <summary>{{ t('audiobook.onlineMetadata') }}</summary>
        <div class="audio-search-actions mt-3">
          <v-select v-model="form.region" :items="regionItems" :label="t('audiobook.region')"
                    variant="outlined" density="compact" hide-details :disabled="searching || submitting" />
          <v-btn variant="tonal" size="small" :loading="searching" :disabled="!form.title.trim() || submitting" @click="lookup">
            {{ t('audiobook.findMetadata') }}
          </v-btn>
        </div>
        <p v-if="lookupError" class="text-error text-body-2 mt-3" role="alert">{{ lookupError }}</p>
        <p v-else-if="candidates?.length === 0" class="text-body-2 mt-3" role="status">{{ t('audiobook.emptyMetadata') }}</p>
        <ul v-else-if="candidates?.length" class="audio-candidate-list mt-3">
          <li v-for="candidate in candidates" :key="candidate.source + ':' + candidate.externalId" class="audio-candidate">
            <div class="audio-file-name">
              <strong>{{ candidate.title }}</strong>
              <div v-if="candidate.author || candidate.narrator || candidate.publishedDate" class="text-caption">
                {{ [candidate.author, candidate.narrator, candidate.publishedDate].filter(Boolean).join(' · ') }}
              </div>
              <p v-if="candidate.description" class="audio-candidate-description text-caption">{{ candidate.description }}</p>
            </div>
            <v-btn variant="text" size="small" :disabled="submitting || selectedCandidate?.externalId === candidate.externalId"
                   @click="useCandidate(candidate)">{{ t('audiobook.useMetadata') }}</v-btn>
          </li>
        </ul>
        <div v-if="selectedCandidate" class="d-flex flex-wrap align-center mt-2 ga-2">
          <p class="text-body-2">{{ t('audiobook.appliedMetadata', { title: selectedCandidate.title }) }}</p>
          <v-btn v-if="selectedCandidate.description" variant="text" size="small" :disabled="submitting"
                 @click="form.description = selectedCandidate.description.slice(0, 4000)">
            {{ t('audiobook.useMetadataSummary') }}
          </v-btn>
          <v-btn variant="text" size="small" :disabled="submitting" @click="selectedCandidate = undefined">
            {{ t('audiobook.clearMetadataSource') }}
          </v-btn>
        </div>
      </details>
      <div class="text-caption text-medium-emphasis mb-2">{{ t('audiobook.trackCount', { count: preview.tracks.length }) }}</div>
      <v-progress-linear v-if="ordering" indeterminate color="primary" :aria-label="t('common.loading')" />
      <v-alert v-else-if="orderError" type="error" variant="tonal" density="compact">
        {{ orderError }}
        <v-btn variant="text" @click="refreshTrackOrder">{{ t('common.retry') }}</v-btn>
      </v-alert>
      <ol v-else class="audio-track-preview">
        <li v-for="{ track, credits } in previewTracks" :key="track.sourcePath">
          <div class="audio-track-row">
            <span class="audio-file-name">{{ track.name }}</span>
            <span v-if="track.durationMillis != null" class="text-caption">{{ audioDuration(track.durationMillis) }}</span>
            <span v-if="track.chapters.length" class="text-caption">{{ t('audiobook.chapterCount', { count: track.chapters.length }) }}</span>
          </div>
          <p v-if="credits" class="audio-track-info text-caption text-medium-emphasis">{{ credits }}</p>
          <p v-if="track.metadata?.description" class="audio-track-info text-caption">{{ track.metadata.description }}</p>
        </li>
      </ol>
      <v-alert v-if="submitError" type="error" variant="tonal" class="mt-3">{{ submitError }}</v-alert>
    </template>
  </div>
</template>

<style scoped>
.audiobook-embedded { min-width: 0; }
.audiobook-top-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: .75rem; }
.audiobook-identity { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: .75rem; }
.audiobook-search summary { cursor: pointer; }
.audio-search-actions { display: grid; grid-template-columns: minmax(0, 12rem) auto; align-items: center; justify-content: start; gap: .75rem; }
.audio-candidate-list { list-style: none; padding: 0; }
.audio-candidate, .audio-track-row { display: flex; justify-content: space-between; align-items: baseline; gap: .75rem; }
.audio-candidate, .audio-track-preview li { padding: .45rem 0; }
.audio-track-preview { padding-left: 1.25rem; max-height: 15rem; overflow: auto; }
.audio-track-info { overflow-wrap: anywhere; margin-top: .15rem; }
.audio-file-name { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.audio-candidate-description { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
@media (max-width: 600px) {
  .audiobook-identity { grid-template-columns: 1fr; gap: 0; }
  .audio-search-actions { grid-template-columns: minmax(0, 1fr); }
}
</style>
