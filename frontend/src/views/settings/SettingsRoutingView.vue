<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getStorageRoutings, createStorageRouting, updateStorageRouting, deleteStorageRouting, getStorageNodes } from '../../api/modules'
import { useToast } from '../../composables/useToast'

const { toast } = useToast()
const routings = ref<any[]>([])
const nodes = ref<any[]>([])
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
function openEdit(r: any) {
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
      toast.success('已更新')
    } else {
      await createStorageRouting(payload)
      toast.success('已创建')
    }
    dialogVisible.value = false; fetchRoutings()
  } catch { toast.error('保存失败') }
}

function askDelete(id: string) { confirmId.value = id; confirmVisible.value = true }
async function doDelete() {
  try { await deleteStorageRouting(confirmId.value); toast.success('已删除'); fetchRoutings() } catch { toast.error('删除失败') }
  confirmVisible.value = false
}

const categoryOptions = ['ALL', 'BOOK', 'COMIC', 'VIDEO', 'MUSIC', 'AUDIO']
const roleOptions = ['ALL', 'COVER', 'BACKDROP', 'THUMBNAIL', 'SUBTITLE', 'TRAILER', 'ATTACHMENT', 'SOURCE']

function catLabel(c: string) { return c === 'ALL' ? '全部' : c }
function roleLabel(r: string) {
  const m: Record<string, string> = { ALL: '全部', COVER: '封面', BACKDROP: '背景图', THUMBNAIL: '缩略图', SUBTITLE: '字幕', TRAILER: '预告片', ATTACHMENT: '其他', SOURCE: '源文件' }
  return m[r] || r
}
function catColor(c: string) { return c === 'ALL' ? 'grey' : 'primary' }
function roleColor(r: string) { return r === 'ALL' ? 'grey' : r === 'COVER' ? 'success' : 'warning' }

