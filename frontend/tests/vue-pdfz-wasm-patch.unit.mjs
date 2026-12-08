import test from 'node:test'
import assert from 'node:assert/strict'
import { patchVuePdfzCode, vuePdfzWasmPatch } from '../build-plugins/vue-pdfz-wasm-patch.ts'

const REAL_ID = '/proj/node_modules/vue-pdfz/dist/index-Bm5JnLdg.js'
const BARREL_ID = '/proj/node_modules/vue-pdfz/dist/index.js'
const ANCHOR = 'e.withCredentials != null && (n.withCredentials = e.withCredentials);'

test('barrel vue-pdfz/dist/index.js skips patching without false warning', () => {
  const warnings = []
  const barrelCode = 'import { P as o } from "./index-Bm5JnLdg.js"; export { o };'
  const out = patchVuePdfzCode(barrelCode, BARREL_ID, msg => warnings.push(msg))
  assert.equal(out, null)
  assert.deepEqual(warnings, [])
})

test('real vue-pdfz/dist/index-*.js patches wasmUrl passthrough cleanly', () => {
  const warnings = []
  const out = patchVuePdfzCode(`function norm(e){let n={};${ANCHOR}return n;}`, REAL_ID, msg => warnings.push(msg))
  assert.ok(out && out.includes('e.wasmUrl != null && (n.wasmUrl = e.wasmUrl)'))
  assert.deepEqual(warnings, [])
})

test('real vue-pdfz/dist/index-*.js emits diagnostic warning if anchor disappears', () => {
  const warnings = []
  const out = patchVuePdfzCode('function norm(e){return {url:e.url};}', REAL_ID, msg => warnings.push(msg))
  assert.equal(out, null)
  assert.equal(warnings.length, 1)
  assert.match(warnings[0], /vue-pdfz-wasm-patch/)
  assert.match(warnings[0], /锚点未命中/)
})

test('plugin buildEnd warns if vue-pdfz entry loaded without patching any index-*.js module', () => {
  const plugin = vuePdfzWasmPatch()
  const warnings = []
  const origWarn = console.warn
  console.warn = msg => warnings.push(String(msg))
  try {
    plugin.buildStart.call({})
    plugin.transform.call({}, 'export { a } from "./renamed-chunk.js";', BARREL_ID)
    plugin.buildEnd.call({}, undefined)
  } finally {
    console.warn = origWarn
  }
  assert.equal(warnings.length, 1)
  assert.match(warnings[0], /vue-pdfz-wasm-patch/)
})
