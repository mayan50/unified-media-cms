<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import api from '../../api/index'
import type { PluginInfo } from '../../api/types'
import { useToast } from '../../composables/useToast'
import { extractApiError } from '../../utils/apiError'
import PluginConfigurationDialog from '../../components/settings/PluginConfigurationDialog.vue'
import PluginToolDialog from '../../components/tools/PluginToolDialog.vue'
import {hasPluginConfiguration} from '../../components/settings/pluginConfigurationEditors'

const { t } = useI18n()
const { toast } = useToast()

const plugins = ref<PluginInfo[]>([])
const loading = ref(false)
const reloading = ref(false)
const busy = computed(() => loading.value || reloading.value)
const loadError = ref('')
const reloadError = ref('')
const awaitingReloadList = ref(false)
const pluginActionsDisabled = computed(() => busy.value || awaitingReloadList.value)
const viewMode = ref<'card' | 'table'>('card')
const configuringPlugin = ref<PluginInfo | null>(null)
const configurationBusy = ref(false)
const route=useRoute()
const router=useRouter()
const toolOpen=computed(()=>typeof route.query.tool==='string')
const toolId=computed(()=>typeof route.query.tool==='string'?route.query.tool:'')
const toolJobId=computed(()=>typeof route.query.job==='string'?route.query.job:undefined)
function openTool(id:string|null|undefined){
  if(!id)return
  void router.push({query:{...route.query,tool:id,job:undefined}})
}
function closeTool(){
  const {tool:_tool,job:_job,...query}=route.query
  void router.replace({query})
}
function showToolJob(value:{toolId:string;jobId:string}){
  if(route.query.tool===value.toolId&&route.query.job===value.jobId)return
  void router.replace({query:{...route.query,tool:value.toolId,job:value.jobId}})
}
const reloadBlocked = ref(false)
let mounted = true
onBeforeUnmount(() => { mounted = false })
// Only advertise configuration editors that are actually implemented.
function storageProvider(plugin:PluginInfo){return plugin.capabilities.some(capability=>capability.category==='storage')}
function configurable(plugin:PluginInfo) { return hasPluginConfiguration(plugin) }

const selectedCategory = ref('ALL')
function category(plugin: PluginInfo) {
  if(plugin.webSearch)return 'webSearch'
  const categories=plugin.capabilities.map(capability=>capability.category)
  for(const value of ['extraction','metadata','analysis','conversion','storage','reading','tool'] as const)
    if(categories.includes(value))return value
  return 'other'
}
const pluginGroups = computed(() => ['extraction','metadata','webSearch','analysis','conversion','storage','reading','tool','flow','other'].map(key => ({
  key, title: t(`pluginPresentation.group_${key}`),
  items: plugins.value.filter(p => !p.webSearch && p.pluginId !== 'core' && !['flow','reading'].includes(category(p)) && category(p) === key),
})).filter(group => group.items.length))
const allPluginCount = computed(() => plugins.value.filter(p => !p.webSearch && p.pluginId !== 'core' && !['flow','reading'].includes(category(p))).length)
const visiblePlugins = computed(() => plugins.value.filter(p => !p.webSearch && p.pluginId !== 'core' && !['flow','reading'].includes(category(p)) && (selectedCategory.value==='ALL' || category(p)===selectedCategory.value)))

async function fetchPlugins() {
  if (!mounted || loading.value || configurationBusy.value) return false
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await api.get('/plugins')
    if (!mounted) return false
    plugins.value = data || []
    awaitingReloadList.value = false
    if (selectedCategory.value !== 'ALL' && !pluginGroups.value.some(group => group.key === selectedCategory.value)) selectedCategory.value = 'ALL'
    if(typeof route.query.configure==='string') {
      const requested=plugins.value.find(plugin=>plugin.pluginId===route.query.configure)
      if(requested?.webSearch) { await router.replace({path:'/settings/internet-metadata',query:{provider:requested.pluginId}}); return true }
      configuringPlugin.value=requested&&configurable(requested)?requested:null
    }
    return true
  } catch (e: unknown) {
    if (mounted) loadError.value = extractApiError(e, t('settings.pluginLoadFailed')).message
    return false
  } finally {
    loading.value = false
  }
}

async function handleReload() {
  if (pluginActionsDisabled.value || configurationBusy.value) return
  reloadBlocked.value = false
  reloadError.value = ''
  reloading.value = true
  try {
    await api.post('/plugins/reload')
    if (!mounted) return
    awaitingReloadList.value = true
    if (await fetchPlugins()) toast.success(t('settings.pluginReloadSuccess'))
  } catch (e: unknown) {
    if (!mounted) return
    const failure = extractApiError(e, t('settings.pluginReloadFailed'))
    if (failure.code === 'PLUGIN_RELOAD_ACTIVE_RUN') reloadBlocked.value = true
    else reloadError.value = failure.message
  } finally {
    reloading.value = false
  }
}