function scoreHint(r: any) {
  const catScore = r.mediaCategory === 'ALL' ? 0 : 100
  const roleScore = r.attachmentRole === 'ALL' ? 0 : 100
  return `${catScore}+${roleScore}+${r.priority} = ${catScore + roleScore + r.priority}`
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <h3>存储路由规则</h3>
      <div class="page-toolbar-right">
        <div class="view-toggle mr-3">
          <v-btn icon="mdi-view-grid" size="small" :variant="viewMode === 'card' ? 'tonal' : 'plain'" :color="viewMode === 'card' ? 'primary' : undefined" @click="viewMode = 'card'" />
          <v-btn icon="mdi-view-list" size="small" :variant="viewMode === 'table' ? 'tonal' : 'plain'" :color="viewMode === 'table' ? 'primary' : undefined" @click="viewMode = 'table'" />
        </div>
        <v-btn color="primary" size="small" prepend-icon="mdi-plus" @click="openNew">新建规则</v-btn>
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
            <v-btn icon="mdi-pencil" size="x-small" variant="tonal" color="primary" @click="openEdit(r)" title="编辑" />
            <v-btn icon="mdi-delete" size="x-small" variant="tonal" color="error" @click="askDelete(r.id)" title="删除" />
          </div>
        </div>
        <div class="rt-card-body">
          <div class="rt-card-row">
            <span class="rt-card-label">目标节点</span>
            <span class="rt-card-value">{{ r.primaryNodeName || '-' }}</span>
          </div>
          <div class="rt-card-row">
            <span class="rt-card-label">路径模板</span>
            <code class="rt-card-code">{{ r.pathTemplate }}</code>
          </div>
          <div class="rt-card-row">
            <span class="rt-card-label">权重积分</span>
            <span class="rt-card-value">{{ scoreHint(r) }}</span>
          </div>
        </div>
      </div>
      <div v-if="!routings.length && !loading" class="text-caption text-disabled text-center py-8" style="grid-column:1/-1">暂无路由规则</div>
    </div>

    <!-- Table View -->
    <div v-else class="page-body">
      <div class="page-table-wrap">
        <v-table density="compact" hover>
          <thead>
            <tr>
              <th>分类</th>
              <th>角色</th>
              <th>目标节点</th>
              <th>路径模板</th>
              <th>权重</th>
              <th style="width:100px">操作</th>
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
            <tr v-if="!routings.length && !loading"><td colspan="6" class="text-center text-disabled py-4">暂无路由规则</td></tr>
          </tbody>
        </v-table>
      </div>

      <!-- 权重积分法说明 -->
      <div class="rt-hint page-card mt-4">
        <div class="rt-hint-title">
          <v-icon icon="mdi-information-outline" size="18" color="primary" />
          <span>权重积分法</span>
        </div>
        <div class="rt-hint-body">
          <div class="rt-hint-row">精确匹配 Category → <strong>+100</strong>，ALL → <strong>+0</strong></div>
          <div class="rt-hint-row">精确匹配 Role → <strong>+100</strong>，ALL → <strong>+0</strong></div>
          <div class="rt-hint-row">配置的 priority → <strong>+n</strong></div>
          <div class="rt-hint-row mt-2">最终积分：<strong>精确匹配(200+n)</strong> &gt; 单侧ALL(100+n) &gt; 双侧ALL(0+n)</div>
        </div>
      </div>
    </div>

    <!-- Dialog -->
    <v-dialog v-model="dialogVisible" max-width="560">
      <v-card>
        <v-card-title>{{ editId ? '编辑路由规则' : '新建路由规则' }}</v-card-title>
        <v-card-text>
          <v-select v-model="form.mediaCategory" label="资产分类" :items="categoryOptions" class="mb-3" />
          <v-select v-model="form.attachmentRole" label="附件角色" :items="roleOptions" class="mb-3" />
          <v-select v-model="form.primaryNodeId" label="目标存储节点" :items="nodes" item-title="name" item-value="id" class="mb-3" />
          <v-text-field v-model="form.pathTemplate" label="路径模板" class="mb-1" />
          <div class="rt-template-hint">
            <div class="rt-hint-title">
              <v-icon icon="mdi-information-outline" size="14" color="primary" />
              <span>路径模板语法</span>
            </div>
            <div class="rt-hint-body">
              <div class="rt-hint-section">可用变量：</div>
              <div class="rt-hint-row"><code>material.role</code> — 附件角色（COVER、BACKDROP、SUBTITLE…）</div>
              <div class="rt-hint-row"><code>material.fileName</code> — 原始文件名（如"封面.jpg"）</div>
              <div class="rt-hint-row"><code>material.ext</code> — 文件扩展名（如"jpg"）</div>
              <div class="rt-hint-row"><code>asset.title</code> — 资产标题</div>
              <div class="rt-hint-row"><code>asset.mediaType</code> — 资产分类（BOOK、VIDEO…）</div>
              <div class="rt-hint-row"><code>asset.id</code> — 资产 UUID</div>
              <div class="rt-hint-section mt-2">示例：</div>
              <div class="rt-hint-row"><code v-pre>{{material.role}}/{{material.fileName}}</code></div>
              <div class="rt-hint-row"><code v-pre>{{asset.title}}/{{material.role}}.{{material.ext}}</code></div>
              <div class="rt-hint-row"><code v-pre>{% if asset.series %}{{asset.series}}/{% endif %}{{material.role}}/{{material.fileName}}</code></div>
              <div class="rt-hint-more">
                更多用法见
                <a href="https://pebbletemplates.io/" target="_blank" rel="noopener">Pebble 官方文档 ↗</a>
              </div>
            </div>
          </div>
          <v-text-field v-model.number="form.priority" label="优先级" type="number" hint="数字越大越优先" persistent-hint class="mt-3" />
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="dialogVisible = false">取消</v-btn>
          <v-btn color="primary" @click="save">{{ editId ? '更新' : '创建' }}</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- Confirm Delete -->
    <v-dialog v-model="confirmVisible" max-width="400" persistent>
      <v-card>
        <v-card-title>确认删除</v-card-title>
        <v-card-text>确定删除此路由规则？删除后文件上传将不再匹配此规则。</v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmVisible = false">取消</v-btn>
          <v-btn color="error" @click="doDelete">删除</v-btn>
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
