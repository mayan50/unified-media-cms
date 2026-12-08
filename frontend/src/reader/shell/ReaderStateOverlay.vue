<script setup lang="ts">
import { ref, watch } from 'vue'
import type { ReaderStateSnapshot } from '../adapters/adapter'

const props = defineProps<{
  shown: boolean
  state: ReaderStateSnapshot | null
}>()

const password = ref('')

watch(
  () => props.state,
  async (state) => {
    if (state?.phase === 'blocked') {
      password.value = ''
    }
  },
)
</script>

<template>
  <!-- native 阻塞：真实引擎自带 UI（如 vue-pdfz 密码遮罩），外壳只让出舞台，不重复绘制 -->
  <div v-if="shown && !(state?.phase === 'blocked' && state.reason === 'native')" class="rs-overlay" data-testid="rs-overlay">
    <div class="rs-overlay-card">
      <template v-if="state?.phase === 'loading'">
        <strong data-testid="rs-overlay-loading">正在加载文档…</strong>
        <div class="rs-progress-track">
          <div class="rs-progress-fill" :style="{ width: `${state.percent}%` }" data-testid="rs-loading-bar"></div>
        </div>
        <span style="color:var(--rs-muted);font-size:12px">{{ state.percent }}%</span>
      </template>

      <template v-else-if="state?.phase === 'blocked' && state.reason === 'password'">
        <strong>文档已加密，请输入密码</strong>
        <input
          v-model="password" type="password" aria-label="文档密码"
          data-testid="rs-password-input" placeholder="密码（Mock 任意非空即可）"
          @keydown.stop
        >
        <button
          class="rs-text-btn" data-testid="rs-password-submit"
          @click="state.submit(password)"
        >提交密码</button>
        <p v-if="state.error" role="alert" style="color:#c0392b;font-size:12px;margin:0">密码不能为空</p>
      </template>

      <template v-else-if="state?.phase === 'error'">
        <strong role="alert" data-testid="rs-overlay-error">{{ state.message }}</strong>
        <button class="rs-text-btn" data-testid="rs-retry" @click="state.retry()">重试</button>
      </template>
    </div>
  </div>
</template>
