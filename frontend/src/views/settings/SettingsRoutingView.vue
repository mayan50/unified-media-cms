<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { getStorageRoutings, createStorageRouting, updateStorageRouting, deleteStorageRouting, getStorageNodes } from '../../api/endpoints'
import { useToast } from '../../composables/useToast'
import { mediaCategoryOptionsWithAll, attachmentRoleOptionsWithAll, getAttachmentRoleColor } from '@/constants/media'
import { computed } from 'vue'
import type { StorageRouting, StorageNode } from '../../api/types'

const { t } = useI18n()

const { toast } = useToast()
const routings = ref<StorageRouting[]>([])
const nodes = ref<StorageNode[]>([])
const loading = ref(false)
const viewMode = ref<'card' | 'table'>('card')
const dialogVisible = ref(false)
const confirmVisible = ref(false)
const confirmId = ref('')
const editId = ref<string | null>(null)
const form = ref({
  mediaCategory: 'ALL', attachmentRole: 'ALL',
  pathTemplate: '{{material.role}}/{{material.fileName}}', priority: 0, primaryNodeId: ''
})

onMounted(() => { fetchRoutings(); fetchNodes() })

async function fetchRoutings() {
  loading.value = true
  try { const { data } = await getStorageRoutings(); routings.value = data } finally { loading.value = false }
}
async function fetchNodes() {
  try { const { data } = await getStorageNodes(); nodes.value = data } catch { /* */ }
}

function openNew() {
  editId.value = null
  form.value = { mediaCategory: 'ALL', attachmentRole: 'ALL', pathTemplate: '{{material.role}}/{{material.fileName}}', priority: 0, primaryNodeId: nodes.value[0]?.id || '' }
  dialogVisible.value = true
}
function openEdit(r: StorageRouting) {
  editId.value = r.id
  form.value = {
    mediaCategory: r.mediaCategory, attachmentRole: r.attachmentRole,
    pathTemplate: r.pathTemplate, priority: r.priority,
    primaryNodeId: r.primaryNodeId || ''
  }
  dialogVisible.value = true
}

async function save() {
  const payload = {
    mediaCategory: form.value.mediaCategory,
    attachmentRole: form.value.attachmentRole,
    pathTemplate: form.value.pathTemplate,
    priority: form.value.priority,
    primaryNodeId: form.value.primaryNodeId
  }
  try {
    if (editId.value) {
      await updateStorageRouting(editId.value, payload)
      toast.success(t('toast.updated'))
    } else {
      await createStorageRouting(payload)
      toast.success(t('toast.created'))
    }
    dialogVisible.value = false; fetchRoutings()
  } catch { toast.error(t('assetDetail.saveFailed')) }
}

function askDelete(id: string) { confirmId.value = id; confirmVisible.value = true }
async function doDelete() {
  try { await deleteStorageRouting(confirmId.value); toast.success(t('toast.deleted')); fetchRoutings() } catch { toast.error(t('toast.deleteFailed')) }
  confirmVisible.value = false
}

const categoryOptions = computed(() => mediaCategoryOptionsWithAll())
const roleOptions = computed(() => attachmentRoleOptionsWithAll())

function catLabel(c: string) { return c === 'ALL' ? t('common.all') : c }
function roleLabel(r: string) {
  const m: Record<string, string> = { ALL: t('common.all'), COVER: t('settings.roleCover'), BACKDROP: t('settings.roleBackdrop'), THUMBNAIL: t('settings.roleThumbnail'), SUBTITLE: t('settings.roleSubtitle'), TRAILER: t('settings.roleTrailer'), ATTACHMENT: t('settings.roleAttachment'), SOURCE: t('settings.roleSource') }
  return m[r] || r
}
function catColor(c: string) { return c === 'ALL' ? 'grey' : 'primary' }
function roleColor(r: string) { return getAttachmentRoleColor(r) }

