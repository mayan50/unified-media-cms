// P1 模型层纯逻辑单测（node:test；Node 25 原生类型擦除直接 import .ts）。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  describeLocation,
  fingerprintMatches,
  findCurrentChapter,
  flattenToc,
  formatOfPosition,
  percentText,
  positionEquals,
} from '../src/reader/model/locator.ts'
import { THEME_LIST, READER_THEME_TOKENS } from '../src/reader/model/themes.ts'

const fp = 'a1'.repeat(32)
const loc = (overrides = {}) => ({
  position: { kind: 'epub-cfi', cfi: 'epubcfi(/6/4!/4/2/2:0)' },
  fraction: null,
  chapterTitle: '第二章 山城',
  renditionFingerprint: fp,
  updatedAt: '2026-11-05T00:00:00.000Z',
  ...overrides,
})

test('formatOfPosition 四映射与判别联合一致', () => {
  assert.equal(formatOfPosition({ kind: 'epub-cfi', cfi: 'x' }), 'EPUB')
  assert.equal(formatOfPosition({ kind: 'pdf-page', page: 1 }), 'PDF')
  assert.equal(formatOfPosition({ kind: 'cbz-section', section: 1, href: 's' }), 'CBZ')
  assert.equal(formatOfPosition({ kind: 'txt-offset', offset: 0 }), 'TXT')
})

test('percentText：null/undefined/NaN 一律返回 null，绝不虚构 0%', () => {
  assert.equal(percentText(null), null)
  assert.equal(percentText(undefined), null)
  assert.equal(percentText(Number.NaN), null)
  assert.equal(percentText(0), '0%')
  assert.equal(percentText(0.1234), '12%')
  assert.equal(percentText(2), '100%')
})

test('决策细节 3：EPUB fraction=null 且有章节名时正常显示章节名，不显示位置未知/0%', () => {
  const text = describeLocation(loc())
  assert.equal(text, '第二章 山城')
  assert.ok(!text.includes('0%'))
  assert.ok(!text.includes('位置未知'))
})

test('EPUB fraction 与章节名都缺失时才显示位置未知', () => {
  const text = describeLocation(loc({ chapterTitle: undefined, fraction: null }))
  assert.equal(text, '位置未知')
})

test('EPUB 同时有章节名与 fraction 时拼接显示', () => {
  assert.equal(describeLocation(loc({ fraction: 0.25 })), '第二章 山城 · 25%')
})

test('PDF/CBZ/TXT 文案格式', () => {
  assert.equal(
    describeLocation({ position: { kind: 'pdf-page', page: 24 }, fraction: 1, renditionFingerprint: fp, updatedAt: '' }, { pageCount: 24 }),
    '第 24 / 24 页 · 100%',
  )
  assert.equal(
    describeLocation({ position: { kind: 'cbz-section', section: 3, href: 's3' }, fraction: 0.3, chapterTitle: '图 3', renditionFingerprint: fp, updatedAt: '' }, { sectionTotal: 10 }),
    '第 3 / 10 图 · 30%',
  )
  assert.equal(
    describeLocation({ position: { kind: 'txt-offset', offset: 9000 }, fraction: 0.09, chapterTitle: '第一章 风起', renditionFingerprint: fp, updatedAt: '' }),
    '第一章 风起 · 9%',
  )
})

test('fingerprintMatches：不同指纹拒绝复用，相同通过', () => {
  assert.equal(fingerprintMatches(loc(), fp), true)
  assert.equal(fingerprintMatches(loc(), 'b2'.repeat(32)), false)
})

test('positionEquals 按 kind 判别，跨 kind 直接 false', () => {
  assert.equal(positionEquals({ kind: 'pdf-page', page: 1 }, { kind: 'pdf-page', page: 1 }), true)
  assert.equal(positionEquals({ kind: 'pdf-page', page: 1 }, { kind: 'pdf-page', page: 2 }), false)
  assert.equal(positionEquals({ kind: 'pdf-page', page: 1 }, { kind: 'txt-offset', offset: 1 }), false)
})

test('flattenToc 递归展平嵌套目录', () => {
  const items = [
    { id: 'a', title: 'A', level: 0, target: { kind: 'txt-offset', offset: 0 }, children: [
      { id: 'a1', title: 'A1', level: 1, target: { kind: 'txt-offset', offset: 10 } },
    ] },
    { id: 'b', title: 'B', level: 0, target: { kind: 'txt-offset', offset: 20 } },
  ]
  const flat = flattenToc(items)
  assert.deepEqual(flat.map((i) => i.id), ['a', 'a1', 'b'])
  assert.equal(findCurrentChapter(items, { position: { kind: 'txt-offset', offset: 15 }, renditionFingerprint: fp, updatedAt: '' })?.id, 'a1')
  assert.equal(findCurrentChapter(items, { position: { kind: 'txt-offset', offset: 100 }, renditionFingerprint: fp, updatedAt: '' })?.id, 'b')
  assert.equal(findCurrentChapter(items, null), null)
})

test('主题固定三套且 token 完整', () => {
  assert.deepEqual(THEME_LIST.map((t) => t.name), ['paper', 'sepia', 'dark'])
  for (const name of ['paper', 'sepia', 'dark']) {
    const t = READER_THEME_TOKENS[name]
    assert.ok(t.bg && t.surface && t.text && t.accent)
  }
})
