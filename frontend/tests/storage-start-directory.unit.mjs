import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test,beforeEach} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript'),module={exports:{}}
const code=ts.transpileModule(readFileSync(new URL('../src/utils/storageStartDirectory.ts',import.meta.url),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText
new Function('exports','globalThis',code)(module.exports,globalThis)
const {resolveStartDirectory,isValidStartDirectory,readStartDirectory,rememberStartDirectory,forgetStartDirectory}=module.exports
const KEY='umcms.storage.startDirectory.v1'
function fakeStorage(){
  const map=new Map()
  return {map,api:{getItem:k=>map.get(k)??null,setItem:(k,v)=>{map.set(k,v)},removeItem:k=>{map.delete(k)}}}
}
beforeEach(()=>{Object.defineProperty(globalThis,'localStorage',{value:fakeStorage().api,configurable:true,writable:true})})

test('start directory order: explicit path wins, then valid memory, then the node root',()=>{
  assert.equal(resolveStartDirectory('/explicit/deep','/remembered'),'/explicit/deep')
  assert.equal(resolveStartDirectory('','/remembered'),'/remembered')
  assert.equal(resolveStartDirectory('   ','/remembered'),'/remembered')
  assert.equal(resolveStartDirectory('',null),'/')
  assert.equal(resolveStartDirectory(undefined,undefined),'/')
  // 记忆本身不合法时不能当起点。
  assert.equal(resolveStartDirectory('','../relative'),'/')
  assert.equal(resolveStartDirectory('',String.raw`C:\Windows`),'/')
})

test('only absolute, control-free, non-root paths count as a usable memory',()=>{
  assert.equal(isValidStartDirectory('/books/2024'),true)
  assert.equal(isValidStartDirectory('/'),false)
  assert.equal(isValidStartDirectory(''),false)
  assert.equal(isValidStartDirectory('books'),false)
  assert.equal(isValidStartDirectory('/books\u0000evil'),false)
  assert.equal(isValidStartDirectory('/'+'a'.repeat(1100)),false)
  assert.equal(isValidStartDirectory(42),false)
})

test('memory is per node, ignores root, and survives a corrupted store',()=>{
  rememberStartDirectory('local','/books/2024')
  rememberStartDirectory('cloud','/1001/2002')
  assert.equal(readStartDirectory('local'),'/books/2024')
  assert.equal(readStartDirectory('cloud'),'/1001/2002')
  // 根目录等于默认起点，不必记，也不能覆盖已有记忆。
  rememberStartDirectory('local','/')
  assert.equal(readStartDirectory('local'),'/books/2024')
  rememberStartDirectory('local','relative/path')
  assert.equal(readStartDirectory('local'),'/books/2024')
  assert.equal(readStartDirectory(''),null)
  assert.equal(readStartDirectory(null),null)
  localStorage.setItem(KEY,'{not json')
  assert.equal(readStartDirectory('local'),null)
  localStorage.setItem(KEY,'["array"]')
  assert.equal(readStartDirectory('local'),null)
  localStorage.setItem(KEY,JSON.stringify({local:'/kept',broken:7,'bad\u0000id':'/x'}))
  assert.equal(readStartDirectory('local'),'/kept')
  assert.equal(readStartDirectory('broken'),null)
  assert.equal(readStartDirectory('bad\u0000id'),null)
})

test('memory stays silent when storage is unavailable, and forget is path-guarded',()=>{
  rememberStartDirectory('local','/books')
  // 慢响应场景：忘掉旧路径时，若记忆已被新选择覆盖则不动。
  forgetStartDirectory('local','/stale')
  assert.equal(readStartDirectory('local'),'/books')
  forgetStartDirectory('local','/books')
  assert.equal(readStartDirectory('local'),null)
  rememberStartDirectory('local','/books')
  forgetStartDirectory('local')
  assert.equal(readStartDirectory('local'),null)
  Object.defineProperty(globalThis,'localStorage',{value:{getItem(){throw new Error('denied')},setItem(){throw new Error('denied')},removeItem(){throw new Error('denied')}},configurable:true,writable:true})
  assert.equal(readStartDirectory('local'),null)
  assert.doesNotThrow(()=>rememberStartDirectory('local','/books'))
  assert.doesNotThrow(()=>forgetStartDirectory('local','/books'))
})
