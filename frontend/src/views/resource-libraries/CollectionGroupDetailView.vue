<template>
  <div class="rl-page" data-testid="rl-group-page" v-if="group">
    <div class="rl-toolbar">
      <div class="d-flex align-center gap-2">
        <v-btn icon="mdi-arrow-left" variant="text" :aria-label="t('resourceLibraries.backToLibrary')"
               data-testid="rl-group-back" @click="returnToSource" />
        <div>
          <span class="rl-eyebrow">资源库作品组 · 管理多卷文件排序、资料覆盖与清单同步</span>
          <h1>{{ group.title }}</h1>
          <p class="rl-subtitle">
            <v-chip size="x-small" variant="outlined">{{ mediaTypeLabel(t, group.mediaType) }}</v-chip>
            <v-chip size="x-small" variant="outlined" class="ml-1">{{ organizationModeLabel(t, group.organizationMode) }}</v-chip>
            <v-chip size="x-small" :color="group.status === 'PARTIAL' ? 'warning' : 'success'" variant="tonal" class="ml-1">{{ groupStatusLabel(t, group.status) }}</v-chip>
            <v-chip size="x-small" :color="syncColor(group.syncState)" variant="tonal" class="ml-1" data-testid="rl-sync-chip">{{ syncStateLabel(t, group.syncState) }}</v-chip>
          </p>
        </div>
      </div>
      <div class="rl-toolbar-actions">
        <!-- LIBRARY-01 作业整合：版本组同步清单/诊断按钮从退役的独立资源库作业页迁到本详情页 -->
        <v-btn variant="tonal" prepend-icon="mdi-sync" :loading="syncing"
               data-testid="rl-group-sync-btn" @click="syncManifest">{{ t('resourceLibraries.syncNow') }}</v-btn>
        <v-btn variant="text" size="small" prepend-icon="mdi-file-document-outline"
               data-testid="rl-group-diag-btn" @click="openDiagnostic">清单详情</v-btn>
        <v-btn color="primary" variant="tonal" prepend-icon="mdi-pencil-outline"
               data-testid="rl-edit-btn" @click="editOpen = true">{{ t('resourceLibraries.editWorkMetadata') }}</v-btn>
      </div>
    </div>

    <v-alert v-if="error" type="error" density="compact" class="mb-3" closable @click:close="error = ''">{{ error }}</v-alert>
    <v-alert v-if="group?.lastSyncError" type="warning" density="compact" class="mb-3" data-testid="rl-sync-error">
      {{ t('resourceLibraries.lastSyncError') }}：{{ group.lastSyncError }}
    </v-alert>

    <v-row>
      <v-col cols="12" md="4">
        <!-- 封面：展示页只呈现当前封面，上传入口在“编辑资料”弹窗内 -->
        <v-card class="mb-4">
          <v-card-title>{{ t('resourceLibraries.cover') }}</v-card-title>
          <v-card-text>
            <v-img v-if="coverUrl && coverLoaded" :src="coverUrl" max-width="220" class="mb-2" data-testid="rl-cover-img"
                   @error="coverLoaded = false" />
            <v-alert v-else type="info" density="compact" class="mb-2">{{ t('resourceLibraries.notConfigured') }}</v-alert>
            <v-btn variant="tonal" prepend-icon="mdi-image-edit" size="small"
                   data-testid="rl-cover-edit-entry" @click="editOpen = true">
              {{ t('resourceLibraries.uploadCover') }}
            </v-btn>
          </v-card-text>
        </v-card>
      </v-col>

      <v-col cols="12" md="8">
        <v-card class="mb-4">
          <v-card-title class="d-flex align-center gap-2 flex-wrap">
            {{ t('resourceLibraries.entries') }}
            <v-chip size="x-small" variant="outlined">{{ group.cachePresent ? t('resourceLibraries.cached') : t('resourceLibraries.notCached') }}</v-chip>
          </v-card-title>
          <v-card-text>
            <v-list density="compact" data-testid="rl-entry-list">
              <v-list-item v-for="(entry, idx) in mainEntries" :key="entry.id">
                <template #prepend>
                  <div class="d-flex flex-column">
                    <v-btn icon="mdi-arrow-up" size="x-small" variant="text" :disabled="idx === 0"
                           :aria-label="t('resourceLibraries.moveUp')" @click="move(group.entries.findIndex(item => item.id === entry.id), -1)" />
                    <v-btn icon="mdi-arrow-down" size="x-small" variant="text" :disabled="idx === mainEntries.length - 1"
                           :aria-label="t('resourceLibraries.moveDown')" @click="move(group.entries.findIndex(item => item.id === entry.id), 1)" />
                  </div>
                </template>
                <v-list-item-title>
                  #{{ entry.position }} {{ entry.displayName }}
                  <span class="text-caption ml-1">{{ entry.sourceKey }}</span>
                </v-list-item-title>
                <v-list-item-subtitle>
                  <div class="rl-files">
                    <div v-for="f in entry.files" :key="f.collectionFileId" class="d-flex align-center gap-1 flex-wrap mb-1">
                      <v-chip size="small" variant="tonal"
                              :color="f.resourceState === 'AVAILABLE' ? 'default' : 'error'" data-testid="rl-file-chip">
                        <v-icon start icon="mdi-file-outline" size="14" />
                        {{ f.fileName }} · {{ f.mediaFormat }} · {{ f.storageName }}
                      </v-chip>
                      <!-- 返工 R6：真实可达性/hash 核验状态；不伪造链接，不可达时按钮禁用并如实标注 -->
                      <v-chip size="x-small" variant="outlined" :color="accessColor(f.accessState)"
                              data-testid="rl-file-access">{{ accessLabel(f.accessState) }}</v-chip>
                      <v-btn size="x-small" variant="tonal" prepend-icon="mdi-open-in-new"
                             :href="f.openUrl || undefined" target="_blank" rel="noopener"
                             :disabled="!f.contentAccessible" :title="accessLabel(f.accessState)"
                             data-testid="rl-file-open">{{ t('resourceLibraries.openFile') }}</v-btn>
                    </div>
                  </div>
                  <!-- REQ-UX-03：人读字段在前，机器 JSON 折叠在后 -->
                  <v-expansion-panels v-if="Object.keys(entry.coverage).length || Object.keys(entry.traits).length" variant="accordion" class="mt-2">
                    <v-expansion-panel>
                      <v-expansion-panel-title class="text-caption">{{ t('resourceLibraries.technicalDetails') }}</v-expansion-panel-title>
                      <v-expansion-panel-text class="text-caption mono">
                        <div v-if="Object.keys(entry.coverage).length">{{ t('resourceLibraries.coverage') }}: {{ JSON.stringify(entry.coverage) }}</div>
                        <div v-if="Object.keys(entry.traits).length">{{ t('resourceLibraries.traits') }}: {{ JSON.stringify(entry.traits) }}</div>
                      </v-expansion-panel-text>
                    </v-expansion-panel>
                  </v-expansion-panels>
                </v-list-item-subtitle>
              </v-list-item>
            </v-list>
          </v-card-text>
        </v-card>

        <v-card v-if="supplements.length" class="mb-4" data-testid="collection-supplements">
          <v-card-title>附属资源</v-card-title>
          <v-card-text>
            <div v-for="file in supplements" :key="file.collectionFileId" class="mb-3">
              <div class="d-flex align-center flex-wrap ga-2">
                <v-chip size="small" variant="tonal">{{ supplementLabel(file.supplement!.kind) }}</v-chip>
                <strong class="text-break">{{ file.supplement?.title || file.fileName }}</strong>
                <v-btn size="small" variant="text" :href="file.openUrl || undefined" target="_blank" rel="noopener"
                  :disabled="!file.contentAccessible" :title="accessLabel(file.accessState)" data-testid="supplement-open">打开文件</v-btn>
              </div>
              <p v-if="file.supplement?.description" class="text-body-2 text-medium-emphasis mt-1">{{ file.supplement.description }}</p>
              <p class="text-caption text-medium-emphasis">{{ file.fileName }} · {{ file.mediaFormat }} · {{ accessLabel(file.accessState) }}</p>
            </div>
          </v-card-text>
        </v-card>
        <v-btn v-if="group.assetId && typeof group.versionTraits.preferredReadingFileId === 'string'"
          class="mb-4" color="primary" prepend-icon="mdi-book-open-page-variant"
          :to="{ name: 'AssetReader', params: { id: group.assetId }, query: { groupId: group.id } }"
          data-testid="read-assembled-text">阅读选用正文</v-btn>
        <v-alert v-if="fragmentCoverage" type="info" variant="tonal" class="mb-4" data-testid="fragment-coverage">
          已收录序号：{{fragmentCoverage.present.join('、') || '无'}}。
          <span v-if="fragmentCoverage.missing.length">缺少序号：{{fragmentCoverage.missing.join('、')}}。</span>
          序号齐全不等于正文连续，请核对下方衔接预览后再生成合并文件；原件始终保留。
        </v-alert>
        <TextVariantPanel :group-id="group.id" :automatic="group.versionTraits.textComparison" />
        <TextAssemblyPanel :group-id="group.id"
          :files="[...mainEntries.flatMap(entry => entry.files), ...looseMainFiles]"
          :can-undo="assemblyIsSelected"
          :preferred-file-id="typeof group.versionTraits.preferredReadingFileId === 'string' ? group.versionTraits.preferredReadingFileId : undefined" />
        <v-card v-if="looseMainFiles.length" class="mb-4">
          <v-card-title>{{ t('resourceLibraries.looseFiles') }}</v-card-title>
          <v-card-text>
            <div v-for="f in looseMainFiles" :key="f.collectionFileId" class="d-flex align-center gap-1 flex-wrap mb-2">
              <v-chip size="small" variant="outlined" data-testid="rl-loose-file-chip">
                <v-icon start icon="mdi-file-outline" size="14" />{{ f.fileName }}
              </v-chip>
              <v-chip size="x-small" variant="outlined" :color="accessColor(f.accessState)"
                      data-testid="rl-loose-file-access">{{ accessLabel(f.accessState) }}</v-chip>
              <v-btn size="x-small" variant="tonal" prepend-icon="mdi-open-in-new"
                     :href="f.openUrl || undefined" target="_blank" rel="noopener"
                     :disabled="!f.contentAccessible" :title="accessLabel(f.accessState)"
                     data-testid="rl-loose-file-open">{{ t('resourceLibraries.openFile') }}</v-btn>
            </div>
          </v-card-text>
        </v-card>
      </v-col>
    </v-row>

    <!-- 作品资料编辑弹窗：封面、刮削、人工采用与字段锁统一在此，展示页保持只读浏览 -->
    <v-dialog :model-value="editOpen" max-width="760" scrollable no-click-animation
              @update:model-value="v => editOpen = v">
      <v-card class="rl-edit-card" data-testid="rl-edit-dialog">
        <v-card-title class="text-h6 px-5 pt-4">{{ t('resourceLibraries.editDialogTitle') }}</v-card-title>
        <v-card-text class="px-5">
          <section class="rl-edit-section" data-testid="rl-edit-section-cover">
            <h2 class="rl-edit-section-title">{{ t('resourceLibraries.cover') }}</h2>
            <v-file-input accept="image/*" density="compact" prepend-icon="mdi-upload" data-testid="rl-cover-input"
                          :label="t('resourceLibraries.uploadCover')" @update:model-value="onCover" />
          </section>

          <!-- 返工 R1：真实 SPI 刮削（受控测试来源显式标注模拟，无外部网络） -->
          <section class="rl-edit-section" data-testid="rl-scrape-card">
            <h2 class="rl-edit-section-title d-flex align-center gap-2 flex-wrap">
              {{ t('resourceLibraries.scrapeTitle') }}
              <v-chip v-if="scrapeSources.some(s => s.source === controlledSource)" size="x-small" color="info"
                      variant="tonal" data-testid="rl-scrape-simulated-badge">{{ t('resourceLibraries.scrapeSimulated') }}</v-chip>
            </h2>
            <v-alert v-if="!scrapeSources.length" type="info" density="compact" class="mb-2" data-testid="rl-scrape-empty-sources">
              {{ t('resourceLibraries.scrapeNoSources') }}
            </v-alert>
            <template v-else>
              <v-select v-model="scrapeSource" :items="scrapeSources" item-title="label" item-value="source"
                        :label="t('resourceLibraries.scrapeSource')" data-testid="rl-scrape-source" density="compact" />
              <v-text-field v-model="scrapeQuery" :label="t('resourceLibraries.scrapeQuery')"
                            :placeholder="group.title" data-testid="rl-scrape-query" density="compact" class="mb-2" />
              <v-btn color="primary" variant="tonal" prepend-icon="mdi-magnify" :loading="scraping"
                     :disabled="!scrapeSource" data-testid="rl-scrape-search-btn" @click="runScrape">
                {{ t('resourceLibraries.scrapeSearch') }}
              </v-btn>
              <v-list v-if="scrapeResults.length" density="compact" class="mt-2" data-testid="rl-scrape-results">
                <v-list-item v-for="(r, idx) in scrapeResults" :key="r.source + r.externalId + idx" class="rl-scrape-item">
                  <v-list-item-title class="d-flex align-center gap-1 flex-wrap">
                    <span data-testid="rl-scrape-result-title">{{ r.assetDraft?.title || r.externalId }}</span>
                    <v-chip v-if="isSimulated(r)" size="x-small" color="info" variant="tonal"
                            data-testid="rl-scrape-simulated">{{ t('resourceLibraries.scrapeSimulated') }}</v-chip>
                  </v-list-item-title>
                  <v-list-item-subtitle>
                    <div v-if="r.assetDraft as any">{{ scrapeSummary(r) }}</div>
                    <div v-for="(w, wi) in r.warnings" :key="wi" class="text-warning">{{ w }}</div>
                    <a v-if="r.externalUrl" :href="r.externalUrl" target="_blank" rel="noopener"
                       class="text-caption" data-testid="rl-scrape-external">{{ t('resourceLibraries.scrapeExternalLink') }}</a>
                  </v-list-item-subtitle>
                  <template #append>
                    <v-btn size="small" variant="tonal" prepend-icon="mdi-check"
                           :loading="adoptingScrape === idx" :disabled="!r.assetDraft"
                           data-testid="rl-scrape-adopt" @click="adoptResult(r, idx)">
                      {{ t('resourceLibraries.scrapeAdopt') }}
                    </v-btn>
                  </template>
                </v-list-item>
              </v-list>
              <p v-else-if="scrapeSearched" class="text-caption rl-empty" data-testid="rl-scrape-no-results">
                {{ t('resourceLibraries.scrapeEmptyResults') }}
              </p>
            </template>
          </section>

          <!-- 人工采用资料 -->
          <section class="rl-edit-section">
            <h2 class="rl-edit-section-title">{{ t('resourceLibraries.adoptedMetadata') }}</h2>
            <v-alert v-if="group.automationLocked" type="warning" density="compact" class="mb-2">{{ t('resourceLibraries.unlockRequired') }}</v-alert>
            <v-switch v-model="manualOverride" :label="t('resourceLibraries.manualOverride')"
                      :disabled="!group.automationLocked" data-testid="rl-manual-override" />
            <div v-for="(row, idx) in metadataRows" :key="idx" class="d-flex gap-1 mb-1 align-center"
                 :data-testid="'rl-meta-row-' + row.kind">
              <v-text-field v-model="row.key" density="compact" :label="t('resourceLibraries.metadataKey')" style="max-width: 180px" />
              <!-- A7：标签数组使用 chip 编辑器，不再靠手写 JSON 保全数组类型 -->
              <v-combobox v-if="row.kind === 'tags'" v-model="row.tags" multiple chips closable-chips
                          density="compact" :label="t('resourceLibraries.tagsEditor')"
                          data-testid="rl-tags-editor" class="flex-grow-1" />
              <v-switch v-else-if="row.kind === 'boolean'" v-model="row.booleanValue" density="compact"
                        :label="t('resourceLibraries.metadataValue')" color="primary"
                        data-testid="rl-boolean-field" />
              <v-text-field v-else-if="row.kind === 'number'" v-model="row.text" type="number"
                            density="compact" :label="t('resourceLibraries.metadataValue')"
                            data-testid="rl-number-field" class="flex-grow-1" />
              <!-- 结构化字段只读：展示真实 JSON 形态，提交时原样透传，普通编辑不会破坏其类型 -->
              <v-textarea v-else-if="row.kind === 'structured'" :model-value="row.text" readonly rows="2"
                          density="compact" :label="t('resourceLibraries.structuredPreserved')"
                          data-testid="rl-structured-field" class="flex-grow-1" />
              <!-- B3：原值为 null 的未编辑字段以 null 占位明示，与用户清空字符串区分 -->
              <v-text-field v-else v-model="row.text" density="compact"
                            :label="t('resourceLibraries.metadataValue')" class="flex-grow-1"
                            :placeholder="row.kind === 'string' && row.raw === null ? 'null' : ''" />
              <v-btn icon="mdi-delete-outline" variant="text" :aria-label="t('resourceLibraries.removeField')"
                      @click="metadataRows.splice(idx, 1)" />
            </div>
            <v-btn variant="text" size="small" prepend-icon="mdi-plus"
                   @click="metadataRows.push(buildMetadataRow('', ''))">{{ t('resourceLibraries.addField') }}</v-btn>
            <v-checkbox-btn v-model="lockTitle" :label="t('resourceLibraries.lockedFields') + ': title'" inline class="d-block mt-2" data-testid="rl-lock-title" />
            <v-btn color="primary" class="mt-2" :loading="adopting" data-testid="rl-adopt-btn" @click="submitAdopt">{{ t('resourceLibraries.saveAdopt') }}</v-btn>
          </section>

          <!-- 锁（返工 R5：全量集合语义，取消勾选即真正解锁） -->
          <section class="rl-edit-section">
            <h2 class="rl-edit-section-title">{{ t('resourceLibraries.lockedFields') }}</h2>
            <v-chip v-for="f in group.lockedFields" :key="f" size="small" class="mr-1 mb-1" data-testid="rl-locked-chip">{{ f }}</v-chip>
            <p v-if="!group.lockedFields.length" class="text-caption">{{ t('resourceLibraries.notConfigured') }}</p>
            <p class="text-caption">{{ t('resourceLibraries.lockFieldsHint') }}</p>
            <v-checkbox-btn v-for="lf in lockableFields" :key="lf" v-model="lockSelection" :value="lf"
                            :label="lockFieldLabel(lf)" inline class="d-block"
                            :data-testid="`rl-lock-field-${lf}`" />
            <v-switch v-model="automationLocked" :label="t('resourceLibraries.automationLock')" data-testid="rl-automation-lock" />
            <v-btn variant="tonal" class="mt-2" :loading="locking" data-testid="rl-lock-btn" @click="submitLocks">{{ t('resourceLibraries.applyLocks') }}</v-btn>
          </section>
        </v-card-text>
        <v-card-actions class="px-5 pb-4">
          <v-spacer />
          <v-btn variant="text" @click="editOpen = false">{{ t('common.close') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- 版本组清单诊断：回读来源、指纹比对、rev/groupKey 与原始清单（自退役作业页迁入） -->
    <v-dialog v-model="diagOpen" max-width="820" scrollable>
      <v-card data-testid="rl-group-diag-dialog">
        <v-card-title>{{ t('resourceLibraries.groupDiagnostic') }}</v-card-title>
        <v-card-text>
          <v-progress-linear v-if="diagLoading" indeterminate />
          <v-alert v-if="diagError" type="error" density="compact" class="mb-3" closable
                   @click:close="diagError = ''">{{ diagError }}</v-alert>
          <template v-if="diagGroup">
            <div class="d-flex align-center gap-2 flex-wrap mb-2">
              <strong>{{ diagGroup.title }}</strong>
              <v-chip size="x-small" :color="readSourceColor(diagGroup.metadataReadSource)" variant="outlined"
                      data-testid="rl-metadata-read-source">
                {{ readSourceLabel(diagGroup.metadataReadSource) }}
              </v-chip>
              <v-chip size="x-small" :color="diagGroup.manifestReadMatchesDb ? 'success' : 'error'" variant="tonal"
                      data-testid="rl-manifest-match">
                {{ diagGroup.manifestReadMatchesDb
                  ? t('resourceLibraries.manifestMatch')
                  : t('resourceLibraries.manifestMismatch') }}
                <span v-if="diagGroup.manifestReadSha256" class="ml-1 rl-hash">
                  {{ shortHash(diagGroup.manifestReadSha256) }}
                </span>
              </v-chip>
            </div>
            <p class="text-caption mb-2">rev.{{ diagGroup.revision }} · {{ diagGroup.groupKey }}</p>
            <v-alert v-if="diagGroup.lastSyncError" type="warning" density="compact" class="mb-2"
                     data-testid="rl-sync-error">
              {{ t('resourceLibraries.lastSyncError') }}: {{ diagGroup.lastSyncError }}
            </v-alert>
            <pre class="rl-manifest" data-testid="rl-manifest-pre">{{ diagManifest }}</pre>
          </template>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="diagOpen = false">{{ t('common.close') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
  <div v-else-if="loading" class="rl-state-wrap" role="status">
    <v-progress-circular indeterminate color="primary" size="30" />
    <span>{{ t('common.loading') }}</span>
  </div>
  <div v-else class="rl-state-wrap" role="alert">
    <div class="rl-state-card">
      <div class="rl-state-icon" :class="notFound ? 'is-muted' : 'is-error'">
        <v-icon :icon="notFound ? 'mdi-folder-off-outline' : 'mdi-alert-circle-outline'" size="28" />
      </div>
      <h2>{{ notFound ? '作品组不存在或已删除' : '作品组读取失败' }}</h2>
      <p>{{ error || '当前链接对应的资源库作品组已不存在，可能已被移除或重建。' }}</p>
      <div class="rl-state-actions">
        <v-btn v-if="notFound" color="primary" variant="flat" prepend-icon="mdi-home-outline" to="/">返回资料库首页</v-btn>
        <v-btn v-else color="primary" variant="flat" prepend-icon="mdi-refresh" @click="load">{{ t('common.retry') }}</v-btn>
        <v-btn variant="tonal" @click="returnToSource">{{ t('common.back') }}</v-btn>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import TextAssemblyPanel from '../../components/resource-libraries/TextAssemblyPanel.vue'
import TextVariantPanel from '../../components/resource-libraries/TextVariantPanel.vue'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { isAxiosError } from 'axios'
import { useI18n } from 'vue-i18n'
import { useToast } from '../../composables/useToast'
import { usePageReturn } from '../../composables/usePageReturn'
import { extractApiError } from '../../utils/apiError'
import { getRun } from '../../api/endpoints'
import {
  mediaTypeLabel, organizationModeLabel, groupStatusLabel, syncStateLabel,
} from '../../utils/rlLabels'
import {
  getCollectionGroup, manualAdopt, setGroupLocks, reorderGroupEntries,
  uploadGroupCover, groupCoverUrl, syncGroupManifest, getGroupManifest,
  listScrapeSources, searchScrape, adoptScrape,
  type GroupDetail, type FileView, type ScrapeSource, type ScrapeSearchResult,
} from '../../api/resourceLibraries'

const { t } = useI18n()
const { toast } = useToast()
const route = useRoute()
const groupId = String(route.params.groupId)
// 返回箭头回到实际进入来源（统一首页/资产详情）；直达或刷新无来源时回落统一浏览首页。
const { returnToSource } = usePageReturn('/')

// 与后端受控测试提供者常量保持一致；仅用于页面“模拟”角标，不参与任何请求构造。
const controlledSource = 'controlled-library-source'
const lockableFields = ['title', 'summary', 'author', 'tagline', 'publishYear', 'tags', 'coverUrl', 'externalIds']

// LIBRARY-01 作业整合：版本组同步/诊断状态（从退役的独立资源库作业页迁入）
const syncing = ref(false)
const diagOpen = ref(false)
const diagLoading = ref(false)
const diagGroup = ref<GroupDetail | null>(null)
const diagManifest = ref('')
const diagError = ref('')

const group = ref<GroupDetail | null>(null)
const fragmentCoverage=computed(()=>{
  const value=group.value?.versionTraits.fragmentCoverage
  if(!value||typeof value!=='object'||Array.isArray(value))return null
  const coverage=value as Record<string,unknown>
  const numbers=(items:unknown)=>Array.isArray(items)?items.filter((item):item is number=>typeof item==='number'&&Number.isSafeInteger(item)):[]
  return {present:numbers(coverage.present),missing:numbers(coverage.missingExpected)}
})
const mainEntries = computed(() => (group.value?.entries ?? []).map(entry => ({ ...entry,
  files: entry.files.filter(file => !file.supplement?.kind),
})).filter(entry => entry.files.length > 0))
const looseMainFiles = computed(() => (group.value?.looseFiles ?? []).filter(file => !file.supplement?.kind))
const assemblyIsSelected = computed(() => {
  if(!group.value || group.value.versionTraits.readingSelection)return false
  const assembly=group.value.versionTraits.textAssembly as {sha256?:string}|undefined
  return !!assembly?.sha256 && [...mainEntries.value.flatMap(e=>e.files),...looseMainFiles.value].some(f=>f.assetFileId===group.value?.versionTraits.preferredReadingFileId && f.contentSha256===assembly.sha256)
})
const supplements = computed(() => [...(group.value?.entries.flatMap(entry => entry.files) ?? []),
  ...(group.value?.looseFiles ?? [])].filter(file => file.supplement?.kind))
function supplementLabel(kind: string) {
  return ({ SOUNDTRACK: '原声带', TRAILER: '预告', INTERVIEW: '访谈', AFTERWORD: '后日谈／后记', BONUS: '番外／特典', OTHER: '其他附属资源' } as Record<string,string>)[kind] ?? kind
}

const error = ref('')
const loading = ref(true)
const notFound = ref(false)
/**
 * 二轮返工 A7：人工资料行携带原始类型值，不再统一 String() 后全量字符串回写。
 * - tags：字符串数组专用 chip 编辑器，用户不手写 JSON；
 * - number/boolean：按原类型编辑与提交；
 * - structured（对象/其他数组/未知结构化字段）：只读展示并原样透传，普通保存绝不改其类型；
 * - string：沿用文本框。未修改行提交时与原值逐字节同型。
 */
type MetadataRow = {
  key: string
  kind: 'string' | 'number' | 'boolean' | 'tags' | 'structured'
  raw: unknown
  text: string
  booleanValue: boolean
  tags: string[]
}
const metadataRows = ref<MetadataRow[]>([])

function buildMetadataRow(key: string, value: unknown): MetadataRow {
  if (key === 'tags' && Array.isArray(value)) {
    return { key, kind: 'tags', raw: value, text: '', booleanValue: false, tags: value.map(v => String(v)) }
  }
  if (Array.isArray(value) || (value !== null && typeof value === 'object')) {
    return { key, kind: 'structured', raw: value, text: JSON.stringify(value, null, 2), booleanValue: false, tags: [] }
  }
  if (typeof value === 'number') {
    return { key, kind: 'number', raw: value, text: String(value), booleanValue: false, tags: [] }
  }
  if (typeof value === 'boolean') {
    return { key, kind: 'boolean', raw: value, text: '', booleanValue: value, tags: [] }
  }
  return { key, kind: 'string', raw: value, text: value === null || value === undefined ? '' : String(value), booleanValue: false, tags: [] }
}
const lockTitle = ref(false)
const lockSelection = ref<string[]>([])
const manualOverride = ref(false)
const automationLocked = ref(false)
const adopting = ref(false)
const locking = ref(false)
// 编辑操作统一收进弹窗；展示页保持只读浏览（与 AssetDetailView 既有详情编辑习惯一致）。
const editOpen = ref(false)
const coverUrl = ref(groupCoverUrl(groupId))
const coverLoaded = ref(true)

// 返工 R1：刮削面板状态
const scrapeSources = ref<ScrapeSource[]>([])
const scrapeSource = ref<string | null>(null)
const scrapeQuery = ref('')
const scrapeResults = ref<ScrapeSearchResult[]>([])
const scrapeSearched = ref(false)
const scraping = ref(false)
const adoptingScrape = ref<number | null>(null)

function syncColor(state: string) {
  return state === 'SYNCED' ? 'success' : state === 'PENDING_SYNC' ? 'warning' : state === 'CONFLICT' ? 'error' : 'info'
}

const ACCESS_LABEL_KEYS: Record<string, string> = {
  VERIFIED: 'accessVerified',
  HASH_MISMATCH: 'accessHashMismatch',
  MISSING: 'accessMissing',
  NODE_MISSING: 'accessNodeMissing',
  REMOTE_PRESENT_UNVERIFIED: 'accessRemotePresentUnverified',
  UNREADABLE: 'accessUnreadable',
}
function accessLabel(state: string) {
  // 返工 R6：状态枚举到 i18n 键显式映射，旧的字符串拼接会生成 accessVERIFIED
  // 这种不存在的键，页面直接泄露原始键名而不是人读标注。
  const key = ACCESS_LABEL_KEYS[state || 'UNREADABLE'] ?? 'accessUnreadable'
  return t(`resourceLibraries.${key}`)
}
function accessColor(state: string) {
  if (state === 'VERIFIED') return 'success'
  if (state === 'REMOTE_PRESENT_UNVERIFIED') return 'warning'
  if (state === 'UNREADABLE') return 'warning'
  return 'error'
}
function lockFieldLabel(field: string) {
  return t(`resourceLibraries.lockField${field.replace(/^./, c => c.toUpperCase())}`)
}
function isSimulated(result: ScrapeSearchResult) {
  return Boolean(result.extraData && (result.extraData as Record<string, unknown>).simulated)
}
function scrapeSummary(r: ScrapeSearchResult) {
  const d = r.assetDraft
  if (!d) return ''
  return [d.author, d.publishYear, (d.pendingTagNames || []).join('/')].filter(Boolean).join(' · ')
}

async function load() {
  loading.value = true
  error.value = ''
  notFound.value = false
  try {
    const { data } = await getCollectionGroup(groupId)
    group.value = data
    metadataRows.value = Object.entries(data.adoptedMetadata)
      .filter(([k]) => !k.startsWith('cover'))
      .map(([key, value]) => buildMetadataRow(key, value))
    lockTitle.value = data.lockedFields.includes('title')
    // R5：锁面板初始化为后端当前完整锁集合（含未知字段，提交时原样保留）
    lockSelection.value = [...data.lockedFields]
    automationLocked.value = data.automationLocked
    coverUrl.value = `${groupCoverUrl(groupId)}?ts=${Date.now()}`
    coverLoaded.value = true
    await loadScrapeSources()
  } catch (e) {
    const apiErr = extractApiError(e, t('toast.operationFailed'))
    notFound.value = (isAxiosError(e) && e.response?.status === 404) || /not found|不存在/i.test(apiErr.message)
    error.value = notFound.value ? '当前链接对应的资源库作品组已不存在，可能已被移除或重建。' : apiErr.message
  } finally {
    loading.value = false
  }
}

// LIBRARY-01 作业整合：版本组同步/诊断能力保留（原独立作业页退役）。
// /sync 是异步维护作业：提交只代表已受理，必须跟踪到实际写回终态再按权威 syncState 提示成功或具体阶段失败。
let syncAlive = true
onBeforeUnmount(() => { syncAlive = false })
async function syncManifest() {
  if (syncing.value) return
  syncing.value = true
  try {
    const { data } = await syncGroupManifest(groupId)
    const runId = typeof data?.runId === 'string' && data.runId ? data.runId : null
    if (!runId) {
      await load()
      if (group.value?.syncState === 'SYNCED') toast.success(t('resourceLibraries.syncDone'))
      else toast.error(group.value?.lastSyncError || t('resourceLibraries.syncStillPending'))
      return
    }
    toast.info(t('resourceLibraries.syncAccepted'))
    const terminal = new Set(['SUCCESS', 'WARN', 'FAILED', 'CANCELLED', 'COMPLETED'])
    let finished = false
    for (let i = 0; i < 40 && syncAlive; i++) {
      await new Promise(resolve => setTimeout(resolve, 1000))
      if (!syncAlive) return
      try {
        const runRes = await getRun(runId)
        const st = runRes.data?.status
        if (st && terminal.has(st)) { finished = true; break }
      } catch { /* 继续轮询直至超时 */ }
    }
    if (!syncAlive) return
    await load()
    if (group.value?.syncState === 'SYNCED') {
      toast.success(t('resourceLibraries.syncDone'))
    } else if (finished) {
      toast.error(group.value?.lastSyncError || t('resourceLibraries.syncStillPending'))
    } else {
      toast.info(t('resourceLibraries.syncTimeout'))
    }
  } catch (e) {
    // 失败保留服务端记录的具体原因；同时回读状态，避免页面停在旧 chip 上。
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
    await load()
  } finally {
    if (syncAlive) syncing.value = false
  }
}

function shortHash(sha: string) { return sha.length > 12 ? `${sha.slice(0, 8)}…` : sha }

function readSourceLabel(source: string) {
  if (source === 'CACHE') return t('resourceLibraries.readSourceCACHE')
  if (source === 'FORMAL') return t('resourceLibraries.readSourceFORMAL')
  return t('resourceLibraries.readSourceUNAVAILABLE')
}
function readSourceColor(source: string) {
  if (source === 'CACHE') return 'info'
  if (source === 'FORMAL') return 'success'
  return 'warning'
}

async function openDiagnostic() {
  diagOpen.value = true
  diagLoading.value = true
  diagError.value = ''
  try {
    const [{ data: detail }, { data: manifest }] = await Promise.all([
      getCollectionGroup(groupId), getGroupManifest(groupId),
    ])
    diagGroup.value = detail
    diagManifest.value = typeof manifest === 'string' ? manifest : JSON.stringify(manifest, null, 2)
  } catch (e) {
    diagError.value = extractApiError(e, t('toast.operationFailed')).message
  } finally {
    diagLoading.value = false
  }
}

async function loadScrapeSources() {
  try {
    const { data } = await listScrapeSources(groupId)
    scrapeSources.value = data
    if (data.length && !data.some(s => s.source === scrapeSource.value)) {
      scrapeSource.value = data[0].source
    }
  } catch (e) {
    // 来源列表失败不阻断详情页主流程，只在刮削卡片内如实呈现
    scrapeSources.value = []
  }
}

async function runScrape() {
  if (!scrapeSource.value) return
  scraping.value = true
  scrapeSearched.value = false
  try {
    const { data } = await searchScrape(groupId, scrapeSource.value, scrapeQuery.value.trim() || undefined)
    scrapeResults.value = data
    scrapeSearched.value = true
  } catch (e) {
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
  } finally {
    scraping.value = false
  }
}

async function adoptResult(result: ScrapeSearchResult, index: number) {
  if (!scrapeSource.value || !result.assetDraft) return
  adoptingScrape.value = index
  try {
    const { data } = await adoptScrape(groupId, scrapeSource.value, result)
    toast.success(t('resourceLibraries.scrapeAdopted'))
    const skipped = (data as Record<string, unknown>).lockedSkipped
    if (Array.isArray(skipped) && skipped.length) {
      toast.warning(`${t('resourceLibraries.lockedFields')}: ${skipped.join(', ')}`)
    }
    scrapeResults.value = []
    scrapeSearched.value = false
    await load()
  } catch (e) {
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
  } finally {
    adoptingScrape.value = null
  }
}

async function submitAdopt() {
  if (!group.value) return
  const patch: Record<string, unknown> = { _manualOverride: manualOverride.value }
  for (const row of metadataRows.value) {
    const key = row.key.trim()
    if (!key) continue
    switch (row.kind) {
      case 'tags':
        // chip 编辑器产出真正的字符串数组，不要求用户手写 JSON。
        patch[key] = [...row.tags]
        break
      case 'structured':
        // 未提供结构化编辑器：原样透传加载时的同型原值，普通保存不可能把对象/数组改成字符串。
        patch[key] = row.raw
        break
      case 'boolean':
        patch[key] = row.booleanValue
        break
      case 'number': {
        if (row.text === String(row.raw)) {
          patch[key] = row.raw // 未修改：提交原始数字，类型与值都不变
        } else {
          const parsed = Number(row.text)
          patch[key] = Number.isFinite(parsed) ? parsed : row.text
        }
        break
      }
      default:
        // B3：null 原值且文本框未被编辑时保留 null（无修改保存值与类型不变）；
        // 用户显式输入后 row.text 非空，按正常输入语义作为字符串提交。
        if (row.kind === 'string' && row.raw === null && row.text === '') {
          patch[key] = null
        } else {
          patch[key] = row.text
        }
    }
  }
  adopting.value = true
  try {
    await manualAdopt(groupId, patch, lockTitle.value ? ['title'] : [])
    toast.success(t('resourceLibraries.adoptSuccess'))
    await load()
  } catch (e) {
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
  } finally {
    adopting.value = false
  }
}

async function submitLocks() {
  if (!group.value) return
  locking.value = true
  try {
    // R5：提交的是用户期望的完整锁集合，未勾选即移除；后端同样按全量集合落库
    await setGroupLocks(groupId, [...new Set(lockSelection.value)], automationLocked.value)
    toast.success(t('resourceLibraries.lockSuccess'))
    await load()
  } catch (e) {
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
  } finally {
    locking.value = false
  }
}

async function move(index: number, delta: number) {
  if (!group.value) return
  const entries = [...group.value.entries]
  const target = index + delta
  if (target < 0 || target >= entries.length) return
  ;[entries[index], entries[target]] = [entries[target], entries[index]]
  try {
    await reorderGroupEntries(groupId, entries.map(e => e.id))
    toast.success(t('resourceLibraries.reorderSuccess'))
    await load()
  } catch (e) {
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
  }
}

async function onCover(files: File | File[] | null) {
  const file = Array.isArray(files) ? files[0] : files
  if (!file) return
  try {
    await uploadGroupCover(groupId, file)
    toast.success(t('resourceLibraries.coverSuccess'))
    await load()
  } catch (e) {
    toast.error(extractApiError(e, t('toast.operationFailed')).message)
  }
}

onMounted(load)
</script>

<style scoped>
.rl-page { width: 100%; max-width: none; margin: 0; padding: 24px 32px 40px; }
.rl-toolbar { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; flex-wrap: wrap; margin-bottom: 20px; padding-bottom: 16px; border-bottom: 1px solid rgb(var(--v-theme-border-color)); }
.rl-eyebrow { display: block; font-size: 11.5px; color: rgb(var(--v-theme-on-surface-variant)); margin-bottom: 4px; }
.rl-toolbar h1 { font-family: inherit; margin: 0 0 6px; font-size: 22px; font-weight: 600; }
.rl-subtitle { margin: 4px 0 0; display: flex; align-items: center; flex-wrap: wrap; gap: 4px; }
.rl-toolbar-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.rl-files { display: flex; flex-direction: column; align-items: flex-start; max-width: 580px; }
.rl-empty { color: rgb(var(--v-theme-on-surface-variant)); padding: 12px; text-align: center; }
.rl-scrape-item { align-items: flex-start; }
.rl-edit-card { max-height: 90vh; }
.rl-edit-section { padding: 14px 0; border-top: 1px solid rgb(var(--v-border-color)); }
.rl-edit-section:first-of-type { border-top: 0; padding-top: 4px; }
.rl-edit-section-title { font-size: .82rem; font-weight: 700; letter-spacing: .4px; margin: 0 0 12px;
  color: rgb(var(--v-theme-on-surface-variant)); text-transform: uppercase; }
.rl-manifest { max-height: 50vh; overflow: auto; font-size: .78rem;
  white-space: pre-wrap; word-break: break-all; }
.rl-hash, .mono { font-family: var(--font-mono, monospace); }
.rl-state-wrap { min-height: 60vh; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 12px; padding: 48px 24px; color: rgb(var(--v-theme-on-surface-variant)); }
.rl-state-card { width: 100%; max-width: 460px; padding: 32px 28px; border-radius: 16px; border: 1px solid rgb(var(--v-theme-border-color)); background: rgb(var(--v-theme-surface)); display: flex; flex-direction: column; align-items: center; text-align: center; gap: 12px; }
.rl-state-icon { width: 56px; height: 56px; border-radius: 16px; display: grid; place-items: center; margin-bottom: 4px; }
.rl-state-icon.is-muted { background: rgb(var(--v-theme-surface-variant)); color: rgb(var(--v-theme-on-surface-variant)); }
.rl-state-icon.is-error { background: rgba(var(--v-theme-error), .14); color: rgb(var(--v-theme-error)); }
.rl-state-card h2 { margin: 0; font-family: inherit; font-size: 18px; font-weight: 600; color: rgb(var(--v-theme-on-surface)); }
.rl-state-card p { margin: 0; font-size: 13.5px; line-height: 1.65; color: rgb(var(--v-theme-on-surface-variant)); }
.rl-state-actions { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 10px; margin-top: 8px; }
</style>
