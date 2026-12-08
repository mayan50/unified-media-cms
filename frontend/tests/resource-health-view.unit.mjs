import {readFileSync} from 'node:fs'
import {createRequire,registerHooks} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript'),vue=require('vue')
const {parse,compileScript}=require('@vue/compiler-sfc'),{renderToString}=require('@vue/server-renderer')
// Render the real checkbox, whose root has grid-area: control and flex: 1.
// CSS is inspected separately; SSR still cannot prove browser geometry.
registerHooks({load(url,context,next){
  if(url.endsWith('.css'))return {format:'module',source:'',shortCircuit:true}
  return next(url,context)
}})
const {createVuetify}=await import('vuetify')
const {VCheckboxBtn}=await import('vuetify/components/VCheckbox')
function compile(source,resolve=require){
  const code=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText
  const module={exports:{}};new Function('require','module','exports',code)(resolve,module,module.exports);return module.exports
}
const messages=compile(readFileSync(new URL('../src/locales/zh.ts',import.meta.url),'utf8')).default
const utility=compile(readFileSync(new URL('../src/utils/resourceHealthPresentation.ts',import.meta.url),'utf8'))
const formatting=compile(readFileSync(new URL('../src/utils/format.ts',import.meta.url),'utf8'))
const {descriptor}=parse(readFileSync(new URL('../src/views/workshop/ResourceHealthView.vue',import.meta.url),'utf8'))
const script=compileScript(descriptor,{id:'resource-works-test',inlineTemplate:true}).content
async function render(items,query={}){
  let reads=0,writes=0;const pending=[]
  const component=compile(script,id=>{
    if(id==='vue-router')return {useRoute:()=>({query,fullPath:'/workshop/resources'}),useRouter:()=>({replace:async()=>{}})}
    if(id==='@/api/workMaintenance')return {
      listMaintenance:()=>{reads++;const promise=Promise.resolve({data:{items,total:items.length,pending:0,unconfirmed:0,libraryIssues:items.length,libraryUnconfirmed:items.filter(row=>row.state==='UNCONFIRMED').length,libraryCleanup:0}});pending.push(promise);return promise},
      requestMaintenance:()=>{writes++;throw Error('must not auto-check')},
    }
    if(id==='@/utils/resourceHealthPresentation')return utility
    if(id==='@/utils/format')return formatting
    if(id==='@/utils/apiError')return {extractApiError:()=>({message:'request failed'})}
    if(id==='@/composables/usePageReturn')return {usePageReturn:()=>({returnToSource:()=>{}})}
    return require(id)
  }).default
  const app=vue.createSSRApp({async setup(props,ctx){const result=component.setup(props,ctx);await Promise.all(pending);return result}})
  app.use(require('vue-i18n').createI18n({legacy:false,locale:'zh',messages:{zh:messages}}))
  app.use(createVuetify())
  app.component('VCheckboxBtn',VCheckboxBtn)
  for(const name of ['VBtn','VSelect','VTextField','VPagination','VAlert','VProgressLinear','VChip','VIcon','VCard','VCardText','VCardActions','VSpacer']){
    app.component(name,{props:['disabled'],setup(props,{slots}){return()=>vue.h(name==='VBtn'?'button':'div',{disabled:props.disabled},slots.default?.())}})
  }
  app.component('VDialog',{setup(){return()=>null}})
  app.component('RouterLink',{setup(props,{slots}){return()=>vue.h('a',slots.default?.())}})
  const html=await renderToString(app);return {html,reads,writes}
}
const work={assetId:'a',title:'测试作品',state:'INCOMPLETE',message:'封面待补全，正文可正常使用',cleanupEligible:false,pending:false}
test('work page shows actionable work result, not a resource inventory',async()=>{
  const {html,reads,writes}=await render([work])
  assert.equal((html.match(/data-testid="resource-work"/g)||[]).length,1)
  assert.match(html,/封面待补全，正文可正常使用/);assert.match(html,/待补全/)
  assert.doesNotMatch(html,/资源详情|资源类型|修复全部问题|正文文件.txt|后台分批检查|打开此页不会|重复请求会合并/)
  assert.match(html,/尝试修复/);assert.match(html,/待处理作品 · 1 部/);assert.equal(reads,1);assert.equal(writes,0)
})
test('same-title works remain separate',async()=>{
  const {html}=await render(['a','b'].map(assetId=>({...work,assetId,title:'同名作品'})))
  assert.equal((html.match(/data-testid="resource-work"/g)||[]).length,2)
})
test('offline work is not labelled unusable and manual delete remains present',async()=>{
  const {html}=await render([{...work,state:'UNCONFIRMED',message:'暂时无法读取内容，请检查存储连接或权限'}])
  assert.match(html,/暂时无法读取内容/);assert.match(html,/>删除</)
  assert.doesNotMatch(html,/class="work-status unusable"/)
  // 「暂时无法确认」与「已确认不可用」必须能一眼分开，前者仍可直接重试。
  assert.match(html,/class="work-status unconfirmed">暂时无法确认/)
  assert.doesNotMatch(html,/class="work-status unusable">/)
  assert.match(html,/其中 1 部暂时无法确认/)
  assert.match(html,/尝试修复/)
})
test('empty cached result performs no automatic file checks',async()=>{
  const {html,writes}=await render([])
  assert.match(html,/目前没有发现需要处理的作品/);assert.equal(writes,0)
})
test('checkboxes are isolated and pagination size is outside search toolbar',async()=>{
  const {html}=await render([work])
  assert.equal((html.match(/class="work-select"><div class="v-selection-control/g)||[]).length,2)
  const css=descriptor.styles.map(s=>s.content).join('\n')
  assert.match(css,/\.work-select\{[^}]*flex:0 0 40px/)
  assert.ok(css.includes('grid-template-areas:"select title summary actions"'))
  assert.ok(css.includes('grid-template-areas:"select title" ". summary" ". actions"'))
  assert.ok(html.indexOf('pagination-controls')>html.indexOf('work-list'))
})
