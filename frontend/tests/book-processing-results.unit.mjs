import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'
import assert from 'node:assert/strict'

// Render the real component and translations without a browser or network.
// This verifies result content, not browser interaction or visual acceptance.
const require = createRequire(import.meta.url)
const { parse, compileScript } = require('@vue/compiler-sfc')
const ts = require('typescript')
const { createSSRApp } = require('vue')
const { createI18n } = require('vue-i18n')
const { renderToString } = require('@vue/server-renderer')
function loadTs(source) {
  const code = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText
  const module = { exports: {} }
  new Function('require', 'module', 'exports', code)((id) => id.startsWith('@/utils/')
    ? loadTs(readFileSync(new URL(`../src/${id.slice(2)}.ts`, import.meta.url), 'utf8'))
    : id === '@/api/endpoints' ? {decideDocumentPurpose:()=>{throw Error('Rendering must not submit a purpose decision')}}
    : id === '@/composables/useToast' ? {useToast:()=>({toast:{error:()=>{}}})} : require(id), module, module.exports)
  return module.exports
}
const file = new URL('../src/components/pipeline/BookProcessingResults.vue', import.meta.url)
const { descriptor } = parse(readFileSync(file, 'utf8'), { filename: fileURLToPath(file) })
const component = loadTs(compileScript(descriptor, { id: 'results-test', inlineTemplate: true }).content).default
const locales = Object.fromEntries(['zh', 'en'].map(locale => [locale,
  loadTs(readFileSync(new URL(`../src/locales/${locale}.ts`, import.meta.url), 'utf8')).default]))
const purposeFile=new URL('../src/components/workshop/DocumentPurposePanel.vue',import.meta.url)
const purposeDescriptor=parse(readFileSync(purposeFile,'utf8'),{filename:fileURLToPath(purposeFile)}).descriptor
const purposeComponent=loadTs(compileScript(purposeDescriptor,{id:'purpose-test',inlineTemplate:true}).content).default
for(const locale of ['zh','en'])for(const [kind,message] of [
  ['RESOURCE_LINK','link'],['INSTRUCTIONS','instructions'],['CREDITS','credits'],['CONFIGURATION','configuration'],['NEW_KIND','other']]){
  test(`${locale}: purpose ${kind} shows its own reason and preserves the user's choice`,async()=>{
    const app=createSSRApp(purposeComponent,{taskId:'fixture',review:{inputHash:'a'.repeat(64),kind,reasons:[],decision:'PENDING'}})
    app.use(createI18n({legacy:false,locale,messages:locales}))
    const html=await renderToString(app)
    assert.equal(typeof locales[locale].documentPurpose[message],'string')
    assert.ok(html.includes(locales[locale].documentPurpose[message]))
    assert.ok(html.includes(locales[locale].documentPurpose.include));assert.ok(html.includes(locales[locale].documentPurpose.skip))
    if(kind!=='INSTRUCTIONS')assert.ok(!html.includes(locales[locale].documentPurpose.instructions))
  })
}
async function render(outcome, locale = 'zh') {
  const app = createSSRApp(component, { task: { status: 'WARN', organizationOutcome: outcome } })
  app.use(createI18n({ legacy: false, locale, messages: locales }))
  return renderToString(app)
}
const metadata = (overrides = {}) => ({ selected: false, sources: [], supplements: [], ...overrides })

test('file-reading step points to encoding damage shown in task issues',async()=>{
  const message='正文有1处编码损坏，已用�标记，请核对'
  const html=await render({information:{format:'TXT',bytes:427297,chapters:59,fields:['title','author'],readWarnings:[message]}})
  assert.ok(html.includes(locales.zh.bookResults.readIssuesPointer));assert.ok(html.includes('59'))
})

test('blank pages and text normalization do not show an attention pointer',async()=>{
  const html=await render({information:{format:'PDF',bytes:100,chapters:1,fields:[],readWarnings:[
    'OCR空白页：1页（第5页），原页已保留',
    'OCR文字已归一化：半角标点转全角1处、繁体转简体0处',
  ]}})
  assert.ok(!html.includes('book-results-ocr-pointer'))
})

