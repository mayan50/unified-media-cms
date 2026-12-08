import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript'),vue=require('vue')
const {parse,compileScript}=require('@vue/compiler-sfc')
function compile(source,resolve=require){
 const module={exports:{}}
 new Function('require','module','exports',ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText)(resolve,module,module.exports)
 return module.exports
}
const messages=compile(readFileSync(new URL('../src/locales/zh.ts',import.meta.url),'utf8')).default
const {descriptor}=parse(readFileSync(new URL('../src/components/workshop/SourceFileOperationDialog.vue',import.meta.url),'utf8'))
const script=compileScript(descriptor,{id:'source-operation-test',inlineTemplate:true}).content
// In-memory Vue renderer: exercises component handlers/watchers without browser or network.
// This is not a browser layout or real storage acceptance test.
const node=(type,text='')=>({type,text,props:{},children:[],parent:null})
const renderer=vue.createRenderer({
 createElement:type=>node(type),createText:text=>node('#text',text),createComment:()=>node('#comment'),
 setText:(n,text)=>n.text=text,setElementText:(n,text)=>{n.children=[];n.text=text},
 patchProp:(n,key,old,value)=>n.props[key]=value,
 insert(n,parent,anchor){if(n.parent){const i=n.parent.children.indexOf(n);if(i>=0)n.parent.children.splice(i,1)}n.parent=parent;const i=parent.children.indexOf(anchor);parent.children.splice(i<0?parent.children.length:i,0,n)},
 remove(n){const i=n.parent?.children.indexOf(n);if(i>=0)n.parent.children.splice(i,1)},
 parentNode:n=>n.parent,nextSibling:n=>n.parent?.children[n.parent.children.indexOf(n)+1]??null,
})
const settle=async()=>{for(let i=0;i<6;i++){await Promise.resolve();await vue.nextTick()}}
const flatten=n=>[n,...n.children.flatMap(flatten)]
const text=n=>n.text+n.children.map(text).join('')
async function mount(action,handler,paths=['/books/原件.txt'],options={}){
 const calls=[],events=[]
 const component=compile(script,id=>id==='@/api'?{__esModule:true,default:{post:async(url,body)=>{calls.push({url,body});return {data:await handler(url,body)}}}}:id==='@/utils/apiError'?{extractApiError:error=>({message:error.message})}:require(id)).default
 // 组件要求 names（展示名映射）；真实调用方由文件管理传入，夹具按 paths 派生，避免 props 缺省导致渲染中断。
 const names=Object.fromEntries(paths.map(path=>[path,path.slice(path.lastIndexOf('/')+1)]))
 const props=vue.reactive({modelValue:false,nodeId:'local',directory:'/books',paths,names,action,refreshState:'idle',...(options.directoryPaths?{directoryPaths:options.directoryPaths}:{})})
 const app=renderer.createApp({setup:()=>()=>vue.h(component,{...props,'onUpdate:modelValue':value=>props.modelValue=value,onFinished:value=>events.push(value)})})
 app.use(require('vue-i18n').createI18n({legacy:false,locale:'zh',messages:{zh:messages}}))
 for(const name of ['VCard','VCardTitle','VCardText','VCardActions','VAlert','VProgressLinear','VSpacer','VBtn'])app.component(name,{setup:(_,ctx)=>()=>vue.h(name==='VBtn'?'button':'div',ctx.attrs,ctx.slots.default?.())})
 app.component('VDialog',{props:['modelValue'],setup:(p,ctx)=>()=>p.modelValue?vue.h('section',ctx.slots.default?.()):null})
 app.component('VTextField',{props:['modelValue'],emits:['update:modelValue'],setup:(p,ctx)=>()=>vue.h('input',{...ctx.attrs,value:p.modelValue,onInput:value=>ctx.emit('update:modelValue',value)})})
 const root=node('root');app.mount(root);props.modelValue=true;await settle()
 return {app,props,calls,events,root,html:()=>text(root),
  button:label=>flatten(root).find(n=>n.type==='button'&&text(n)===label),
  async edit(value){flatten(root).find(n=>n.type==='input').props.onInput(value);await settle()},
  async click(label){const b=this.button(label);assert.ok(b,label);assert.ok(!b.props.disabled,label+' disabled');b.props.onClick();await settle()},
 }
}
const preview=(action,items=[{path:'/books/原件.txt',name:'原件.txt',allowed:true}])=>({token:'frozen-token',action,items})
const waitPreview=async()=>{await new Promise(resolve=>setTimeout(resolve,400));await settle()}
test('单文件重命名：未改名不可提交，改名后一次提交并关闭',async()=>{
 const view=await mount('RENAME',()=>({items:[{path:'/books/原件.txt',completed:true}]}))
 try{
  assert.ok(view.button('重命名').props.disabled);assert.equal(view.calls.length,0)
  await view.edit('新名.txt');await view.click('重命名')
  // 单文件不冻结预览，直接按显式动作提交一次。
  assert.deepEqual(view.calls.map(c=>c.url),['/files/operations/submit'])
  assert.equal(view.calls[0].body.newName,'新名.txt');assert.equal(view.calls[0].body.action,'RENAME')
  assert.deepEqual(view.calls[0].body.paths,['/books/原件.txt'])
  assert.equal(view.props.modelValue,false);assert.equal(view.events.length,1)
  assert.doesNotMatch(view.html(),/检查操作|可以操作|不影响|成果/)
 }finally{view.app.unmount()}
})
test('目录重命名：预览被拒时保留输入且不执行，改成可用名后才按冻结范围执行',async()=>{
 const view=await mount('RENAME',(url,body)=>url.endsWith('preview')
  ?(body.newName==='冲突.txt'?preview('RENAME',[{path:'/books/文件夹',name:'文件夹',allowed:false,reason:'同名文件已存在，不能覆盖'}]):preview('RENAME',[{path:'/books/文件夹',name:'文件夹',allowed:true}]))
  :{items:[{path:'/books/文件夹',completed:true}]},['/books/文件夹'],{directoryPaths:['/books/文件夹']})
 try{
  await view.edit('冲突.txt');await waitPreview()
  assert.match(view.html(),/同名文件已存在/);assert.ok(view.button('重命名').props.disabled)
  assert.deepEqual(view.calls.map(c=>c.url),['/files/operations/preview'])
  await view.edit('别名.txt');await waitPreview()
  assert.doesNotMatch(view.html(),/同名文件已存在/)
  await view.click('重命名')
  assert.deepEqual(view.calls.map(c=>c.url),['/files/operations/preview','/files/operations/preview','/files/operations/execute'])
  assert.equal(view.calls.at(-1).body.token,'frozen-token')
  assert.equal(view.events.length,1)
 }finally{view.app.unmount()}
})
test('单文件删除：点名到具体文件，取消不产生任何请求',async()=>{
 const view=await mount('DELETE',()=>({items:[]}))
 try{
  assert.match(view.html(),/确认要删除源文件「原件.txt」吗？/);assert.doesNotMatch(view.html(),/无法撤销|不受影响|可以操作|\/books/)
  assert.ok(!view.button('删除').props.disabled);await view.click('取消')
  assert.equal(view.props.modelValue,false);assert.equal(view.calls.length,0);assert.equal(view.events.length,0)
 }finally{view.app.unmount()}
})
test('多选删除部分失败时逐项交代结果与原因',async()=>{
 const view=await mount('DELETE',()=>({items:[{path:'/books/甲.txt',completed:true},{path:'/books/乙.txt',completed:false,reason:'文件正在使用'}]}),['/books/甲.txt','/books/乙.txt'])
 try{
  await view.click('删除')
  assert.deepEqual(view.calls.map(c=>c.url),['/files/operations/submit'])
  assert.match(view.html(),/已完成 1 \/ 2/);assert.match(view.html(),/乙.txt/);assert.match(view.html(),/文件正在使用/)
  assert.deepEqual(view.events[0].items.filter(i=>!i.completed).map(i=>i.path),['/books/乙.txt']);assert.equal(view.events[0].uncertain,false)
 }finally{view.app.unmount()}
})
test('执行结果不确定时不报成功，也不自动重试',async()=>{
 const view=await mount('RENAME',()=>{throw Error('结果暂无法确认，请刷新目录')})
 try{await view.edit('新名.txt');await view.click('重命名')
  assert.match(view.html(),/结果暂无法确认/);assert.doesNotMatch(view.html(),/已完成/)
  assert.equal(view.calls.length,1);assert.equal(view.events[0].uncertain,true)
  assert.deepEqual(view.events[0].items.map(i=>[i.path,i.completed]),[['/books/原件.txt',false]])
 }finally{view.app.unmount()}
})
test('迟到的旧响应不得在对话框关闭后回写或再次提交',async()=>{
 let release;const waiting=new Promise(resolve=>release=resolve)
 const view=await mount('RENAME',()=>waiting)
 try{await view.edit('新名.txt');await view.click('重命名');assert.ok(view.button('重命名').props.disabled)
  view.props.modelValue=false;await settle();release({items:[{path:'/books/原件.txt',completed:true}]});await settle()
  assert.equal(view.calls.length,1);assert.equal(view.events.length,0);assert.equal(view.props.modelValue,false)
 }finally{view.app.unmount()}
})
