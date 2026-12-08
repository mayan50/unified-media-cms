// P2a：pdfjs 6.x 的 WASM 解码资产（JBIG2/OpenJPEG/qcms/quickjs）随
// public/pdfjs/wasm 一并发布，目录名与 pdfjs 拼接约定（`${wasmUrl}jbig2.wasm` 等）
// 保持一致。仅统一阅读器 PDF 适配器在挂载时取用；MVP 既有 PdfReader 调用方
// 不传 wasmUrl，永远不会发起这些请求。
export function pdfjsWasmBaseUrl(): string {
  return new URL(`${import.meta.env.BASE_URL}pdfjs/wasm/`, window.location.origin).href
}
