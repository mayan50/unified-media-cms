<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowRef, useTemplateRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { getAudiobook, saveAudiobookProgress, type AudiobookDetail, type AudiobookProgress } from '../../api/audiobooks'
import { audioDuration } from '../../utils/audioDuration'

const props = defineProps<{ assetId: string }>()
const { t } = useI18n()
const audio = useTemplateRef<HTMLAudioElement>('audio')
const controller = new AbortController()
const book = shallowRef<AudiobookDetail>()
const index = shallowRef(0)
const speed = shallowRef(1)
const positionMillis = shallowRef(0)
const loading = shallowRef(false)
const loadError = shallowRef(false)
const playbackError = shallowRef(false)
const progressError = shallowRef(false)
const playingAll = shallowRef(false)
const independent = computed(() => book.value?.collectionMode === 'INDEPENDENT')
const track = computed(() => book.value?.tracks[index.value])
const chapters = computed(() => track.value?.chapters ?? [])
const trackCredits = computed(() => {
  const metadata = track.value?.metadata
  return [
    metadata?.album && t('audiobook.trackAlbum', { name: metadata.album }),
    metadata?.author && t('audiobook.trackAuthor', { name: metadata.author }),
    metadata?.narrator && metadata.narrator !== book.value?.narrator && t('audiobook.narratedBy', { name: metadata.narrator }),
    metadata?.artist && t('audiobook.trackArtist', { name: metadata.artist }),
    metadata?.albumArtist && t('audiobook.trackAlbumArtist', { name: metadata.albumArtist }),
  ].filter(Boolean).join(' · ')
})
const activeChapter = computed(() => {
  for (let index = chapters.value.length - 1; index >= 0; index--) {
    if (chapters.value[index]!.startMillis <= positionMillis.value) return index
  }
  return -1
})
const speeds = [0.75, 1, 1.25, 1.5, 1.75, 2]
let incomingPosition = 0
let playAfterLoad = false
let retainPosition = false
let mediaReady = false
let restoringSeek = false
let saved: AudiobookProgress | null = null
let desired: AudiobookProgress | null = null
let saving: Promise<void> | undefined
let lastAttempt = 0

async function load() {
  loading.value = true
  loadError.value = false
  try {
    const { data } = await getAudiobook(props.assetId, controller.signal)
    if (controller.signal.aborted) return
    saved = data.progress ?? null
    const savedIndex = data.tracks.findIndex(item => item.fileId === saved?.fileId)
    index.value = Math.max(0, savedIndex)
    incomingPosition = savedIndex < 0 ? 0 : (saved?.positionMillis ?? 0)
    positionMillis.value = incomingPosition
    book.value = data
  } catch {
    if (!controller.signal.aborted) loadError.value = true
  } finally {
    loading.value = false
  }
}

function samePosition(left: AudiobookProgress, right: AudiobookProgress | null) {
  return left.fileId === right?.fileId && left.positionMillis === right.positionMillis
}

function storeProgress() {
  const item = track.value
  if (!item || !retainPosition || !mediaReady) return
  desired = { fileId: item.fileId, positionMillis: positionMillis.value }
  saving ??= Promise.resolve().then(savePending)
}

async function savePending() {
  try {
    while (desired && !samePosition(desired, saved)) {
      const current = desired
      lastAttempt = Date.now()
      await saveAudiobookProgress(props.assetId, current)
      saved = current
      progressError.value = false
    }
  } catch {
    progressError.value = true
  } finally {
    saving = undefined
  }
}

function restorePosition() {
  const element = audio.value
  if (!element) return
  element.playbackRate = speed.value
  mediaReady = true
  restoringSeek = false
  if (incomingPosition > 0) {
    const position = Number.isFinite(element.duration) ? Math.min(incomingPosition / 1000, element.duration) : incomingPosition / 1000
    if (element.currentTime !== position) {
      restoringSeek = true
      element.currentTime = position
    }
    incomingPosition = 0
  }
  positionMillis.value = Math.round(element.currentTime * 1000)
  storeProgress()
  if (playAfterLoad) void element.play().catch(() => { playbackError.value = true })
  playAfterLoad = false
}

function onTimeUpdate() {
  const current = audio.value
  if (!current || !mediaReady) return
  positionMillis.value = Math.round(current.currentTime * 1000)
  if (!current.paused && Date.now() - lastAttempt >= 10000) storeProgress()
}

function onPause() {
  onTimeUpdate()
  storeProgress()
}

function onPlay() {
  retainPosition = true
  playbackError.value = false
  storeProgress()
}

function onSeeked() {
  if (restoringSeek) {
    restoringSeek = false
    return
  }
  retainPosition = true
  onTimeUpdate()
  storeProgress()
}

function selectTrack(nextIndex: number, start = false) {
  if (index.value === nextIndex || !book.value?.tracks[nextIndex]) return
  const wasPlaying = !!audio.value && !audio.value.paused
  onPause()
  retainPosition = true
  mediaReady = false
  incomingPosition = 0
  positionMillis.value = 0
  playbackError.value = false
  playAfterLoad = start || wasPlaying
  index.value = nextIndex
}

function seekTo(millis: number) {
  if (!mediaReady || !audio.value) return
  audio.value.currentTime = millis / 1000
}

function changeSpeed(value: number) {
  speed.value = value
  if (audio.value) audio.value.playbackRate = value
}