function scoreHint(r: StorageRouting) {
  const catScore = r.mediaCategory === 'ALL' ? 0 : 100
  const roleScore = r.attachmentRole === 'ALL' ? 0 : 100
  return `${catScore}+${roleScore}+${r.priority} = ${catScore + roleScore + r.priority}`
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <h3>{{ t('settings.routingRules') }}</h3>
      <div class="page-toolbar-right">
        <div class="view-toggle mr-3">
          <v-btn icon="mdi-view-grid" size="small" :variant="viewMode === 'card' ? 'tonal' : 'plain'" :color="viewMode === 'card' ? 'primary' : undefined" @click="viewMode = 'card'" />
          <v-btn icon="mdi-view-list" size="small" :variant="viewMode === 'table' ? 'tonal' : 'plain'" :color="viewMode === 'table' ? 'primary' : undefined" @click="viewMode = 'table'" />
        </div>
        <v-btn color="primary" size="small" prepend-icon="mdi-plus" @click="openNew">{{ t('settings.createRouting') }}</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="loading" indeterminate color="primary" />

    <!-- Card View -->
    <div v-if="viewMode === 'card'" class="page-cards">
      <div v-for="r in routings" :key="r.id" class="page-card">
        <div class="page-card-top">
          <div>
            <div class="page-card-name" style="display:flex;gap:6px;align-items:center">
              <v-chip size="x-small" :color="catColor(r.mediaCategory)" variant="tonal">{{ catLabel(r.mediaCategory) }}</v-chip>
              <v-chip size="x-small" :color="roleColor(r.attachmentRole)" variant="tonal">{{ roleLabel(r.attachmentRole) }}</v-chip>
            </div>
          </div>
          <div class="page-card-actions">
            <v-btn icon="mdi-pencil" size="x-small" variant="tonal" color="primary" @click="openEdit(r)" :title="t('common.edit')" />
            <v-btn icon="mdi-delete" size="x-small" variant="tonal" color="error" @click="askDelete(r.id)" :title="t('common.delete')" />
          </div>
        </div>
        <div class="rt-card-body">
          <div class="rt-card-row">
            <span class="rt-card-label">{{ t('settings.targetNode') }}</span>
            <span class="rt-card-value">{{ r.primaryNodeName || '-' }}</span>
          </div>
          <div class="rt-card-row">
            <span class="rt-card-label">{{ t('settings.pathTemplate') }}</span>
            <code class="rt-card-code">{{ r.pathTemplate }}</code>
          </div>
          <div class="rt-card-row">
            <span class="rt-card-label">{{ t('settings.weightScore') }}</span>
            <span class="rt-card-value">{{ scoreHint(r) }}</span>
          </div>
        </div>
      </div>
      <div v-if="!routings.length && !loading" class="text-caption text-disabled text-center py-8" style="grid-column:1/-1">{{ t('settings.noRoutingRules') }}</div>
    </div>

    <!-- Table View -->
    <div v-else class="page-body">
      <div class="page-table-wrap">
        <v-table density="compact" hover>
          <thead>
            <tr>
              <th>{{ t('assetDetail.category') }}</th>
              <th>{{ t('settings.attachmentRole') }}</th>
              <th>{{ t('settings.targetNode') }}</th>
              <th>{{ t('settings.pathTemplate') }}</th>
              <th>{{ t('settings.priority') }}</th>
              <th style="width:100px">{{ t('common.action') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in routings" :key="r.id">
              <td><v-chip size="x-small" :color="catColor(r.mediaCategory)" variant="tonal">{{ catLabel(r.mediaCategory) }}</v-chip></td>
              <td><v-chip size="x-small" :color="roleColor(r.attachmentRole)" variant="tonal">{{ roleLabel(r.attachmentRole) }}</v-chip></td>
              <td>{{ r.primaryNodeName || '-' }}</td>
              <td><code class="rt-table-code">{{ r.pathTemplate }}</code></td>
              <td><span class="text-caption">{{ scoreHint(r) }}</span></td>
              <td>
                <v-btn icon="mdi-pencil" size="x-small" variant="plain" color="primary" @click="openEdit(r)" />
                <v-btn icon="mdi-delete" size="x-small" variant="plain" color="error" @click="askDelete(r.id)" />
              </td>
            </tr>
            <tr v-if="!routings.length && !loading"><td colspan="6" class="text-center text-disabled py-4">{{ t('settings.noRoutingRules') }}</td></tr>
          </tbody>
        </v-table>
      </div>

      <!-- 权重积分法说明 -->
      <div class="rt-hint page-card mt-4">
        <div class="rt-hint-title">
          <v-icon icon="mdi-information-outline" size="18" color="primary" />
          <span>{{ t('settings.weightScore') }}</span>
        </div>
        <div class="rt-hint-body">
          <div class="rt-hint-row">{{ t('settings.weightExactMatch') }} Category → <strong>+100</strong>，ALL → <strong>+0</strong></div>
          <div class="rt-hint-row">{{ t('settings.weightExactMatch') }} Role → <strong>+100</strong>，ALL → <strong>+0</strong></div>
          <div class="rt-hint-row">{{ t('settings.configuredPriority') }} → <strong>+n</strong></div>
          <div class="rt-hint-row mt-2">{{ t('settings.weightFinal') }}：<strong>{{ t('settings.weightExactMatch') }}(200+n)</strong> &gt; {{ t('settings.weightOneAll') }}(100+n) &gt; {{ t('settings.weightBothAll') }}(0+n)</div>
        </div>
      </div>
    </div>

    <!-- Dialog -->
    <v-dialog v-model="dialogVisible" max-width="560">
      <v-card>
        <v-card-title>{{ editId ? t('settings.editRouting') : t('settings.createRouting') }}</v-card-title>
        <v-card-text>
          <v-select v-model="form.mediaCategory" :label="t('settings.categories')" :items="categoryOptions" class="mb-3" />
          <v-select v-model="form.attachmentRole" :label="t('settings.routing')" :items="roleOptions" class="mb-3" />
          <v-select v-model="form.primaryNodeId" :label="t('settings.migrationTarget')" :items="nodes" item-title="name" item-value="id" class="mb-3" />
          <v-text-field v-model="form.pathTemplate" :label="t('settings.pathTemplate')" class="mb-1" />
          <div class="rt-template-hint">
            <div class="rt-hint-title">
              <v-icon icon="mdi-information-outline" size="14" color="primary" />
              <span>{{ t('settings.pathTemplateSyntax') }}</span>
            </div>
            <div class="rt-hint-body">
              <div class="rt-hint-section">{{ t('settings.availableVariables') }}</div>
              <div class="rt-hint-row"><code>material.role</code> — {{ t('settings.varMaterialRole') }}</div>
              <div class="rt-hint-row"><code>material.fileName</code> — {{ t('settings.varMaterialFileName') }}</div>
              <div class="rt-hint-row"><code>material.ext</code> — {{ t('settings.varMaterialExt') }}</div>
              <div class="rt-hint-row"><code>asset.title</code> — {{ t('settings.varAssetTitle') }}</div>
              <div class="rt-hint-row"><code>asset.mediaType</code> — {{ t('settings.varAssetMediaType') }}</div>
              <div class="rt-hint-row"><code>asset.id</code> — {{ t('settings.varAssetId') }}</div>
              <div class="rt-hint-section mt-2">{{ t('settings.examples') }}</div>
              <div class="rt-hint-row"><code v-pre>{{material.role}}/{{material.fileName}}</code></div>
              <div class="rt-hint-row"><code v-pre>{{asset.title}}/{{material.role}}.{{material.ext}}</code></div>
              <div class="rt-hint-row"><code v-pre>{% if asset.series %}{{asset.series}}/{% endif %}{{material.role}}/{{material.fileName}}</code></div>
              <div class="rt-hint-more">
                {{ t('settings.moreDocs') }}
                <a href="https://pebbletemplates.io/" target="_blank" rel="noopener">{{ t('settings.pebbleDocs') }} ↗</a>
              </div>
            </div>
          </div>
          <v-text-field v-model.number="form.priority" :label="t('settings.priority')" type="number" :hint="t('settings.priorityHint')" persistent-hint class="mt-3" />
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="dialogVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="primary" @click="save">{{ editId ? t('common.update') : t('common.create') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm Delete -->
    <v-dialog v-model="confirmVisible" max-width="400" persistent>
      <v-card>
        <v-card-title>{{ t('dialog.confirmDelete') }}</v-card-title>
        <v-card-text>{{ t('settings.deleteRoutingConfirm') }}</v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmVisible = false">{{ t('common.cancel') }}</v-btn>
          <v-btn color="error" @click="doDelete">{{ t('common.delete') }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
/* 卡片内行布局 */
.rt-card-body { display: flex; flex-direction: column; gap: 6px; }
.rt-card-row { display: flex; align-items: baseline; gap: 8px; }
.rt-card-label { font-size: 11px; color: rgb(var(--v-theme-secondary)); min-width: 56px; flex-shrink: 0; }
.rt-card-value { font-size: 13px; }
.rt-card-code {
  font-size: 11px; font-family: 'JetBrains Mono', monospace;
  background: rgb(var(--v-theme-surface-variant)); padding: 2px 6px; border-radius: 4px;
  word-break: break-all;
}
.rt-table-code { font-size: 11px; font-family: 'JetBrains Mono', monospace; }

/* 权重说明卡片 */
.rt-hint { max-width: 520px; }
.rt-hint-title { display: flex; align-items: center; gap: 6px; font-size: 13px; font-weight: 600; margin-bottom: 8px; }
.rt-hint-body { font-size: 12px; color: rgb(var(--v-theme-secondary)); line-height: 1.8; }
.rt-hint-row { padding-left: 4px; }

/* 模板提示 */
.rt-template-hint {
  padding: 10px 12px; background: rgb(var(--v-theme-surface-variant)); border-radius: 8px; margin-bottom: 8px;
}
.rt-template-hint .rt-hint-title { font-size: 12px; font-weight: 600; margin-bottom: 6px; }
.rt-hint-link { font-size: 11px; color: rgb(var(--v-theme-primary)); text-decoration: none; margin-left: auto; }
.rt-hint-link:hover { text-decoration: underline; }
.rt-hint-section { font-size: 11px; font-weight: 600; color: rgb(var(--v-theme-on-surface)); margin-bottom: 2px; }
.rt-template-hint .rt-hint-body { font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); line-height: 1.7; }
.rt-template-hint code {
  font-family: 'JetBrains Mono', monospace; font-size: 10.5px;
  background: rgb(var(--v-theme-background)); padding: 1px 5px; border-radius: 3px;
  color: rgb(var(--v-theme-on-surface));
}
.rt-hint-more {
  margin-top: 6px; font-size: 11px; color: rgb(var(--v-theme-on-surface-variant));
}
.rt-hint-more a {
  color: rgb(var(--v-theme-primary)); text-decoration: none;
}
.rt-hint-more a:hover { text-decoration: underline; }
</style>