function stateLabel(state: string) {
  const key = {
    STARTED: 'settings.pluginStateStarted',
    STOPPED: 'settings.pluginStateStopped',
    RESOLVED: 'settings.pluginStateResolved',
    DISABLED: 'settings.pluginStateDisabled',
    CREATED: 'settings.pluginStateCreated',
    FAILED: 'settings.pluginStateFailed',
  }[state]
  return key ? t(key) : state
}

function stateColor(state: string) {
  if (state === 'STARTED') return 'success'
  if (state === 'FAILED') return 'error'
  if (state === 'DISABLED' || state === 'STOPPED') return 'warning'
  return 'info'
}

onMounted(fetchPlugins)
</script>

<template>
  <div class="page-view plugin-settings">
    <div class="page-toolbar page-heading">
      <div>
        <h1>{{ t('settings.pluginManagement') }}</h1>
        <p class="page-heading-description">{{ t('settings.pluginManagementHint') }}</p>
      </div>
      <div class="page-toolbar-right">
        <div class="view-toggle mr-3">
          <v-btn icon="mdi-view-grid" :aria-label="t('pluginPresentation.cardView')" :aria-pressed="viewMode==='card'" size="small" :variant="viewMode === 'card' ? 'tonal' : 'plain'" :color="viewMode === 'card' ? 'primary' : undefined" @click="viewMode = 'card'" />
          <v-btn icon="mdi-view-list" :aria-label="t('pluginPresentation.tableView')" :aria-pressed="viewMode==='table'" size="small" :variant="viewMode === 'table' ? 'tonal' : 'plain'" :color="viewMode === 'table' ? 'primary' : undefined" @click="viewMode = 'table'" />
        </div>
        <v-btn color="primary" prepend-icon="mdi-refresh" :loading="reloading" :disabled="pluginActionsDisabled || configurationBusy" @click="handleReload">{{ t('settings.scanAndReload') }}</v-btn>
      </div>
    </div>

    <v-progress-linear v-if="busy" indeterminate color="primary" />
    <div class="page-body plugin-scroll">
    <v-alert v-if="loadError" :type="awaitingReloadList ? 'warning' : 'error'" role="alert" variant="tonal" density="compact" class="plugin-feedback" data-testid="plugin-list-error">
      <template v-if="awaitingReloadList"><strong>{{t('settings.pluginReloadListFailed')}}</strong><br></template>
      {{loadError}}
      <template #append><v-btn variant="text" size="small" :disabled="busy" @click="fetchPlugins">{{t('settings.pluginReloadList')}}</v-btn></template>
    </v-alert>
    <v-alert v-if="reloadError" role="alert" type="error" variant="tonal" density="compact" class="plugin-feedback">{{reloadError}}</v-alert>
    <v-alert v-if="reloadBlocked" type="warning" variant="tonal" density="compact" class="plugin-feedback">
      {{ t('pluginPresentation.reloadBlocked') }}
      <v-btn to="/workshop/pipeline/jobs?status=ATTENTION" variant="text" size="small">{{ t('pluginPresentation.openRecords') }}</v-btn>
    </v-alert>
    <v-chip-group v-model="selectedCategory" mandatory column class="plugin-filters" selected-class="text-primary">
      <v-chip value="ALL" variant="tonal" role="button" :aria-pressed="selectedCategory === 'ALL'">{{ t('pluginPresentation.all') }}<template v-if="allPluginCount"> · {{ allPluginCount }}</template></v-chip>
      <v-chip v-for="group in pluginGroups" :key="group.key" :value="group.key" variant="tonal" role="button" :aria-pressed="selectedCategory === group.key">{{ group.title }} · {{ group.items.length }}</v-chip>
    </v-chip-group>

    <div v-if="viewMode === 'card'">
      <section class="plugin-group">
        <div class="page-cards">
          <div v-for="p in visiblePlugins" :key="p.pluginId" class="page-card plugin-card">
            <div class="page-card-top">
              <div class="plugin-title-block">
                <div class="page-card-name">{{ p.name || p.pluginId }}</div>
                <div class="plugin-description">{{ p.description || t('settings.noDescription') }}</div>
              </div>
              <div class="page-card-actions">
                <v-chip v-if="p.state !== 'STARTED'" class="plugin-status" size="x-small" :color="stateColor(p.state)" variant="tonal">{{ stateLabel(p.state) }}</v-chip>
                <span v-if="p.version" class="plugin-version-text">v{{ p.version }}</span>
              </div>
            </div>

            <div v-if="storageProvider(p) || p.capabilities.some(c=>c.category==='tool') || configurable(p)" class="plugin-config-actions">
              <v-btn v-if="storageProvider(p)" to="/settings/storage" size="small" variant="tonal" prepend-icon="mdi-cloud-outline">{{t('storageLogin.connections')}}</v-btn>
              <v-btn v-for="tool in p.capabilities.filter(c=>c.category==='tool')" :key="tool.configurationId??tool.label" :disabled="pluginActionsDisabled || !tool.configurationId" @click="openTool(tool.configurationId)" size="small" variant="tonal" color="primary" prepend-icon="mdi-application-outline">{{t('pluginTools.open')}}</v-btn>
              <v-btn v-if="configurable(p)" size="small" variant="tonal" color="primary" prepend-icon="mdi-cog-outline"
                :disabled="pluginActionsDisabled"
                :aria-label="t('coverStyle.configurePlugin', { name: p.name || p.pluginId })"
                @click="configuringPlugin = p">{{ t('coverStyle.configure') }}</v-btn>
            </div>
          </div>
        </div>
      </section>

      <div v-if="!visiblePlugins.length && !busy && !loadError" class="text-caption plugin-muted text-center py-8">
        {{ t('settings.noPlugins') }}
      </div>
    </div>

    <div v-else>
      <div class="page-table-wrap">
        <v-table density="compact" hover>
          <thead>
            <tr>
              <th>{{ t('common.name') }}</th>
              <th>{{ t('common.description') }}</th>
              <th>{{ t('common.status') }}</th>
              <th>{{ t('coverStyle.configure') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="p in visiblePlugins" :key="p.pluginId">
              <td>
                <div class="fw-medium">{{ p.name || p.pluginId }}</div>
                <div v-if="p.version" class="text-caption plugin-muted">v{{ p.version }}</div>
              </td>
              <td class="text-caption">{{ p.description || '-' }}</td>
              <td><v-chip class="plugin-status" size="x-small" :color="stateColor(p.state)" variant="tonal">{{ p.webSearch && p.state === 'STARTED' ? t('webSearch.loaded') : stateLabel(p.state) }}</v-chip></td>
              <td><v-btn v-for="tool in p.capabilities.filter(c=>c.category==='tool')" :key="tool.configurationId??tool.label" :disabled="pluginActionsDisabled || !tool.configurationId" @click="openTool(tool.configurationId)" size="small" variant="tonal">{{t('pluginTools.open')}}</v-btn><v-btn v-if="storageProvider(p)" to="/settings/storage" size="small" variant="tonal">{{t('storageLogin.connections')}}</v-btn><v-btn v-if="configurable(p)" size="small" variant="tonal" color="primary"
                :disabled="pluginActionsDisabled"
                prepend-icon="mdi-cog-outline" :aria-label="t('coverStyle.configurePlugin', { name: p.name || p.pluginId })"
                @click="configuringPlugin = p">{{ t('coverStyle.configure') }}</v-btn></td>
            </tr>
            <tr v-if="!visiblePlugins.length && !busy && !loadError"><td colspan="4" class="text-center plugin-muted py-8">{{ t('settings.noPlugins') }}</td></tr>
          </tbody>
        </v-table>
      </div>
    </div>
    </div>
    <PluginToolDialog v-if="toolOpen" :key="toolId" :tool-id="toolId" :job-id="toolJobId" @close="closeTool" @job="showToolJob"/>
    <PluginConfigurationDialog :model-value="configuringPlugin" @update:model-value="configuringPlugin=null" @busy="configurationBusy=$event"/>
  </div>
</template>

<style scoped>
.plugin-group { margin-bottom: 28px; }
.plugin-muted {color:rgb(var(--v-theme-on-surface-variant));}
.plugin-status :deep(.v-chip__content) {color:rgb(var(--v-theme-on-surface));}
.plugin-feedback {margin-block:0 12px;}
.plugin-feedback :deep(.v-alert__content) {color:rgb(var(--v-theme-on-surface));}
.plugin-scroll .page-cards {padding:0;overflow:visible;grid-template-columns:repeat(auto-fill,minmax(min(100%,270px),1fr));}
.plugin-filters {margin-bottom:12px;}
.page-table-wrap :deep(td) {padding:12px 16px!important;vertical-align:top;border-color:rgb(var(--v-theme-border-color))!important;}
.page-table-wrap :deep(th) {padding:12px 16px!important;border-color:rgb(var(--v-theme-border-color))!important;}
.plugin-group-header {
  box-sizing: border-box;
  margin: 0;
  padding: 0 0 12px;
}
.plugin-group-title { font-size: 14px; font-weight: 650; }
.plugin-card { display: flex; flex-direction: column; gap: 10px; }
.plugin-version-text { font-size: 11px; color: rgb(var(--v-theme-on-surface-variant)); flex-shrink: 0; font-variant-numeric: tabular-nums; }
.plugin-config-actions { display: flex; justify-content: flex-end; align-items: center; gap: 8px; flex-wrap: wrap; margin-top: auto; padding-top: 6px; }
.plugin-config-title { display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 16px 24px; white-space: normal; }
.plugin-config-hint {margin-top:4px;line-height:1.5;}
.plugin-config-content { padding: 20px 24px !important; overflow-y: auto; }
.plugin-title-block { min-width: 0; overflow-wrap:anywhere; }
.plugin-description { margin-top: 4px; font-size: 12px; line-height: 1.55; color: rgb(var(--v-theme-on-surface-variant)); }
@media(max-width:600px) {
  .page-card-top {flex-wrap:wrap;}
  .plugin-config-title {padding:16px;align-items:flex-start;}
  .plugin-config-title .text-h6 {overflow-wrap:anywhere;}
}
</style>
