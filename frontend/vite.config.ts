import { defineConfig } from 'vite'
import { fileURLToPath, URL } from 'node:url'
import {vuePdfzWasmPatch} from './build-plugins/vue-pdfz-wasm-patch'
import vue from '@vitejs/plugin-vue'
import vuetify from 'vite-plugin-vuetify'
import {buttonAuditPlugin} from './tests/support/button-audit-plugin'

export default defineConfig({
  plugins: [
    ...(process.env.CMS_BUTTON_AUDIT==='1'?[buttonAuditPlugin()]:[]),
    // P2a：让 vue-pdfz 透传 pdfjs 6.x 的 wasmUrl（扫描件 JBIG2/OpenJPEG 解码），
    // 不传 wasmUrl 的既有 MVP 路径行为不变。详见 build-plugins/vue-pdfz-wasm-patch.ts。
    vuePdfzWasmPatch(),
    vue(),
    vuetify(),
  ],
  // 同一补丁注入依赖预构建（rolldown-vite 的优化器管线），保证 dev/build 一致。
  optimizeDeps: {
    rolldownOptions: {
      plugins: [vuePdfzWasmPatch()],
    },
  },
  build: {outDir:process.env.CMS_BUTTON_AUDIT==='1'?'dist-button-audit':'dist'},
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: process.env.GRAPH01C_BACKEND || 'http://localhost:8090',
        // Preserve the browser-facing host so the backend recognizes same-origin requests.
        changeOrigin: false,
      },
      '/ws': {
        target: process.env.GRAPH01C_WS || 'ws://localhost:8090',
        ws: true,
      },
    },
  },
  // GRAPH-01C：vite preview（真实流程验收）同样代理 /api 与 /ws 到真实后端
  preview: {
    port: 5199,
    proxy: {
      '/api': {
        target: process.env.GRAPH01C_BACKEND || 'http://localhost:8090',
        changeOrigin: false,
      },
      '/ws': {
        target: process.env.GRAPH01C_WS || 'ws://localhost:8090',
        ws: true,
      },
    },
  },
})