function onEnded() {
  onPause()
  if (independent.value && !playingAll.value) return
  if (!book.value?.tracks[index.value + 1]) {
    playingAll.value = false
    return
  }
  selectTrack(index.value + 1, true)
}

function togglePlayAll() {
  if (playingAll.value) {
    playingAll.value = false
    return
  }
  const element = audio.value
  if (!element) return
  playingAll.value = true
  if (index.value !== 0) {
    selectTrack(0, true)
  } else if (mediaReady) {
    element.currentTime = 0
    void element.play().catch(() => { playbackError.value = true })
  } else {
    incomingPosition = 0
    playAfterLoad = true
  }
}

function reloadTrack() {
  if (!audio.value) return
  incomingPosition = positionMillis.value
  mediaReady = false
  playbackError.value = false
  audio.value.load()
}

onMounted(() => {
  void load()
  window.addEventListener('pagehide', onPause)
})
onBeforeUnmount(() => {
  controller.abort()
  window.removeEventListener('pagehide', onPause)
  onPause()
})
</script>

<template>
  <section class="overview-card audio-player" data-testid="audiobook-player"
           tabindex="-1" :aria-label="t('audiobook.listen')">
    <h3 class="card-title">
      <v-icon icon="mdi-headphones" size="20" />
      {{ t('audiobook.listen') }}
    </h3>
    <v-progress-linear v-if="loading" indeterminate color="primary" :aria-label="t('common.loading')" />
    <v-alert v-else-if="loadError" type="error" variant="tonal" density="compact">
      {{ t('audiobook.playlistFailed') }}
      <v-btn variant="text" @click="load">{{ t('common.retry') }}</v-btn>
    </v-alert>
    <template v-else-if="book && track">
      <p v-if="book.narrator" class="text-body-2 mb-3">{{ t('audiobook.narratedBy', { name: book.narrator }) }}</p>
      <div class="audio-controls">
        <v-select :model-value="index" :items="book.tracks.map((item, order) => ({ title: item.name, value: order }))"
                  :label="t('audiobook.track')" variant="outlined" density="compact" hide-details
                  @update:model-value="selectTrack" />
        <v-select :model-value="speed" :items="speeds.map(value => ({ title: value + '×', value }))"
                  :label="t('audiobook.speed')" variant="outlined" density="compact" hide-details
                  @update:model-value="changeSpeed" />
      </div>
      <div v-if="independent && book.tracks.length > 1" class="audio-collection-actions">
        <span class="text-caption text-medium-emphasis">{{ t('audiobook.independentPlayback') }}</span>
        <v-btn variant="tonal" size="small" :prepend-icon="playingAll ? 'mdi-music-note' : 'mdi-playlist-play'"
               @click="togglePlayAll">
          {{ t(playingAll ? 'audiobook.playSingle' : 'audiobook.playAll') }}
        </v-btn>
      </div>
      <audio :key="track.fileId" ref="audio" class="audio-element" :src="track.url" controls preload="metadata"
             :aria-label="track.name" @loadedmetadata="restorePosition" @timeupdate="onTimeUpdate"
             @play="onPlay" @pause="onPause" @seeked="onSeeked" @ended="onEnded" @error="playbackError = true" />
      <p v-if="trackCredits" class="track-info text-caption text-medium-emphasis">{{ trackCredits }}</p>
      <p v-if="track.metadata?.description" class="track-info text-body-2">{{ track.metadata.description }}</p>
      <v-alert v-if="playbackError" type="error" variant="tonal" density="compact" class="mt-2">
        {{ t('audiobook.streamFailed') }}
        <v-btn variant="text" @click="reloadTrack">{{ t('common.retry') }}</v-btn>
      </v-alert>
      <p v-if="progressError" class="text-warning text-body-2 mt-2" role="status">{{ t('audiobook.progressFailed') }}</p>
      <details v-if="chapters.length" class="chapter-list mt-3">
        <summary>{{ t('audiobook.chapterCount', { count: chapters.length }) }}</summary>
        <ol>
          <li v-for="(chapter, chapterIndex) in chapters" :key="chapterIndex">
            <button type="button" class="chapter-button" :aria-current="chapterIndex === activeChapter ? 'true' : undefined"
                    @click="seekTo(chapter.startMillis)">
              <span class="chapter-name">{{ chapter.title }}</span>
              <span>{{ audioDuration(chapter.startMillis) }}</span>
            </button>
          </li>
        </ol>
      </details>
    </template>
    <p v-else class="text-body-2 text-medium-emphasis">{{ t('audiobook.noTracks') }}</p>
  </section>
</template>

<style scoped>
.audio-player { margin-bottom: 1rem; scroll-margin: 2rem; }
.audio-player .card-title { display: flex; align-items: center; gap: .55rem; }
.audio-controls { display: grid; grid-template-columns: minmax(0, 1fr) minmax(6.5rem, auto); gap: .75rem; }
.audio-collection-actions { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: .5rem; margin-top: .65rem; }
.audio-element { width: 100%; margin-top: .75rem; }
.track-info { overflow-wrap: anywhere; margin-top: .35rem; }
.chapter-list summary { cursor: pointer; }
.chapter-list ol { padding-left: 1.4rem; margin-top: .5rem; max-height: 16rem; overflow: auto; }
.chapter-button { width: 100%; display: flex; justify-content: space-between; gap: .75rem; text-align: start; padding: .4rem .5rem; }
.chapter-button[aria-current="true"] { color: rgb(var(--v-theme-primary)); font-weight: 600; }
.chapter-name { overflow-wrap: anywhere; }
</style>
