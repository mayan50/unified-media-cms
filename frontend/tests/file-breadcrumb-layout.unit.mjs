import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript')
const source=readFileSync(new URL('../src/utils/fileBreadcrumbLayout.ts',import.meta.url),'utf8')
const code=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText
const module={exports:{}};new Function('module','exports',code)(module,module.exports)
const hide=module.exports.hiddenBreadcrumbIndexes
test('keep every ancestor when measured text fits',()=>assert.deepEqual(hide([60,60,60,60,60],460,60,28,20),[]))
test('fold as few ancestors as possible, including first when necessary',()=>{
  assert.deepEqual(hide([60,60,60,60,60],440,60,28,20),[0])
  assert.deepEqual(hide([60,60,60,60,60],420,60,28,20),[0,1])
})
test('narrow space retains current rather than forcing ancestors into second line',()=>{
  assert.deepEqual(hide([600,600,600],240,60,28,20),[0,1])
  assert.deepEqual(hide([60,60,60,60,60],1,60,28,20),[0,1,2,3])
  assert.deepEqual(hide([600],240,60,28,20),[])
})
test('current directory is never hidden for any width',()=>{
  for(let width=1;width<2000;width+=17){
    const indexes=hide([60,110,120,130,160],width,60,28,20)
    assert.ok(!indexes.includes(4));assert.ok(indexes.every((value,index)=>value===index))
  }
})