test('timeline displays actual timing and AI verification, not invented historical times',async()=>{
  const information={format:'TXT',bytes:1200,chapters:107,fields:['title'],assistance:'VERIFIED',finishedAt:'2026-10-25T03:00:02Z'}
  const html=await render({startedAt:'2026-10-25T03:00:00Z',information})
  assert.ok(html.includes('2.0s'));assert.ok(html.includes(locales.zh.bookResults.aiStates.VERIFIED));assert.ok(html.includes('timeline-step'))
  const old=await render({information:{...information,finishedAt:undefined}})
  assert.ok(!old.includes('2.0s'));assert.ok(!old.includes('Invalid Date'))
})
test('detail failures do not count as successfully read pages',async()=>{
  const html=await render({metadata:metadata({details:{attempted:3,failed:2,covers:1}})})
  assert.ok(html.includes('已读取 1 个同书详情页'));assert.ok(html.includes('2 个详情页未取得可用资料'))
})
test('search services use readable names and preserve failure feedback',async()=>{
  const html=await render({metadata:metadata({searches:[{provider:'brave-search',count:8,status:'FOUND'},{provider:'serpapi-search',count:0,status:'QUOTA'}]})})
  assert.ok(html.includes('Brave Search：8 条结果'));assert.ok(html.includes('SerpApi：0 条结果'))
  assert.ok(html.includes('账户额度不足'));assert.ok(!html.includes('brave-search'))
})

for (const locale of ['zh', 'en']) {
  test(`${locale}: partial source is visible without raw diagnostics`, async () => {
    const html = await render({ metadata: metadata({ sources: [{ source: 'jjwxc', name: '晋江文学城', status: 'FOUND', partial: true, fields: ['title'] }] }) }, locale)
    assert.ok(html.includes(locales[locale].bookResults.partialSource))
    assert.ok(html.includes(locales[locale].bookResults.partialSourceDetail))
    assert.ok(html.includes('晋江文学城'))
  })
  test(`${locale}: unreadable cover appears even when content was not saved`, async () => {
    const html = await render({ covers: { unreadable: 2, available: 0 } }, locale)
    assert.ok(html.includes(locales[locale].bookResults.sourceCovers))
    assert.ok(html.includes(locales[locale].bookResults.sourceCoverFailed.replace('{count}', '2')))
    assert.ok(!html.includes(locales[locale].bookResults.noResult))
  })
  for (const status of ['LOCKED', 'ALREADY_COMPLETE', 'EMPTY_DOCUMENT', 'NO_ADDITIONS', 'ENRICHED']) {
    test(`${locale}: ${status} supplement explains why no fields were added`, async () => {
      const html = await render({ metadata: metadata({ supplements: [{ extension: 'web-search', name: '联网补充', status, fields: [] }] }) }, locale)
      assert.ok(html.includes(locales[locale].bookResults.supplementStates[status]))
      assert.ok(html.includes('联网补充'))
      assert.ok(!html.includes(locales[locale].bookResults.noLookup))
    })
  }
  test(`${locale}: no lookup remains accurate when nothing was queried`, async () => {
    const html = await render({ metadata: metadata() }, locale)
    assert.ok(html.includes(locales[locale].bookResults.noLookup))
  })
  test(`${locale}: full source success is not labeled partial`, async () => {
    const html = await render({ metadata: metadata({ sources: [{ source: 'jjwxc', status: 'FOUND', partial: false, fields: [] }] }) }, locale)
    assert.ok(!html.includes(locales[locale].bookResults.partialSource))
  })
}

test('field coverage distinguishes partial returns from a complete agreement',async()=>{
  const html=await render({information:{format:'TXT',bytes:30,chapters:1,fields:['title','categories','tags'],assistance:'VERIFIED',identityReview:{title:'CONFIRMED',categories:'NOT_RETURNED',tags:'PARTIAL'}}})
  assert.ok(html.includes('字段核对与采用'))
  assert.ok(html.includes('AI未返回此字段'))
  assert.ok(html.includes('AI只返回部分词条'))
})
for(const locale of ['zh','en'])test(`${locale}: identity additions and every supported internet field have labels`,async()=>{
  const html=await render({information:{format:'TXT',bytes:30,chapters:1,fields:['title','aliases','tagline'],assistance:'SUPPLEMENTED',identityReview:{aliases:'ADOPTED',tagline:'ADOPTED'}}},locale)
  assert.ok(locales[locale].bookResults.fields.aliases)
  assert.ok(locales[locale].bookResults.fields.tagline)
  assert.ok(html.includes(locales[locale].bookResults.fields.aliases))
  assert.ok(html.includes(locales[locale].bookResults.fields.tagline))
  for(const field of ['title','author','summary','publisher','language','completionStatus','categories','tags'])
    assert.ok(locales[locale].internetReview.fields[field],field+' needs a review label')
})
