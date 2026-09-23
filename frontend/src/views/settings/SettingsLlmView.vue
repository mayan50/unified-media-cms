<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import { getLlmConfig, saveLlmConfig, listOllamaModels } from '../../api/endpoints'
import { useToast } from '../../composables/useToast'
import { useI18n } from 'vue-i18n'

const { t } = useI18n()
const { toast } = useToast()
const config = ref({ provider: 'ollama', baseUrl: '', apiKey: '', modelName: '' })
const ollamaModels = ref<Array<{ name: string; size: number }>>([])
const loadingModels = ref(false)
const modelsLoaded = ref(false)

onMounted(async () => {
  try {
    const { data } = await getLlmConfig()
    if (data && Object.keys(data).length) config.value = { ...config.value, ...data }
    // 如果已有 Ollama 配置，自动拉取模型列表
    if (config.value.provider === 'ollama' && config.value.baseUrl) {
      fetchOllamaModels()
    }
  } catch { /* */ }
})

async function fetchOllamaModels() {
  if (!config.value.baseUrl) {
    toast.error('请先填写 Ollama 地址')
    return
  }
  loadingModels.value = true
  modelsLoaded.value = false
  try {
    const { data } = await listOllamaModels(config.value.baseUrl)
    ollamaModels.value = data || []
    modelsLoaded.value = true
    if (ollamaModels.value.length === 0) {
      toast.error('Ollama 未返回任何模型')
    }
  } catch (e: any) {
    toast.error('无法连接 Ollama，请检查地址是否正确')
    ollamaModels.value = []
  } finally {
    loadingModels.value = false
  }
}

function formatModelSize(bytes: number): string {
  if (!bytes) return ''
  const gb = bytes / (1024 ** 3)
  return gb >= 1 ? `${gb.toFixed(1)} GB` : `${(bytes / (1024 ** 2)).toFixed(0)} MB`
}

async function save() {
  try {
    await saveLlmConfig(config.value)
    toast.success(t('settings.aiConfigSaved'))
  } catch { toast.error(t('toast.saveFailed')) }
}
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar"><h3>{{ t('settings.aiConfig') }}</h3></div>
    <div class="page-body">
      <div class="page-card">
        <!-- 提供商选择 -->
        <div class="text-caption text-disabled mb-2">{{ t('settings.provider') }}</div>
        <v-radio-group v-model="config.provider" inline hide-details density="compact" class="mb-4">
          <v-radio label="Ollama" value="ollama" />
          <v-radio label="OpenAI" value="openai" />
        </v-radio-group>

        <!-- Base URL -->
        <v-text-field
          v-model="config.baseUrl"
          :label="config.provider === 'ollama' ? 'Ollama 地址' : 'Base URL'"
          :placeholder="config.provider === 'ollama' ? 'http://192.168.0.121:11434' : 'https://api.openai.com'"
          class="mb-2"
        />

        <!-- Ollama: 拉取模型按钮 -->
        <div v-if="config.provider === 'ollama'" class="mb-4">
          <v-btn
            size="small"
            variant="tonal"
            color="primary"
            :loading="loadingModels"
            prepend-icon="mdi-refresh"
            @click="fetchOllamaModels"
          >
            {{ modelsLoaded ? '刷新模型列表' : '加载模型列表' }}
          </v-btn>
        </div>

        <!-- Ollama: 模型下拉选择 -->
        <v-select
          v-if="config.provider === 'ollama' && modelsLoaded && ollamaModels.length > 0"
          v-model="config.modelName"
          :items="ollamaModels.map(m => ({ title: `${m.name}  (${formatModelSize(m.size)})`, value: m.name }))"
          :label="t('settings.modelName')"
          item-title="title"
          item-value="value"
          density="compact"
          class="mb-4"
        />

        <!-- OpenAI: API Key -->
        <v-text-field
          v-if="config.provider === 'openai'"
          v-model="config.apiKey"
          :label="t('settings.llm')"
          type="password"
          class="mb-4"
        />

        <!-- OpenAI 或 未加载模型列表时: 手动输入模型名 -->
        <v-text-field
          v-if="config.provider === 'openai' || (config.provider === 'ollama' && !modelsLoaded)"
          v-model="config.modelName"
          :label="t('settings.modelName')"
          :placeholder="config.provider === 'ollama' ? 'qwen3.5:9b' : 'gpt-4o-mini'"
          class="mb-4"
        />

        <!-- 模型列表预览 -->
        <div v-if="config.provider === 'ollama' && modelsLoaded" class="mb-4">
          <div class="text-caption text-disabled mb-1">可用模型 ({{ ollamaModels.length }})</div>
          <div class="model-list">
            <div
              v-for="m in ollamaModels"
              :key="m.name"
              class="model-item"
              :class="{ selected: config.modelName === m.name }"
              @click="config.modelName = m.name"
            >
              <span class="model-name">{{ m.name }}</span>
              <span class="model-size">{{ formatModelSize(m.size) }}</span>
            </div>
          </div>
        </div>

        <v-btn color="primary" @click="save">{{ t('settings.saveConfig') }}</v-btn>
      </div>
    </div>
  </div>
</template>

<style scoped>
.page-card { max-width: 600px; }
.model-list {
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid rgb(var(--v-border-color));
  border-radius: 8px;
  padding: 4px;
}
.model-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 6px 12px;
  border-radius: 6px;
  cursor: pointer;
  font-size: 13px;
  transition: background 0.15s;
}
.model-item:hover {
  background: rgb(var(--v-theme-surface-variant));
}
.model-item.selected {
  background: rgba(var(--v-theme-primary), 0.12);
  color: rgb(var(--v-theme-primary));
  font-weight: 600;
}
.model-name { font-family: 'JetBrains Mono', monospace; font-size: 12px; }
.model-size { color: rgb(var(--v-theme-secondary)); font-size: 11px; }
</style>
