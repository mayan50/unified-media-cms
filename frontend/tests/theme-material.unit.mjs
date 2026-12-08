import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript')
const {createPinia,setActivePinia}=require('pinia'),{nextTick}=require('vue')
function load(file){
  const code=ts.transpileModule(readFileSync(new URL(file,import.meta.url),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText
  const module={exports:{}}
  new Function('require','module','exports',code)(id=>id==='../theme/palettes'?load('../src/theme/palettes.ts'):require(id),module,module.exports)
  return module.exports
}
test('material and brightness persist independently with safe unknown-material fallback',async()=>{
  const saved=new Map([['theme','light'],['theme-material','unknown']]),attributes=new Map()
  globalThis.localStorage={getItem:key=>saved.get(key)||null,setItem:(key,value)=>saved.set(key,value)}
  globalThis.document={documentElement:{setAttribute:(key,value)=>attributes.set(key,value),style:{setProperty(){}}}}
  try {
    setActivePinia(createPinia());const {useThemeStore,materials}=load('../src/stores/theme.ts');const store=useThemeStore()
    assert.equal(store.material,'classic');assert.equal(store.mode,'light')
    for(const material of materials){store.material=material;await nextTick();assert.equal(attributes.get('data-material'),material);assert.equal(saved.get('theme-material'),material);assert.equal(store.mode,'light')}
    store.toggle();await nextTick();assert.equal(store.mode,'dark');assert.equal(store.material,'liquid')
    setActivePinia(createPinia());const restored=useThemeStore();assert.equal(restored.mode,'dark');assert.equal(restored.material,'liquid')
  }finally{delete globalThis.localStorage;delete globalThis.document}
})
