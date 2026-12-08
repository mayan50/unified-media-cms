<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'

const route = useRoute()
const router = useRouter()

function goBack() {
  if (window.history.length > 1) router.back()
  else void router.push('/')
}
</script>

<template>
  <div class="not-found-page" role="alert">
    <div class="not-found-card">
      <div class="not-found-icon">
        <v-icon icon="mdi-compass-off-outline" size="28" />
      </div>
      <h1>页面不存在</h1>
      <p class="not-found-desc">未找到路径 <code>{{ route.path }}</code> 对应的页面，链接可能已失效或输入有误。</p>
      <div class="not-found-actions">
        <v-btn color="primary" variant="flat" prepend-icon="mdi-home-outline" @click="router.push('/')">
          返回资料库首页
        </v-btn>
        <v-btn variant="tonal" @click="goBack">返回上一页</v-btn>
      </div>
    </div>
  </div>
</template>

<style scoped>
.not-found-page {
  min-height: calc(100dvh - var(--v-layout-top, 56px));
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48px 24px;
  background: rgb(var(--v-theme-background));
}

.not-found-card {
  width: 100%;
  max-width: 460px;
  padding: 32px 28px;
  border-radius: 16px;
  border: 1px solid rgb(var(--v-theme-border-color));
  background: rgb(var(--v-theme-surface));
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 12px;
}

.not-found-icon {
  width: 56px;
  height: 56px;
  border-radius: 16px;
  display: grid;
  place-items: center;
  margin-bottom: 4px;
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface-variant));
}

.not-found-card h1 {
  margin: 0;
  font-family: var(--font-serif, serif);
  font-size: 20px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
}

.not-found-desc {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: rgb(var(--v-theme-on-surface-variant));
  overflow-wrap: anywhere;
}

.not-found-desc code {
  font-family: var(--font-mono, monospace);
  font-size: 12.5px;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgb(var(--v-theme-surface-variant));
  color: rgb(var(--v-theme-on-surface));
}

.not-found-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 8px;
}
</style>
