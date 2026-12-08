import type { Plugin } from 'vite'

/**
 * P2a 最小适配（Design-1 P2a 附录，见 docs/plans/READER-SHELL-DESIGN-D1-20261105.md）：
 *
 * vue-pdfz 1.0.3 的 PdfSource 归一化函数对字段做了白名单显式拷贝，pdfjs 6.x
 * 扫描件（JBIG2/OpenJPEG 图像）所需的 DocumentInitParameters.wasmUrl 会被丢弃；
 * wasmUrl 缺省为 null 时，pdfjs worker 拼出 "nulljbig2.wasm" 等无效地址并反复告警
 * （"Ensure that the wasmUrl API parameter is provided"），扫描页无法渲染。
 *
 * 本补丁只在归一化结果上“追加” wasmUrl 透传一行：调用方不传该字段时运行时行为
 * 与原文件完全一致，MVP 既有 PdfReader 的字符串 source 路径零影响；不升级、不替换
 * 任何依赖。锚点文本锁定 vue-pdfz@1.0.3，版本升级后若锚点失配会显式告警。
 *
 * 同一插件同时挂载到主构建管线与 optimizeDeps.rolldownOptions.plugins，
 * 保证 vite dev（依赖预构建）与 vite build / vite preview 行为一致。
 */
const ANCHOR = 'e.withCredentials != null && (n.withCredentials = e.withCredentials);'
const PATCHED = 'e.withCredentials != null && (n.withCredentials = e.withCredentials), e.wasmUrl != null && (n.wasmUrl = e.wasmUrl);'
// vue-pdfz@1.0.3 的 dist/index.js 是纯 re-export 入口文件，真正包含 PdfSource 归一化锚点的是 dist/index-*.js
const ENTRY_RE = /vue-pdfz[\\/]dist[\\/]index\.js$/
const TARGET_RE = /vue-pdfz[\\/]dist[\\/]index-[^/\\]+\.js$/

export function patchVuePdfzCode(code: string, id: string, warn: (msg: string) => void = console.warn): string | null {
  if (!TARGET_RE.test(id)) return null
  if (code.includes(PATCHED)) return code
  if (!code.includes(ANCHOR)) {
    warn(`[vue-pdfz-wasm-patch] 锚点未命中 ${id}：vue-pdfz 版本可能已变化，wasmUrl 透传未生效，请人工复核`)
    return null
  }
  return code.replace(ANCHOR, PATCHED)
}

export function vuePdfzWasmPatch(): Plugin {
  let sawEntry = false
  let patchedCount = 0
  return {
    name: 'vue-pdfz-wasm-patch',
    enforce: 'pre',
    buildStart() {
      sawEntry = false
      patchedCount = 0
    },
    transform(code, id) {
      if (ENTRY_RE.test(id)) {
        sawEntry = true
        return null
      }
      if (!TARGET_RE.test(id)) return null
      const next = patchVuePdfzCode(code, id)
      if (next == null) return null
      patchedCount += 1
      return next === code ? null : { code: next, map: null }
    },
    buildEnd(err) {
      if (!err && sawEntry && patchedCount === 0) {
        console.warn('[vue-pdfz-wasm-patch] 已加载 vue-pdfz 入口但未命中任何 dist/index-*.js 补丁模块：vue-pdfz 目录结构可能已变化，wasmUrl 透传未生效，请人工复核')
      }
    },
  }
}
